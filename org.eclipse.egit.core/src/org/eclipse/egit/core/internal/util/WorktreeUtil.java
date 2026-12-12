/*******************************************************************************
 * Copyright (c) 2026 Lars Vogel and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *    Lars Vogel - initial implementation
 *******************************************************************************/
package org.eclipse.egit.core.internal.util;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import org.eclipse.egit.core.RepositoryCache;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;

/**
 * Utilities for the worktrees created by "git worktree add".
 */
public final class WorktreeUtil {

	private static final String WORKTREES = "worktrees"; //$NON-NLS-1$

	private WorktreeUtil() {
		// Utility class shall not be instantiated
	}

	/**
	 * A worktree of a repository.
	 *
	 * @param workTree
	 *            root directory of the checked out files
	 * @param gitDir
	 *            directory with the HEAD and the index of the worktree
	 */
	public record Worktree(File workTree, File gitDir) {
		// Only data
	}

	/**
	 * Lists the worktrees that share their objects and branches with the given
	 * repository, the main one first. Worktrees missing on disk are left out.
	 *
	 * @param repository
	 *            to get the other worktrees of
	 * @return the worktrees except the one of the repository itself
	 * @throws IOException
	 *             if the worktrees cannot be read
	 */
	public static List<Worktree> getOtherWorktrees(Repository repository)
			throws IOException {
		File commonDir = repository.getCommonDirectory();
		if (commonDir == null) {
			return Collections.emptyList();
		}
		List<Worktree> result = getLinkedWorktrees(
				commonDir.toPath().resolve(WORKTREES));
		Repository main = RepositoryCache.INSTANCE.lookupRepository(commonDir);
		if (!main.isBare()) {
			result.add(0, new Worktree(main.getWorkTree(), commonDir));
		}
		if (!repository.isBare()) {
			Path own = repository.getWorkTree().toPath().toRealPath();
			result.removeIf(worktree -> isSame(worktree, own));
		}
		return result;
	}

	private static List<Worktree> getLinkedWorktrees(Path worktrees)
			throws IOException {
		List<Worktree> result = new ArrayList<>();
		if (!Files.isDirectory(worktrees)) {
			return result;
		}
		try (DirectoryStream<Path> gitDirs = Files
				.newDirectoryStream(worktrees)) {
			for (Path gitDir : gitDirs) {
				Path link = gitDir.resolve(Constants.GITDIR_FILE);
				if (!Files.isRegularFile(link)) {
					continue;
				}
				// Relative if extensions.relativeWorktrees is set
				Path dotGit = gitDir.resolve(Files.readString(link).strip())
						.normalize();
				if (Files.isRegularFile(dotGit)) {
					result.add(new Worktree(dotGit.getParent().toFile(),
							gitDir.toFile()));
				}
			}
		}
		result.sort(Comparator.comparing(Worktree::workTree));
		return result;
	}

	private static boolean isSame(Worktree worktree, Path realPath) {
		try {
			return worktree.workTree().toPath().toRealPath().equals(realPath);
		} catch (IOException e) {
			return false;
		}
	}
}
