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

import java.io.IOException;
import java.net.URISyntaxException;
import java.text.MessageFormat;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.egit.core.RepositoryUtil;
import org.eclipse.egit.core.internal.hosts.GitHosts;
import org.eclipse.egit.core.internal.hosts.GitHosts.ServerType;
import org.eclipse.egit.core.internal.hosts.PullRequestInfo;
import org.eclipse.egit.core.op.PushOperationSpecification;
import org.eclipse.egit.ui.Activator;
import org.eclipse.egit.ui.internal.UIText;
import org.eclipse.egit.ui.internal.fetch.GitServer;
import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IMessageProvider;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.wizard.WizardPage;
import org.eclipse.jgit.annotations.NonNull;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.RemoteConfig;
import org.eclipse.jgit.transport.RemoteRefUpdate;
import org.eclipse.jgit.transport.URIish;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;

/**
 * Wizard page to push the current HEAD to the source branch of a pull request,
 * which may live in a fork the local repository has no remote for.
 */
public class PushToPullRequestPage extends WizardPage {

	private static final int LOOKUP_DELAY_MILLIS = 500;

	private final @NonNull Repository repository;

	private final @NonNull GitServer server;

	private Combo uriCombo;

	private Text changeText;

	private Text targetText;

	private Button forceButton;

	private Job lookupJob;

	private PullRequestInfo info;

	private URIish target;

	PushToPullRequestPage(@NonNull Repository repository,
			@NonNull GitServer server) {
		super(PushToPullRequestPage.class.getName());
		this.repository = repository;
		this.server = server;
		setTitle(MessageFormat.format(UIText.PushToPullRequestPage_Title,
				server.getChangeNameSingular(),
				RepositoryUtil.INSTANCE.getRepositoryName(repository)));
		setMessage(MessageFormat.format(UIText.PushToPullRequestPage_Message,
				server.getChangeNameSingular()));
	}

	@Override
	public void createControl(Composite parent) {
		Composite main = new Composite(parent, SWT.NONE);
		main.setLayout(new GridLayout(2, false));
		GridDataFactory.fillDefaults().grab(true, true).applyTo(main);

		new Label(main, SWT.NONE).setText(UIText.PushToPullRequestPage_UriLabel);
		uriCombo = new Combo(main, SWT.DROP_DOWN);
		GridDataFactory.fillDefaults().grab(true, false).applyTo(uriCombo);

		new Label(main, SWT.NONE).setText(server.getChangeLabel());
		changeText = new Text(main, SWT.SINGLE | SWT.BORDER);
		GridDataFactory.fillDefaults().grab(true, false).applyTo(changeText);

		new Label(main, SWT.NONE)
				.setText(UIText.PushToPullRequestPage_TargetLabel);
		targetText = new Text(main, SWT.SINGLE | SWT.READ_ONLY);
		GridDataFactory.fillDefaults().grab(true, false).applyTo(targetText);

		forceButton = new Button(main, SWT.CHECK);
		forceButton.setText(UIText.PushToPullRequestPage_ForceLabel);
		forceButton.setToolTipText(UIText.PushToPullRequestPage_ForceTooltip);
		GridDataFactory.fillDefaults().span(2, 1).applyTo(forceButton);

		SortedSet<String> uris = new TreeSet<>();
		try {
			for (RemoteConfig rc : GitHosts
					.getServerConfigs(repository.getConfig(), server.getType())) {
				uris.add(rc.getURIs().get(0).toPrivateString());
			}
		} catch (URISyntaxException e) {
			Activator.handleError(e.getMessage(), e, false);
		}
		uris.forEach(uriCombo::add);
		if (uriCombo.getItemCount() > 0) {
			uriCombo.select(0);
		}

		uriCombo.addModifyListener(_ -> scheduleLookup());
		changeText.addModifyListener(_ -> scheduleLookup());
		changeText.setFocus();
		Dialog.applyDialogFont(main);
		setControl(main);
		setPageComplete(false);
	}

	@Override
	public void dispose() {
		cancelLookup();
		super.dispose();
	}

