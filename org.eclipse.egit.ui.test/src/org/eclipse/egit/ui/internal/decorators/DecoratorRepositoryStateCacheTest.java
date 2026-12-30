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
package org.eclipse.egit.ui.internal.decorators;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.io.File;
import java.util.Collections;
import java.util.Set;

import org.eclipse.jgit.junit.LocalDiskRepositoryTestCase;
import org.eclipse.jgit.junit.TestRepository;
import org.eclipse.jgit.lib.ConfigConstants;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class DecoratorRepositoryStateCacheTest
		extends LocalDiskRepositoryTestCase {

	private static final String TRACKING = "refs/remotes/origin/master";

	private static final String OTHER_TRACKING = "refs/remotes/origin/other";

	private final DecoratorRepositoryStateCache cache = DecoratorRepositoryStateCache.INSTANCE;

	private Repository repository;

	private RevCommit first;

	private RevCommit second;

	private RevCommit third;

	@Override
	@Before
	public void setUp() throws Exception {
		super.setUp();
		repository = FileRepositoryBuilder.create(
				new File(createTempDirectory("work"), Constants.DOT_GIT));
		repository.create();
		addRepoToClose(repository);
		// Closing the TestRepository also closes the repository
		repository.incrementOpen();
		try (TestRepository<Repository> tr = new TestRepository<>(repository)) {
			first = tr.commit().create();
			second = tr.commit().parent(first).create();
			third = tr.commit().parent(second).create();
		}
		update(Constants.R_HEADS + Constants.MASTER, first);
		update(TRACKING, third);
		update(OTHER_TRACKING, second);
		setUpstream(Constants.MASTER);
		cache.clear();
	}

	@Override
	@After
	public void tearDown() throws Exception {
		cache.clear();
		super.tearDown();
	}

	@Test
	public void keepsStatusWhileBranchesDoNotMove() throws Exception {
		String status = cache.getBranchStatus(repository);
		assertEquals("\u21932", status);

		cache.clear(repository);
		assertSame(status, cache.getBranchStatus(repository));
	}

	@Test
	public void updatesStatusWhenLocalBranchMoves() throws Exception {
		assertEquals("\u21932", cache.getBranchStatus(repository));

		update(Constants.R_HEADS + Constants.MASTER, second);
		cache.clear(repository);
		assertEquals("\u21931", cache.getBranchStatus(repository));

		update(Constants.R_HEADS + Constants.MASTER, third);
		cache.clear(repository);
		assertNull(cache.getBranchStatus(repository));
	}

	@Test
	public void updatesStatusWhenTrackingBranchMoves() throws Exception {
		update(Constants.R_HEADS + Constants.MASTER, second);
		assertEquals("\u21931", cache.getBranchStatus(repository));

		update(TRACKING, first);
		cache.clear(repository);
		assertEquals("\u21911", cache.getBranchStatus(repository));
	}

	@Test
	public void updatesStatusWhenUpstreamConfigurationChanges()
			throws Exception {
		assertEquals("\u21932", cache.getBranchStatus(repository));

		setUpstream("other");
		cache.resetBranchState(repository);
		assertEquals("\u21931", cache.getBranchStatus(repository));

		StoredConfig config = repository.getConfig();
		config.unsetSection(ConfigConstants.CONFIG_BRANCH_SECTION,
				Constants.MASTER);
		config.save();
		cache.resetBranchState(repository);
		assertNull(cache.getBranchStatus(repository));
	}

	@Test
	public void updatesStatusWhenHistoryIsNoLongerShallow() throws Exception {
		repository.getObjectDatabase()
				.setShallowCommits(Set.of(third));
		assertEquals("\u21911 \u21931", cache.getBranchStatus(repository));

		repository.getObjectDatabase()
				.setShallowCommits(Collections.emptySet());
		cache.clear(repository);
		assertEquals("\u21932", cache.getBranchStatus(repository));
	}

	private void update(String ref, ObjectId id) throws Exception {
		RefUpdate update = repository.updateRef(ref);
		update.setNewObjectId(id);
		update.forceUpdate();
	}

	private void setUpstream(String branch) throws Exception {
		StoredConfig config = repository.getConfig();
		config.setString(ConfigConstants.CONFIG_REMOTE_SECTION, "origin",
				"fetch", "+refs/heads/*:refs/remotes/origin/*");
		config.setString(ConfigConstants.CONFIG_BRANCH_SECTION,
				Constants.MASTER, ConfigConstants.CONFIG_KEY_REMOTE, "origin");
		config.setString(ConfigConstants.CONFIG_BRANCH_SECTION,
				Constants.MASTER, ConfigConstants.CONFIG_KEY_MERGE,
				Constants.R_HEADS + branch);
		config.save();
	}
}
