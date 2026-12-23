/*******************************************************************************
 * Copyright (C) 2018, Thomas Wolf <thomas.wolf@paranor.ch>
 * Copyright (C) 2019, Matthias Sohn <matthias.sohn@sap.com>
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.egit.core.internal;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.eclipse.core.filesystem.URIUtil;
import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.IWorkspaceRoot;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.SubMonitor;
import org.eclipse.egit.core.Activator;
import org.eclipse.egit.core.RepositoryCache;
import org.eclipse.egit.core.internal.indexdiff.IndexDiffCache;
import org.eclipse.egit.core.internal.indexdiff.IndexDiffCacheEntry;
import org.eclipse.egit.core.internal.job.RuleUtil;
import org.eclipse.egit.core.internal.trace.GitTraceLocation;
import org.eclipse.egit.core.internal.util.ResourceUtil.ContainerLocationResolver;
import org.eclipse.egit.core.project.RepositoryMapping;
import org.eclipse.jgit.annotations.NonNull;
import org.eclipse.jgit.events.WorkingTreeModifiedEvent;
import org.eclipse.jgit.events.WorkingTreeModifiedListener;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.treewalk.FileTreeIterator;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.WorkingTreeOptions;
import org.eclipse.jgit.treewalk.filter.PathFilterGroup;

/**
 * Refreshes parts of the workspace changed by JGit operations. This will
 * not refresh any git-ignored resources since those are not reported in the
 * {@link WorkingTreeModifiedEvent}.
 */
public class ResourceRefreshHandler implements WorkingTreeModifiedListener {

	@Override
	public void onWorkingTreeModified(WorkingTreeModifiedEvent event) {
		if (event.isEmpty()) {
			return;
		}
		Repository repo = event.getRepository();
		if (repo == null || repo.isBare()) {
			return; // Should never occur
		}
		Repository cached = RepositoryCache.INSTANCE
				.getRepository(repo.getDirectory().getAbsoluteFile());
		if (cached == null) {
			// Someone is using JGit on some repository not (yet) managed by
			// EGit
			return;
		}
		if (GitTraceLocation.REFRESH.isActive()) {
			GitTraceLocation.getTrace().trace(
					GitTraceLocation.REFRESH.getLocation(),
					"Triggered refresh for repo: " + repo); //$NON-NLS-1$
		}
		try {
			refreshRepository(event,
					event.getRepository().getWorkTree().getAbsoluteFile(),
					null);
		} catch (OperationCanceledException oe) {
			return;
		} catch (CoreException e) {
			Activator.error(CoreText.Activator_refreshFailed, e);
		}
	}

