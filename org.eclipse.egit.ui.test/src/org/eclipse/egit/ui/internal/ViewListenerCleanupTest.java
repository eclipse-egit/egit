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
package org.eclipse.egit.ui.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.egit.ui.Activator;
import org.eclipse.egit.ui.UIPreferences;
import org.eclipse.egit.ui.common.EGitTestCase;
import org.eclipse.egit.ui.internal.actions.BooleanPrefAction;
import org.eclipse.egit.ui.internal.rebase.RebaseInteractiveView;
import org.eclipse.egit.ui.internal.staging.StagingView;
import org.eclipse.jface.action.ActionContributionItem;
import org.eclipse.jface.action.IContributionItem;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.WorkbenchException;
import org.junit.Test;

/**
 * Tests that closed views no longer react to preference changes.
 */
public class ViewListenerCleanupTest extends EGitTestCase {

	@Test
	public void testStagingView() throws Exception {
		assertActionsDisposedOnClose(StagingView.VIEW_ID,
				UIPreferences.STAGING_VIEW_SYNC_SELECTION);
	}

	@Test
	public void testRebaseInteractiveView() throws Exception {
		assertActionsDisposedOnClose(RebaseInteractiveView.VIEW_ID,
				UIPreferences.REBASE_INTERACTIVE_SYNC_SELECTION);
	}

	private void assertActionsDisposedOnClose(String viewId,
			String preference) throws Exception {
		IPreferenceStore store = Activator.getDefault().getPreferenceStore();
		List<BooleanPrefAction> actions = new ArrayList<>();
		boolean[] oldValue = new boolean[1];
		// Assertions in the UI thread would not fail the test
		PlatformUI.getWorkbench().getDisplay().syncExec(() -> {
			// A view shared with another perspective is not disposed when closed
			IWorkbenchWindow window = openWindow();
			try {
				IWorkbenchPage page = window.getActivePage();
				IViewPart view = showView(page, viewId);
				// Opening the staging view sets the default
				oldValue[0] = store.getBoolean(preference);
				for (IContributionItem item : view.getViewSite().getActionBars()
						.getToolBarManager().getItems()) {
					if (item instanceof ActionContributionItem actionItem
							&& actionItem
									.getAction() instanceof BooleanPrefAction action) {
						actions.add(action);
					}
				}
				page.hideView(view);
				store.setValue(preference, !oldValue[0]);
			} finally {
				window.close();
			}
		});
		try {
			assertFalse(actions.isEmpty());
			for (BooleanPrefAction action : actions) {
				assertEquals(Boolean.valueOf(oldValue[0]),
						Boolean.valueOf(action.isChecked()));
			}
		} finally {
			PlatformUI.getWorkbench().getDisplay().syncExec(
					() -> store.setValue(preference, oldValue[0]));
		}
	}

	private static IWorkbenchWindow openWindow() {
		try {
			return PlatformUI.getWorkbench().openWorkbenchWindow(null);
		} catch (WorkbenchException e) {
			throw new IllegalStateException(e);
		}
	}

	private static IViewPart showView(IWorkbenchPage page, String viewId) {
		try {
			return page.showView(viewId);
		} catch (PartInitException e) {
			throw new IllegalStateException(e);
		}
	}
}
