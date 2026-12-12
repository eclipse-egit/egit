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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.egit.core.RepositoryUtil;
import org.eclipse.egit.core.project.RepositoryMapping;
import org.eclipse.egit.ui.common.LocalRepositoryTestCase;
import org.eclipse.egit.ui.internal.UIText;
import org.eclipse.egit.ui.test.TestUtil;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.MessageDialogWithToggle;
import org.eclipse.jface.wizard.WizardDialog;
import org.eclipse.jface.wizard.WizardPage;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swtbot.swt.finder.junit.SWTBotJunit4ClassRunner;
import org.eclipse.swtbot.swt.finder.waits.Conditions;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotCheckBox;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotText;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.internal.ide.IDEInternalPreferences;
import org.eclipse.ui.internal.ide.IDEWorkbenchPlugin;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;

/**
 * Tests for the "Import using the New Project wizard" path in Git import
 * wizards (Bug 324145).
 */
@SuppressWarnings("restriction")
@RunWith(SWTBotJunit4ClassRunner.class)
public class NewProjectWizardImportTest extends LocalRepositoryTestCase {

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private Repository repository;

	private File subprojDir;

	private String savedPerspectiveSwitchMode;

	@Before
	public void prepareTest() throws Exception {
		savedPerspectiveSwitchMode = IDEWorkbenchPlugin.getDefault()
				.getPreferenceStore()
				.getString(IDEInternalPreferences.PROJECT_SWITCH_PERSP_MODE);
		IDEWorkbenchPlugin.getDefault().getPreferenceStore().setValue(
				IDEInternalPreferences.PROJECT_SWITCH_PERSP_MODE,
				MessageDialogWithToggle.NEVER);
		deleteAllProjects();
		repository = createLocalTestRepository("NewProjectWizardRepo");
		File workTree = repository.getWorkTree();
		subprojDir = new File(workTree, "subproj");
		Files.createDirectories(subprojDir.toPath());
		Files.write(new File(subprojDir, "hello.txt").toPath(),
				"hello".getBytes(StandardCharsets.UTF_8));
		try (Git git = new Git(repository)) {
			git.add().addFilepattern(".").call();
			git.commit().setMessage("Add subproj files").call();
		}
	}

	@After
	public void cleanupProjects() throws Exception {
		deleteAllProjects();
		if (savedPerspectiveSwitchMode != null) {
			IDEWorkbenchPlugin.getDefault().getPreferenceStore().setValue(
					IDEInternalPreferences.PROJECT_SWITCH_PERSP_MODE,
					savedPerspectiveSwitchMode);
		}
	}

	@Test
	public void testNewProjectWizardPrePopulatesSelectedFolder()
			throws Exception {
		SWTBotShell importShell = openCreateProjectWizard(subprojDir.getPath());
		importShell.bot()
				.radio(UIText.GitSelectWizardPage_UseNewProjectsWizardButton)
				.click();
		assertTrue(
				"Repository directory tree should stay enabled for New Project wizard",
				importShell.bot().tree().isEnabled());
		assertEquals("subproj",
				importShell.bot().tree().selection().get(0, 0));

		importShell.bot().button(IDialogConstants.FINISH_LABEL).click();
		bot.waitUntil(Conditions.shellIsActive("New Project"));
		SWTBotShell newProjectShell = bot.shell("New Project");

		TestUtil.expandAndWait(
				newProjectShell.bot().tree().getTreeItem("General"))
				.getNode("Project").select();
		newProjectShell.bot().button(IDialogConstants.NEXT_LABEL).click();

		SWTBotCheckBox useDefault = newProjectShell.bot()
				.checkBox("Use default location");
		assertFalse("Use default location should be unchecked",
				useDefault.isChecked());

		SWTBotText locationText = newProjectShell.bot()
				.textWithLabel("Location:");
		assertEquals(subprojDir.getCanonicalPath(),
				new File(locationText.getText()).getCanonicalPath());

		SWTBotText nameText = newProjectShell.bot()
				.textWithLabel("Project name:");
		assertEquals("subproj", nameText.getText());

		newProjectShell.bot().button(IDialogConstants.FINISH_LABEL).click();
		bot.waitUntil(Conditions.shellCloses(newProjectShell));
		bot.waitUntil(Conditions.shellCloses(importShell));

		IProject project = ResourcesPlugin.getWorkspace().getRoot()
				.getProject("subproj");
		assertTrue("Project should exist in workspace", project.exists());
		assertTrue("Project should be open", project.isOpen());
		assertEquals(subprojDir.getCanonicalPath(),
				project.getLocation().toFile().getCanonicalPath());
		assertTrue("Existing repository file should be present in project",
				project.getFile("hello.txt").exists());
		RepositoryMapping mapping = RepositoryMapping.getMapping(project);
		assertNotNull("Project should be connected to Git", mapping);
		assertEquals(repository.getDirectory().getCanonicalPath(),
				mapping.getGitDirAbsolutePath().toFile().getCanonicalPath());
	}