	/**
	 * Refresh the Eclipse workspace resources in response to a
	 * {@link WorkingTreeModifiedEvent}.
	 *
	 * @param event
	 *            describing changes
	 * @param workTree
	 *            of the repository this event relates to
	 * @param monitor
	 *            for progress reporting and cancellation, may be {@code null}
	 *            if neither is desired
	 * @throws CoreException
	 */
	public void refreshRepository(WorkingTreeModifiedEvent event,
			File workTree, IProgressMonitor monitor)
			throws CoreException {
		SubMonitor progress = SubMonitor.convert(monitor, 2);
		if (progress.isCanceled()) {
			throw new OperationCanceledException();
		}
		if (event.isEmpty()) {
			progress.done();
			return; // Should actually not occur
		}
		Map<IPath, IProject> roots = getProjectLocations(workTree);
		if (roots.isEmpty()) {
			// No open projects from this repository in the workspace
			if (!event.getModified().isEmpty()
					|| !event.getDeleted().isEmpty()) {
				Set<String> toRefresh = new HashSet<>(event.getModified());
				toRefresh.addAll(event.getDeleted());
				refreshIndex(event.getRepository(), toRefresh);
			}
			progress.done();
			return;
		}
		IPath wt = new Path(workTree.getPath());
		List<String> needRefresh = new ArrayList<>();
		Map<IResource, Boolean> toRefresh = computeResources(
				event.getModified(), event.getDeleted(), wt, roots, needRefresh,
				progress.newChild(1));
		if (toRefresh.isEmpty()) {
			if (!needRefresh.isEmpty()) {
				refreshIndex(event.getRepository(), needRefresh);
			}
			return;
		}
		IWorkspace workspace = ResourcesPlugin.getWorkspace();
		IWorkspaceRunnable operation = innerMonitor -> {
			SubMonitor innerProgress = SubMonitor.convert(innerMonitor,
					toRefresh.size());
			if (GitTraceLocation.REFRESH.isActive()) {
				GitTraceLocation.getTrace().trace(
						GitTraceLocation.REFRESH.getLocation(),
						"Refreshing repository " + workTree + ' ' //$NON-NLS-1$
								+ toRefresh.size());
			}
			for (Map.Entry<IResource, Boolean> entry : toRefresh.entrySet()) {
				if (innerProgress.isCanceled()) {
					break;
				}
				entry.getKey().refreshLocal(
						entry.getValue().booleanValue()
								? IResource.DEPTH_INFINITE
								: IResource.DEPTH_ONE,
						innerProgress.newChild(1));
			}
			if (GitTraceLocation.REFRESH.isActive()) {
				GitTraceLocation.getTrace().trace(
						GitTraceLocation.REFRESH.getLocation(),
						"Refreshed repository " + workTree + ' ' //$NON-NLS-1$
								+ toRefresh.size());
			}
		};
		// No scheduling rule needed; IResource.refreshLocal() gets its own
		// rule. This workspace operation serves only to batch resource
		// update notifications.
		workspace.run(operation, null, IWorkspace.AVOID_UPDATE,
				progress.newChild(1));
		if (!needRefresh.isEmpty()) {
			refreshIndex(event.getRepository(), needRefresh);
		}
	}

	/**
	 * Refreshes all directories of the open projects shared with the given
	 * repository, except git-ignored ones.
	 *
	 * @param repository
	 *            to refresh the projects of
	 * @param monitor
	 *            for progress reporting and cancellation, may be {@code null}
	 *            if neither is desired
	 * @throws CoreException
	 *             if refreshing fails
	 * @throws IOException
	 *             if the working tree cannot be read
	 */
	public void refreshProjects(Repository repository,
			IProgressMonitor monitor) throws CoreException, IOException {
		SubMonitor progress = SubMonitor.convert(monitor, 2);
		Set<String> projects = new HashSet<>();
		List<String> refreshInIndex = new ArrayList<>();
		// Directories that must not be refreshed recursively. The root contains
		// the .git directory.
		Set<String> shallow = new HashSet<>();
		shallow.add(""); //$NON-NLS-1$
		for (IProject project : RuleUtil.getProjects(repository)) {
			if (!project.isAccessible()) {
				continue;
			}
			RepositoryMapping mapping = RepositoryMapping.getMapping(project);
			if (mapping == null || mapping.getRepository() != repository) {
				continue;
			}
			String path = mapping.getRepoRelativePath(project);
			if (path == null) {
				continue;
			}
			if (!project.getLocation()
					.append(IProjectDescription.DESCRIPTION_FILE_NAME).toFile()
					.exists()) {
				refreshInIndex.add(path + '/');
				continue;
			}
			projects.add(path);
			// Nested projects are refreshed on their own
			addParents(path, shallow);
			collectLinks(project, path, shallow);
		}
		if (!projects.isEmpty()) {
			List<String> directories = collectDirectories(repository, projects,
					shallow, refreshInIndex, progress.newChild(1));
			IPath workTree = new Path(
					repository.getWorkTree().getAbsolutePath());
			// No scheduling rule needed, see refreshRepository()
			ResourcesPlugin.getWorkspace().run(
					(IWorkspaceRunnable) m -> refreshDirectories(workTree,
							directories, shallow, refreshInIndex, m),
					null, IWorkspace.AVOID_UPDATE, progress.newChild(1));
		}
		if (!refreshInIndex.isEmpty()) {
			refreshIndex(repository, refreshInIndex);
		}
	}

