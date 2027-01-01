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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.util.List;

import org.apache.commons.io.FileUtils;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.jdt.ls.core.internal.ResourceUtils;
import org.eclipse.jdt.ls.core.internal.WorkspaceHelper;
import org.eclipse.jdt.ls.core.internal.handlers.ReferencesHandler;
import org.eclipse.jdt.ls.core.internal.managers.AbstractProjectsManagerBasedTest;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.ReferenceContext;
import org.eclipse.lsp4j.ReferenceParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * See {@link JavaLombokTestPlugin} for notes on running these tests.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class LombokReferencesHandlerTest extends AbstractProjectsManagerBasedTest {

	@SuppressWarnings("restriction")
	private ReferencesHandler handler;

	@SuppressWarnings("restriction")
	@BeforeEach
	public void setup() throws Exception {
		handler = new ReferencesHandler(preferenceManager);
	}

	@SuppressWarnings("restriction")
	@Test
	public void testFluentAccessorReferences() throws Exception {
		if (!isLombokAgentLoaded()) {
			return;
		}
		File lombokSrc = new File("lib", "lombok-1.18.48.jar");
		File lombokDst = new File("projects/eclipse/lombok-fluent/lib", "lombok.jar");
		assertTrue(lombokSrc.exists(), "Lombok JAR not found at " + lombokSrc.getAbsolutePath());
		FileUtils.copyFile(lombokSrc, lombokDst);
		importProjects("eclipse/lombok-fluent");
		IProject project = WorkspaceHelper.getProject("lombok-fluent");
		assertNotNull(project, "Project lombok-fluent not found");
		List<IMarker> markers = ResourceUtils.getErrorMarkers(project);
		assertTrue(markers.isEmpty(), "Project has unexpected errors: " + markers);
		IFile file = project.getFile("src/org/sample/FluentTest.java");
		assertTrue(file.exists());
		String fileURI = ResourceUtils.fixURI(file.getRawLocationURI());
		boolean includeAccessors = preferenceManager.getPreferences().isIncludeAccessors();
		try {
			preferenceManager.getPreferences().setIncludeAccessors(true);
			ReferenceParams param = new ReferenceParams();
			param.setPosition(new Position(10, 20));
			param.setContext(new ReferenceContext(false));
			param.setTextDocument(new TextDocumentIdentifier(fileURI));
			List<Location> references = handler.findReferences(param, monitor);
			assertNotNull(references, "findReferences should not return null");
			long sourceRefs = references.stream().filter(l -> l.getUri().endsWith("FluentMain.java")).count();
			long decompiledRefs = references.stream().filter(l -> l.getUri().contains("FluentCaller")).count();
			assertEquals(2, sourceRefs, "source references from FluentMain.java");
			assertEquals(2, decompiledRefs, "decompiled references from FluentCaller.class");
			assertEquals(4, references.size());
		} finally {
			preferenceManager.getPreferences().setIncludeAccessors(includeAccessors);
		}
	}

	private static boolean isLombokAgentLoaded() {
		return ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
			.anyMatch(arg -> arg.startsWith("-javaagent:") && arg.contains("lombok"));
	}
}
