/*******************************************************************************
 * Copyright (C) 2011, Jens Baumgart <jens.baumgart@sap.com>
 * Copyright (C) 2012, Markus Duft <markus.duft@salomon.at>
 * Copyright (C) 2012, 2013 Robin Stocker <robin@nibor.org>
 * Copyright (C) 2016, Thomas Wolf <thomas.wolf@paranor.ch>
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.egit.core.internal.indexdiff;

import java.io.File;
import java.io.IOException;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.resources.WorkspaceJob;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.MultiStatus;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.IJobChangeListener;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.jobs.JobGroup;
import org.eclipse.egit.core.Activator;
import org.eclipse.egit.core.EclipseGitProgressTransformer;
import org.eclipse.egit.core.IteratorService;
import org.eclipse.egit.core.JobFamilies;
import org.eclipse.egit.core.RepositoryCache;
import org.eclipse.egit.core.RepositoryUtil;
import org.eclipse.egit.core.UnitOfWork;
import org.eclipse.egit.core.internal.CoreText;
import org.eclipse.egit.core.internal.SafeRunnable;
import org.eclipse.egit.core.internal.job.RuleUtil;
import org.eclipse.egit.core.internal.trace.GitTraceLocation;
import org.eclipse.egit.core.internal.util.ProjectUtil;
import org.eclipse.egit.core.internal.util.ResourceUtil;
import org.eclipse.jgit.annotations.Nullable;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheIterator;
import org.eclipse.jgit.errors.IndexReadException;
import org.eclipse.jgit.events.IndexChangedListener;
import org.eclipse.jgit.events.ListenerHandle;
import org.eclipse.jgit.events.RefsChangedListener;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.IndexDiff;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.submodule.SubmoduleWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.WorkingTreeIterator;
import org.eclipse.jgit.treewalk.filter.InterIndexDiffFilter;
import org.eclipse.jgit.treewalk.filter.TreeFilter;
import org.eclipse.jgit.treewalk.filter.PathFilterGroup;
import org.eclipse.osgi.util.NLS;

/**
 * This class caches the {@link IndexDiff} for a given repository. The cache
 * listens for changes in the related repository and notifies listeners about
 * changes.
 *
 */
public class IndexDiffCacheEntry {

	private static final int RESOURCE_LIST_UPDATE_LIMIT = 1000;

	private final File repositoryGitDir;

	private final String repositoryName;

	private volatile IndexDiffData indexDiffData;

	private volatile IndexDiffReloadJob reloadJob;

	/** Guards {@link #reloadJob} and {@link #reloadRequested}. */
	private final Object reloadLock = new Object();

	/** Set when changes arrive while a full re-computation is running. */
	private boolean reloadRequested;

	private IndexDiffUpdateJob updateJob;

	private DirCache lastIndex;

	// used to serialize index diff update jobs
	private ReentrantLock lock = new ReentrantLock(true);

	private CopyOnWriteArrayList<IndexDiffChangedListener> listeners = new CopyOnWriteArrayList<>();

	private final IndexChangedListener indexChangedListener = event -> refreshIndexDelta();

	/** HEAD commit the current {@link #indexDiffData} was computed against. */
	private volatile ObjectId headCommit;

	private final Job refsChangedJob = new Job(
			"EGit index diff refs changed") { //$NON-NLS-1$

		@Override
		protected IStatus run(IProgressMonitor monitor) {
			return handleRefsChanged(monitor);
		}

		@Override
		public boolean belongsTo(Object family) {
			return JobFamilies.INDEX_DIFF_CACHE_UPDATE.equals(family)
					|| super.belongsTo(family);
		}
	};

	// Scheduling a job that is already waiting is a no-op, so bursts coalesce
	private final RefsChangedListener refsChangedListener = event -> refsChangedJob
			.schedule();

	private final Set<ListenerHandle> listenerHandles = new HashSet<>();

	/**
	 * Keep hard references to submodules -- we need them in the cache at least
	 * as long as the parent repository.
	 */
	private final Map<Repository, String> submodules = new HashMap<>();

	private record SubmoduleState(IndexDiffData data, ObjectId head) {
	}

