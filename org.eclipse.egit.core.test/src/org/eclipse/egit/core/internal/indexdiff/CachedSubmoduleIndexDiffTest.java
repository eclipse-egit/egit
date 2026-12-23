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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;

import java.io.File;
import java.nio.file.Files;
import java.util.function.Consumer;

import org.eclipse.egit.core.JobFamilies;
import org.eclipse.egit.core.RepositoryCache;
import org.eclipse.egit.core.test.GitTestCase;
import org.eclipse.egit.core.test.TestRepository;
import org.eclipse.egit.core.test.TestUtils;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.IndexDiff;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileBasedConfig;
import org.eclipse.jgit.submodule.SubmoduleWalk;
import org.eclipse.jgit.treewalk.FileTreeIterator;
import org.eclipse.jgit.util.FS;
import org.eclipse.jgit.util.FileUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class CachedSubmoduleIndexDiffTest extends GitTestCase {

	private static final long MAX_WAIT_TIME = 10 * 1000;

	private static final String[] MODES = { null, "untracked", "dirty",
			"all" };

	private TestRepository testRepository;

	private Repository repository;

	private Repository submodule;

	@Override
	@Before
	public void setUp() throws Exception {
		super.setUp();
		testRepository = new TestRepository(gitDir);
		repository = testRepository.getRepository();
		File childDir = testUtils.createTempDir("child");
		try (Git child = Git.init().setDirectory(childDir).call()) {
			Files.writeString(new File(childDir, "a.txt").toPath(), "a\n");
			child.add().addFilepattern("a.txt").call();
			child.commit().setMessage("child commit").call();
		}
		testRepository.createInitialCommit("first commit\n");
		try (Git git = Git.wrap(repository)) {
			git.submoduleAdd().setPath("sub")
					.setURI(childDir.toURI().toString()).call().close();
			git.commit().setMessage("add submodule").call();
		}
		File subGitDir;
		try (Repository sub = SubmoduleWalk.getSubmoduleRepository(repository,
				"sub")) {
			subGitDir = sub.getDirectory();
		}
		submodule = RepositoryCache.INSTANCE.lookupRepository(subGitDir);
	}

	@Override
	@After
	public void tearDown() throws Exception {
		if (submodule != null) {
			IndexDiffCache.INSTANCE.remove(submodule.getDirectory());
		}
		testRepository.dispose();
		// The work tree is the workspace root and outlives the test
		File workTree = repository.getWorkTree();
		FileUtils.delete(new File(workTree, "sub"),
				FileUtils.RECURSIVE | FileUtils.RETRY | FileUtils.SKIP_MISSING);
		FileUtils.delete(new File(workTree, Constants.DOT_GIT_MODULES),
				FileUtils.SKIP_MISSING);
		testUtils.deleteTempDirs();
		super.tearDown();
	}

	@Test
	public void testClean() throws Exception {
		assertSameAsIndexDiff(sub -> {
			// unchanged
		});
	}

	@Test
	public void testUntrackedFile() throws Exception {
		assertSameAsIndexDiff(sub -> write(sub, "b.txt"));
	}

	@Test
	public void testModifiedFile() throws Exception {
		assertSameAsIndexDiff(sub -> write(sub, "a.txt"));
	}

	@Test
	public void testHeadMoved() throws Exception {
		assertSameAsIndexDiff(sub -> {
			try (Git git = Git.wrap(sub)) {
				git.commit().setAllowEmpty(true).setMessage("moved").call();
			} catch (Exception e) {
				throw new IllegalStateException(e);
			}
		});
	}

	@Test
	public void testUsesCachedSubmoduleStatus() throws Exception {
		IndexDiffCache.INSTANCE.getIndexDiffCacheEntry(submodule);
		TestUtils.waitForJobs(MAX_WAIT_TIME,
				JobFamilies.INDEX_DIFF_CACHE_UPDATE);
		// Not seen by the cache, which has not been refreshed
		write(submodule, "b.txt");
		IndexDiff diff = new CachedSubmoduleIndexDiff(repository,
				repository.resolve(Constants.HEAD),
				new FileTreeIterator(repository));
		diff.diff(() -> RepositoryCache.INSTANCE.getBuilder(false, false));
		assertFalse(diff.getModified().contains("sub"));
	}

	private void assertSameAsIndexDiff(Consumer<Repository> change)
			throws Exception {
		change.accept(submodule);
		for (String mode : MODES) {
			setIgnoreMode(mode);
			IndexDiff expected = new IndexDiff(repository, Constants.HEAD,
					new FileTreeIterator(repository));
			expected.diff();
			// Without a cache entry the submodule is diffed directly
			assertSameModified(mode + " uncached", expected);
			IndexDiffCacheEntry entry = IndexDiffCache.INSTANCE
					.getIndexDiffCacheEntry(submodule);
			assertNotNull(entry);
			entry.refresh();
			TestUtils.waitForJobs(MAX_WAIT_TIME,
					JobFamilies.INDEX_DIFF_CACHE_UPDATE);
			assertSameModified(mode + " cached", expected);
			IndexDiffCache.INSTANCE.remove(submodule.getDirectory());
		}
	}

	private void assertSameModified(String message, IndexDiff expected)
			throws Exception {
		IndexDiff actual = new CachedSubmoduleIndexDiff(repository,
				repository.resolve(Constants.HEAD),
				new FileTreeIterator(repository));
		actual.diff(() -> RepositoryCache.INSTANCE.getBuilder(false, false));
		assertEquals(message, expected.getModified(), actual.getModified());
		assertEquals(message, expected.getPathsWithIndexMode(FileMode.GITLINK),
				actual.getPathsWithIndexMode(FileMode.GITLINK));
	}

	private void setIgnoreMode(String mode) throws Exception {
		FileBasedConfig modules = new FileBasedConfig(
				new File(repository.getWorkTree(), Constants.DOT_GIT_MODULES),
				FS.DETECTED);
		modules.load();
		if (mode == null) {
			modules.unset("submodule", "sub", "ignore");
		} else {
			modules.setString("submodule", "sub", "ignore", mode);
		}
		modules.save();
	}

	private static void write(Repository repo, String name) {
		try {
			Files.writeString(new File(repo.getWorkTree(), name).toPath(),
					"changed\n");
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}
}