	private void scheduleLookup() {
		cancelLookup();
		info = null;
		target = null;
		targetText.setText(""); //$NON-NLS-1$
		setPageComplete(false);

		setMessage(MessageFormat.format(UIText.PushToPullRequestPage_Message,
				server.getChangeNameSingular()));
		setErrorMessage(null);
		String uriText = uriCombo.getText().trim();
		long number = server.getType().fromString(changeText.getText().trim());
		if (uriText.isEmpty()) {
			setErrorMessage(MessageFormat.format(
					UIText.PushToPullRequestPage_MissingUriMessage,
					server.getChangeNameSingular()));
			return;
		}
		if (number == ServerType.NO_CHANGE_ID) {
			if (!changeText.getText().trim().isEmpty()) {
				setErrorMessage(MessageFormat.format(
						UIText.PushToPullRequestPage_InvalidChangeMessage,
						server.getChangeNameSingular()));
			}
			return;
		}
		@NonNull URIish upstream;
		try {
			upstream = new URIish(uriText);
		} catch (URISyntaxException e) {
			setErrorMessage(e.getLocalizedMessage());
			return;
		}
		@SuppressWarnings("null")
		@NonNull
		String input = changeText.getText().trim();
		if (!PullRequestInfo.isForRepository(input, upstream)) {
			// A pasted URL decides the repository, not the number alone
			for (String item : uriCombo.getItems()) {
				try {
					if (!item.equals(uriText) && PullRequestInfo
							.isForRepository(input, new URIish(item))) {
						uriCombo.setText(item); // looks up again
						return;
					}
				} catch (URISyntaxException e) {
					// skip invalid remote URIs
				}
			}
			setErrorMessage(MessageFormat.format(
					UIText.PushToPullRequestPage_OtherRepositoryMessage,
					server.getChangeNameSingular(), uriText));
			return;
		}
		setMessage(MessageFormat.format(UIText.PushToPullRequestPage_LookingUp,
				server.getChangeNameSingular(), Long.toString(number)));
		Job job = new Job(MessageFormat.format(
				UIText.PushToPullRequestPage_LookupJob,
				server.getChangeNameSingular())) {

			@Override
			protected IStatus run(IProgressMonitor monitor) {
				PullRequestInfo result = PullRequestInfo.lookup(repository,
						server.getType(), upstream, number);
				Control control = getControl();
				if (monitor.isCanceled() || control == null
						|| control.isDisposed()) {
					return Status.CANCEL_STATUS;
				}
				control.getDisplay().asyncExec(() -> {
					if (!control.isDisposed() && lookupJob == this) {
						lookedUp(upstream, number, result);
					}
				});
				return Status.OK_STATUS;
			}
		};
		job.setSystem(true);
		lookupJob = job;
		job.schedule(LOOKUP_DELAY_MILLIS);
	}

	private void cancelLookup() {
		if (lookupJob != null) {
			lookupJob.cancel();
			lookupJob = null;
		}
	}

	private void lookedUp(@NonNull URIish upstream, long number,
			PullRequestInfo result) {
		lookupJob = null;
		String change = Long.toString(number);
		if (result == null) {
			setMessage(null);
			setErrorMessage(MessageFormat.format(
					UIText.PushToPullRequestPage_NotFoundMessage,
					server.getChangeNameSingular(), change));
			return;
		}
		URIish source = result.getSourceRepository(upstream);
		if (source == null) {
			setMessage(null);
			setErrorMessage(MessageFormat.format(
					UIText.PushToPullRequestPage_NoSourceRepositoryMessage,
					server.getChangeNameSingular(), change));
			return;
		}
		info = result;
		target = source;
		targetText.setText(MessageFormat.format(
				UIText.PushToPullRequestPage_TargetText,
				result.getSourceBranch(), source.toString()));
		if (!result.isOpen()) {
			setMessage(MessageFormat.format(
					UIText.PushToPullRequestPage_NotOpenWarning,
					server.getChangeNameSingular(), change),
					IMessageProvider.WARNING);
		} else if (Boolean.FALSE.equals(result.getMaintainerCanModify())
				&& !result.isFromRepository(upstream)) {
			// Only forks have the "allow edits by maintainers" option
			setMessage(MessageFormat.format(
					UIText.PushToPullRequestPage_NoMaintainerEditsWarning,
					server.getChangeNameSingular(), change),
					IMessageProvider.WARNING);
		} else {
			setMessage(MessageFormat.format(
					UIText.PushToPullRequestPage_ReadyMessage,
					server.getChangeNameSingular(), change));
		}
		setPageComplete(true);
	}

	/**
	 * Starts pushing HEAD to the looked up source branch.
	 *
	 * @return whether the push was started
	 */
	boolean doPush() {
		if (info == null || target == null) {
			return false;
		}
		try {
			Ref head = repository.exactRef(Constants.HEAD);
			if (head == null || head.getObjectId() == null) {
				setErrorMessage(UIText.PushToPullRequestPage_NoHeadMessage);
				return false;
			}
			// The commit the host reported guards against overwriting what
			// the contributor pushed meanwhile, even when forcing.
			ObjectId expected = info.getSourceCommit();
			RemoteRefUpdate update = new RemoteRefUpdate(repository, head,
					Constants.R_HEADS + info.getSourceBranch(),
					forceButton.getSelection(), null, expected);
			PushOperationSpecification spec = new PushOperationSpecification();
			spec.addURIRefUpdates(target, List.of(update));
			PushOperationUI op = new PushOperationUI(repository, spec, false);
			op.setShowConfigureButton(false);
			op.start();
			return true;
		} catch (IOException e) {
			Activator.handleError(e.getMessage(), e, true);
			return false;
		}
	}
}
