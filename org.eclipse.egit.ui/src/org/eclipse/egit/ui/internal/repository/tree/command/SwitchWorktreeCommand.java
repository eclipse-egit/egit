/*******************************************************************************
 * Copyright (c) 2026 Lars Vogel and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *    Lars Vogel - initial implementation
 *******************************************************************************/
package org.eclipse.egit.ui.internal.repository.tree.command;

import java.io.File;
import java.io.IOException;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.WorkspaceJob;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.egit.core.RepositoryCache;
import org.eclipse.egit.core.RepositoryUtil;
import org.eclipse.egit.core.internal.util.WorktreeUtil;
import org.eclipse.egit.core.internal.util.WorktreeUtil.Worktree;
import org.eclipse.egit.core.op.SwitchWorktreeOperation;
import org.eclipse.egit.ui.Activator;
import org.eclipse.egit.ui.UIUtils;
import org.eclipse.egit.ui.internal.UIIcons;
import org.eclipse.egit.ui.internal.UIText;
import org.eclipse.egit.ui.internal.repository.tree.RepositoryNode;
import org.eclipse.egit.ui.internal.repository.tree.RepositoryTreeNode;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.jface.resource.LocalResourceManager;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.window.Window;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.dialogs.ElementListSelectionDialog;
import org.eclipse.ui.ide.ResourceUtil;
import org.eclipse.ui.part.FileEditorInput;
import org.eclipse.ui.texteditor.ITextEditor;

/**
 * Relocates the open projects of the selected repository to another worktree.
 */
