/*******************************************************************************
 * Copyright (C) 2026 IBM and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.egit.ui.internal.staging;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.jobs.IJobChangeEvent;
import org.eclipse.core.runtime.jobs.JobChangeAdapter;
import org.eclipse.egit.core.RepositoryUtil;
import org.eclipse.egit.core.internal.job.JobUtil;
import org.eclipse.egit.core.op.AssumeUnchangedOperation;
import org.eclipse.egit.ui.JobFamilies;
import org.eclipse.egit.ui.internal.UIText;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.CheckboxTableViewer;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.viewers.ViewerComparator;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.util.StringUtils;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.ui.PlatformUI;

/**
 * List all files of the repository which are marked as "Assume Unchanged" and
 * allowing to unset this flag when required.
 */
public class AssumeUnchangedFilesDialog extends TitleAreaDialog {

	private static final int REMOVE_ID = IDialogConstants.CLIENT_ID + 1;

	private final Repository repository;

	private final List<String> paths;

	private CheckboxTableViewer viewer;

	private Button removeButton;

	private boolean busy;

	/**
	 * Creates a new dialog to list the files.
	 *
	 * @param parentShell
	 *            to use as parent
	 * @param repository
	 *            the files belong to
	 * @param assumeUnchangedPaths
	 *            repository-relative paths of the files that are marked as
	 *            "Assume Unchanged"
	 */
	public AssumeUnchangedFilesDialog(Shell parentShell, Repository repository,
			Collection<String> assumeUnchangedPaths) {
		super(parentShell);
		this.repository = repository;
		this.paths = new ArrayList<>(assumeUnchangedPaths);
		setShellStyle(getShellStyle() | SWT.RESIZE);
	}

	@Override
	protected void configureShell(Shell newShell) {
		super.configureShell(newShell);
		newShell.setText(UIText.AssumeUnchangedFilesDialog_Title);
	}

	@Override
	protected Control createDialogArea(Composite parent) {
		Composite area = (Composite) super.createDialogArea(parent);
		setTitle(UIText.AssumeUnchangedFilesDialog_Title);
		setMessage(NLS.bind(UIText.AssumeUnchangedFilesDialog_Message,
				RepositoryUtil.INSTANCE.getRepositoryName(repository)));

		Composite main = new Composite(area, SWT.NONE);
		GridDataFactory.fillDefaults().grab(true, true).applyTo(main);
		GridLayoutFactory.swtDefaults().numColumns(2).applyTo(main);

		viewer = CheckboxTableViewer.newCheckList(main,
				SWT.BORDER | SWT.MULTI | SWT.FULL_SELECTION | SWT.V_SCROLL
						| SWT.H_SCROLL);
		Table table = viewer.getTable();
		GridDataFactory.fillDefaults().grab(true, true)
				.hint(450, 250).applyTo(table);
		viewer.setContentProvider(ArrayContentProvider.getInstance());
		viewer.setLabelProvider(new LabelProvider());
		viewer.setComparator(new ViewerComparator());
		viewer.setInput(paths);
		viewer.addCheckStateListener(_ -> updateButtons());

		Composite buttons = new Composite(main, SWT.NONE);
		GridDataFactory.fillDefaults().align(SWT.FILL, SWT.BEGINNING)
				.applyTo(buttons);
		GridLayoutFactory.fillDefaults().applyTo(buttons);
		createCheckButton(buttons, UIText.AssumeUnchangedFilesDialog_SelectAll,
				true);
		createCheckButton(buttons,
				UIText.AssumeUnchangedFilesDialog_DeselectAll, false);
		return area;
	}

	private void createCheckButton(Composite parent, String label,
			boolean checked) {
		Button button = new Button(parent, SWT.PUSH);
		button.setText(label);
		GridDataFactory.fillDefaults().applyTo(button);
		button.addSelectionListener(new SelectionAdapter() {
			@Override
			public void widgetSelected(SelectionEvent e) {
				viewer.setAllChecked(checked);
				updateButtons();
			}
		});
	}

	@Override
	protected void createButtonsForButtonBar(Composite parent) {
		removeButton = createButton(parent, REMOVE_ID,
				UIText.AssumeUnchangedFilesDialog_Remove, false);
		createButton(parent, IDialogConstants.CLOSE_ID,
				IDialogConstants.CLOSE_LABEL, true);
		updateButtons();
	}

	@Override
	protected void buttonPressed(int buttonId) {
		if (buttonId == REMOVE_ID) {
			removeAssumeUnchanged();
		} else if (buttonId == IDialogConstants.CLOSE_ID) {
			close();
		} else {
			super.buttonPressed(buttonId);
		}
	}

	private void updateButtons() {
		if (removeButton != null && !removeButton.isDisposed()) {
			removeButton.setEnabled(!busy
					&& viewer.getCheckedElements().length > 0);
		}
	}

	private void removeAssumeUnchanged() {
		Object[] checked = viewer.getCheckedElements();
		if (checked.length == 0) {
			return;
		}
		IPath workTree = new Path(repository.getWorkTree().getAbsolutePath());
		List<String> selectedPaths = new ArrayList<>();
		List<IPath> locations = new ArrayList<>();
		for (Object element : checked) {
			String path = (String) element;
			if (!StringUtils.isEmptyOrNull(path)) {
				selectedPaths.add(path);
				locations.add(workTree.append(path));
			}
		}
		busy = true;
		updateButtons();
		JobUtil.scheduleUserJob(
				new AssumeUnchangedOperation(repository, locations, false),
				UIText.AssumeUnchanged_assumeUnchanged,
				JobFamilies.ASSUME_NOASSUME_UNCHANGED, new JobChangeAdapter() {

					@Override
					public void done(IJobChangeEvent event) {
						boolean ok = event.getResult().isOK();
						Display display = PlatformUI.getWorkbench()
								.getDisplay();
						if (!display.isDisposed()) {
							display.asyncExec(() -> jobDone(ok, selectedPaths));
						}
					}
				});
	}

	private void jobDone(boolean success, List<String> removedPaths) {
		busy = false;
		Shell shell = getShell();
		if (shell == null || shell.isDisposed()) {
			return;
		}
		if (success) {
			paths.removeAll(removedPaths);
			viewer.remove(removedPaths.toArray());
			if (paths.isEmpty()) {
				close();
				return;
			}
		}
		updateButtons();
	}
}