	// A submodule notifying with the same data and HEAD again only had other
	// refs changed, which does not affect its status in the parent
	private final Map<Repository, SubmoduleState> submoduleStates = new ConcurrentHashMap<>();

	private final IndexDiffChangedListener submoduleListener = (submodule,
			diffData) -> {
		String path = submodules.get(submodule);
		if (path == null) {
			return;
		}
		ObjectId head;
		try {
			head = resolveHead(submodule);
		} catch (IOException e) {
			head = null;
		}
		SubmoduleState previous = submoduleStates.put(submodule,
				new SubmoduleState(diffData, head));
		if (previous == null || diffData == null || previous.data() != diffData
				|| head == null || !head.equals(previous.head())) {
			scheduleUpdateJob(Collections.singletonList(path),
					Collections.emptyList());
		}
	};

	private IResourceChangeListener resourceChangeListener;

	/**
	 * Shared {@link JobGroup} used to cap the number of full index diff reloads
	 * that run concurrently, across all repositories, at two. The {@code Job}
	 * manager itself is aware of a {@link JobGroup}'s {@code maxThreads}: a
	 * reload job that is scheduled while two others belonging to this group are
	 * already running simply stays queued (in {@link Job#WAITING} state) until
	 * a slot frees up.
	 */
	private static final JobGroup RELOAD_JOB_GROUP = new JobGroup(
			"EGit index diff reload", 2, 0) { //$NON-NLS-1$

		@Override
		protected boolean shouldCancel(IStatus lastCompletedJobResult,
				int numberOfFailedJobs, int numberOfCanceledJobs) {
			// A failed/cancelled reload must not affect other reload jobs
			return false;
		}

		@Override
		protected MultiStatus computeGroupResult(List<IStatus> jobResults) {
			// Don't accumulate results in this long-lived (static) group:
			// reload jobs will log their errors themselves instead.
			return new MultiStatus(Activator.PLUGIN_ID, 0, getName());
		}
	};

	/**
	 * @param repository
	 * @param listener
	 *            can be null
	 */
	public IndexDiffCacheEntry(Repository repository,
			@Nullable IndexDiffChangedListener listener) {
		this.repositoryGitDir = repository.getDirectory();
		this.repositoryName = RepositoryUtil.INSTANCE
				.getRepositoryName(repository);
		if (listener != null) {
			addIndexDiffChangedListener(listener);
		}

		listenerHandles.add(repository.getListenerList()
				.addIndexChangedListener(indexChangedListener));
		listenerHandles.add(repository.getListenerList()
				.addRefsChangedListener(refsChangedListener));
		// Add a listener also to all submodules in order to be notified when
		// a branch switch or so occurs in a submodule.
		RepositoryCache cache = RepositoryCache.INSTANCE;
		try {
			UnitOfWork.run(repository, () -> {
				try (SubmoduleWalk walk = SubmoduleWalk.forIndex(repository)) {
					walk.setBuilderFactory(() -> cache.getBuilder(false, false));
					while (walk.next()) {
						Repository submodule = walk.getRepository();
						if (submodule != null && !submodule.isBare()) {
							submodules.put(submodule, walk.getPath());
							IndexDiffCacheEntry submoduleCache = IndexDiffCache.INSTANCE
									.getIndexDiffCacheEntry(submodule);
							if (submoduleCache != null) {
								submoduleCache.addIndexDiffChangedListener(
										submoduleListener);
							}
						}
					}
				}
			});
		} catch (IOException ex) {
			ILog.of(getClass()).error(MessageFormat.format(
					CoreText.IndexDiffCacheEntry_errorCalculatingIndexDelta,
					repository), ex);
		}
		refsChangedJob.setSystem(true);
		scheduleReloadJob("IndexDiffCacheEntry construction"); //$NON-NLS-1$
		createResourceChangeListener();
		if (!repository.isBare()) {
			try {
				lastIndex = DirCache.read(repository.getIndexFile(),
						repository.getFS());
			} catch (IOException ex) {
				ILog.of(getClass()).error(MessageFormat.format(
						CoreText.IndexDiffCacheEntry_errorCalculatingIndexDelta,
						repository), ex);
			}
		}
	}

