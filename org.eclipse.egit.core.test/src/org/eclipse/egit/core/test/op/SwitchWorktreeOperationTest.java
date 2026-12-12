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
package org.eclipse.egit.core.test.op;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.egit.core.JobFamilies;
import org.eclipse.egit.core.RepositoryCache;
import org.eclipse.egit.core.internal.util.WorktreeUtil;
import org.eclipse.egit.core.internal.util.WorktreeUtil.Worktree;
import org.eclipse.egit.core.op.SwitchWorktreeOperation;
import org.eclipse.egit.core.project.RepositoryMapping;
import org.eclipse.egit.core.test.GitTestCase;
import org.eclipse.egit.core.test.TestRepository;
import org.eclipse.egit.core.test.TestUtils;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class SwitchWorktreeOperationTest extends GitTestCase {

	private final IWorkspace workspace = ResourcesPlugin.getWorkspace();

	private final List<IProject> projects = new ArrayList<>();

	private File root;

	private TestRepository testRepository;

	private Repository repository;

	@Before
	public void createRepository() throws Exception {
		root = testUtils.createTempDir("worktreetest").getCanonicalFile();
		testRepository = new TestRepository(
				new File(root, "main/" + Constants.DOT_GIT));
		repository = testRepository.getRepository();
	}

	@After
	public void deleteProjects() throws Exception {
		TestUtils.waitForJobs(10000, JobFamilies.INDEX_DIFF_CACHE_UPDATE);
		for (IProject p : projects) {
			p.delete(false, true, null);
		}
		testRepository.dispose();
		testUtils.deleteTempDirs();
	}

	@Test
	public void testSwitchAndSwitchBack() throws Exception {
		IProject first = createProject("first", "bundles/first");
		IProject second = createProject("second", "second");
		File worktree = createWorktree("worktree", "bundles/first", "second");
		IFile file = first.getFile("file.txt");
		IMarker marker = file.createMarker(IMarker.BOOKMARK);

		AtomicInteger changes = new AtomicInteger();
		IResourceChangeListener listener = event -> changes.incrementAndGet();
		workspace.addResourceChangeListener(listener,
				IResourceChangeEvent.POST_CHANGE);
		try {
			switchTo(repository, worktree);
		} finally {
			workspace.removeResourceChangeListener(listener);
		}

		assertEquals(1, changes.get());
		assertLocation(first, worktree, "bundles/first");
		assertLocation(second, worktree, "second");
		assertEquals("worktree", file.readString());
		assertTrue(marker.exists());

		Repository linked = RepositoryMapping.getMapping(first)
				.getRepository();
		switchTo(linked, repository.getWorkTree());

		assertLocation(first, repository.getWorkTree(), "bundles/first");
		assertLocation(second, repository.getWorkTree(), "second");
		assertEquals("main", file.readString());
	}

	@Test
	public void testProjectDescriptionInWorktreeIsKept() throws Exception {
		IProject p = createProject("first", "first");
		File worktree = createWorktree("worktree", "first");
		Path description = worktree.toPath().resolve("first/.project");
		byte[] content = """
				<?xml version="1.0" encoding="UTF-8"?>
				<projectDescription><name>first</name>
				 <comment>On the branch</comment>
				</projectDescription>
				""".getBytes();
		Files.write(description, content);

		switchTo(repository, worktree);

		assertArrayEquals(content, Files.readAllBytes(description));
		assertEquals("On the branch", p.getDescription().getComment());
		assertLocation(p, worktree, "first");
	}

	@Test
	public void testMissingProjectIsSkipped() throws Exception {
		IProject first = createProject("first", "first");
		IProject second = createProject("second", "second");
		File worktree = createWorktree("worktree", "first");

		SwitchWorktreeOperation operation = switchTo(repository, worktree);

		assertEquals(List.of(second), operation.getSkippedProjects());
		assertLocation(first, worktree, "first");
		assertLocation(second, repository.getWorkTree(), "second");
		assertFalse(new File(worktree, "second").exists());
	}

	@Test
	public void testProjectContainingTheWorktreeIsSkipped() throws Exception {
		IProject rootProject = createProject("root", "");
		IProject first = createProject("first", "first");
		File worktree = createWorktree("main/worktrees/worktree", "", "first");

		SwitchWorktreeOperation operation = switchTo(repository, worktree);

		assertEquals(List.of(rootProject), operation.getSkippedProjects());
		assertLocation(first, worktree, "first");
		assertEquals(List.of(rootProject),
				SwitchWorktreeOperation.getProjects(repository));
	}

	@Test
	public void testClosedProjectIsSwitched() throws Exception {
		IProject first = createProject("first", "first");
		IProject closed = createProject("closed", "closed");
		File worktree = createWorktree("worktree", "first", "closed");
		closed.close(null);

		SwitchWorktreeOperation operation = switchTo(repository, worktree);

		assertEquals(List.of(), operation.getSkippedProjects());
		assertFalse(closed.isOpen());
		assertEquals(IPath.fromFile(new File(worktree, "closed")),
				closed.getLocation());
		assertLocation(first, worktree, "first");
	}

	@Test
	public void testClosedProjectOfNestedRepositoryIsIgnored()
			throws Exception {
		IProject first = createProject("first", "first");
		IProject nested = createProject("nested", "sub/nested");
		Files.writeString(new File(repository.getWorkTree(),
				"sub/" + Constants.DOT_GIT).toPath(), "gitdir: elsewhere\n");
		nested.close(null);

		assertEquals(List.of(first),
				SwitchWorktreeOperation.getProjects(repository));
	}

	@Test
	public void testGetOtherWorktrees() throws Exception {
		assertEquals(List.of(),
				WorktreeUtil.getOtherWorktrees(repository));
		File worktree1 = createWorktree("worktree1");
		File worktree2 = createWorktree("worktree2");
		File deleted = createWorktree("worktree3");
		Files.delete(deleted.toPath().resolve(Constants.DOT_GIT));
		File gitDir1 = new File(repository.getDirectory(),
				"worktrees/worktree1");
		File gitDir2 = new File(repository.getDirectory(),
				"worktrees/worktree2");
		// As with extensions.relativeWorktrees
		Files.writeString(gitDir2.toPath().resolve(Constants.GITDIR_FILE),
				"../../../../worktree2/.git\n");

		assertEquals(
				List.of(new Worktree(worktree1, gitDir1),
						new Worktree(worktree2, gitDir2)),
				WorktreeUtil.getOtherWorktrees(repository));
		assertEquals(
				List.of(new Worktree(repository.getWorkTree(),
						repository.getDirectory()),
						new Worktree(worktree2, gitDir2)),
				WorktreeUtil.getOtherWorktrees(
						RepositoryCache.INSTANCE.lookupRepository(gitDir1)));
	}

	private SwitchWorktreeOperation switchTo(Repository source,
			File worktree) throws Exception {
		SwitchWorktreeOperation operation = new SwitchWorktreeOperation(source,
				worktree);
		operation.execute(null);
		return operation;
	}

	private void assertLocation(IProject p, File worktree, String path) {
		assertEquals(IPath.fromFile(new File(worktree, path)),
				p.getLocation());
		assertEquals(worktree, RepositoryMapping.getMapping(p).getRepository()
				.getWorkTree());
	}

	private IProject createProject(String name, String path)
			throws Exception {
		IProject p = workspace.getRoot().getProject(name);
		projects.add(p);
		IProjectDescription description = workspace
				.newProjectDescription(name);
		description.setLocation(IPath
				.fromFile(new File(repository.getWorkTree(), path)));
		p.create(description, null);
		p.open(null);
		p.getFile("file.txt").create("main".getBytes(), IResource.NONE, null);
		testRepository.connect(p);
		TestUtils.waitForJobs(10000, JobFamilies.INDEX_DIFF_CACHE_UPDATE);
		return p;
	}

	// Does what "git worktree add" does, which JGit does not support
	private File createWorktree(String path, String... projectPaths)
			throws IOException {
		File worktree = new File(root, path);
		Path gitDir = new File(repository.getDirectory(),
				"worktrees/" + worktree.getName()).toPath();
		Files.createDirectories(gitDir);
		Files.createDirectories(worktree.toPath());
		Path dotGit = worktree.toPath().resolve(Constants.DOT_GIT);
		Files.writeString(dotGit, Constants.GITDIR + gitDir + '\n');
		Files.writeString(gitDir.resolve(Constants.GITDIR_FILE),
				dotGit.toString() + '\n');
		Files.writeString(gitDir.resolve(Constants.COMMONDIR_FILE),
				"../..\n");
		Files.writeString(gitDir.resolve(Constants.HEAD),
				"ref: refs/heads/" + worktree.getName() + '\n');
		for (String projectPath : projectPaths) {
			Path target = worktree.toPath().resolve(projectPath);
			Files.createDirectories(target);
			Files.copy(repository.getWorkTree().toPath().resolve(projectPath)
					.resolve(".project"), target.resolve(".project"));
			Files.writeString(target.resolve("file.txt"), "worktree");
		}
		return worktree;
	}
}
