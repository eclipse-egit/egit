/*******************************************************************************
 * Copyright (c) 2026 Eclipse EGit contributors.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package org.eclipse.egit.ui.internal.clone;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.core.commands.ExecutionException;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.MultiStatus;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.SubMonitor;
import org.eclipse.egit.core.op.ConnectProviderOperation;
import org.eclipse.egit.core.project.RepositoryFinder;
import org.eclipse.egit.core.project.RepositoryMapping;
import org.eclipse.egit.ui.Activator;
import org.eclipse.egit.ui.internal.UIText;
import org.eclipse.jface.dialogs.IDialogSettings;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.jface.window.Window;
import org.eclipse.jface.wizard.IWizardContainer;
import org.eclipse.jface.wizard.IWizardPage;
import org.eclipse.jface.wizard.WizardDialog;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IFileEditorInput;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.dialogs.WizardNewProjectCreationPage;
import org.eclipse.ui.ide.undo.MoveProjectOperation;
import org.eclipse.ui.internal.dialogs.NewWizard;
import org.eclipse.ui.internal.ide.IDEWorkbenchMessages;

/**
 * Shared helper for launching Eclipse's New Project wizard from Git import
 * wizards, pre-populating the selected repository directory when supported, and
 * moving or connecting newly created projects to the target Git repository.
 */
@SuppressWarnings("restriction")
final class NewProjectWizardHelper {

	private static final int SIZING_WIZARD_WIDTH = 500;

	private static final int SIZING_WIZARD_HEIGHT = 500;

	private static final String NEW_WIZARD_SETTINGS_SECTION = "NewWizardAction"; //$NON-NLS-1$

	private static final String NEW_PROJECT_HELP_CONTEXT = "org.eclipse.ui.ide.new_project_wizard_context"; //$NON-NLS-1$

	private NewProjectWizardHelper() {
		// Utility class
	}

	/**
	 * Opens the New Project wizard with the target repository directory
	 * pre-populated where supported, then moves/connects any newly created
	 * projects to the repository.
	 *
	 * @param parentShell
	 *            parent shell for the New Project wizard dialog
	 * @param container
	 *            wizard container used to run post-creation progress work
	 * @param repository
	 *            target Git repository
	 * @param targetDirectory
	 *            selected directory inside the repository working tree, or
	 *            {@code null} to default to the working tree root
	 * @return {@code true} if the New Project wizard finished, {@code false} if
	 *         it was cancelled or aborted
	 */
	static boolean runNewProjectWizard(Shell parentShell,
			IWizardContainer container, Repository repository,
			File targetDirectory) {
		if (repository == null) {
			return false;
		}
		File effectiveTargetDir = targetDirectory != null ? targetDirectory
				: repository.getWorkTree();

		Set<IProject> previousProjects = new HashSet<>(Arrays.asList(
				ResourcesPlugin.getWorkspace().getRoot().getProjects()));

		IWorkbench workbench = PlatformUI.getWorkbench();
		NewWizard wizard = new NewWizard();
		wizard.setProjectsOnly(true);
		wizard.init(workbench, new StructuredSelection(effectiveTargetDir));
		wizard.setDialogSettings(getNewWizardDialogSettings());
		wizard.setForcePreviousAndNextButtons(true);

		WizardDialog dialog = new WizardDialog(parentShell, wizard);
		Set<IWizardPage> initializedPages = new HashSet<>();
		dialog.addPageChangedListener(event -> {
			Object selectedPage = event.getSelectedPage();
			if (selectedPage instanceof IWizardPage page
					&& initializedPages.add(page)) {
				applyTargetDirectory(page, effectiveTargetDir);
			}
		});
		dialog.create();
		dialog.getShell().setSize(
				Math.max(SIZING_WIZARD_WIDTH, dialog.getShell().getSize().x),
				SIZING_WIZARD_HEIGHT);
		workbench.getHelpSystem().setHelp(dialog.getShell(),
				NEW_PROJECT_HELP_CONTEXT);

		if (dialog.open() != Window.OK) {
			return false;
		}

		List<IProject> newProjects = new ArrayList<>();
		for (IProject project : ResourcesPlugin.getWorkspace().getRoot()
				.getProjects()) {
			if (!previousProjects.contains(project)) {
				newProjects.add(project);
			}
		}
		if (newProjects.isEmpty()) {
			return true;
		}

		IStatus[] result = new IStatus[1];
		try {
			container.run(true, true, monitor -> result[0] = connectNewProjects(
					newProjects, repository, effectiveTargetDir, monitor));
		} catch (InvocationTargetException e) {
			Throwable cause = e.getCause() != null ? e.getCause() : e;
			Activator.handleError(cause.getMessage(), cause, true);
			return false;
		} catch (InterruptedException e) {
			Activator.handleError(
					UIText.GitCreateProjectViaWizardWizard_AbortedMessage, e,
					true);
			return false;
		}

		if (result[0] != null && !result[0].isOK()) {
			Activator.handleStatus(result[0], true);
		}
		return true;
	}

