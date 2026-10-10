/*******************************************************************************
 * Copyright (C) 2026, João Dinis Ferreira <joaodinis.sf@gmail.com>
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.egit.ui.internal.blame;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Platform;
import org.eclipse.egit.ui.JobFamilies;
import org.eclipse.egit.ui.common.LocalRepositoryTestCase;
import org.eclipse.egit.ui.test.JobJoiner;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.texteditor.AbstractDecoratedTextEditor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * Tests for {@link BlameOperation}.
 */
public class BlameOperationTest extends LocalRepositoryTestCase {

	private final List<IStatus> logged = new CopyOnWriteArrayList<>();

	private final ILogListener logListener = (status, plugin) -> logged
			.add(status);

	private Repository repository;

	private IWorkbenchPage page;

	@Before
	public void setup() throws Exception {
		repository = lookupRepository(createProjectAndCommitToRepository());
		display().syncExec(() -> page = window().getActivePage());
		Platform.addLogListener(logListener);
	}

	@After
	public void teardown() {
		Platform.removeLogListener(logListener);
	}

	@Test
	public void testRefreshWithoutBlameResult() throws Exception {
		showAnnotations();
		logged.clear();
		// Move HEAD to a commit that doesn't contain the file, but keep the
		// file in the workspace. There is no blame for it anymore.
		JobJoiner refresh = JobJoiner.startListening(JobFamilies.BLAME, 30,
				TimeUnit.SECONDS);
		try (Git git = new Git(repository)) {
			git.rm().setCached(true).addFilepattern(FILE1_PATH).call();
			git.commit().setMessage("Remove file").call();
		}
		assertTrue("Refresh should succeed", refresh.join().getResult().isOK());
		assertNoExceptionInUI();
	}

	private void showAnnotations() throws Exception {
		IFile file = ResourcesPlugin.getWorkspace().getRoot().getProject(PROJ1)
				.getFolder(FOLDER).getFile(FILE1);
		new BlameOperation(repository, file, FILE1_PATH, null,
				window().getShell(), page).execute(new NullProgressMonitor());
		boolean[] showing = { false };
		display().syncExec(() -> showing[0] = page
				.getActiveEditor() instanceof AbstractDecoratedTextEditor e
				&& e.isChangeInformationShowing());
		assertTrue("Annotations should be showing", showing[0]);
	}

	private void assertNoExceptionInUI() {
		// Wait until the UI has run everything the refresh job queued.
		display().syncExec(() -> {
			// Nothing to do
		});
		assertEquals("Unexpected exceptions", List.of(),
				logged.stream()
						.filter(s -> s.getSeverity() == IStatus.ERROR
								&& PlatformUI.PLUGIN_ID.equals(s.getPlugin()))
						.toList());
	}

	private static Display display() {
		return PlatformUI.getWorkbench().getDisplay();
	}

	private static IWorkbenchWindow window() {
		return PlatformUI.getWorkbench().getWorkbenchWindows()[0];
	}
}
