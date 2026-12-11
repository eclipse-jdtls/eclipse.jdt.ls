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

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.ls.core.internal.WorkspaceHelper;
import org.eclipse.jdt.ls.core.internal.handlers.FormatterHandler;
import org.eclipse.jdt.ls.core.internal.managers.AbstractProjectsManagerBasedTest;
import org.eclipse.lsp4j.DocumentFormattingParams;
import org.eclipse.lsp4j.DocumentOnTypeFormattingParams;
import org.eclipse.lsp4j.DocumentRangeFormattingParams;
import org.eclipse.lsp4j.FormattingOptions;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextEdit;
import org.junit.jupiter.api.Test;

/**
 * Regression coverage for formatting .jsh files: {@link FormatterHandler} resolves .jsh URIs to
 * {@link JshDocumentManager}'s synthetic wrapped-source working copy (like any generic
 * {@code ICompilationUnit}-resolving handler, via {@code JDTUtils.resolveCompilationUnit}), but
 * never translates positions/ranges into or results back out of that synthetic source's
 * coordinates. Without a guard, formatting (on-type, whole-document, or range) computes edits
 * against the longer synthetic buffer and returns their offsets as-is, which the client then
 * applies to the original (shorter, differently-shaped) .jsh document - corrupting it further with
 * every formatting-triggering keystroke. Until formatting gets a real offset-translation layer
 * like completion/hover/diagnostics/definition have, it must no-op for .jsh files instead.
 */
public class JshFormattingTest extends AbstractProjectsManagerBasedTest {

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

	@Test
	public void testOnTypeFormattingNoOpsForJshFile() throws Exception {
		IProject project = importProjectOnce("maven/salut", "foo.bar-salut");
		String uri = project.getLocationURI().toString() + "/OnTypeFormatting.jsh";

		String content = "void myMethod() {\n";
		JshDocumentManager.getInstance().didOpen(uri, content);
		try {
			DocumentOnTypeFormattingParams params = new DocumentOnTypeFormattingParams(new TextDocumentIdentifier(uri), new FormattingOptions(4, true), new Position(0, content.length()), "\n");

			FormatterHandler handler = new FormatterHandler(preferenceManager);
			List<? extends TextEdit> edits = handler.onTypeFormatting(params, new NullProgressMonitor());
			assertTrue(edits.isEmpty(), "Expected no on-type-formatting edits for a .jsh file (would corrupt it), got: " + edits);
		} finally {
			JshDocumentManager.getInstance().didClose(uri);
		}
	}

	@Test
	public void testDocumentFormattingNoOpsForJshFile() throws Exception {
		IProject project = importProjectOnce("maven/salut", "foo.bar-salut");
		String uri = project.getLocationURI().toString() + "/DocumentFormatting.jsh";

		String content = "int   x=1;\n";
		JshDocumentManager.getInstance().didOpen(uri, content);
		try {
			DocumentFormattingParams params = new DocumentFormattingParams(new TextDocumentIdentifier(uri), new FormattingOptions(4, true));

			FormatterHandler handler = new FormatterHandler(preferenceManager);
			List<? extends TextEdit> edits = handler.formatting(params, new NullProgressMonitor());
			assertTrue(edits.isEmpty(), "Expected no whole-document-formatting edits for a .jsh file (would corrupt it), got: " + edits);
		} finally {
			JshDocumentManager.getInstance().didClose(uri);
		}
	}

	@Test
	public void testRangeFormattingNoOpsForJshFile() throws Exception {
		IProject project = importProjectOnce("maven/salut", "foo.bar-salut");
		String uri = project.getLocationURI().toString() + "/RangeFormatting.jsh";

		String content = "int   x=1;\n";
		JshDocumentManager.getInstance().didOpen(uri, content);
		try {
			DocumentRangeFormattingParams params = new DocumentRangeFormattingParams(new TextDocumentIdentifier(uri), new FormattingOptions(4, true), new Range(new Position(0, 0), new Position(0, content.length())));

			FormatterHandler handler = new FormatterHandler(preferenceManager);
			List<? extends TextEdit> edits = handler.rangeFormatting(params, new NullProgressMonitor());
			assertTrue(edits.isEmpty(), "Expected no range-formatting edits for a .jsh file (would corrupt it), got: " + edits);
		} finally {
			JshDocumentManager.getInstance().didClose(uri);
		}
	}

}