	private @Nullable Repository getRepository() {
		Repository repository = RepositoryCache.INSTANCE
				.getRepository(repositoryGitDir);
		if (repository == null) {
			return null;
		}
		File directory = repository.getDirectory();
		if (directory == null || !directory.exists()) {
			return null;
		}
		return repository;
	}

	/**
	 * Use this method to register an {@link IndexDiffChangedListener}. The
	 * listener is notified when a new index diff is available.
	 *
	 * @param listener
	 */
	public void addIndexDiffChangedListener(IndexDiffChangedListener listener) {
		listeners.addIfAbsent(listener);
	}

	/**
	 * @param listener
	 */
	public void removeIndexDiffChangedListener(IndexDiffChangedListener listener) {
		listeners.remove(listener);
	}

	/**
	 * This method creates (but does not start) a {@link Job} that refreshes all
	 * open projects related to the repository and afterwards triggers the
	 * (asynchronous) recalculation of the {@link IndexDiff}. This ensures that
	 * the {@link IndexDiff} calculation is not working on out-dated resources.
	 *
	 * @return new job ready to be scheduled, never null
	 */
	public Job createRefreshResourcesAndIndexDiffJob() {
		String jobName = MessageFormat
				.format(CoreText.IndexDiffCacheEntry_refreshingProjects,
						repositoryName);
		Job job = new WorkspaceJob(jobName) {

			@Override
			public IStatus runInWorkspace(IProgressMonitor monitor) {
				Repository repository = getRepository();
				if (repository == null) {
					return Status.CANCEL_STATUS;
				}
				final long start = System.currentTimeMillis();
				ISchedulingRule rule = RuleUtil.getRule(repository);
				try {
					Job.getJobManager().beginRule(rule, monitor);
					try {
						IProject[] validOpenProjects = ProjectUtil
								.getValidOpenProjects(repository);
						repository = null;
						ResourcesPlugin.getWorkspace()
								.run(pm -> ProjectUtil.refreshResources(
										validOpenProjects, pm), null,
										IWorkspace.AVOID_UPDATE, monitor);
					} catch (CoreException e) {
						return Activator.error(e.getMessage(), e);
					}
					if (Activator.getDefault().isDebugging()) {
						final long refresh = System.currentTimeMillis();
						ILog.of(getClass()).info("Resources refresh took " //$NON-NLS-1$
								+ (refresh - start) + " ms for " //$NON-NLS-1$
								+ repositoryName);

					}
				} catch (OperationCanceledException e) {
					return Status.CANCEL_STATUS;
				} finally {
					Job.getJobManager().endRule(rule);
					repository = null;
				}
				refresh();
				Job next = reloadJob;
				if (next != null) {
					try {
						next.join();
					} catch (InterruptedException e) {
						return Status.CANCEL_STATUS;
					}
				}
				if (Activator.getDefault().isDebugging()) {
					final long refresh = System.currentTimeMillis();
					ILog.of(getClass()).info("Diff took " + (refresh - start) //$NON-NLS-1$
							+ " ms for " + repositoryName); //$NON-NLS-1$

				}
				return Status.OK_STATUS;
			}

		};
		return job;
	}

	/**
	 * Trigger a new index diff calculation manually
	 */
	public void refresh() {
		scheduleReloadJob("Refresh called"); //$NON-NLS-1$
	}

	/**
	 * Trigger a new index diff calculation manually for the passed files.
	 *
	 * @param filesToRefresh (repository-relative paths)
	 */
	public void refreshFiles(final Collection<String> filesToRefresh) {
		List<IResource> resources = Collections.emptyList();
		scheduleUpdateJob(filesToRefresh, resources);
	}