	/**
	 * Attempts to pre-populate the given project creation page with
	 * {@code targetDirectory} and a suggested project name.
	 *
	 * @param page
	 *            wizard page whose controls have been created
	 * @param targetDirectory
	 *            directory inside the repository working tree
	 */
	static void applyTargetDirectory(IWizardPage page, File targetDirectory) {
		if (page == null || targetDirectory == null) {
			return;
		}
		boolean isWorkspaceChild = isDirectWorkspaceChild(targetDirectory);
		String suggestedName = getSuggestedProjectName(targetDirectory);

		if (page instanceof WizardNewProjectCreationPage) {
			applyToStandardCreationPage(page.getControl(), targetDirectory,
					suggestedName, isWorkspaceChild);
			return;
		}
		applyViaLocationURIMethod(page, targetDirectory, suggestedName,
				isWorkspaceChild);
	}

	/**
	 * Connects newly created projects to {@code repository}, moving projects
	 * created in the default workspace location into {@code targetDirectory}
	 * when safe, and returning an actionable warning status for any project
	 * that remains outside the repository working tree.
	 *
	 * @param newProjects
	 *            projects created by the New Project wizard
	 * @param repository
	 *            target Git repository
	 * @param targetDirectory
	 *            selected directory inside {@code repository}'s working tree
	 * @param monitor
	 *            progress monitor
	 * @return {@link Status#OK_STATUS} if all projects were connected, or a
	 *         non-OK status describing any projects that could not be moved or
	 *         connected
	 */
	static IStatus connectNewProjects(Collection<IProject> newProjects,
			Repository repository, File targetDirectory,
			IProgressMonitor monitor) {
		MultiStatus status = new MultiStatus(Activator.PLUGIN_ID, 0,
				UIText.NewProjectWizardHelper_ConnectErrorTitle, null);
		File repoDir = repository.getDirectory();
		File workTree = repository.getWorkTree();
		File effectiveTargetDir = targetDirectory != null ? targetDirectory
				: workTree;

		SubMonitor progress = SubMonitor.convert(monitor,
				newProjects.size() * 2);
		for (IProject project : newProjects) {
			if (!project.exists()) {
				progress.worked(2);
				continue;
			}
			IPath location = project.getLocation();
			if (location == null) {
				status.add(new Status(IStatus.WARNING, Activator.PLUGIN_ID,
						NLS.bind(
								UIText.NewProjectWizardHelper_NoLocalLocationWarning,
								project.getName())));
				progress.worked(2);
				continue;
			}

			if (isInsideDirectory(location.toFile(), workTree)) {
				progress.worked(1);
				connectProject(project, repoDir, status, progress.newChild(1));
				continue;
			}

			if (!isDefaultWorkspaceLocation(project)) {
				status.add(new Status(IStatus.WARNING, Activator.PLUGIN_ID,
						NLS.bind(
								UIText.NewProjectWizardHelper_OutsideRepositoryWarning,
								new Object[] { project.getName(),
										location.toOSString(),
										workTree.getPath() })));
				progress.worked(2);
				continue;
			}

			File destination = new File(effectiveTargetDir, project.getName());
			if (destination.exists()) {
				status.add(new Status(IStatus.WARNING, Activator.PLUGIN_ID,
						NLS.bind(
								UIText.NewProjectWizardHelper_DestinationExistsWarning,
								new Object[] { project.getName(),
										location.toOSString(),
										destination.getPath() })));
				progress.worked(2);
				continue;
			}

			IStatus validation = ResourcesPlugin.getWorkspace()
					.validateProjectLocationURI(project, destination.toURI());
			if (!validation.isOK()) {
				status.add(new Status(IStatus.WARNING, Activator.PLUGIN_ID,
						NLS.bind(
								UIText.NewProjectWizardHelper_CannotMoveProjectWarning,
								new Object[] { project.getName(),
										destination.getPath(),
										validation.getMessage() })));
				progress.worked(2);
				continue;
			}

			closeOpenEditorsForProject(project);
			MoveProjectOperation moveOp = new MoveProjectOperation(project,
					destination.toURI(),
					UIText.SharingWizard_MoveProjectActionLabel);
			try {
				IStatus moveResult = moveOp.execute(progress.newChild(1), null);
				if (!moveResult.isOK()) {
					status.add(new Status(IStatus.WARNING, Activator.PLUGIN_ID,
							NLS.bind(
									UIText.NewProjectWizardHelper_CannotMoveProjectWarning,
									new Object[] { project.getName(),
											destination.getPath(),
											moveResult.getMessage() }),
							moveResult.getException()));
					progress.worked(1);
					continue;
				}
			} catch (ExecutionException e) {
				Throwable cause = e.getCause() != null ? e.getCause() : e;
				status.add(new Status(IStatus.WARNING, Activator.PLUGIN_ID,
						NLS.bind(
								UIText.NewProjectWizardHelper_CannotMoveProjectWarning,
								new Object[] { project.getName(),
										destination.getPath(),
										cause.getMessage() }),
						cause));
				progress.worked(1);
				continue;
			}

			connectProject(project, repoDir, status, progress.newChild(1));
		}

		return status.getChildren().length == 0 ? Status.OK_STATUS : status;
	}

