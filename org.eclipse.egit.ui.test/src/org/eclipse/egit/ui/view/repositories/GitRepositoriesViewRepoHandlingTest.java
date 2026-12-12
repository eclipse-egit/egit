/*******************************************************************************
 * Copyright (c) 2010, 2019 SAP AG and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *    Mathias Kinzler (SAP AG) - initial implementation
 *    Laurent Goubet <laurent.goubet@obeo.fr - 404121
 *******************************************************************************/
package org.eclipse.egit.ui.view.repositories;

import static org.eclipse.swtbot.swt.finder.waits.Conditions.shellCloses;
import static org.eclipse.swtbot.swt.finder.waits.Conditions.widgetIsEnabled;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;
import org.eclipse.egit.core.RepositoryUtil;
import org.eclipse.egit.ui.JobFamilies;
import org.eclipse.egit.ui.internal.CommonUtils;
import org.eclipse.egit.ui.internal.UIText;
import org.eclipse.egit.ui.test.ContextMenuHelper;
import org.eclipse.egit.ui.test.TestUtil;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.RepositoryCache.FileKey;
import org.eclipse.jgit.util.FS;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swtbot.eclipse.finder.widgets.SWTBotView;
import org.eclipse.swtbot.swt.finder.SWTBot;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.junit.SWTBotJunit4ClassRunner;
import org.eclipse.swtbot.swt.finder.utils.TableCollection;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotLabel;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotText;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTree;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTreeItem;
import org.eclipse.ui.PlatformUI;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * SWTBot Tests for the Git Repositories View (repository handling)
 */
