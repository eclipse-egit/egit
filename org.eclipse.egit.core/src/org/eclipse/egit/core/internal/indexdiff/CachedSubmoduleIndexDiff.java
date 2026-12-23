/*******************************************************************************
 * Copyright (C) 2026 Lars Vogel <Lars.Vogel@vogella.com> and others.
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
import java.util.HashSet;
import java.util.Set;

import org.eclipse.jgit.errors.ConfigInvalidException;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.IndexDiff;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ProgressMonitor;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryBuilderFactory;
import org.eclipse.jgit.submodule.SubmoduleWalk;
import org.eclipse.jgit.submodule.SubmoduleWalk.IgnoreSubmoduleMode;
import org.eclipse.jgit.treewalk.FileTreeIterator;
import org.eclipse.jgit.treewalk.WorkingTreeIterator;
import org.eclipse.jgit.treewalk.filter.TreeFilter;

/**
 * An {@link IndexDiff} that takes whether a submodule has uncommitted changes
 * from the submodule's {@link IndexDiffCacheEntry} instead of diffing the
 * submodule's working tree again.
 */
class CachedSubmoduleIndexDiff extends IndexDiff {

	private final Repository repository;

	private TreeFilter filter;

	private final Set<String> dirtySubmodules = new HashSet<>();

	private final Set<String> ignoredSubmodules = new HashSet<>();

	CachedSubmoduleIndexDiff(Repository repository, ObjectId tree,
			WorkingTreeIterator iterator) throws IOException {
		super(repository, tree, iterator);
		this.repository = repository;
		// Still reports submodules whose HEAD differs from the recorded commit
		setIgnoreSubmoduleMode(IgnoreSubmoduleMode.DIRTY);
	}

	@Override
	public void setFilter(TreeFilter filter) {
		super.setFilter(filter);
		this.filter = filter;
	}

	@Override
	public boolean diff(ProgressMonitor monitor, int estWorkTreeSize,
			int estIndexSize, String title, RepositoryBuilderFactory factory)
			throws IOException {
		boolean changes = super.diff(monitor, estWorkTreeSize, estIndexSize,
				title, factory);
		dirtySubmodules.clear();
		ignoredSubmodules.clear();
		if (!new File(repository.getWorkTree(), Constants.DOT_GIT_MODULES)
				.exists()) {
			return changes;
		}
		Set<String> modified = super.getModified();
		try (SubmoduleWalk walk = SubmoduleWalk.forIndex(repository)) {
			if (filter != null) {
				walk.setFilter(filter);
			}
			if (factory != null) {
				walk.setBuilderFactory(factory);
			}
			while (walk.next()) {
				String path = walk.getPath();
				IgnoreSubmoduleMode mode;
				try {
					mode = walk.getModulesIgnore();
				} catch (ConfigInvalidException e) {
					throw new IOException(e.getMessage(), e);
				}
				if (mode == IgnoreSubmoduleMode.ALL) {
					// Not even a moved HEAD counts
					if (modified.contains(path)) {
						ignoredSubmodules.add(path);
					}
					continue;
				}
				if (mode == IgnoreSubmoduleMode.DIRTY
						|| modified.contains(path)) {
					continue;
				}
				try (Repository submodule = walk.getRepository()) {
					if (submodule != null && isDirty(submodule,
							walk.getObjectId(), mode, factory)) {
						dirtySubmodules.add(path);
					}
				}
			}
		}
		return changes || !dirtySubmodules.isEmpty();
	}

	private static boolean isDirty(Repository submodule, ObjectId recorded,
			IgnoreSubmoduleMode mode, RepositoryBuilderFactory factory)
			throws IOException {
		IndexDiffCacheEntry entry = IndexDiffCache.INSTANCE
				.getExistingIndexDiffCacheEntry(submodule);
		IndexDiffData data = entry == null ? null : entry.getIndexDiff();
		if (data != null) {
			return isDirty(mode, data.getAdded(), data.getChanged(),
					data.getRemoved(), data.getMissing(), data.getModified(),
					data.getConflicting(), data.getUntracked());
		}
		IndexDiff diff = new CachedSubmoduleIndexDiff(submodule, recorded,
				new FileTreeIterator(submodule));
		diff.diff(factory);
		return isDirty(mode, diff.getAdded(), diff.getChanged(),
				diff.getRemoved(), diff.getMissing(), diff.getModified(),
				diff.getConflicting(), diff.getUntracked());
	}

	// The untracked paths come last
	@SafeVarargs
	private static boolean isDirty(IgnoreSubmoduleMode mode,
			Set<String>... changes) {
		int count = mode == IgnoreSubmoduleMode.UNTRACKED ? changes.length - 1
				: changes.length;
		for (int i = 0; i < count; i++) {
			if (!changes[i].isEmpty()) {
				return true;
			}
		}
		return false;
	}

	@Override
	public Set<String> getModified() {
		return adjustSubmodules(super.getModified());
	}

	@Override
	public Set<String> getPathsWithIndexMode(FileMode mode) {
		Set<String> paths = super.getPathsWithIndexMode(mode);
		return mode == FileMode.GITLINK ? adjustSubmodules(paths) : paths;
	}

	private Set<String> adjustSubmodules(Set<String> paths) {
		if (dirtySubmodules.isEmpty() && ignoredSubmodules.isEmpty()) {
			return paths;
		}
		Set<String> result = new HashSet<>(paths);
		result.addAll(dirtySubmodules);
		result.removeAll(ignoredSubmodules);
		return result;
	}
}
