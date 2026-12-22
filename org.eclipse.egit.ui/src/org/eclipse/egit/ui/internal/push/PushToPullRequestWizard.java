/*******************************************************************************
 * Copyright (c) 2026 Vector Informatik GmbH and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.egit.ui.internal.push;

import java.text.MessageFormat;

import org.eclipse.egit.ui.internal.UIIcons;
import org.eclipse.egit.ui.internal.UIText;
import org.eclipse.egit.ui.internal.fetch.GitServer;
import org.eclipse.jface.wizard.Wizard;
import org.eclipse.jgit.annotations.NonNull;
import org.eclipse.jgit.lib.Repository;

/**
 * Wizard for pushing the current HEAD to the source branch of a pull request.
 */
public class PushToPullRequestWizard extends Wizard {

	private final @NonNull Repository repository;

	private final @NonNull GitServer server;

	private PushToPullRequestPage page;

	/**
	 * Creates a wizard pushing to a pull request on the given kind of server.
	 *
	 * @param repository
	 *            to push from
	 * @param server
	 *            kind of server hosting the pull request
	 */
	public PushToPullRequestWizard(@NonNull Repository repository,
			@NonNull GitServer server) {
		this.repository = repository;
		this.server = server;
		setHelpAvailable(false);
		setWindowTitle(MessageFormat.format(
				UIText.PushToPullRequestWizard_Title,
				server.getChangeNameSingular()));
		setDefaultPageImageDescriptor(UIIcons.WIZBAN_PUSH);
	}

	@Override
	public void addPages() {
		page = new PushToPullRequestPage(repository, server);
		addPage(page);
	}

	@Override
	public boolean performFinish() {
		return page.doPush();
	}
}
