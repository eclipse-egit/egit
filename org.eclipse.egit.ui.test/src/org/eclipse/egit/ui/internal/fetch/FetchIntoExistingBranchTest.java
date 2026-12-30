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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.egit.core.op.ResetOperation;
import org.eclipse.egit.ui.common.LocalRepositoryTestCase;
import org.eclipse.egit.ui.internal.UIText;
import org.eclipse.jgit.api.ResetCommand.ResetType;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests for fetching a change into a local branch that exists already.
 */
public class FetchIntoExistingBranchTest extends LocalRepositoryTestCase {

	private Repository repository;

	private ObjectId base;

	private RevCommit change;

	@Before
	public void setup() throws Exception {
		repository = lookupRepository(createProjectAndCommitToRepository());
		base = repository.resolve(Constants.HEAD);
		touchAndSubmit("change", "Change");
		change = repository.parseCommit(repository.resolve(Constants.HEAD));
		new ResetOperation(repository, base.name(), ResetType.HARD)
				.execute(new NullProgressMonitor());
	}

	@Test
	public void testFastForward() throws Exception {
		assertTrue(AbstractFetchFromHostPage.fastForward(repository, change,
				new NullProgressMonitor()));
		assertEquals(change, repository.resolve(Constants.HEAD));
		assertEquals("change", getTestFileContent());
	}

	@Test
	public void testFastForwardWithConflictingEdit() throws Exception {
		touch("local edit");
		assertFalse(AbstractFetchFromHostPage.fastForward(repository, change,
				new NullProgressMonitor()));
		bot.shell(UIText.BranchResultDialog_CheckoutConflictsTitle).close();
		assertEquals(base, repository.resolve(Constants.HEAD));
		assertEquals("local edit", getTestFileContent());
	}

	@Test
	public void testResetMessage() {
		String ahead = AbstractFetchFromHostPage.getResetMessage("topic",
				"pull request", 2, 0);
		assertTrue(ahead, ahead.startsWith(
				"Local branch 'topic' already exists and has 2 commits that are not in the pull request."));
		String diverged = AbstractFetchFromHostPage.getResetMessage("topic",
				"pull request", 2, 1);
		assertTrue(diverged, diverged.contains(
				"the pull request has 1 commit that is not in the branch"));
	}
}