	/**
	 * Refreshes all resources that changed in the index since the last call to
	 * this method. This is suitable for incremental updates on index changed
	 * events
	 *
	 * For bare repositories this does nothing.
	 */
	private void refreshIndexDelta() {
		Repository repository = getRepository();
		if (repository == null || repository.isBare()) {
			return;
		}
		try {
			DirCache currentIndex = DirCache.read(repository.getIndexFile(),
					repository.getFS());
			DirCache oldIndex = lastIndex;

			lastIndex = currentIndex;

			if (oldIndex == null) {
				refresh(); // full refresh in case we have no data to compare.
				return;
			}

			Set<String> paths = new TreeSet<>();
			try (TreeWalk walk = new TreeWalk(repository)) {
				walk.addTree(new DirCacheIterator(oldIndex));
				walk.addTree(new DirCacheIterator(currentIndex));
				walk.setFilter(new InterIndexDiffFilter());

				while (walk.next()) {
					if (walk.isSubtree())
						walk.enterSubtree();
					else
						paths.add(walk.getPathString());
				}
			}

			if (!paths.isEmpty())
				refreshFiles(paths);

		} catch (IOException ex) {
			ILog.of(getClass()).error(MessageFormat.format(
					CoreText.IndexDiffCacheEntry_errorCalculatingIndexDelta,
					repository), ex);
			scheduleReloadJob("Exception while calculating index delta, doing full reload instead"); //$NON-NLS-1$
		}
	}

	/*
	 * Updates the status after a ref change. Only a different HEAD commit
	 * changes the status, and then only for the paths that differ between the
	 * old and the new HEAD tree.
	 */
	private IStatus handleRefsChanged(IProgressMonitor monitor) {
		Repository repository = getRepository();
		if (repository == null) {
			return Status.CANCEL_STATUS;
		}
		if (indexDiffData == null || headCommit == null || reloadJob != null
				|| repository.isBare()) {
			scheduleReloadJob("RefsChanged"); //$NON-NLS-1$
			return Status.OK_STATUS;
		}
		lock.lock();
		try {
			if (!Objects.equals(headCommit, resolveHead(repository))) {
				IndexDiffData result = calcIndexDiffDataIncremental(monitor,
						getUpdateJobName(), repository,
						Collections.emptyList(), Collections.emptyList());
				if (monitor.isCanceled() || result == null) {
					return Status.CANCEL_STATUS;
				}
				indexDiffData = result;
			}
			// Also on an unchanged HEAD: labels show branch names and tracking
			notifyListeners(repository);
			return Status.OK_STATUS;
		} catch (IOException e) {
			scheduleReloadJob("RefsChanged, cannot compare HEAD trees"); //$NON-NLS-1$
			return Status.OK_STATUS;
		} finally {
			lock.unlock();
		}
	}

	private static Set<String> changedPaths(Repository repository,
			ObjectId oldHead, ObjectId newHead) throws IOException {
		Set<String> paths = new TreeSet<>();
		try (RevWalk rw = new RevWalk(repository);
				TreeWalk walk = new TreeWalk(repository)) {
			walk.addTree(rw.parseCommit(oldHead).getTree());
			walk.addTree(rw.parseCommit(newHead).getTree());
			walk.setRecursive(true);
			walk.setFilter(TreeFilter.ANY_DIFF);
			while (walk.next()) {
				paths.add(walk.getPathString());
			}
		}
		return paths;
	}

	private static @Nullable ObjectId resolveHead(Repository repository)
			throws IOException {
		Ref head = repository.exactRef(Constants.HEAD);
		return head == null ? null : head.getObjectId();
	}

	/**
	 * The method returns the current index diff or null. Null is returned if
	 * the first index diff calculation has not completed yet.
	 *
	 * @return index diff
	 */
	public IndexDiffData getIndexDiff() {
		return indexDiffData;
	}

