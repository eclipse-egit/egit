/*******************************************************************************
 * Copyright (C) 2026 Lars Vogel <Lars.Vogel@vogella.com> and others
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.egit.ui.internal.fetch;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Repository;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Tests for choosing the local branch a fetched change goes to.
 */
public class FetchBranchNameTest {

	@Rule
	public TemporaryFolder folder = new TemporaryFolder();

	private Git git;

	private Repository repository;

	@Before
	public void setUp() throws Exception {
		git = Git.init().setDirectory(folder.newFolder("main")).call();
		repository = git.getRepository();
		git.commit().setMessage("Initial commit").setAuthor("A", "a@example.org")
				.setCommitter("A", "a@example.org").setSign(Boolean.FALSE)
				.call();
	}

	@After
	public void tearDown() {
		git.close();
	}

	@Test
	public void testUnusedBranchName() throws Exception {
		assertUnusedName("pr-7-topic");
		git.branchCreate().setName("pr-7-topic").call();
		assertUnusedName("pr-7-topic-2");
		git.branchCreate().setName("pr-7-topic-2").call();
		assertUnusedName("pr-7-topic-3");
	}

	@Test
	public void testWorktreeWithAbsolutePath() throws Exception {
		File worktree = new File(folder.getRoot(), "linked");
		createWorktree(new File(worktree, ".git").getAbsolutePath());
		assertWorktree(worktree);
	}

	@Test
	public void testWorktreeWithRelativePath() throws Exception {
		createWorktree("../../../../linked/.git");
		assertWorktree(new File(folder.getRoot(), "linked"));
	}

	private void assertUnusedName(String expected) throws Exception {
		assertEquals(expected, AbstractFetchFromHostPage
				.getUnusedBranchName(repository, "pr-7-topic"));
	}

	private void createWorktree(String dotGit) throws Exception {
		Path gitDir = Files.createDirectories(repository.getDirectory().toPath()
				.resolve("worktrees").resolve("linked"));
		Files.writeString(gitDir.resolve("HEAD"), "ref: refs/heads/topic\n");
		Files.writeString(gitDir.resolve("gitdir"), dotGit + '\n');
	}

	private void assertWorktree(File expected) {
		assertEquals(expected, FetchChangeFromServerPage
				.findOtherWorktree(repository, "topic"));
		assertNull(FetchChangeFromServerPage.findOtherWorktree(repository,
				"other"));
	}
}
