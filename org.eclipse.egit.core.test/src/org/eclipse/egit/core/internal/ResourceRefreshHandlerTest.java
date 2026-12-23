/*******************************************************************************
 * Copyright (C) 2026, Lars Vogel <Lars.Vogel@vogella.com>
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.egit.core.internal;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.egit.core.JobFamilies;
import org.eclipse.egit.core.RepositoryCache;
import org.eclipse.egit.core.op.ConnectProviderOperation;
import org.eclipse.egit.core.test.GitTestCase;
import org.eclipse.jgit.lib.ConfigConstants;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests {@link ResourceRefreshHandler#refreshProjects}.
 */
public class ResourceRefreshHandlerTest extends GitTestCase {

	private Path workTree;

	private Repository repository;

	private IProject outer;

	private IProject nested;

	@Override
	@Before
	public void setUp() throws Exception {
		super.setUp();
		workTree = testUtils.createTempDir("ResourceRefreshHandlerTest")
				.getCanonicalFile().toPath();
		File dotGit = workTree.resolve(".git").toFile();
		try (Repository r = FileRepositoryBuilder.create(dotGit)) {
			r.create();
		}
		write(".gitignore", "bin/\n");
		write("bundles/outer/src/a/A.txt", "a");
		write("bundles/outer/bin/old.txt", "old");
		write("bundles/outer/sub/nested/src/N.txt", "n");
		repository = RepositoryCache.INSTANCE.lookupRepository(dotGit);
		outer = createProject("outer", "bundles/outer");
		nested = createProject("nested", "bundles/outer/sub/nested");
		Job.getJobManager().join(JobFamilies.INDEX_DIFF_CACHE_UPDATE, null);
	}

	@Override
	@After
	public void tearDown() throws Exception {
		for (IProject p : new IProject[] { nested, outer }) {
			if (p != null && p.exists()) {
				p.delete(false, true, null);
			}
		}
		Job.getJobManager().join(JobFamilies.INDEX_DIFF_CACHE_UPDATE, null);
		RepositoryCache.INSTANCE.clear();
		testUtils.deleteTempDirs();
		super.tearDown();
	}

	private void write(String path, String content) throws Exception {
		Path file = workTree.resolve(path);
		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
	}

	private IProject createProject(String name, String path) throws Exception {
		IWorkspace workspace = ResourcesPlugin.getWorkspace();
		IProjectDescription description = workspace.newProjectDescription(name);
		description.setLocation(IPath.fromPath(workTree.resolve(path)));
		IProject result = workspace.getRoot().getProject(name);
		result.create(description, null);
		result.open(null);
		result.refreshLocal(IResource.DEPTH_INFINITE, null);
		new ConnectProviderOperation(result, repository.getDirectory())
				.execute(null);
		return result;
	}

	private void refresh() throws Exception {
		new ResourceRefreshHandler().refreshProjects(repository, null);
	}

	@Test
	public void newNestedDirectories() throws Exception {
		// Below a directory without and one with an ignored directory
		write("bundles/outer/src/x/y/z/New.txt", "new");
		write("bundles/outer/x/y/z/New.txt", "new");
		write("bundles/outer/x/y/bin/Ignored.txt", "ignored");
		write("bundles/outer/sub/nested/x/y/New.txt", "new");
		refresh();
		assertTrue(outer.getFile("src/x/y/z/New.txt").exists());
		assertTrue(outer.getFile("x/y/z/New.txt").exists());
		assertFalse(outer.getFile("x/y/bin/Ignored.txt").exists());
		assertTrue(nested.getFile("x/y/New.txt").exists());
	}

	@Test
	public void changedAndDeletedFiles() throws Exception {
		write("bundles/outer/src/a/A.txt", "changed content");
		Files.delete(workTree.resolve("bundles/outer/sub/nested/src/N.txt"));
		Files.delete(workTree.resolve("bundles/outer/sub/nested/src"));
		refresh();
		assertTrue(outer.getFile("src/a/A.txt")
				.isSynchronized(IResource.DEPTH_ZERO));
		assertFalse(nested.getFolder("src").exists());
	}

	@Test
	public void ignoredDirectoriesAreNotRefreshed() throws Exception {
		write("bundles/outer/bin/new.txt", "new");
		refresh();
		assertTrue(outer.getFile("bin/old.txt").exists());
		assertFalse(outer.getFile("bin/new.txt").exists());
	}

	@Test
	public void nestedRepositoriesAreNotRefreshed() throws Exception {
		IFolder inner = outer.getFolder("src/inner");
		try (Repository r = FileRepositoryBuilder.create(
				workTree.resolve("bundles/outer/src/inner/.git").toFile())) {
			r.create();
		}
		write("bundles/outer/src/inner/dir/old.txt", "old");
		inner.refreshLocal(IResource.DEPTH_INFINITE, null);
		write("bundles/outer/src/inner/dir/new.txt", "new");
		write("bundles/outer/src/a/B.txt", "b");
		refresh();
		assertTrue(outer.getFile("src/a/B.txt").exists());
		assertTrue(inner.getFile("dir/old.txt").exists());
		assertFalse(inner.getFile("dir/new.txt").exists());
	}

	@Test
	public void linkedFoldersAreNotRefreshed() throws Exception {
		Path target = testUtils.createTempDir("linkTarget").toPath();
		IFolder link = outer.getFolder("link");
		link.createLink(IPath.fromPath(target), IResource.NONE, null);
		Files.createDirectory(target.resolve("dir"));
		link.refreshLocal(IResource.DEPTH_INFINITE, null);
		Files.writeString(target.resolve("dir/new.txt"), "new");
		write("bundles/outer/src/a/B.txt", "b");
		refresh();
		assertTrue(outer.getFile("src/a/B.txt").exists());
		assertFalse(link.getFile("dir/new.txt").exists());
	}

	@Test
	public void nestedLinkedFoldersAreNotRefreshed() throws Exception {
		Path target = testUtils.createTempDir("linkTarget").toPath();
		IFolder link = outer.getFolder("src/link");
		link.createLink(IPath.fromPath(target), IResource.NONE, null);
		Files.createDirectory(target.resolve("dir"));
		link.refreshLocal(IResource.DEPTH_INFINITE, null);
		Files.writeString(target.resolve("dir/new.txt"), "new");
		write("bundles/outer/src/a/B.txt", "b");
		refresh();
		assertTrue(outer.getFile("src/a/B.txt").exists());
		assertFalse(link.getFile("dir/new.txt").exists());
	}

	@Test
	public void gitDirectoryIsNotRefreshedWithoutGitLinks() throws Exception {
		repository.getConfig().setBoolean(ConfigConstants.CONFIG_CORE_SECTION,
				null, ConfigConstants.CONFIG_KEY_DIRNOGITLINKS, true);
		try (Repository r = FileRepositoryBuilder.create(
				workTree.resolve("bundles/outer/src/inner/.git").toFile())) {
			r.create();
		}
		write("bundles/outer/src/inner/dir/new.txt", "new");
		refresh();
		assertTrue(outer.getFile("src/inner/dir/new.txt").exists());
		assertFalse(outer.getFile("src/inner/.git/HEAD").exists());
	}

	@Test
	public void projectAtRepositoryRoot() throws Exception {
		IProject root = createProject("root", "");
		try {
			write("x/y/New.txt", "new");
			write(".git/New.txt", "new");
			refresh();
			assertTrue(root.getFile("x/y/New.txt").exists());
			assertFalse(root.getFile(".git/New.txt").exists());
			assertTrue(outer.getFile("src/a/A.txt").exists());
		} finally {
			root.delete(false, true, null);
		}
	}
}