	/**
	 * THIS METHOD IS PROTECTED FOR TESTS ONLY!
	 *
	 * @param trigger
	 */
	protected void scheduleReloadJob(final String trigger) {
		synchronized (reloadLock) {
			if (reloadJob != null) {
				if (reloadJob.isPending()) {
					return;
				}
				if (reloadJob.getState() == Job.RUNNING) {
					// Computing the full status is expensive. Let the running
					// computation finish and repeat it once afterwards instead
					// of cancelling it and starting all over again.
					reloadRequested = true;
					return;
				}
				reloadJob.cancel();
			}
			if (updateJob != null) {
				updateJob.cleanupAndCancel();
			}

			if (getRepository() == null) {
				return;
			}
			reloadJob = createReloadJob(trigger);
			reloadJob.setSystem(true);
			// Cap full-reload concurrency across all repositories at two by
			// putting every reload job into the same shared JobGroup.
			reloadJob.setJobGroup(RELOAD_JOB_GROUP);
			reloadJob.addJobChangeListener(IJobChangeListener.onDone(event -> {
				// The job manager defers logging of errors of jobs in a group
				// and the group's own logging is disabled in
				// computeGroupResult(), so log errors here instead.
				IStatus result = event.getResult();
				if (result.matches(IStatus.ERROR)) {
					ILog.of(IndexDiffCacheEntry.class).log(result);
				}
			}));
			reloadJob.schedule();
		}
	}

	private void rerunIfRequested(IndexDiffReloadJob finishedJob) {
		synchronized (reloadLock) {
			if (reloadJob != finishedJob) {
				// Disposed, or already replaced by a newer job
				return;
			}
			// The job calling this is done, but is still in state RUNNING until
			// it returns. Drop it, so that a trigger arriving in that window
			// creates a new job instead of waiting for a re-run that nobody
			// would do any more.
			reloadJob = null;
			if (reloadRequested) {
				reloadRequested = false;
				// Defensive: nothing cancels the group today. A job scheduled
				// into a canceling group would never run and block the group
				// for good.
				if (RELOAD_JOB_GROUP.getState() == JobGroup.CANCELING) {
					return;
				}
				// Still under the lock, so that dispose() cannot slip in
				scheduleReloadJob("Changes arrived while computing the status"); //$NON-NLS-1$
			}
		}
	}

	private IndexDiffReloadJob createReloadJob(final String trigger) {
		return new IndexDiffReloadJob(getReloadJobName()) {

			@Override
			protected IStatus reload(IProgressMonitor monitor) {
				lock.lock();
				try {
					if (monitor.isCanceled()) {
						return Status.CANCEL_STATUS;
					}
					long startTime = System.currentTimeMillis();
					Repository repository = getRepository();
					if (repository == null) {
						return Status.CANCEL_STATUS;
					}
					IndexDiffData result = calcIndexDiffDataFull(monitor,
							getName(), repository);
					if (monitor.isCanceled() || (result == null)) {
						return Status.CANCEL_STATUS;
					}
					indexDiffData = result;
					if (GitTraceLocation.INDEXDIFFCACHE.isActive()) {
						long time = System.currentTimeMillis() - startTime;
						StringBuilder message = new StringBuilder(
								getTraceMessage(time));
						GitTraceLocation.getTrace().trace(
								GitTraceLocation.INDEXDIFFCACHE.getLocation(),
								message.append(indexDiffData.toString())
										.toString());
					}
					notifyListeners(repository);
					return Status.OK_STATUS;
				} catch (IndexReadException e) {
					return Activator.error(CoreText.IndexDiffCacheEntry_cannotReadIndex, e);
				} catch (IOException e) {
					if (GitTraceLocation.INDEXDIFFCACHE.isActive())
						GitTraceLocation.getTrace().trace(
								GitTraceLocation.INDEXDIFFCACHE.getLocation(),
								"Calculating IndexDiff failed", e); //$NON-NLS-1$
					return Status.OK_STATUS;
				} finally {
					lock.unlock();
				}
			}

			private String getTraceMessage(long time) {
				return NLS
						.bind("\nUpdated IndexDiffData in {0} ms\nReason: {1}\nRepository: {2}\n", //$NON-NLS-1$
						new Object[] { Long.valueOf(time), trigger,
								repositoryGitDir });
			}

			@Override
			protected void finished() {
				rerunIfRequested(this);
			}

			@Override
			public boolean belongsTo(Object family) {
				if (JobFamilies.INDEX_DIFF_CACHE_UPDATE.equals(family)) {
					return true;
				}
				return super.belongsTo(family);
			}

		};
	}