	@Test
	public void testNewProjectWizardMovesDefaultWorkspaceProjectIntoRepo()
			throws Exception {
		File workTree = repository.getWorkTree();
		SWTBotShell importShell = openCreateProjectWizard(workTree.getPath());
		importShell.bot()
				.radio(UIText.GitSelectWizardPage_UseNewProjectsWizardButton)
				.click();
		importShell.bot().button(IDialogConstants.FINISH_LABEL).click();

		bot.waitUntil(Conditions.shellIsActive("New Project"));
		SWTBotShell newProjectShell = bot.shell("New Project");
		TestUtil.expandAndWait(
				newProjectShell.bot().tree().getTreeItem("General"))
				.getNode("Project").select();
		newProjectShell.bot().button(IDialogConstants.NEXT_LABEL).click();

		// Simulate a wizard or user creating the project in the default
		// workspace location rather than inside the Git repository.
		String projectName = "moved-from-workspace";
		newProjectShell.bot().textWithLabel("Project name:")
				.setText(projectName);
		SWTBotCheckBox useDefault = newProjectShell.bot()
				.checkBox("Use default location");
		if (!useDefault.isChecked()) {
			useDefault.click();
		}
		assertTrue(useDefault.isChecked());

		newProjectShell.bot().button(IDialogConstants.FINISH_LABEL).click();
		bot.waitUntil(Conditions.shellCloses(newProjectShell));
		bot.waitUntil(Conditions.shellCloses(importShell));

		IProject project = ResourcesPlugin.getWorkspace().getRoot()
				.getProject(projectName);
		assertTrue("Project should exist in workspace", project.exists());
		File expectedLocation = new File(workTree, projectName);
		assertEquals(expectedLocation.getCanonicalPath(),
				project.getLocation().toFile().getCanonicalPath());
		RepositoryMapping mapping = RepositoryMapping.getMapping(project);
		assertNotNull("Moved project should be connected to Git", mapping);
		assertEquals(repository.getDirectory().getCanonicalPath(),
				mapping.getGitDirAbsolutePath().toFile().getCanonicalPath());
	}

	@Test
	public void testNewProjectWizardCancelledKeepsImportWizardOpen()
			throws Exception {
		SWTBotShell importShell = openCreateProjectWizard(
				repository.getWorkTree().getPath());
		importShell.bot()
				.radio(UIText.GitSelectWizardPage_UseNewProjectsWizardButton)
				.click();
		importShell.bot().button(IDialogConstants.FINISH_LABEL).click();

		bot.waitUntil(Conditions.shellIsActive("New Project"));
		SWTBotShell newProjectShell = bot.shell("New Project");
		newProjectShell.bot().button(IDialogConstants.CANCEL_LABEL).click();
		bot.waitUntil(Conditions.shellCloses(newProjectShell));

		assertTrue("Import wizard should remain open after cancelling New Project",
				importShell.isOpen());
		assertEquals(0,
				ResourcesPlugin.getWorkspace().getRoot().getProjects().length);

		importShell.bot().button(IDialogConstants.CANCEL_LABEL).click();
		bot.waitUntil(Conditions.shellCloses(importShell));
	}

	@Test
	public void testConnectNewProjectsWhenDestinationExistsReturnsWarning()
			throws Exception {
		String projectName = "existing-dir";
		File existingInRepo = new File(repository.getWorkTree(), projectName);
		Files.createDirectories(existingInRepo.toPath());
		File marker = new File(existingInRepo, "keep.txt");
		Files.write(marker.toPath(), "keep".getBytes(StandardCharsets.UTF_8));

		IProject project = ResourcesPlugin.getWorkspace().getRoot()
				.getProject(projectName);
		project.create(new NullProgressMonitor());
		project.open(new NullProgressMonitor());

		IStatus status = NewProjectWizardHelper.connectNewProjects(
				Collections.singletonList(project), repository,
				repository.getWorkTree(), new NullProgressMonitor());

		assertFalse("Status should report a warning", status.isOK());
		assertEquals(IStatus.WARNING, status.getSeverity());
		assertTrue("Existing repository file must not be overwritten",
				marker.exists());
		assertNull("Project outside repo should not be mapped",
				RepositoryMapping.getMapping(project));
	}

