/*******************************************************************************
 * Copyright (c) 2012 Red Hat, Inc. Distributed under license by Red Hat, Inc.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *    Andre Dietisheim - initial API and implementation
 *******************************************************************************/
package org.eclipse.egit.core.test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.isIn;
import static org.hamcrest.core.IsNot.not;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;
import org.eclipse.egit.core.RepositoryCache;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.ConfigConstants;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.util.FileUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class RepositoryCacheTest extends GitTestCase {

	private TestRepository testRepository;
	private Repository repository;

	@Override
	@Before
	public void setUp() throws Exception {
		super.setUp();
		this.testRepository = new TestRepository(gitDir);
		this.repository = testRepository.getRepository();
	}

	@Override
	@After
	public void tearDown() throws Exception {
		testRepository.dispose();
		repository = null;
		super.tearDown();
	}

	@Test
	public void shouldNotContainDeletedRepository() throws IOException {
		RepositoryCache.INSTANCE.lookupRepository(repository.getDirectory());
		assertThat(repository,
				isIn(RepositoryCache.INSTANCE.getAllRepositories()));
		FileUtils.delete(repository.getDirectory(), FileUtils.RECURSIVE);
		assertThat(repository,
				not(isIn(RepositoryCache.INSTANCE.getAllRepositories())));
	}

	@Test
	public void findsRepositoryForOpenProject() throws Exception {
		IFile a = testUtils.addFileToProject(project.getProject(),
				"folder1/a.txt", "a");
		assertEquals(repository, RepositoryCache.INSTANCE.getRepository(a));
	}

	@Test
	public void findsRepositoryForClosedProject() throws Exception {
		IFile a = testUtils.addFileToProject(project.getProject(),
				"folder1/a.txt", "a");
		project.getProject().close(null);
		assertEquals(repository, RepositoryCache.INSTANCE.getRepository(a));
	}

	@Test
	public void findsNestedRepositoryForClosedProject()
			throws Exception {
		IFile a = testUtils.addFileToProject(project.getProject(),
				"folder1/a.txt", "a");

		// now we create a second project2 in a nested repository2
		File workdir = project.createFolder("nested").getLocation().toFile();
		TestRepository repository2 = new TestRepository(new File(workdir,
				Constants.DOT_GIT));

		String projectName = "project2";
		IProject project2 = testUtils.createProjectInLocalFileSystem(workdir,
				projectName);
		IFile b = testUtils.addFileToProject(project2, "folder1/b.txt",
				"Hello world");
		repository2.connect(project2);

		project.getProject().close(null);
		project2.getProject().close(null);

		// assert that we don't get confused by nesting repositories
		assertEquals(repository, RepositoryCache.INSTANCE.getRepository(a));
		assertEquals(repository2.getRepository(),
				RepositoryCache.INSTANCE.getRepository(b));
	}

	@Test
	public void findsOuterRepositoryWhenNestedOneIsDeleted() throws Exception {
		File nested = new File(repository.getWorkTree(), "nested");
		File nestedGitDir = createRepository(nested, false);
		Repository inner = RepositoryCache.INSTANCE
				.lookupRepository(nestedGitDir);
		IPath location = new Path(new File(nested, "a.txt").getAbsolutePath());
		assertEquals(inner, RepositoryCache.INSTANCE.getRepository(location));

		FileUtils.delete(nestedGitDir, FileUtils.RECURSIVE);

		assertEquals(repository,
				RepositoryCache.INSTANCE.getRepository(location));
	}

	@Test
	public void ignoresBareRepository() throws Exception {
		File bare = new File(repository.getWorkTree(), "bare.git");
		Repository bareRepository = RepositoryCache.INSTANCE
				.lookupRepository(createRepository(bare, true));
		assertTrue(bareRepository.isBare());

		assertEquals(repository, RepositoryCache.INSTANCE.getRepository(
				new Path(new File(bare, "config").getAbsolutePath())));
	}

	@Test
	public void usesNewWorkTreeWhenRepositoryIsLoadedAgain() throws Exception {
		File oldWorkTree = new File(testUtils.getBaseTempDir(), "old");
		File newWorkTree = new File(testUtils.getBaseTempDir(), "new");
		FileUtils.mkdirs(newWorkTree, true);
		File otherGitDir = createRepository(oldWorkTree, false);
		IPath oldLocation = new Path(
				new File(oldWorkTree, "a.txt").getAbsolutePath());
		IPath newLocation = new Path(
				new File(newWorkTree, "a.txt").getAbsolutePath());
		Repository other = RepositoryCache.INSTANCE
				.lookupRepository(otherGitDir);
		assertEquals(other,
				RepositoryCache.INSTANCE.getRepository(oldLocation));

		StoredConfig config = other.getConfig();
		config.setString(ConfigConstants.CONFIG_CORE_SECTION, null,
				ConfigConstants.CONFIG_KEY_WORKTREE,
				newWorkTree.getAbsolutePath());
		config.save();
		RepositoryCache.INSTANCE.clear();
		other = RepositoryCache.INSTANCE.lookupRepository(otherGitDir);

		assertNull(RepositoryCache.INSTANCE.getRepository(oldLocation));
		assertEquals(other,
				RepositoryCache.INSTANCE.getRepository(newLocation));
	}

	private static File createRepository(File directory, boolean bare)
			throws Exception {
		try (Git git = Git.init().setDirectory(directory).setBare(bare)
				.call()) {
			return git.getRepository().getDirectory();
		}
	}
}