	/**
	 * THIS METHOD IS PROTECTED FOR TESTS ONLY!
	 *
	 * @param filesToUpdate
	 * @param resourcesToUpdate
	 */
	protected void scheduleUpdateJob(final Collection<String> filesToUpdate,
			final Collection<IResource> resourcesToUpdate) {
		if (getRepository() == null) {
			return;
		}
		IndexDiffReloadJob currentReloadJob = reloadJob;
		if (currentReloadJob != null && currentReloadJob.isPending()) {
			return;
		}
		if (shouldReload(filesToUpdate)) {
			// Calculate new IndexDiff if too many resources changed
			// This happens e.g. when a project is opened
			scheduleReloadJob("Too many resources changed: " + filesToUpdate.size()); //$NON-NLS-1$
			return;
		}

		if (updateJob != null) {
			updateJob.addChanges(filesToUpdate, resourcesToUpdate);
			return;
		}
		updateJob = new IndexDiffUpdateJob(getUpdateJobName(), 10) {
			@Override
			protected IStatus updateIndexDiff(Collection<String> files,
					Collection<IResource> resources,
					IProgressMonitor monitor) {
				if (monitor.isCanceled()) {
					return Status.CANCEL_STATUS;
				}

				// second check here is required because we collect changes
				if (shouldReload(files)) {
					// Calculate new IndexDiff if too many resources changed
					// This happens e.g. when a project is opened
					scheduleReloadJob("Too many resources changed: " + files.size()); //$NON-NLS-1$
					return Status.CANCEL_STATUS;
				}

				if (monitor.isCanceled()) {
					return Status.CANCEL_STATUS;
				}
				lock.lock();
				try {
					long startTime = System.currentTimeMillis();
					Repository repository = getRepository();
					if (repository == null) {
						return Status.CANCEL_STATUS;
					}
					IndexDiffData result = calcIndexDiffDataIncremental(monitor,
							getName(), repository, files, resources);
					if (monitor.isCanceled() || (result == null)) {
						return Status.CANCEL_STATUS;
					}
					indexDiffData = result;
					if (GitTraceLocation.INDEXDIFFCACHE.isActive()) {
						long time = System.currentTimeMillis() - startTime;
						StringBuilder message = new StringBuilder(
								NLS.bind(
										"Updated IndexDiffData based on resource list (length = {0}) in {1} ms\n", //$NON-NLS-1$
										Integer.valueOf(resources
												.size()), Long.valueOf(time)));
						GitTraceLocation.getTrace().trace(
								GitTraceLocation.INDEXDIFFCACHE.getLocation(),
								message.append(indexDiffData.toString())
								.toString());
					}
					notifyListeners(repository);
					return Status.OK_STATUS;
				} catch (IOException e) {
					if (GitTraceLocation.INDEXDIFFCACHE.isActive()) {
						GitTraceLocation.getTrace().trace(
								GitTraceLocation.INDEXDIFFCACHE.getLocation(),
								"Calculating IndexDiff failed", e); //$NON-NLS-1$
					}
					return Status.OK_STATUS;
				} finally {
					lock.unlock();
				}
			}
			@Override
			public boolean belongsTo(Object family) {
				if (JobFamilies.INDEX_DIFF_CACHE_UPDATE.equals(family)) {
					return true;
				}
				return super.belongsTo(family);
			}

		};

		updateJob.addChanges(filesToUpdate, resourcesToUpdate);
	}

	/**
	 * Check if the index update or reload is recommended for given files
	 *
	 * @param filesToUpdate
	 * @return true if the reload operation is preferred
	 */
	protected boolean shouldReload(final Collection<String> filesToUpdate) {
		return filesToUpdate.size() > RESOURCE_LIST_UPDATE_LIMIT;
	}