	private static void connectProject(IProject project, File defaultRepoDir,
			MultiStatus status, IProgressMonitor monitor) {
		if (RepositoryMapping.getMapping(project) != null) {
			return;
		}
		File repoDir = findRepositoryDirForProject(project, defaultRepoDir);
		try {
			new ConnectProviderOperation(project, repoDir).execute(monitor);
		} catch (CoreException e) {
			status.add(e.getStatus());
		}
	}

	private static File findRepositoryDirForProject(IProject project,
			File defaultRepoDir) {
		try {
			RepositoryFinder finder = new RepositoryFinder(project);
			finder.setFindInChildren(false);
			Collection<RepositoryMapping> mappings = finder
					.find(SubMonitor.convert(null));
			File expected = Path.fromOSString(defaultRepoDir.getPath())
					.toFile();
			File firstFound = null;
			for (RepositoryMapping mapping : mappings) {
				IPath gitDir = mapping.getGitDirAbsolutePath();
				if (gitDir == null) {
					continue;
				}
				File gitDirFile = gitDir.toFile();
				if (expected.equals(gitDirFile)) {
					return defaultRepoDir;
				}
				if (firstFound == null) {
					firstFound = gitDirFile;
				}
			}
			if (firstFound != null) {
				return firstFound;
			}
		} catch (CoreException e) {
			// Fall back to defaultRepoDir and let ConnectProviderOperation
			// report any issue.
		}
		return defaultRepoDir;
	}

	private static void applyToStandardCreationPage(Control root,
			File targetDirectory, String suggestedName,
			boolean isWorkspaceChild) {
		if (!(root instanceof Composite)) {
			return;
		}
		StandardPageControls controls = new StandardPageControls();
		collectStandardPageControls((Composite) root, controls);

		if (!isWorkspaceChild && controls.useDefaultsButton != null
				&& controls.locationPathField != null) {
			if (controls.useDefaultsButton.getSelection()) {
				controls.useDefaultsButton.setSelection(false);
				controls.useDefaultsButton.notifyListeners(SWT.Selection,
						new Event());
			}
			controls.locationPathField.setText(targetDirectory.getPath());
		}

		if (controls.projectNameField != null
				&& controls.projectNameField.getText().isEmpty()
				&& suggestedName != null) {
			controls.projectNameField.setText(suggestedName);
		}
	}

	private static void collectStandardPageControls(Composite composite,
			StandardPageControls controls) {
		Control[] children = composite.getChildren();
		for (int i = 0; i < children.length; i++) {
			Control child = children[i];
			if (child instanceof Button button
					&& (button.getStyle() & SWT.CHECK) != 0
					&& IDEWorkbenchMessages.ProjectLocationSelectionDialog_useDefaultLabel
							.equals(button.getText())) {
				controls.useDefaultsButton = button;
			} else if (child instanceof Label label && i + 1 < children.length
					&& children[i + 1] instanceof Text text) {
				String labelText = label.getText();
				if (IDEWorkbenchMessages.ProjectLocationSelectionDialog_locationLabel
						.equals(labelText)) {
					controls.locationPathField = text;
				} else if (IDEWorkbenchMessages.WizardNewProjectCreationPage_nameLabel
						.equals(labelText)) {
					controls.projectNameField = text;
				}
			} else if (child instanceof Composite nested) {
				collectStandardPageControls(nested, controls);
			}
		}
	}