	@Test
	public void testConnectNewProjectsAtCustomExternalLocationReturnsWarning()
			throws Exception {
		File externalDir = tmp.newFolder("external-project");
		IProject project = ResourcesPlugin.getWorkspace().getRoot()
				.getProject("external-project");
		IProjectDescription desc = ResourcesPlugin.getWorkspace()
				.newProjectDescription("external-project");
		desc.setLocation(Path.fromOSString(externalDir.getAbsolutePath()));
		project.create(desc, new NullProgressMonitor());
		project.open(new NullProgressMonitor());

		IStatus status = NewProjectWizardHelper.connectNewProjects(
				Collections.singletonList(project), repository,
				repository.getWorkTree(), new NullProgressMonitor());

		assertFalse("Status should report a warning", status.isOK());
		assertEquals(IStatus.WARNING, status.getSeverity());
		assertEquals(externalDir.getCanonicalPath(),
				project.getLocation().toFile().getCanonicalPath());
		assertNull("External project should not be mapped",
				RepositoryMapping.getMapping(project));
	}

	@Test
	public void testApplyTargetDirectoryOnLocationURIPage() {
		LocationURITestPage page = new LocationURITestPage();
		NewProjectWizardHelper.applyTargetDirectory(page, subprojDir);
		assertEquals(subprojDir.toURI(), page.locationURI);
		assertEquals("subproj", page.projectName);
	}

	@Test
	public void testJavaProjectWizardPrePopulatesSelectedFolder()
			throws Exception {
		SWTBotShell importShell = openCreateProjectWizard(subprojDir.getPath());
		importShell.bot()
				.radio(UIText.GitSelectWizardPage_UseNewProjectsWizardButton)
				.click();
		importShell.bot().button(IDialogConstants.FINISH_LABEL).click();

		bot.waitUntil(Conditions.shellIsActive("New Project"));
		SWTBotShell newProjectShell = bot.shell("New Project");
		TestUtil.expandAndWait(
				newProjectShell.bot().tree().getTreeItem("Java"))
				.getNode("Java Project").select();
		newProjectShell.bot().button(IDialogConstants.NEXT_LABEL).click();

		SWTBotCheckBox useDefault = newProjectShell.bot()
				.checkBox("Use default location");
		assertFalse("Use default location should be unchecked for Java Project",
				useDefault.isChecked());

		SWTBotText locationText = newProjectShell.bot()
				.textWithLabel("Location:");
		assertEquals(subprojDir.getCanonicalPath(),
				new File(locationText.getText()).getCanonicalPath());

		SWTBotText nameText = newProjectShell.bot()
				.textWithLabel("Project name:");
		assertEquals("subproj", nameText.getText());

		newProjectShell.bot().button(IDialogConstants.FINISH_LABEL).click();
		bot.waitUntil(Conditions.shellCloses(newProjectShell));
		bot.waitUntil(Conditions.shellCloses(importShell));

		IProject project = ResourcesPlugin.getWorkspace().getRoot()
				.getProject("subproj");
		assertTrue("Java project should exist in workspace", project.exists());
		assertEquals(subprojDir.getCanonicalPath(),
				project.getLocation().toFile().getCanonicalPath());
		assertTrue("Existing repository file should be present in Java project",
				project.getFile("hello.txt").exists());
		RepositoryMapping mapping = RepositoryMapping.getMapping(project);
		assertNotNull("Java project should be connected to Git", mapping);
		assertEquals(repository.getDirectory().getCanonicalPath(),
				mapping.getGitDirAbsolutePath().toFile().getCanonicalPath());
	}

