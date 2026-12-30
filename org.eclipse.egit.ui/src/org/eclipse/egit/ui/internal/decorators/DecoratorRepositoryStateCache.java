/*******************************************************************************
 * Copyright (C) 2019 Thomas Wolf <thomas.wolf@paranor.ch>
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.egit.ui.internal.decorators;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.eclipse.egit.core.RepositoryUtil;
import org.eclipse.egit.core.UnitOfWork;
import org.eclipse.egit.core.internal.CoreText;
import org.eclipse.egit.ui.internal.GitLabels;
import org.eclipse.egit.ui.internal.RepositoryStateCache;
import org.eclipse.jgit.lib.BranchConfig;
import org.eclipse.jgit.lib.BranchTrackingStatus;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryState;
import org.eclipse.jgit.util.StringUtils;

/**
 * A {@link RepositoryStateCache} for decorators.
 */
public class DecoratorRepositoryStateCache extends RepositoryStateCache {

	/**
	 * The singleton {@link DecoratorRepositoryStateCache}.
	 */
	public static final DecoratorRepositoryStateCache INSTANCE = new DecoratorRepositoryStateCache();

	private final Map<File, String> branchLabels = new ConcurrentHashMap<>();

	private final Map<File, String> branchStateLabels = new ConcurrentHashMap<>();

	private final Set<File> branchStatesToClear = ConcurrentHashMap.newKeySet();

	/** Kept when a single repository is cleared; the key tells if it is valid. */
	private final Map<File, TrackingLabel> trackingLabels = new ConcurrentHashMap<>();

	private record TrackingKey(ObjectId local, ObjectId tracking,
			Set<ObjectId> shallowCommits) {
	}

	private record TrackingLabel(TrackingKey key, String label) {
	}

	private DecoratorRepositoryStateCache() {
		// No public instantiation
	}

	@Override
	public void initialize() {
		// Nothing. Instead the label providers or decorators that listen to
		// events will clear their instance of this cache as appropriate.
	}

	@Override
	public void clear() {
		super.clear();
		branchLabels.clear();
		branchStateLabels.clear();
		branchStatesToClear.clear();
		trackingLabels.clear();
	}

	@Override
	public void clear(Repository repository) {
		super.clear(repository);
		File gitDir = repository.getDirectory();
		branchLabels.remove(gitDir);
		branchStateLabels.remove(gitDir);
		branchStatesToClear.remove(gitDir);
	}

	/**
	 * Clears the cache for {@link #getBranchStatus(Repository)}.
	 *
	 * @param repository
	 *            to clear the state of
	 */
	public void resetBranchState(Repository repository) {
		branchStatesToClear.add(repository.getDirectory());
	}

	/**
	 * Retrieves a display name for the {@link Repository}, possibly augmented
	 * with state information.
	 *
	 * @param repository
	 *            to get the name of
	 * @return the name
	 */
	public String getRepositoryNameAndState(Repository repository) {
		String repoName = RepositoryUtil.INSTANCE.getRepositoryName(repository);
		RepositoryState state = getRepositoryState(repository);
		if (state != RepositoryState.SAFE) {
			return repoName + '|' + state.getDescription();
		} else {
			return repoName;
		}
	}

	/**
	 * Retrieves a label for the current HEAD of a {@link Repository}.
	 *
	 * @param repository
	 *            to get the label of the current HEAD of
	 * @return the label
	 */
	public String getCurrentBranchLabel(Repository repository) {
		return branchLabels.computeIfAbsent(repository.getDirectory(), dir -> {
			return UnitOfWork.get(repository, () -> {
				Ref head = getHeadRef(repository);
				if (head == null) {
					return CoreText.RepositoryUtil_noHead;
				}
				if (head.isSymbolic()) {
					String branchName = getFullBranchName(repository);
					return Repository.shortenRefName(branchName);
				}
				ObjectId objectId = head.getObjectId();
				if (objectId == null) {
					return CoreText.RepositoryUtil_noHead;
				}
				String ref = RepositoryUtil.INSTANCE.mapCommitToRef(repository,
						objectId.name(), false);
				if (ref != null) {
					return Repository.shortenRefName(ref) + ' '
							+ objectId.abbreviate(7).name();
				} else {
					return objectId.abbreviate(7).name();
				}
			});
		});
	}

	/**
	 * Retrieves a label for the {@link BranchTrackingStatus} of the current
	 * HEAD.
	 *
	 * @param repository
	 *            to get the status label for
	 * @return the label, or {@code null} if none
	 */
	public String getBranchStatus(Repository repository) {
		File gitDir = repository.getDirectory();
		// Clear if needed
		if (branchStatesToClear.remove(gitDir)) {
			branchStateLabels.remove(gitDir);
		}
		String label = branchStateLabels
				.computeIfAbsent(gitDir, dir -> {
					return UnitOfWork.get(repository, () -> {
						String branchName = getFullBranchName(repository);
						if (branchName == null) {
							return ""; //$NON-NLS-1$
						}
						try {
							return getTrackingLabel(repository, branchName);
						} catch (IOException e) {
							return ""; //$NON-NLS-1$
						}
					});
				});
		return StringUtils.isEmptyOrNull(label) ? null : label;
	}

	private String getTrackingLabel(Repository repository, String branchName)
			throws IOException {
		TrackingKey key = getTrackingKey(repository, branchName);
		if (key == null) {
			return ""; //$NON-NLS-1$
		}
		File gitDir = repository.getDirectory();
		TrackingLabel cached = trackingLabels.get(gitDir);
		if (cached != null && cached.key().equals(key)) {
			return cached.label();
		}
		// JGit may modify its set of shallow commits
		key = new TrackingKey(key.local(), key.tracking(),
				Set.copyOf(key.shallowCommits()));
		// Counting the commits is expensive if the branches diverged a lot
		BranchTrackingStatus status = BranchTrackingStatus.of(repository,
				branchName);
		String label = status == null ? "" //$NON-NLS-1$
				: GitLabels.formatBranchTrackingStatus(status);
		// The branches may have moved while counting
		if (key.equals(getTrackingKey(repository, branchName))) {
			trackingLabels.put(gitDir, new TrackingLabel(key, label));
		}
		return label;
	}

	private static TrackingKey getTrackingKey(Repository repository,
			String branchName) throws IOException {
		String trackingBranch = new BranchConfig(repository.getConfig(),
				Repository.shortenRefName(branchName)).getTrackingBranch();
		if (trackingBranch == null) {
			return null;
		}
		Ref local = repository.exactRef(branchName);
		Ref tracking = repository.exactRef(trackingBranch);
		if (local == null || tracking == null) {
			return null;
		}
		return new TrackingKey(local.getObjectId(), tracking.getObjectId(),
				repository.getObjectDatabase().getShallowCommits());
	}
}
