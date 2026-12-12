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
package org.eclipse.egit.core.op;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IProjectDescription;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.MultiStatus;
import org.eclipse.core.runtime.SubMonitor;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.egit.core.Activator;
import org.eclipse.egit.core.internal.CoreText;
import org.eclipse.egit.core.internal.util.ProjectUtil;
import org.eclipse.egit.core.project.RepositoryMapping;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;

/**
 * Relocates the projects of a repository to another worktree of it,
 * without touching any files in the worktrees.
 */
public class SwitchWorktreeOperation implements IEGitOperation {

	private final Repository repository;

	private final IPath targetWorkTree;

	private final List<IProject> skippedProjects = new ArrayList<>();

	/**
	 * @param repository
	 *            whose projects shall be relocated
	 * @param targetWorkTree
	 *            root directory of the worktree to switch to
	 */
	public SwitchWorktreeOperation(Repository repository,
			File targetWorkTree) {
		this.repository = repository;
		this.targetWorkTree = IPath.fromFile(targetWorkTree);
	}

	/**
	 * Gets the open and closed projects of a repository, without those of
	 * submodules and of worktrees nested in its working tree.
	 *
	 * @param repository
	 *            to get the projects of
	 * @return the projects
	 */
	public static List<IProject> getProjects(Repository repository) {
		List<IProject> result = new ArrayList<>();
		if (repository.isBare()) {
			return result;
		}
		File workTree = repository.getWorkTree();
		for (IProject project : ProjectUtil
				.getProjectsUnderPath(IPath.fromFile(workTree))) {
			if (project.isOpen() ? isMappedTo(project, repository)
					: isInWorkTree(project, workTree)) {
				result.add(project);
			}
		}
		return result;
	}

	private static boolean isMappedTo(IProject project,
			Repository repository) {
		RepositoryMapping mapping = RepositoryMapping.getMapping(project);
		Repository mapped = mapping == null ? null : mapping.getRepository();
		return mapped != null
				&& mapped.getDirectory().equals(repository.getDirectory());
	}

	// A closed project has no mapping, so check that no nested repository
	// (submodule or worktree) lies between it and the working tree.
	private static boolean isInWorkTree(IProject project, File workTree) {
		IPath location = project.getLocation();
		if (location == null) {
			return false;
		}
		Path root = workTree.toPath().toAbsolutePath().normalize();
		Path dir = location.toPath().toAbsolutePath().normalize();
		while (dir != null && !dir.equals(root)) {
			if (Files.exists(dir.resolve(Constants.DOT_GIT))) {
				return false;
			}
			dir = dir.getParent();
		}
		return dir != null;
	}

	@Override
	public void execute(IProgressMonitor monitor) throws CoreException {
		// One workspace operation, so that only one build runs
		ResourcesPlugin.getWorkspace().run(this::switchProjects,
				getSchedulingRule(), IWorkspace.AVOID_UPDATE, monitor);
	}

	private void switchProjects(IProgressMonitor monitor)
			throws CoreException {
		List<IProject> projects = getProjects(repository);
		IPath sourceWorkTree = IPath.fromFile(repository.getWorkTree());
		MultiStatus errors = new MultiStatus(SwitchWorktreeOperation.class, 0,
				CoreText.SwitchWorktreeOperation_failed);
		SubMonitor progress = SubMonitor.convert(monitor, projects.size());
		for (IProject project : projects) {
			progress.checkCanceled();
			IPath location = project.getLocation();
			IPath target = targetWorkTree
					.append(location.makeRelativeTo(sourceWorkTree));
			// The platform cannot relocate a project into itself
			if (location.isPrefixOf(target) || !target
					.append(IProjectDescription.DESCRIPTION_FILE_NAME).toFile()
					.isFile()) {
				skippedProjects.add(project);
				progress.worked(1);
				continue;
			}
			try {
				boolean closed = !project.isOpen();
				SubMonitor steps = progress.newChild(1).setWorkRemaining(3);
				// Only an open project has a description that can be moved
				if (closed) {
					project.open(steps.newChild(1));
				}
				relocate(project, target, steps.newChild(1));
				if (closed) {
					project.close(steps.newChild(1));
				}
			} catch (CoreException e) {
				errors.add(e.getStatus());
			} catch (IOException e) {
				errors.add(Activator.error(e.getMessage(), e));
			}
		}
		if (!errors.isOK()) {
			throw new CoreException(errors);
		}
	}

	private void relocate(IProject project, IPath target,
			IProgressMonitor monitor) throws CoreException, IOException {
		Path targetFile = target
				.append(IProjectDescription.DESCRIPTION_FILE_NAME).toPath();
		byte[] sourceContent = Files.readAllBytes(project.getLocation()
				.append(IProjectDescription.DESCRIPTION_FILE_NAME).toPath());
		byte[] targetContent = Files.readAllBytes(targetFile);
		IProjectDescription description = project.getDescription();
		description.setLocation(target);
		project.move(description, IResource.FORCE | IResource.REPLACE,
				monitor);
		// The move may write the old description to the new location
		if (!Arrays.equals(sourceContent, targetContent) || !Arrays
				.equals(targetContent, Files.readAllBytes(targetFile))) {
			project.getFile(IProjectDescription.DESCRIPTION_FILE_NAME)
					.setContents(targetContent, IResource.FORCE, null);
		}
	}

	/**
	 * Gets the projects that were left at their location because the target
	 * worktree does not contain them or is located inside of them.
	 *
	 * @return the projects
	 */
	public List<IProject> getSkippedProjects() {
		return Collections.unmodifiableList(skippedProjects);
	}

	@Override
	public ISchedulingRule getSchedulingRule() {
		return ResourcesPlugin.getWorkspace().getRoot();
	}
}