	@Test
	public void testGitImportWizardUsingNewProjectWizard() throws Exception {
		RepositoryUtil.INSTANCE
				.addConfiguredRepository(repository.getDirectory());
		PlatformUI.getWorkbench().getDisplay().asyncExec(() -> {
			Shell parent = PlatformUI.getWorkbench().getActiveWorkbenchWindow()
					.getShell();
			GitImportWizard wizard = new GitImportWizard();
			WizardDialog dialog = new WizardDialog(parent, wizard);
			dialog.setHelpAvailable(false);
			dialog.open();
		});
		bot.waitUntil(
				Conditions.shellIsActive(UIText.GitImportWizard_WizardTitle));
		SWTBotShell importShell = bot.shell(UIText.GitImportWizard_WizardTitle);

		// First page: select "Existing local repository"
		importShell.bot().tree().select(
				UIText.GitCloneSourceProviderExtension_Local);
		assertFalse(
				"Finish must stay disabled before reaching GitSelectWizardPage",
				importShell.bot().button(IDialogConstants.FINISH_LABEL)
						.isEnabled());
		importShell.bot().button(IDialogConstants.NEXT_LABEL).click();

		// Select our configured repository
		String repoName = repository.getWorkTree().getName();
		SWTBotTreeItem repoItem = null;
		for (SWTBotTreeItem item : importShell.bot().tree().getAllItems()) {
			if (item.getText().startsWith(repoName)) {
				repoItem = item;
				break;
			}
		}
		assertNotNull("Configured repository should appear in list", repoItem);
		repoItem.select();
		assertFalse(
				"Finish must stay disabled on repository selection page",
				importShell.bot().button(IDialogConstants.FINISH_LABEL)
						.isEnabled());
		importShell.bot().button(IDialogConstants.NEXT_LABEL).click();

		// GitSelectWizardPage: choose NEW_WIZARD and select subproj folder
		importShell.bot()
				.radio(UIText.GitSelectWizardPage_UseNewProjectsWizardButton)
				.click();
		assertTrue("Directory tree should be enabled in GitImportWizard",
				importShell.bot().tree().isEnabled());
		TestUtil.expandAndWait(importShell.bot().tree().getAllItems()[0])
				.getNode("subproj").select();
		assertTrue(importShell.bot().button(IDialogConstants.FINISH_LABEL)
				.isEnabled());
		importShell.bot().button(IDialogConstants.FINISH_LABEL).click();

		bot.waitUntil(Conditions.shellIsActive("New Project"));
		SWTBotShell newProjectShell = bot.shell("New Project");
		TestUtil.expandAndWait(
				newProjectShell.bot().tree().getTreeItem("General"))
				.getNode("Project").select();
		newProjectShell.bot().button(IDialogConstants.NEXT_LABEL).click();

		assertEquals(subprojDir.getCanonicalPath(), new File(
				newProjectShell.bot().textWithLabel("Location:").getText())
						.getCanonicalPath());
		newProjectShell.bot().button(IDialogConstants.FINISH_LABEL).click();
		bot.waitUntil(Conditions.shellCloses(newProjectShell));
		bot.waitUntil(Conditions.shellCloses(importShell));

		IProject project = ResourcesPlugin.getWorkspace().getRoot()
				.getProject("subproj");
		assertTrue("Project should exist in workspace", project.exists());
		assertEquals(subprojDir.getCanonicalPath(),
				project.getLocation().toFile().getCanonicalPath());
		RepositoryMapping mapping = RepositoryMapping.getMapping(project);
		assertNotNull("Project should be connected to Git", mapping);
		assertEquals(repository.getDirectory().getCanonicalPath(),
				mapping.getGitDirAbsolutePath().toFile().getCanonicalPath());
	}

	private SWTBotShell openCreateProjectWizard(String initialPath) {
		String wizardTitle = NLS.bind(
				UIText.GitCreateProjectViaWizardWizard_WizardTitle,
				repository.getDirectory().getPath());
		PlatformUI.getWorkbench().getDisplay().asyncExec(() -> {
			Shell parent = PlatformUI.getWorkbench().getActiveWorkbenchWindow()
					.getShell();
			GitCreateProjectViaWizardWizard wizard = new GitCreateProjectViaWizardWizard(
					repository, initialPath);
			WizardDialog dialog = new WizardDialog(parent, wizard);
			dialog.setHelpAvailable(false);
			dialog.open();
		});
		bot.waitUntil(Conditions.shellIsActive(wizardTitle));
		return bot.shell(wizardTitle);
	}

	public static final class LocationURITestPage extends WizardPage {
		URI locationURI;

		String projectName = "";

		LocationURITestPage() {
			super("locationUriTest");
		}

		@Override
		public void createControl(Composite parent) {
			// Not needed for method invocation test
		}

		@SuppressWarnings("unused")
		public void setProjectLocationURI(URI uri) {
			this.locationURI = uri;
		}

		@SuppressWarnings("unused")
		public String getProjectName() {
			return projectName;
		}

		@SuppressWarnings("unused")
		public void setProjectName(String name) {
			this.projectName = name;
		}
	}
}