public class SwitchWorktreeCommand
		extends RepositoriesViewCommandHandler<RepositoryTreeNode> {

	@Override
	public Object execute(ExecutionEvent event) throws ExecutionException {
		List<RepositoryTreeNode> nodes = getSelectedNodes(event);
		if (nodes.isEmpty()) {
			return null;
		}
		Repository repository = nodes.get(0).getRepository();
		if (repository == null || repository.isBare()) {
			return null;
		}
		Shell shell = getActiveShell(event);
		Worktree target = selectWorktree(shell, repository);
		if (target == null || !UIUtils.saveAllEditors(repository)) {
			return null;
		}
		List<IProject> projects = SwitchWorktreeOperation
				.getProjects(repository);
		if (!confirmDiscard(shell, projects)) {
			return null;
		}
		closeDirtyEditors(projects);
		SwitchWorktreeOperation operation = new SwitchWorktreeOperation(
				repository, target.workTree());
		WorkspaceJob job = new WorkspaceJob(MessageFormat.format(
				UIText.SwitchWorktreeCommand_jobTitle,
				target.workTree().getName())) {

			@Override
			public IStatus runInWorkspace(IProgressMonitor monitor)
					throws CoreException {
				operation.execute(monitor);
				// Show the worktree, so that one can switch back from it
				RepositoryUtil.INSTANCE
						.addConfiguredRepository(target.gitDir());
				List<IProject> moved = new ArrayList<>(projects);
				moved.removeAll(operation.getSkippedProjects());
				PlatformUI.getWorkbench().getDisplay()
						.asyncExec(() -> reopenEditors(moved));
				reportSkipped(shell, operation.getSkippedProjects());
				return Status.OK_STATUS;
			}
		};
		job.setRule(operation.getSchedulingRule());
		job.setUser(true);
		job.schedule();
		return null;
	}

	private static Worktree selectWorktree(Shell shell,
			Repository repository) {
		ElementListSelectionDialog dialog = new ElementListSelectionDialog(
				shell, new WorktreeLabelProvider());
		dialog.setTitle(UIText.SwitchWorktreeCommand_dialogTitle);
		dialog.setMessage(MessageFormat.format(
				UIText.SwitchWorktreeCommand_dialogMessage,
				RepositoryUtil.INSTANCE.getRepositoryName(repository)));
		dialog.setMultipleSelection(false);
		dialog.setElements(getOtherWorktrees(repository).toArray());
		return dialog.open() == Window.OK
				? (Worktree) dialog.getFirstResult()
				: null;
	}

	// Otherwise unsaved text could be saved to the file in the other worktree
	// Editors the user chose not to save would otherwise lose their changes
	// without notice when they are closed.
	private static boolean confirmDiscard(Shell shell,
			List<IProject> projects) {
		List<String> files = new ArrayList<>();
		for (IWorkbenchWindow window : PlatformUI.getWorkbench()
				.getWorkbenchWindows()) {
			for (IWorkbenchPage page : window.getPages()) {
				for (IEditorPart editor : page.getDirtyEditors()) {
					IFile file = ResourceUtil.getFile(editor.getEditorInput());
					if (file != null && projects.contains(file.getProject())) {
						files.add(file.getFullPath().toString());
					}
				}
			}
		}
		if (files.isEmpty()) {
			return true;
		}
		Collections.sort(files);
		MessageDialog dialog = new MessageDialog(shell,
				UIText.SwitchWorktreeCommand_dialogTitle, null,
				MessageFormat.format(
						UIText.SwitchWorktreeCommand_discardMessage,
						String.join("\n", files)), //$NON-NLS-1$
				MessageDialog.WARNING, 1,
				UIText.SwitchWorktreeCommand_discardButton,
				IDialogConstants.CANCEL_LABEL);
		return dialog.open() == 0;
	}

	// Language servers and other document listeners keep the old location of
	// an open file, so the editors of moved projects are opened anew.
	private static void reopenEditors(List<IProject> moved) {
		if (moved.isEmpty()) {
			return;
		}
		for (IWorkbenchWindow window : PlatformUI.getWorkbench()
				.getWorkbenchWindows()) {
			for (IWorkbenchPage page : window.getPages()) {
				reopenEditors(page, moved);
			}
		}
	}

	private static void reopenEditors(IWorkbenchPage page,
			List<IProject> moved) {
		IEditorPart active = page.getActiveEditor();
		List<IEditorReference> references = new ArrayList<>();
		List<IFile> files = new ArrayList<>();
		List<ITextSelection> selections = new ArrayList<>();
		int activeIndex = -1;
		for (IEditorReference reference : page.getEditorReferences()) {
			IFile file;
			try {
				file = ResourceUtil.getFile(reference.getEditorInput());
			} catch (PartInitException e) {
				continue;
			}
			IEditorPart editor = reference.getEditor(false);
			if (file == null || !moved.contains(file.getProject())
					|| (editor != null && editor.isDirty())) {
				continue;
			}
			if (editor != null && editor == active) {
				activeIndex = references.size();
			}
			references.add(reference);
			files.add(file);
			selections.add(getTextSelection(editor));
		}
		if (references.isEmpty()) {
			return;
		}
		List<String> ids = references.stream().map(IEditorReference::getId)
				.toList();
		page.closeEditors(references.toArray(new IEditorReference[0]),
				false);
		IEditorPart toActivate = null;
		for (int i = 0; i < files.size(); i++) {
			try {
				IEditorPart editor = page.openEditor(
						new FileEditorInput(files.get(i)), ids.get(i), false);
				ITextSelection selection = selections.get(i);
				if (selection != null && editor instanceof ITextEditor text) {
					restoreSelection(text, selection);
				}
				if (i == activeIndex) {
					toActivate = editor;
				}
			} catch (PartInitException e) {
				Activator.logError(e.getMessage(), e);
			}
		}
		if (toActivate != null) {
			page.activate(toActivate);
		}
	}

	// The file in the other worktree may be shorter
	private static void restoreSelection(ITextEditor editor,
			ITextSelection selection) {
		IDocument document = editor.getDocumentProvider()
				.getDocument(editor.getEditorInput());
		if (document == null) {
			return;
		}
		int end = document.getLength();
		int offset = Math.min(selection.getOffset(), end);
		int length = Math.min(selection.getLength(), end - offset);
		editor.selectAndReveal(offset, length);
	}

	private static ITextSelection getTextSelection(IEditorPart editor) {
		if (editor instanceof ITextEditor text && text.getSelectionProvider()
				.getSelection() instanceof ITextSelection selection) {
			return selection;
		}
		return null;
	}

	private static void closeDirtyEditors(List<IProject> projects) {
		for (IWorkbenchWindow window : PlatformUI.getWorkbench()
				.getWorkbenchWindows()) {
			for (IWorkbenchPage page : window.getPages()) {
				for (IEditorPart editor : page.getDirtyEditors()) {
					IFile file = ResourceUtil.getFile(editor.getEditorInput());
					if (file != null && projects.contains(file.getProject())) {
						page.closeEditor(editor, false);
					}
				}
			}
		}
	}

	private static void reportSkipped(Shell shell, List<IProject> projects) {
		if (projects.isEmpty()) {
			return;
		}
		String names = projects.stream().map(IProject::getName).sorted()
				.collect(Collectors.joining("\n")); //$NON-NLS-1$
		PlatformUI.getWorkbench().getDisplay()
				.asyncExec(() -> MessageDialog.openInformation(
						shell.isDisposed() ? null : shell,
						UIText.SwitchWorktreeCommand_dialogTitle,
						MessageFormat.format(
								UIText.SwitchWorktreeCommand_skippedMessage,
								names)));
	}

	private static List<Worktree> getOtherWorktrees(Repository repository) {
		try {
			return WorktreeUtil.getOtherWorktrees(repository);
		} catch (IOException e) {
			Activator.logError(MessageFormat.format(
					UIText.SwitchWorktreeCommand_failed,
					repository.getDirectory()), e);
			return Collections.emptyList();
		}
	}

	@Override
	public boolean isEnabled() {
		List<RepositoryTreeNode> nodes = getSelectedNodes();
		if (nodes.size() != 1 || !(nodes.get(0) instanceof RepositoryNode)) {
			return false;
		}
		Repository repository = nodes.get(0).getRepository();
		return repository != null && !repository.isBare()
				&& !SwitchWorktreeOperation.getProjects(repository).isEmpty()
				&& !getOtherWorktrees(repository).isEmpty();
	}

	private static class WorktreeLabelProvider extends LabelProvider {

		private final LocalResourceManager resources = new LocalResourceManager(
				JFaceResources.getResources());

		@Override
		public String getText(Object element) {
			Worktree worktree = (Worktree) element;
			String branch = null;
			try {
				branch = RepositoryUtil.INSTANCE
						.getShortBranch(RepositoryCache.INSTANCE
								.lookupRepository(worktree.gitDir()));
			} catch (IOException e) {
				Activator.logError(e.getMessage(), e);
			}
			File workTree = worktree.workTree();
			String name = workTree.getName();
			if (branch != null) {
				name += " [" + branch + ']'; //$NON-NLS-1$
			}
			return name + " - " + workTree.getPath(); //$NON-NLS-1$
		}

		@Override
		public Image getImage(Object element) {
			return UIIcons.getImage(resources, UIIcons.REPOSITORY);
		}

		@Override
		public void dispose() {
			resources.dispose();
			super.dispose();
		}
	}
}
