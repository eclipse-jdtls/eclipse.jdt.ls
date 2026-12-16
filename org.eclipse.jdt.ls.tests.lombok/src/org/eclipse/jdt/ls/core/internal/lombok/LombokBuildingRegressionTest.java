/*******************************************************************************
 * Copyright (c) 2026 IBM Corp. and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     IBM Corp. - initial API and implementation
 *******************************************************************************/
package org.eclipse.jdt.ls.core.internal.lombok;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.List;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IncrementalProjectBuilder;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jdt.ls.core.internal.ResourceUtils;
import org.eclipse.jdt.ls.core.internal.WorkspaceHelper;
import org.eclipse.jdt.ls.core.internal.handlers.DocumentLifeCycleHandler;
import org.eclipse.jdt.ls.core.internal.managers.AbstractProjectsManagerBasedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
public class LombokBuildingRegressionTest extends AbstractProjectsManagerBasedTest {

	@Test
	public void testBuildMavenLombokProject() {
		try {
			importProjects("maven/mavenlombok");
			IProject proj = WorkspaceHelper.getProject("org.sample-mavenlombok");
			proj.build(IncrementalProjectBuilder.CLEAN_BUILD, new NullProgressMonitor());
			proj.build(IncrementalProjectBuilder.FULL_BUILD, new NullProgressMonitor());
			Job.getJobManager().join(DocumentLifeCycleHandler.DOCUMENT_LIFE_CYCLE_JOBS, new NullProgressMonitor());
			List<IMarker> markers = ResourceUtils.getErrorMarkers(proj);
			assertEquals(0, markers.size(), "There are errors in the test project");
		} catch (Exception e) {
			fail("Building the test lombok project failed", e);
		}
	}
}