	private IndexDiffData calcIndexDiffDataIncremental(IProgressMonitor monitor,
			String jobName, Repository repository,
			Collection<String> filesToUpdate,
			Collection<IResource> resourcesToUpdate) throws IOException {
		if (indexDiffData == null)
			// Incremental update not possible without prior indexDiffData
			// -> do full refresh instead
			return calcIndexDiffDataFull(monitor, jobName, repository);

		ObjectId head = resolveHead(repository);
		ObjectId oldHead = headCommit;
		Collection<String> files = filesToUpdate;
		if (!Objects.equals(head, oldHead)) {
			if (head == null || oldHead == null) {
				return calcIndexDiffDataFull(monitor, jobName, repository);
			}
			Set<String> all = changedPaths(repository, oldHead, head);
			all.addAll(filesToUpdate);
			if (shouldReload(all)) {
				return calcIndexDiffDataFull(monitor, jobName, repository);
			}
			files = all;
		}
		Collection<String> updatePaths = files;
		if (updatePaths.isEmpty()) {
			headCommit = head;
			return indexDiffData;
		}

		EclipseGitProgressTransformer jgitMonitor = new EclipseGitProgressTransformer(
				monitor);

		List<String> treeFilterPaths = calcTreeFilterPaths(updatePaths);

		return UnitOfWork.run(repository, () -> {
			WorkingTreeIterator iterator = IteratorService
					.createInitialIterator(repository);
			if (iterator == null)
				return null; // workspace is closed
			IndexDiff diffForChangedResources = new CachedSubmoduleIndexDiff(
					repository, head, iterator);
			diffForChangedResources.setFilter(
					PathFilterGroup.createFromStrings(treeFilterPaths));
			diffForChangedResources.diff(jgitMonitor, 0, 0, jobName,
					() -> RepositoryCache.INSTANCE.getBuilder(true, true));
			IndexDiffData previous = indexDiffData;
			if (previous == null) {
				// Can happen when the index diff cache entry is already
				// disposed, but the updateJob is still running (and about to
				// cancel).
				return null;
			}
			headCommit = head;
			return new IndexDiffData(previous, updatePaths, resourcesToUpdate,
					diffForChangedResources);
		});
	}

	/*
	 * In the case when a file to update was in a folder that was untracked
	 * before, we need to visit more that just the file. E.g. when the file is
	 * now tracked, the folder is no longer untracked but maybe some sub folders
	 * have become newly untracked.
	 */
	private List<String> calcTreeFilterPaths(Collection<String> filesToUpdate) {
		List<String> paths = new ArrayList<>();
		for (String fileToUpdate : filesToUpdate) {
			for (String untrackedFolder : indexDiffData.getUntrackedFolders()) {
				if (fileToUpdate.startsWith(untrackedFolder)
						&& !fileToUpdate.equals(untrackedFolder)) {
					paths.add(untrackedFolder);
				}
			}
			paths.add(fileToUpdate);
		}
		return paths;
	}

	private void notifyListeners(Repository repository) {
		for (IndexDiffChangedListener listener : listeners) {
			SafeRunnable.run(
					() -> listener.indexDiffChanged(repository, indexDiffData));
		}
	}

	private IndexDiffData calcIndexDiffDataFull(IProgressMonitor monitor,
			String jobName, Repository repository)
			throws IOException {
		EclipseGitProgressTransformer jgitMonitor = new EclipseGitProgressTransformer(
				monitor);

		return UnitOfWork.run(repository, () -> {
			WorkingTreeIterator iterator = IteratorService
					.createInitialIterator(repository);
			if (iterator == null)
				return null; // workspace is closed
			ObjectId head = resolveHead(repository);
			IndexDiff newDiff = new CachedSubmoduleIndexDiff(repository, head,
					iterator);
			newDiff.diff(jgitMonitor, 0, 0, jobName,
					() -> RepositoryCache.INSTANCE.getBuilder(true, true));
			headCommit = head;
			return new IndexDiffData(newDiff);
		});
	}

	private String getReloadJobName() {
		return MessageFormat.format(CoreText.IndexDiffCacheEntry_reindexing,
				repositoryName);
	}

	private String getUpdateJobName() {
		return MessageFormat.format(
				CoreText.IndexDiffCacheEntry_reindexingIncrementally,
				repositoryName);
	}