	// Linked resources can be on any level of a project.
	private static void collectLinks(IProject project, String projectPath,
			Set<String> shallow) throws CoreException {
		project.accept(proxy -> {
			if (!proxy.isLinked()) {
				return true;
			}
			String path = proxy.requestFullPath().removeFirstSegments(1)
					.toString();
			addParents(projectPath.isEmpty() ? path : projectPath + '/' + path,
					shallow);
			return false;
		}, IContainer.INCLUDE_HIDDEN);
	}

	// Returns the non-ignored directories of the projects, parents first, and
	// adds those that must not be refreshed recursively to shallow.
	private static List<String> collectDirectories(Repository repository,
			Set<String> projects, Set<String> shallow,
			Collection<String> outside, SubMonitor progress)
			throws IOException {
		List<String> directories = new ArrayList<>();
		String project = null;
		boolean noGitLinks = repository.getConfig().get(WorkingTreeOptions.KEY)
				.isDirNoGitLinks();
		try (TreeWalk walk = new TreeWalk(repository)) {
			walk.addTree(new FileTreeIterator(repository));
			if (projects.contains("")) { //$NON-NLS-1$
				project = ""; //$NON-NLS-1$
				directories.add(project);
			} else {
				walk.setFilter(PathFilterGroup.createFromStrings(projects));
			}
			walk.setRecursive(false);
			while (walk.next()) {
				if (progress.isCanceled()) {
					throw new OperationCanceledException();
				}
				if (!walk.isSubtree()) {
					FileMode mode = walk.getFileMode(0);
					if (mode == FileMode.GITLINK || mode == FileMode.SYMLINK) {
						addParents(walk.getPathString(), shallow);
					}
					continue;
				}
				String path = walk.getPathString();
				FileTreeIterator iterator = walk.getTree(0,
						FileTreeIterator.class);
				if (iterator == null || iterator.isEntryIgnored()) {
					addParents(path, shallow);
					continue;
				}
				if (!isBelow(path, project)) {
					project = projects.contains(path) ? path : null;
				}
				if (project != null) {
					directories.add(path);
				} else {
					outside.add(path + '/');
				}
				if (noGitLinks && new File(iterator.getEntryFile(),
						Constants.DOT_GIT).exists()) {
					addParents(path, shallow);
					shallow.add(path);
				}
				walk.enterSubtree();
			}
		}
		return directories;
	}

	private static void refreshDirectories(IPath workTree,
			List<String> directories, Set<String> shallow,
			Collection<String> notInWorkspace, IProgressMonitor monitor)
			throws CoreException {
		SubMonitor progress = SubMonitor.convert(monitor, directories.size());
		IWorkspaceRoot root = ResourcesPlugin.getWorkspace().getRoot();
		ContainerLocationResolver resolver = new ContainerLocationResolver(
				workTree);
		String refreshed = null;
		for (String path : directories) {
			if (progress.isCanceled()) {
				throw new OperationCanceledException();
			}
			if (isBelow(path, refreshed)) {
				progress.worked(1);
				continue;
			}
			// Look up the container only now: refreshing its parent may have
			// created it.
			IContainer container = getContainerForLocation(root, resolver,
					workTree.append(path));
			if (container == null || container.getType() == IResource.ROOT) {
				notInWorkspace.add(path + '/');
				progress.worked(1);
				continue;
			}
			boolean recursive = !shallow.contains(path);
			container.refreshLocal(recursive ? IResource.DEPTH_INFINITE
					: IResource.DEPTH_ONE, progress.newChild(1));
			if (recursive) {
				refreshed = path;
			}
		}
	}

	private static boolean isBelow(String path, String parent) {
		return parent != null && (parent.isEmpty() || path.startsWith(parent)
				&& path.length() > parent.length()
				&& path.charAt(parent.length()) == '/');
	}

	private static void addParents(String path, Set<String> parents) {
		for (int i = path.lastIndexOf('/'); i > 0; i = path.lastIndexOf('/',
				i - 1)) {
			if (!parents.add(path.substring(0, i))) {
				return;
			}
		}
	}

