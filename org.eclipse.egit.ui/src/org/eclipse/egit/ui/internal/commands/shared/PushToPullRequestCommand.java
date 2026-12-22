/*******************************************************************************
 * Copyright (c) 2026 Vector Informatik GmbH and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.egit.ui.internal.commands.shared;

import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.core.runtime.IConfigurationElement;
import org.eclipse.core.runtime.IExecutableExtension;
import org.eclipse.egit.core.settings.GitSettings;
import org.eclipse.egit.ui.internal.fetch.GitServer;
import org.eclipse.egit.ui.internal.push.PushToPullRequestWizard;
import org.eclipse.egit.ui.internal.push.PushWizardDialog;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Pushes the current HEAD to the source branch of a pull request. The kind of
 * server is given as initialization data, for example
 * {@code PushToPullRequestCommand:GITHUB}.
 */
public class PushToPullRequestCommand extends AbstractSharedCommandHandler
		implements IExecutableExtension {

	private GitServer server = GitServer.GITHUB;

	@Override
	public void setInitializationData(IConfigurationElement config,
			String propertyName, Object data) {
		if (data instanceof String name && !name.isEmpty()) {
			server = GitServer.valueOf(name);
		}
	}

	@Override
	public boolean isEnabled() {
		// Also covers key bindings and Quick Access, not only the menus
		return GitSettings.isPushToPullRequestEnabled();
	}

	@Override
	public Object execute(ExecutionEvent event) throws ExecutionException {
		Repository repository = getRepository(event);
		GitServer type = server;
		if (repository == null || type == null
				|| !GitSettings.isPushToPullRequestEnabled()) {
			return null;
		}
		PushWizardDialog dlg = new PushWizardDialog(
				HandlerUtil.getActiveShellChecked(event),
				new PushToPullRequestWizard(repository, type));
		dlg.setHelpAvailable(false);
		dlg.open();
		return null;
	}
}