	private void createResourceChangeListener() {
		resourceChangeListener = new IResourceChangeListener() {

			private final Map<IProject, IPath> deletedProjects = new HashMap<>();

			@Override
			public void resourceChanged(IResourceChangeEvent event) {
				if (event.getDelta() != null) {
					SkipNotInterestingDeltaVisitor skipNotInterestingVisitor = new SkipNotInterestingDeltaVisitor();
					try {
						event.getDelta().accept(skipNotInterestingVisitor);
						if (!skipNotInterestingVisitor
								.hasAtLeastOneInterestingDelta()) {
							return;
						}
					} catch (CoreException e) {
						ILog.of(getClass()).error(e.getMessage(), e);
					}
				}

				Repository repository = getRepository();
				if (repository == null) {
					ResourcesPlugin.getWorkspace()
							.removeResourceChangeListener(this);
					resourceChangeListener = null;
					return;
				}
				if (event.getType() == IResourceChangeEvent.PRE_DELETE) {
					// Deletion of a project.
					IResource resource = event.getResource();
					if (resource.getType() == IResource.PROJECT) {
						IPath projectPath = resource.getLocation();
						if (projectPath != null) {
							IPath repoPath = ResourceUtil
									.getRepositoryRelativePath(projectPath,
											repository);
							if (repoPath != null) {
								deletedProjects.put((IProject) resource,
										projectPath);
							}
						}
					}
					// Recomputing the index diff on PRE_DELETE might still find
					// the files/resources. We'll handle it in the POST_CHANGE
					// event for the deletion.
					return;
				}
				GitResourceDeltaVisitor visitor = new GitResourceDeltaVisitor(
						repository, deletedProjects);
				try {
					event.getDelta().accept(visitor);
				} catch (CoreException e) {
					ILog.of(getClass()).error(e.getMessage(), e);
					return;
				}
				if (visitor.getGitIgnoreChanged()) {
					scheduleReloadJob("A .gitignore changed"); //$NON-NLS-1$
				} else if (visitor.isProjectDeleted()) {
					scheduleReloadJob("A project was deleted"); //$NON-NLS-1$
				} else if (indexDiffData == null) {
					scheduleReloadJob("Resource changed, no diff available"); //$NON-NLS-1$
				} else {
					Collection<String> filesToUpdate = visitor
							.getFilesToUpdate();
					Collection<IResource> resourcesToUpdate = visitor
							.getResourcesToUpdate();
					if (!filesToUpdate.isEmpty()) {
						scheduleUpdateJob(filesToUpdate, resourcesToUpdate);
					}
				}
			}

		};
		ResourcesPlugin.getWorkspace().addResourceChangeListener(
				resourceChangeListener, IResourceChangeEvent.POST_CHANGE
						| IResourceChangeEvent.PRE_DELETE);
	}

	/**
	 * FOR TESTS ONLY
	 *
	 * @return job used to schedule incremental updates
	 */
	protected IndexDiffUpdateJob getUpdateJob() {
		return updateJob;
	}

	/**
	 * Dispose cache entry by removing listeners. Pending update or reload jobs
	 * are canceled.
	 */
	public void dispose() {
		for (ListenerHandle h : listenerHandles) {
			h.remove();
		}
		listenerHandles.clear();
		refsChangedJob.cancel();
		submodules.clear();
		submoduleStates.clear();
		if (resourceChangeListener != null) {
			ResourcesPlugin.getWorkspace().removeResourceChangeListener(resourceChangeListener);
		}
		listeners.clear();
		synchronized (reloadLock) {
			reloadRequested = false;
			if (reloadJob != null) {
				reloadJob.cancel();
				reloadJob = null;
			}
		}
		if (updateJob != null) {
			updateJob.cleanupAndCancel();
			updateJob = null;
		}
		indexDiffData = null;
		lastIndex = null;
	}

	private static abstract class IndexDiffReloadJob extends Job {

		private volatile boolean started;

		protected IndexDiffReloadJob(String name) {
			super(name);
		}

		@Override
		protected IStatus run(IProgressMonitor monitor) {
			started = true;
			try {
				return reload(monitor);
			} finally {
				finished();
			}
		}

		protected abstract IStatus reload(IProgressMonitor monitor);

		/** Called when {@link #reload(IProgressMonitor)} has returned. */
		protected abstract void finished();

		protected boolean isPending() {
			// A job canceled before it started never runs
			return !started && getState() != Job.NONE;
		}
	}
}