	private static void applyViaLocationURIMethod(IWizardPage page,
			File targetDirectory, String suggestedName,
			boolean isWorkspaceChild) {
		try {
			Method setLocationURI = page.getClass()
					.getMethod("setProjectLocationURI", URI.class); //$NON-NLS-1$
			if (!isWorkspaceChild) {
				setLocationURI.invoke(page, targetDirectory.toURI());
			}
			if (suggestedName != null) {
				try {
					Method getName = page.getClass()
							.getMethod("getProjectName"); //$NON-NLS-1$
					Object currentName = getName.invoke(page);
					if (currentName == null
							|| currentName.toString().isEmpty()) {
						Method setName = page.getClass()
								.getMethod("setProjectName", String.class); //$NON-NLS-1$
						setName.invoke(page, suggestedName);
					}
				} catch (NoSuchMethodException e) {
					// Optional companion methods not provided by this page.
				}
			}
		} catch (NoSuchMethodException e) {
			// Page does not expose setProjectLocationURI(URI).
		} catch (ReflectiveOperationException e) {
			Activator.logError(
					"Failed to pre-populate project location on wizard page", //$NON-NLS-1$
					e);
		}
	}

	private static String getSuggestedProjectName(File targetDirectory) {
		String name = targetDirectory.getName();
		if (name == null || name.isEmpty()) {
			return null;
		}
		if (!ResourcesPlugin.getWorkspace()
				.validateName(name, IResource.PROJECT).isOK()) {
			return null;
		}
		if (ResourcesPlugin.getWorkspace().getRoot().getProject(name)
				.exists()) {
			return null;
		}
		return name;
	}

	private static boolean isDirectWorkspaceChild(File directory) {
		IPath workspaceRoot = ResourcesPlugin.getWorkspace().getRoot()
				.getLocation();
		if (workspaceRoot == null) {
			return false;
		}
		File parent = directory.getAbsoluteFile().getParentFile();
		return parent != null && pathsEqual(parent, workspaceRoot.toFile());
	}

	private static boolean isDefaultWorkspaceLocation(IProject project) {
		IPath projectLocation = project.getLocation();
		IPath workspaceRoot = ResourcesPlugin.getWorkspace().getRoot()
				.getLocation();
		if (projectLocation == null || workspaceRoot == null) {
			return false;
		}
		File defaultDir = workspaceRoot.append(project.getName()).toFile();
		return pathsEqual(projectLocation.toFile(), defaultDir);
	}

	private static boolean isInsideDirectory(File candidate, File directory) {
		java.nio.file.Path candidatePath = canonicalPath(candidate);
		java.nio.file.Path directoryPath = canonicalPath(directory);
		return candidatePath.startsWith(directoryPath);
	}

	private static boolean pathsEqual(File first, File second) {
		return canonicalPath(first).equals(canonicalPath(second));
	}

	private static java.nio.file.Path canonicalPath(File file) {
		try {
			return file.getCanonicalFile().toPath();
		} catch (IOException e) {
			return file.toPath().toAbsolutePath().normalize();
		}
	}

	private static void closeOpenEditorsForProject(IProject project) {
		if (!PlatformUI.isWorkbenchRunning()) {
			return;
		}
		PlatformUI.getWorkbench().getDisplay().syncExec(() -> {
			IWorkbenchWindow window = PlatformUI.getWorkbench()
					.getActiveWorkbenchWindow();
			if (window == null) {
				return;
			}
			IWorkbenchPage activePage = window.getActivePage();
			if (activePage == null) {
				return;
			}
			List<IEditorReference> editorRefsToClose = new ArrayList<>();
			for (IEditorReference editorReference : activePage
					.getEditorReferences()) {
				try {
					IEditorInput editorInput = editorReference.getEditorInput();
					if (editorInput instanceof IFileEditorInput fileInput) {
						IFile file = fileInput.getFile();
						if (project.equals(file.getProject())) {
							editorRefsToClose.add(editorReference);
						}
					}
				} catch (PartInitException e) {
					Activator.logError("Failed to inspect open editor input", //$NON-NLS-1$
							e);
				}
			}
			if (!editorRefsToClose.isEmpty()) {
				activePage.closeEditors(
						editorRefsToClose.toArray(new IEditorReference[0]),
						true);
			}
		});
	}

	private static IDialogSettings getNewWizardDialogSettings() {
		IDialogSettings settings = Activator.getDefault().getDialogSettings();
		IDialogSettings wizardSettings = settings
				.getSection(NEW_WIZARD_SETTINGS_SECTION);
		if (wizardSettings == null) {
			wizardSettings = settings
					.addNewSection(NEW_WIZARD_SETTINGS_SECTION);
		}
		return wizardSettings;
	}

	private static final class StandardPageControls {
		Button useDefaultsButton;

		Text locationPathField;

		Text projectNameField;
	}
}
