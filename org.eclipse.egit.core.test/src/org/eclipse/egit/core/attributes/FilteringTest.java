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
package org.eclipse.egit.core.attributes;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import org.eclipse.egit.core.test.GitTestCase;
import org.eclipse.jgit.attributes.FilterCommand;
import org.eclipse.jgit.attributes.FilterCommandRegistry;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests that {@link Filtering} removes the temporary files of large results.
 */
public class FilteringTest extends GitTestCase {

	private static final String BUILTIN = "egit://builtin/test/copy";

	// Larger than the in-memory limit; the odd size identifies our files
	private static final int SIZE = 2 * 1024 * 1024 + 4711;

	private final byte[] data = new byte[SIZE];

	private Repository repository;

	private Set<File> before;

	@Override
	@Before
	public void setUp() throws Exception {
		super.setUp();
		repository = FileRepositoryBuilder.create(gitDir);
		repository.create();
		Arrays.fill(data, (byte) 'a');
		before = temporaryFiles();
	}

	@Override
	@After
	public void tearDown() throws Exception {
		FilterCommandRegistry.unregister(BUILTIN);
		repository.close();
		super.tearDown();
	}

	@Test
	public void testExternalFilter() throws Exception {
		assertFiltered("cat");
	}

	@Test
	public void testFailingExternalFilter() throws Exception {
		assertThrows(IOException.class, () -> filter("cat; exit 1"));
		assertEquals(before, temporaryFiles());
	}

	@Test
	public void testBuiltinFilter() throws Exception {
		registerBuiltin(false);
		assertFiltered(BUILTIN);
	}

	@Test
	public void testFailingBuiltinFilter() throws Exception {
		registerBuiltin(true);
		assertThrows(IOException.class, () -> filter(BUILTIN));
		assertEquals(before, temporaryFiles());
	}

	private void assertFiltered(String command) throws IOException {
		try (InputStream in = filter(command)) {
			assertArrayEquals(data, in.readAllBytes());
		}
		assertEquals(before, temporaryFiles());
	}

	private InputStream filter(String command) throws IOException {
		return Filtering.filter(repository, "file.txt",
				new ByteArrayInputStream(data), command);
	}

	private static void registerBuiltin(boolean fail) {
		FilterCommandRegistry.register(BUILTIN,
				(repo, in, out) -> new CopyCommand(in, out, fail));
	}

	private static Set<File> temporaryFiles() {
		File[] files = new File(System.getProperty("java.io.tmpdir"))
				.listFiles(file -> file.getName().startsWith("jgit_")
						&& file.length() == SIZE);
		return new HashSet<>(Arrays.asList(files));
	}

	private static class CopyCommand extends FilterCommand {

		private final boolean fail;

		CopyCommand(InputStream in, OutputStream out, boolean fail) {
			super(in, out);
			this.fail = fail;
		}

		@Override
		public int run() throws IOException {
			in.transferTo(out);
			out.close();
			if (fail) {
				throw new IOException("Filter failed");
			}
			return -1;
		}
	}
}
