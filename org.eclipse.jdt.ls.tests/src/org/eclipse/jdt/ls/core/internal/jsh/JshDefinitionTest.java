/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package org.eclipse.jdt.ls.core.internal.jsh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.ls.core.internal.WorkspaceHelper;
import org.eclipse.jdt.ls.core.internal.handlers.NavigateToDefinitionHandler;
import org.eclipse.jdt.ls.core.internal.managers.AbstractProjectsManagerBasedTest;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentPositionParams;
import org.junit.jupiter.api.Test;

public class JshDefinitionTest extends AbstractProjectsManagerBasedTest {

	// All tests only read from "foo.bar-salut"; import it once and reuse it instead of
	// reimporting/deleting it before and after every test. See issue #3621.
	@Override
	protected boolean reuseProjectsAcrossTests() {
		return true;
	}

	@org.junit.jupiter.api.AfterAll
	public static void tearDownSharedProject() throws Exception {
		WorkspaceHelper.deleteAllProjects();
		java.io.File workspaceDir = new java.io.File("target", "workingProjects");
		org.apache.commons.io.FileUtils.deleteQuietly(workspaceDir);
		org.junit.jupiter.api.Assertions.assertFalse(workspaceDir.exists(), "Failed to delete " + workspaceDir);
	}

	/**
	 * Regression test: clicking "Bar" on the second line used to jump into "System" on the first
	 * line, because the query position was never translated from the original .jsh document's
	 * coordinates into the synthetic wrapped source's coordinates before being used to find the
	 * element under the cursor.
	 */
	@Test
	public void testDefinitionOnImportedClassResolvesToItsOwnFile() throws Exception {
		IProject project = importProjectOnce("maven/salut", "foo.bar-salut");
		String uri = project.getLocationURI().toString() + "/Definition.jsh";

		String line0 = "System.out.println(\"Hello\");";
		String line1 = "new org.sample.Bar();";
		String content = line0 + "\n" + line1;
		JshDocumentManager.getInstance().didOpen(uri, content);
		try {
			int column = line1.indexOf("Bar") + 1;

			TextDocumentPositionParams params = new TextDocumentPositionParams();
			params.setTextDocument(new TextDocumentIdentifier(uri));
			params.setPosition(new Position(1, column));

			NavigateToDefinitionHandler handler = new NavigateToDefinitionHandler(preferenceManager);
			List<? extends Location> locations = handler.definition(params, new NullProgressMonitor());
			assertEquals(1, locations.size(), "Expected exactly one definition result, got: " + locations);
			assertTrue(locations.get(0).getUri().endsWith("Bar.java"), "Expected definition to resolve to Bar.java, got: " + locations.get(0).getUri());
		} finally {
			JshDocumentManager.getInstance().didClose(uri);
		}
	}

	/**
	 * A definition landing back inside the same .jsh script (e.g. a local variable declared
	 * earlier in the snippet) must have its range translated back to the original document's
	 * coordinates, not left pointing at the synthetic wrapped source's (shifted) line.
	 */
	@Test
	public void testDefinitionWithinSameScriptTranslatesRange() throws Exception {
		IProject project = importProjectOnce("maven/salut", "foo.bar-salut");
		String uri = project.getLocationURI().toString() + "/DefinitionSelf.jsh";

		String line0 = "int answer = 42;";
		String line1 = "System.out.println(answer);";
		String content = line0 + "\n" + line1;
		JshDocumentManager.getInstance().didOpen(uri, content);
		try {
			int column = line1.indexOf("answer") + 1;

			TextDocumentPositionParams params = new TextDocumentPositionParams();
			params.setTextDocument(new TextDocumentIdentifier(uri));
			params.setPosition(new Position(1, column));

			NavigateToDefinitionHandler handler = new NavigateToDefinitionHandler(preferenceManager);
			List<? extends Location> locations = handler.definition(params, new NullProgressMonitor());
			assertEquals(1, locations.size(), "Expected exactly one definition result, got: " + locations);
			Location location = locations.get(0);
			assertEquals(uri, location.getUri(), "Expected definition to resolve back to the original .jsh URI");
			assertEquals(0, location.getRange().getStart().getLine(), "Expected the declaration's range to be translated back to original line 0, got: " + location.getRange());
		} finally {
			JshDocumentManager.getInstance().didClose(uri);
		}
	}

	/**
	 * Regression test: a field whose initializer depends on an excluded {@code var} is split (see
	 * {@link JshSnippetWrapper}'s class javadoc) into a bare declaration plus a separate assignment
	 * left in original position. The declaration's name segment ends immediately before synthesized
	 * scaffolding (the bare declaration's {@code ";\n"} terminator) with no segment of its own
	 * covering that boundary, so a definition landing back on it used to fail to translate its range
	 * end back to original coordinates and return no result.
	 */
	@Test
	public void testDefinitionOnSplitFieldTranslatesRange() throws Exception {
		IProject project = importProjectOnce("maven/salut", "foo.bar-salut");
		String uri = project.getLocationURI().toString() + "/DefinitionSplitField.jsh";

		String line0 = "var n = 2;";
		String line1 = "int m = n;";
		String line2 = "System.out.println(m);";
		String content = line0 + "\n" + line1 + "\n" + line2;
		JshDocumentManager.getInstance().didOpen(uri, content);
		try {
			int column = line2.indexOf("m)") + 1;

			TextDocumentPositionParams params = new TextDocumentPositionParams();
			params.setTextDocument(new TextDocumentIdentifier(uri));
			params.setPosition(new Position(2, column));

			NavigateToDefinitionHandler handler = new NavigateToDefinitionHandler(preferenceManager);
			List<? extends Location> locations = handler.definition(params, new NullProgressMonitor());
			assertEquals(1, locations.size(), "Expected exactly one definition result, got: " + locations);
			Location location = locations.get(0);
			assertEquals(uri, location.getUri(), "Expected definition to resolve back to the original .jsh URI");
			assertEquals(1, location.getRange().getStart().getLine(), "Expected the split field's declaration to translate back to original line 1, got: " + location.getRange());
		} finally {
			JshDocumentManager.getInstance().didClose(uri);
		}
	}

	@Test
	public void testDefinitionOutsideContentReturnsEmpty() throws Exception {
		IProject project = importProjectOnce("maven/salut", "foo.bar-salut");
		String uri = project.getLocationURI().toString() + "/DefinitionEmpty.jsh";

		String content = "int x = 1;";
		JshDocumentManager.getInstance().didOpen(uri, content);
		try {
			TextDocumentPositionParams params = new TextDocumentPositionParams();
			params.setTextDocument(new TextDocumentIdentifier(uri));
			// Whitespace position: no element under the cursor.
			params.setPosition(new Position(0, content.length()));

			NavigateToDefinitionHandler handler = new NavigateToDefinitionHandler(preferenceManager);
			List<? extends Location> locations = handler.definition(params, new NullProgressMonitor());
			assertNotNull(locations);
			assertTrue(locations.isEmpty(), "Expected no definition result when there is no element at the position, got: " + locations);
		} finally {
			JshDocumentManager.getInstance().didClose(uri);
		}
	}

}
