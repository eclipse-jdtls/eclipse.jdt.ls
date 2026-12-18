/*******************************************************************************
 * Copyright (c) 2026 Seungsu Lee and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     Seungsu Lee - initial API and implementation
 *******************************************************************************/
package org.eclipse.jdt.ls.core.internal.managers;

import java.io.File;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.gradle.tooling.BuildAction;
import org.gradle.tooling.BuildController;
import org.gradle.tooling.model.UnsupportedMethodException;
import org.gradle.tooling.model.gradle.GradleBuild;

/**
 * Fetches the annotation processing model contributed by
 * <code>/gradle/apt/init.gradle</code> for the root build and for every
 * included build of a composite build.
 * <p>
 * The model builder only sees the projects of the build it is requested for,
 * so requesting it once (for the root build) misses the projects of included
 * builds.
 * </p>
 */
public class AnnotationProcessingModelAction implements BuildAction<Map<File, Map<String, Object>>> {

	private static final long serialVersionUID = 1L;

	@Override
	public Map<File, Map<String, Object>> execute(BuildController controller) {
		Map<File, Map<String, Object>> result = new HashMap<>();
		collect(controller, controller.getBuildModel(), true, result, new HashSet<>());
		return result;
	}

	@SuppressWarnings("unchecked")
	private static void collect(BuildController controller, GradleBuild build, boolean rootBuild, Map<File, Map<String, Object>> result, Set<File> visited) {
		if (!visited.add(build.getRootProject().getProjectDirectory())) {
			return;
		}
		try {
			Map<File, Map<String, Object>> model = controller.findModel(build.getRootProject(), Map.class);
			if (model != null) {
				result.putAll(model);
			}
		} catch (RuntimeException e) {
			if (rootBuild) {
				throw e;
			}
			// skip an included build whose model fails, keep the others
		}
		try {
			for (GradleBuild includedBuild : build.getIncludedBuilds()) {
				collect(controller, includedBuild, false, result, visited);
			}
		} catch (UnsupportedMethodException e) {
			// included builds are not available before Gradle 3.3
		}
	}
}