	private void refreshIndex(Repository repository,
			Collection<String> toRefresh) {
		IndexDiffCacheEntry cache = IndexDiffCache.INSTANCE
				.getIndexDiffCacheEntry(repository);
		if (cache != null) {
			cache.refreshFiles(toRefresh);
		}
	}

	private Map<IPath, IProject> getProjectLocations(File workTree) {
		IProject[] projects = RuleUtil.getProjects(workTree);
		if (projects == null) {
			return Collections.emptyMap();
		}
		Map<IPath, IProject> result = new HashMap<>();
		for (IProject project : projects) {
			if (project.isAccessible()) {
				IPath path = project.getLocation();
				if (path != null) {
					IPath projectFilePath = path.append(
							IProjectDescription.DESCRIPTION_FILE_NAME);
					if (projectFilePath.toFile().exists()) {
						result.put(path, project);
					}
				}
			}
		}
		return result;
	}

	private Map<IResource, Boolean> computeResources(
			Collection<String> modified, Collection<String> deleted,
			IPath workTree, Map<IPath, IProject> roots,
			Collection<String> needRefresh, IProgressMonitor monitor) {
		// Attempt to minimize the refreshes by returning IContainers if
		// more than one file in a container has changed.
		if (GitTraceLocation.REFRESH.isActive()) {
			GitTraceLocation.getTrace().trace(
					GitTraceLocation.REFRESH.getLocation(),
					"Calculating refresh for repository " + workTree + ' ' //$NON-NLS-1$
							+ modified.size() + ' ' + deleted.size());
		}
		SubMonitor progress = SubMonitor.convert(monitor,
				modified.size() + deleted.size());
		Set<IPath> fullRefreshes = new HashSet<>();
		Map<IPath, IFile> handled = new HashMap<>();
		Map<IResource, Boolean> result = new HashMap<>();
		IWorkspaceRoot eclipseWorkspace = ResourcesPlugin.getWorkspace()
				.getRoot();
		// Share one snapshot of the project locations for all paths instead
		// of scanning all workspace projects for each of them.
		ContainerLocationResolver resolver = new ContainerLocationResolver(
				workTree);
		Set<IPath> rootKeys = new HashSet<>();
		roots.keySet().forEach(
				root -> rootKeys.add(ContainerLocationResolver.key(root)));
		Stream.concat(modified.stream(), deleted.stream()).forEach(path -> {
			if (progress.isCanceled()) {
				throw new OperationCanceledException();
			}
			IPath filePath = "/".equals(path) ? workTree //$NON-NLS-1$
					: workTree.append(path);
			IProject project = roots.get(filePath);
			if (project != null) {
				// Eclipse knows this as a project. Make sure it gets
				// refreshed as such. One can refresh a folder via an IFile,
				// but not an IProject.
				handled.put(filePath, null);
				result.put(project, Boolean.FALSE);
				progress.worked(1);
				return;
			}
			if (fullRefreshes.stream()
					.anyMatch(full -> full.isPrefixOf(filePath))) {
				// Covered by a full container refresh
				progress.worked(1);
				return;
			}
			IFile eclipseFile = resolver.findFile(filePath);
			if (eclipseFile != null && mayBeFiltered(eclipseFile)) {
				// The resolver ignores resource filters; the workspace root
				// returns null for filtered files, which still need an index
				// refresh.
				eclipseFile = eclipseWorkspace.getFileForLocation(filePath);
			}
			// The file may not be in the Eclipse resource tree. But it may be
			// in a closed project.
			if (eclipseFile != null
					&& !eclipseFile.getProject().isAccessible()) {
				eclipseFile = null;
				// Try harder to find a file
				URI uri = URIUtil.toURI(filePath);
				IFile[] files = eclipseWorkspace.findFilesForLocationURI(uri);
				if (files.length > 1) {
					eclipseFile = Arrays.stream(files)
							.filter(f -> f.getProject().isAccessible())
							.findFirst().orElse(null);
				}
			}
			if (eclipseFile == null || !isBelowAny(rootKeys, filePath)) {
				// Not in workspace.
				needRefresh.add(path);
				progress.worked(1);
				return;
			}
			IPath containerPath;
			boolean isFile;
			if (path.endsWith("/")) { //$NON-NLS-1$
				// It's already a directory
				isFile = false;
				containerPath = filePath.removeTrailingSeparator();
			} else {
				isFile = true;
				containerPath = filePath.removeLastSegments(1);
			}
			if (!handled.containsKey(containerPath)) {
				if (!isFile && containerPath != null) {
					IContainer container = getContainerForLocation(
							eclipseWorkspace, resolver, containerPath);
					if (container != null) {
						IFile file = handled.get(containerPath);
						handled.put(containerPath, null);
						if (file != null) {
							result.remove(file);
						}
						result.put(container, Boolean.FALSE);
					}
				} else if (isFile) {
					// First file in this container. Find the deepest
					// existing container and record its child.
					String lastPart = filePath.lastSegment();
					while (containerPath != null
							&& workTree.isPrefixOf(containerPath)) {
						IContainer container = getContainerForLocation(
								eclipseWorkspace, resolver, containerPath);
						if (container == null) {
							lastPart = containerPath.lastSegment();
							containerPath = containerPath
									.removeLastSegments(1);
							isFile = false;
							continue;
						}
						if (container.getType() == IResource.ROOT) {
							// Missing project... ignore it and anything
							// beneath. The user or our own branch project
							// tracker will have to properly add/import the
							// project.
							containerPath = containerPath.append(lastPart);
							fullRefreshes.add(containerPath);
							handled.put(containerPath, null);
						} else if (isFile) {
							IFile file = container
									.getFile(new Path(lastPart));
							handled.put(containerPath, file);
							result.put(file, Boolean.FALSE);
						} else {
							// New or deleted folder.
							container = container
									.getFolder(new Path(lastPart));
							containerPath = containerPath.append(lastPart);
							fullRefreshes.add(containerPath);
							handled.put(containerPath, null);
							result.put(container, Boolean.TRUE);
						}
						break;
					}
				}
			} else {
				IFile file = handled.get(containerPath);
				if (file != null) {
					// Second file in this container: replace file by
					// its container.
					handled.put(containerPath, null);
					result.remove(file);
					result.put(file.getParent(), Boolean.FALSE);
				}
				// Otherwise we already have this container.
			}
			progress.worked(1);
		});

		if (GitTraceLocation.REFRESH.isActive()) {
			GitTraceLocation.getTrace().trace(
					GitTraceLocation.REFRESH.getLocation(),
					"Calculated refresh for repository " + workTree); //$NON-NLS-1$
		}
		return result;
	}

