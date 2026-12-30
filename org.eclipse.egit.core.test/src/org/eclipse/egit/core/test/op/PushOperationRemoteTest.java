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
package org.eclipse.egit.core.test.op;

import static org.junit.Assert.assertEquals;

import org.eclipse.egit.core.op.PushOperation;
import org.eclipse.jgit.lib.Config;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests for {@link PushOperation#getRemote(String, Config)}.
 */
public class PushOperationRemoteTest {

	private Config config;

	@Before
	public void setUp() {
		config = new Config();
		for (String remote : new String[] { "fork", "origin", "other",
				"upstream" }) {
			config.setString("remote", remote, "url",
					"https://example.org/" + remote + ".git");
		}
		config.setString("branch", "topic", "remote", "upstream");
	}

	@Test
	public void testBranchRemote() {
		assertRemote("upstream", "topic");
	}

	@Test
	public void testPushDefaultOverridesBranchRemote() {
		config.setString("remote", null, "pushDefault", "fork");
		assertRemote("fork", "topic");
	}

	@Test
	public void testPushRemoteOverridesPushDefault() {
		config.setString("remote", null, "pushDefault", "fork");
		config.setString("branch", "topic", "pushRemote", "other");
		assertRemote("other", "topic");
	}

	@Test
	public void testPushDefaultWithoutBranchConfiguration() {
		config.setString("remote", null, "pushDefault", "fork");
		assertRemote("fork", "unconfigured");
	}

	@Test
	public void testOriginWithoutConfiguration() {
		assertRemote("origin", "unconfigured");
	}

	private void assertRemote(String expected, String branch) {
		assertEquals(expected,
				PushOperation.getRemote(branch, config).getName());
	}
}