@RunWith(SWTBotJunit4ClassRunner.class)
public class GitRepositoriesViewRepoHandlingTest extends
		GitRepositoriesViewTestBase {

	private static final String REMOVE_REPOSITORY_MENU_LABEL = "RemoveRepositoryMenu.label";

	private static final String REMOVE_REPOSITORY_CONTEXT_MENU_LABEL = "RemoveRepositoryMenu.fromView.label";

	private static final String PASTE_PATH_CONTEXT_MENU_LABEL = "RepoViewPastePath.label";

	private File repositoryFile;

	@Before
	public void before() throws Exception {
		repositoryFile = createProjectAndCommitToRepository();
	}

	@Test
	public void testCopyPathToClipboard() throws Exception {
		clearView();
		RepositoryUtil.INSTANCE.addConfiguredRepository(repositoryFile);
		refreshAndWait();
		final SWTBotTree tree = getOrOpenView().bot().tree();
		tree.getAllItems()[0].select();
		PlatformUI.getWorkbench().getDisplay().syncExec(new Runnable() {

			@Override
			public void run() {
				Clipboard clp = new Clipboard(Display.getCurrent());
				try {
					clp.clearContents();
					clp.setContents(new Object[] { "x" },
							new TextTransfer[] { TextTransfer.getInstance() });
					String value = (String) clp
							.getContents(TextTransfer.getInstance());
					assertEquals("Clipboard content should be x", "x", value);

					ContextMenuHelper.clickContextMenuSync(tree,
							myUtil.getPluginLocalizedValue("CopyPathCommand"));
					value = (String) clp
							.getContents(TextTransfer.getInstance());
					assertTrue(
							"Clipboard content (" + value
									+ ")should be a repository path",
							FileKey.isGitRepository(new File(value),
									FS.DETECTED));
				} finally {
					clp.dispose();
				}
			}
		});

	}

	@Test
	public void testPasteRepoPath() throws Exception {
		clearView();
		refreshAndWait();
		final Exception[] exceptions = new Exception[1];
		final SWTBotLabel label = getOrOpenView().bot().label(
				UIText.RepositoriesView_messageEmpty);
		PlatformUI.getWorkbench().getDisplay().syncExec(new Runnable() {

			@Override
			public void run() {
				Clipboard clip = new Clipboard(
						PlatformUI.getWorkbench().getDisplay());
				try {
					clip.setContents(new Object[] { repositoryFile.getPath() },
							new Transfer[] { TextTransfer.getInstance() });

					ContextMenuHelper.clickContextMenuSync(label,
							myUtil.getPluginLocalizedValue(
									PASTE_PATH_CONTEXT_MENU_LABEL));
				} catch (Exception e) {
					exceptions[0] = e;
				} finally {
					clip.dispose();
				}
			}
		});

		if (exceptions[0] != null)
			throw exceptions[0];
		refreshAndWait();
		assertHasRepo(repositoryFile);
	}

	@Test
	public void testRemoveRepositoryWithoutProjects() throws Exception {
		deleteAllProjects();
		clearView();
		RepositoryUtil.INSTANCE.addConfiguredRepository(repositoryFile);
		refreshAndWait();
		assertHasRepo(repositoryFile);
		SWTBotTree tree = getOrOpenView().bot().tree();
		tree.getAllItems()[0].select();
		ContextMenuHelper.clickContextMenuSync(tree,
				myUtil.getPluginLocalizedValue(REMOVE_REPOSITORY_MENU_LABEL),
				myUtil.getPluginLocalizedValue(
						REMOVE_REPOSITORY_CONTEXT_MENU_LABEL));
		refreshAndWait();
		assertEmpty();
	}

	@Test
	public void testRemoveRepositoryWithProjectsYes() throws Exception {
		deleteAllProjects();
		assertProjectExistence(PROJ1, false);
		clearView();
		RepositoryUtil.INSTANCE.addConfiguredRepository(repositoryFile);
		shareProjects(repositoryFile);
		assertProjectExistence(PROJ1, true);
		refreshAndWait();
		assertHasRepo(repositoryFile);
		SWTBotTree tree = getOrOpenView().bot().tree();
		tree.getAllItems()[0].select();
		ContextMenuHelper.clickContextMenu(tree,
				myUtil.getPluginLocalizedValue(REMOVE_REPOSITORY_MENU_LABEL),
				myUtil.getPluginLocalizedValue(
						REMOVE_REPOSITORY_CONTEXT_MENU_LABEL));
		SWTBotShell shell = bot
				.shell(UIText.RepositoriesView_ConfirmProjectDeletion_WindowTitle);
		shell.bot().button(IDialogConstants.YES_LABEL).click();
		refreshAndWait();
		assertEmpty();
		assertProjectExistence(PROJ1, false);
	}

	@Test
	public void testRemoveRepositoryWithProjectsNo() throws Exception {
		deleteAllProjects();
		assertProjectExistence(PROJ1, false);
		clearView();
		RepositoryUtil.INSTANCE.addConfiguredRepository(repositoryFile);
		shareProjects(repositoryFile);
		assertProjectExistence(PROJ1, true);
		refreshAndWait();
		assertHasRepo(repositoryFile);
		SWTBotTree tree = getOrOpenView().bot().tree();
		tree.getAllItems()[0].select();
		ContextMenuHelper.clickContextMenu(tree,
				myUtil.getPluginLocalizedValue(REMOVE_REPOSITORY_MENU_LABEL),
				myUtil.getPluginLocalizedValue(
						REMOVE_REPOSITORY_CONTEXT_MENU_LABEL));
		SWTBotShell shell = bot
				.shell(UIText.RepositoriesView_ConfirmProjectDeletion_WindowTitle);
		shell.bot().button(IDialogConstants.NO_LABEL).click();
		refreshAndWait();
		assertEmpty();
		assertProjectExistence(PROJ1, true);
	}

	@Test
	public void testRemoveRepositoryWithProjectsCancel() throws Exception {
		deleteAllProjects();
		assertProjectExistence(PROJ1, false);
		clearView();
		RepositoryUtil.INSTANCE.addConfiguredRepository(repositoryFile);
		shareProjects(repositoryFile);
		assertProjectExistence(PROJ1, true);
		refreshAndWait();
		assertHasRepo(repositoryFile);
		SWTBotTree tree = getOrOpenView().bot().tree();
		tree.getAllItems()[0].select();
		ContextMenuHelper.clickContextMenu(tree,
				myUtil.getPluginLocalizedValue(REMOVE_REPOSITORY_MENU_LABEL),
				myUtil.getPluginLocalizedValue(
						REMOVE_REPOSITORY_CONTEXT_MENU_LABEL));
		SWTBotShell shell = bot
				.shell(UIText.RepositoriesView_ConfirmProjectDeletion_WindowTitle);
		shell.bot().button(IDialogConstants.CANCEL_LABEL).click();
		refreshAndWait();
		assertHasRepo(repositoryFile);
		assertProjectExistence(PROJ1, true);
	}

	@Test
	public void testShowIn() throws Exception {
		clearView();
		deleteAllProjects();
		shareProjects(repositoryFile);
		refreshAndWait();
		assertProjectExistence(PROJ1, true);
		assertEmpty();

		getOrOpenView().show();

		SWTBotView view = TestUtil.showExplorerView();
		SWTBotTree explorerTree = view.bot().tree();
		SWTBotTreeItem projectItem = getProjectItem(explorerTree, PROJ1)
				.select();
		ContextMenuHelper.clickContextMenuSync(explorerTree, "Show In",
				viewName);
		refreshAndWait();
		assertHasRepo(repositoryFile);
		SWTBotTree viewerTree = getOrOpenView().bot().tree();

		TableCollection selection = viewerTree.selection();
		assertEquals("Selection should contain one element: " + selection, 1,
				selection.rowCount());
		String nodeText = selection.get(0).get(0);
		assertTrue("Node text should contain project name", projectItem
				.getText().startsWith(nodeText));

		view.show();
		SWTBotTreeItem item = TestUtil.expandAndWait(projectItem);
		item = TestUtil.expandAndWait(item.getNode(FOLDER));
		item.getNode(FILE1).select();

		ContextMenuHelper.clickContextMenuSync(explorerTree, "Show In",
				viewName);

		selection = viewerTree.selection();
		assertTrue("Selection should contain one eelement",
				selection.rowCount() == 1);
		nodeText = selection.get(0).get(0);
			assertEquals("Node text should contain file name", FILE1, nodeText);
	}

	@Test
	public void testAddRepoButton() throws Exception {
		deleteAllProjects();
		clearView();
		refreshAndWait();
		assertEmpty();
		getOrOpenView()
				.toolbarButton(
						myUtil
								.getPluginLocalizedValue("RepoViewAddRepository.tooltip"))
				.click();
		SWTBotShell shell = bot
				.shell(UIText.RepositorySearchDialog_AddGitRepositories);
		SWTBot dlg = shell.bot();
		dlg.textWithLabel(UIText.RepositorySearchDialog_directory)
				.setText(getTestDirectory().getPath());

		SWTBotTree tree = dlg.tree();
		dlg.button(UIText.RepositorySearchDialog_Search).click();
		dlg.waitUntil(new DefaultCondition() {

			@Override
			public boolean test() throws Exception {
				return tree.hasItems();
			}

			@Override
			public String getFailureMessage() {
				return "No items appeared in 'Add Existing Local Git Repository' dialog";
			}
		});

		shell.activate();
		SWTBotTreeItem item = tree.getAllItems()[0];
		item.check();
		dlg.button(UIText.AddCommand_AddButtonLabel).click();
		TestUtil.joinJobs(org.eclipse.egit.core.JobFamilies.AUTO_SHARE);
		refreshAndWait();
		assertHasRepo(repositoryFile);
	}

	@Test
	public void testCloneRepoButton() throws Exception {
		clearView();
		refreshAndWait();
		assertEmpty();
		getOrOpenView()
				.toolbarButton(
						myUtil
								.getPluginLocalizedValue("RepoViewCloneRepository.tooltip"))
				.click();
		SWTBotShell shell = bot.shell(UIText.GitCloneWizard_title);
		shell.bot().tree().select("Clone URI");

		shell.bot().button("Next >").click();		// for some reason, textWithLabel doesn't seem to work
		shell.bot()
				.textInGroup(UIText.RepositorySelectionPage_groupLocation, 0)
				.setText(repositoryFile.getPath());
		shell.bot().button(IDialogConstants.NEXT_LABEL).click();
		bot.waitUntil(widgetIsEnabled(shell.bot().tree()), 60000);
		shell.bot().button(IDialogConstants.NEXT_LABEL).click();
		// for some reason textWithLabel doesn't work; 0 is path text
		SWTBotText pathText = shell.bot().text(0);
		pathText.setText(pathText.getText() + "Cloned");
		shell.bot().button(IDialogConstants.FINISH_LABEL).click();
		TestUtil.joinJobs(JobFamilies.CLONE);
		refreshAndWait();
		assertHasClonedRepo();
	}

	@Test
	public void testCloneFinishOnUriPage() throws Exception {
		try (Git git = Git.open(repositoryFile)) {
			git.branchCreate().setName("other").call();
		}
		File destination = new File(RepositoryUtil.getDefaultRepositoryDir(),
				repositoryFile.getParentFile().getName());
		SWTBotShell shell = openCloneWizardOnUriPage();
		shell.bot().button(IDialogConstants.FINISH_LABEL).click();
		TestUtil.joinJobs(JobFamilies.CLONE);
		try (Git cloned = Git.open(destination)) {
			Repository repository = cloned.getRepository();
			assertEquals(Constants.MASTER, repository.getBranch());
			assertNotNull(repository.exactRef(Constants.R_REMOTES
					+ Constants.DEFAULT_REMOTE_NAME + "/" + Constants.MASTER));
			assertNotNull(repository.exactRef(Constants.R_REMOTES
					+ Constants.DEFAULT_REMOTE_NAME + "/other"));
			assertTrue(new File(destination, FILE1_PATH).isFile());
			assertTrue(cloned.status().call().isClean());
		}
	}

	@Test
	public void testCloneFinishOnUriPageNeedsEmptyDestination()
			throws Exception {
		File destination = new File(RepositoryUtil.getDefaultRepositoryDir(),
				repositoryFile.getParentFile().getName());
		assertTrue(destination.mkdirs());
		assertTrue(new File(destination, "existing.txt").createNewFile());
		SWTBotShell shell = openCloneWizardOnUriPage();
		shell.bot().button(IDialogConstants.FINISH_LABEL).click();
		assertTrue(shell.isOpen());
		assertFalse(new File(destination, Constants.DOT_GIT).exists());
		shell.bot().button(IDialogConstants.CANCEL_LABEL).click();
	}

	private SWTBotShell openCloneWizardOnUriPage() throws Exception {
		clearView();
		refreshAndWait();
		getOrOpenView()
				.toolbarButton(myUtil
						.getPluginLocalizedValue("RepoViewCloneRepository.tooltip"))
				.click();
		SWTBotShell shell = bot.shell(UIText.GitCloneWizard_title);
		shell.bot().tree().select("Clone URI");
		shell.bot().button(IDialogConstants.NEXT_LABEL).click();
		shell.bot()
				.textInGroup(UIText.RepositorySelectionPage_groupLocation, 0)
				.setText(repositoryFile.getPath());
		bot.waitUntil(widgetIsEnabled(
				shell.bot().button(IDialogConstants.FINISH_LABEL)));
		return shell;
	}

	@Test
	public void testCloneWithViewClosed() throws Exception {
		clearView();
		refreshAndWait();
		assertEmpty();
		getOrOpenView().close();
		UIThreadRunnable.asyncExec(() -> {
			CommonUtils.runCommand("org.eclipse.egit.ui.RepositoriesViewClone",
					null);
		});
		SWTBotShell shell = bot.shell(UIText.GitCloneWizard_title);
		shell.bot().tree().select("Clone URI");

		shell.bot().button("Next >").click(); // for some reason, textWithLabel
												// doesn't seem to work
		shell.bot().textInGroup(UIText.RepositorySelectionPage_groupLocation, 0)
				.setText(repositoryFile.getPath());
		shell.bot().button(IDialogConstants.NEXT_LABEL).click();
		bot.waitUntil(widgetIsEnabled(shell.bot().tree()), 60000);
		shell.bot().button(IDialogConstants.NEXT_LABEL).click();
		// for some reason textWithLabel doesn't work; 0 is path text
		SWTBotText pathText = shell.bot().text(0);
		pathText.setText(pathText.getText() + "Cloned");
		shell.bot().button(IDialogConstants.FINISH_LABEL).click();
		TestUtil.joinJobs(JobFamilies.CLONE);
		refreshAndWait();
		assertHasClonedRepo();
	}

	@Test
	public void testCreateRepository() throws Exception {
		clearView();
		refreshAndWait();
		assertEmpty();
		// create a non-bare repository
		getOrOpenView()
				.toolbarButton(
						myUtil.getPluginLocalizedValue("RepoViewCreateRepository.tooltip"))
				.click();
		SWTBotShell shell = bot.shell(UIText.NewRepositoryWizard_WizardTitle);
		IPath newPath = new Path(getTestDirectory().getPath());
		shell.bot().textWithLabel(UIText.CreateRepositoryPage_DirectoryLabel)
				.setText(newPath.append("NewRepository").toOSString());
		shell.bot().button(UIText.CreateRepositoryCommand_CreateButtonLabel)
				.click();
		refreshAndWait();
		File repoFile = new File(newPath.append("NewRepository").toFile(),
				Constants.DOT_GIT);
		myRepoViewUtil.getRootItem(getOrOpenView().bot().tree(), repoFile);
		assertFalse(myRepoViewUtil.lookupRepository(repoFile).isBare());

		// create a bare repository
		getOrOpenView()
				.toolbarButton(
						myUtil.getPluginLocalizedValue("RepoViewCreateRepository.tooltip"))
				.click();
		shell = bot.shell(UIText.NewRepositoryWizard_WizardTitle);
		newPath = new Path(getTestDirectory().getPath()).append("bare").append(
				"NewBareRepository");
		shell.bot().textWithLabel(UIText.CreateRepositoryPage_DirectoryLabel)
				.setText(newPath.toOSString());
		shell.bot().checkBox(UIText.CreateRepositoryPage_BareCheckbox).select();
		shell.bot().button(UIText.CreateRepositoryCommand_CreateButtonLabel)
				.click();
		refreshAndWait();
		repoFile = newPath.toFile();
		myRepoViewUtil.getRootItem(getOrOpenView().bot().tree(), repoFile);
		assertTrue(myRepoViewUtil.lookupRepository(repoFile).isBare());
	}

	@Test
	public void testSearchDirectoryWithBareRepos() throws Exception {
		deleteAllProjects();
		shutDownRepositories();
		clearView();
		refreshAndWait();
		assertEmpty();

		Git.init().setBare(true)
				.setDirectory(new File(getTestDirectory(), "BareRepository1"))
				.call();

		Git.init().setBare(true)
				.setDirectory(new File(getTestDirectory(), "BareRepository2"))
				.call();

		getOrOpenView()
				.toolbarButton(
						myUtil.getPluginLocalizedValue("RepoViewAddRepository.tooltip"))
				.click();

		SWTBotShell shell = bot
				.shell(UIText.RepositorySearchDialog_AddGitRepositories);
		SWTBot dlg = shell.bot();

		dlg.checkBox(UIText.RepositorySearchDialog_DeepSearch_button)
				.deselect();

		dlg.textWithLabel(UIText.RepositorySearchDialog_directory)
				.setText(getTestDirectory().getPath());

		SWTBotTree tree = dlg.tree();
		shell.bot().button(UIText.RepositorySearchDialog_Search).click();
		dlg.waitUntil(new DefaultCondition() {

			@Override
			public boolean test() throws Exception {
				return tree.hasItems();
			}

			@Override
			public String getFailureMessage() {
				return "No items appeared in 'Add Existing Local Git Repository' dialog";
			}
		});

		shell.activate();
		TestUtil.waitUntilTreeHasNodeContainsText(dlg, tree, "BareRepository1",
				10000);
		TestUtil.waitUntilTreeHasNodeContainsText(dlg, tree, "BareRepository2",
				10000);
	}

	private void assertHasClonedRepo() throws Exception {
		final SWTBotTree tree = getOrOpenView().bot().tree();
		String text = repositoryFile.getParentFile().getName() + "Cloned";
		TestUtil.waitUntilTreeHasNodeContainsText(bot, tree, text, 10000);
	}

	@Test
	public void testSwitchToWorktree() throws Exception {
		clearView();
		RepositoryUtil.INSTANCE.addConfiguredRepository(repositoryFile);
		File worktree = new File(getTestDirectory(), "linkedWorktree");
		java.nio.file.Path gitDir = repositoryFile.toPath().resolve("worktrees/linked");
		java.nio.file.Path projectDir = worktree.toPath().resolve(PROJ1);
		Files.createDirectories(gitDir);
		Files.createDirectories(projectDir);
		java.nio.file.Path dotGit = worktree.toPath().resolve(Constants.DOT_GIT);
		Files.writeString(dotGit, Constants.GITDIR + gitDir);
		Files.writeString(gitDir.resolve(Constants.GITDIR_FILE),
				dotGit.toString());
		Files.writeString(gitDir.resolve(Constants.COMMONDIR_FILE), "../..");
		Files.writeString(gitDir.resolve(Constants.HEAD),
				"ref: refs/heads/stable");
		IProject project = ResourcesPlugin.getWorkspace().getRoot()
				.getProject(PROJ1);
		Files.copy(project.getFile(".project").getLocation().toPath(),
				projectDir.resolve(".project"));
		refreshAndWait();

		SWTBotTree tree = getOrOpenView().bot().tree();
		myRepoViewUtil.getRootItem(tree, repositoryFile).select();
		ContextMenuHelper.clickContextMenu(tree,
				myUtil.getPluginLocalizedValue("RepoViewProjectsMenu.label"),
				myUtil.getPluginLocalizedValue(
						"RepoViewSwitchWorktree.label"));
		SWTBotShell dialog = bot
				.shell(UIText.SwitchWorktreeCommand_dialogTitle);
		assertEquals("linkedWorktree [stable] - " + worktree.getPath(),
				dialog.bot().table().getTableItem(0).getText());
		dialog.bot().button(IDialogConstants.OK_LABEL).click();

		bot.waitUntil(shellCloses(dialog));

		// PROJ2 does not exist in the worktree
		SWTBotShell skipped = bot
				.shell(UIText.SwitchWorktreeCommand_dialogTitle);
		skipped.bot().button(IDialogConstants.OK_LABEL).click();
		assertEquals(projectDir.toFile(), project.getLocation().toFile());
		assertTrue(RepositoryUtil.INSTANCE.contains(gitDir.toString()));
	}
}