	private static IContainer getContainerForLocation(IWorkspaceRoot root,
			ContainerLocationResolver resolver,
			@NonNull
			IPath location) {
		IContainer dir = resolver.findContainer(location);
		if (dir == null) {
			return null;
		}
		if (isValid(dir)) {
			return dir;
		}
		URI uri = URIUtil.toURI(location);
		IContainer[] containers = root.findContainersForLocationURI(uri);
		return Arrays.stream(containers).filter(ResourceRefreshHandler::isValid)
				.findFirst().orElse(null);
	}

	private static boolean isBelowAny(Set<IPath> rootKeys, IPath location) {
		IPath key = ContainerLocationResolver.key(location);
		for (IPath prefix = key;; prefix = prefix.removeLastSegments(1)
				.removeTrailingSeparator()) {
			if (rootKeys.contains(prefix)) {
				return true;
			}
			if (prefix.segmentCount() == 0) {
				return false;
			}
		}
	}

	private static boolean mayBeFiltered(
			@NonNull
			IFile file) {
		if (file.exists()) {
			return false;
		}
		try {
			for (IContainer c = file.getParent(); c != null
					&& c.getType() != IResource.ROOT; c = c.getParent()) {
				if (c.getFilters().length > 0) {
					return true;
				}
			}
		} catch (CoreException e) {
			return true;
		}
		return false;
	}

	private static boolean isValid(@NonNull IResource resource) {
		return resource.isAccessible() && resource.getProject().isAccessible()
				&& !resource.isLinked(IResource.CHECK_ANCESTORS);
	}

}