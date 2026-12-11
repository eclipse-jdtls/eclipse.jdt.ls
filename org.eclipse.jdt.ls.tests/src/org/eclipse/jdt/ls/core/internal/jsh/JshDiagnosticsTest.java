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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.jdt.ls.core.internal.JavaClientConnection;
import org.eclipse.jdt.ls.core.internal.WorkspaceHelper;
import org.eclipse.jdt.ls.core.internal.managers.AbstractInvisibleProjectBasedTest;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.junit.jupiter.api.Test;

public class JshDiagnosticsTest extends AbstractInvisibleProjectBasedTest {

	// All tests only read from "foo.bar-salut"/"foo.bar-salut-java11"; import each once and reuse
	// it instead of reimporting/deleting it before and after every test. See issue #3621.
	@Override
	protected boolean reuseProjectsAcrossTests() {
		return true;
	}

	@org.junit.jupiter.api.AfterAll
	public static void tearDownSharedProjects() throws Exception {
		WorkspaceHelper.deleteAllProjects();
		java.io.File workspaceDir = new java.io.File("target", "workingProjects");
		org.apache.commons.io.FileUtils.deleteQuietly(workspaceDir);
		org.junit.jupiter.api.Assertions.assertFalse(workspaceDir.exists(), "Failed to delete " + workspaceDir);
	}

	@SuppressWarnings("unchecked")
	private <T> List<T> getClientRequests(String name) {
		List<?> requests = clientRequests.get(name);
		return requests != null ? (List<T>) requests : Collections.emptyList();
	}

	@Test
	public void testDiagnosticPublishedWithOriginalCoordinates() throws Exception {
		IProject project = importProjectOnce("maven/salut", "foo.bar-salut");
		String uri = project.getLocationURI().toString() + "/Diagnostics.jsh";

		JshDocumentManager manager = new JshDocumentManager();
		manager.setClientConnection(new JavaClientConnection(client));
		try {
			// "undefinedVariable" doesn't exist anywhere - a real, unambiguous compile error on
			// line 0 of the .jsh content.
			manager.didOpen(uri, "int x = undefinedVariable;");

			List<PublishDiagnosticsParams> publishes = getClientRequests("publishDiagnostics");
			assertFalse(publishes.isEmpty(), "Expected at least one publishDiagnostics call after didOpen");
			PublishDiagnosticsParams last = publishes.get(publishes.size() - 1);
			assertEquals(uri, last.getUri(), "Diagnostics should be published against the original .jsh URI, not a synthetic one");

			List<Diagnostic> diagnostics = last.getDiagnostics();
			assertFalse(diagnostics.isEmpty(), "Expected a real diagnostic for the undefined variable");
			Diagnostic diagnostic = diagnostics.get(0);
			// The whole point: this must be in original .jsh coordinates (line 0), not the
			// synthetic wrapped source's line numbering.
			assertEquals(0, diagnostic.getRange().getStart().getLine());
			assertEquals(0, diagnostic.getRange().getEnd().getLine());
		} finally {
			manager.didClose(uri);
		}
	}

	/**
	 * {@link #testDiagnosticPublishedWithOriginalCoordinates} only ever puts the error on line 0,
	 * which can't catch an off-by-one in shifting by the generated header's line count.
	 */
	@Test
	public void testDiagnosticOnSecondLineResolvesToOriginalLine() throws Exception {
		IProject project = importProjectOnce("maven/salut", "foo.bar-salut");
		String uri = project.getLocationURI().toString() + "/DiagnosticsSecondLine.jsh";

		JshDocumentManager manager = new JshDocumentManager();
		manager.setClientConnection(new JavaClientConnection(client));
		try {
			manager.didOpen(uri, "int x = 1;\nint y = undefinedVariable;");

			List<PublishDiagnosticsParams> publishes = getClientRequests("publishDiagnostics");
			assertFalse(publishes.isEmpty(), "Expected at least one publishDiagnostics call after didOpen");
			PublishDiagnosticsParams last = publishes.get(publishes.size() - 1);

			List<Diagnostic> diagnostics = last.getDiagnostics();
			assertFalse(diagnostics.isEmpty(), "Expected a real diagnostic for the undefined variable");
			Diagnostic diagnostic = diagnostics.get(0);
			assertEquals(1, diagnostic.getRange().getStart().getLine(), "Diagnostic should land on original line 1, not shifted by the generated header");
			assertEquals(1, diagnostic.getRange().getEnd().getLine(), "Diagnostic should land on original line 1, not shifted by the generated header");
		} finally {
			manager.didClose(uri);
		}
	}

	/**
	 * Regression test for a CodeRabbit finding on this PR: a script variable must be visible to a
	 * later-declared method, a real JShell pattern (declare state, then a helper function that uses
	 * it). Requires promoting variable declarations to fields (not leaving them local to __run__,
	 * which would make them invisible to a separately-promoted method) - see
	 * {@link JshSnippetClassifier}'s class javadoc for why this is safe to do unconditionally.
	 */
	@Test
	public void testScriptVariableIsVisibleToALaterDeclaredMethod() throws Exception {
		IProject project = importProjectOnce("maven/salut", "foo.bar-salut");
		String uri = project.getLocationURI().toString() + "/VariableVisibility.jsh";

		JshDocumentManager manager = new JshDocumentManager();
		manager.setClientConnection(new JavaClientConnection(client));
		try {
			String content = "int n = 2;\nint twice() { return n * 2; }\n";
			manager.didOpen(uri, content);

			List<PublishDiagnosticsParams> publishes = getClientRequests("publishDiagnostics");
			assertFalse(publishes.isEmpty(), "Expected at least one publishDiagnostics call after didOpen");
			PublishDiagnosticsParams last = publishes.get(publishes.size() - 1);
			assertTrue(last.getDiagnostics().isEmpty(),
					"Expected twice() to resolve the script variable n, got: " + last.getDiagnostics());
		} finally {
			manager.didClose(uri);
		}
	}

	/**
	 * Regression test for a reviewer finding on {@code 6c63e9b0}: a field that depends on a
	 * non-promotable {@code var} (e.g. {@code var n = 2; int m = n;}) must not be promoted as a normal
	 * field-with-initializer (its initializer would run at construction time, before {@code n} is ever
	 * assigned) - {@code m} is instead split into a bare field declaration plus an assignment left in
	 * {@code __run__} in its original position (see {@link JshSnippetWrapper}'s class javadoc), so
	 * {@code n} is already assigned by the time {@code m}'s assignment runs. Uses
	 * {@code maven/salut-java11} (not {@code maven/salut}, which is compiled at source/target 1.8 and
	 * doesn't support {@code var} at all - using it here would conflate this bug with an unrelated
	 * "var cannot be resolved to a type" from the fixture's compliance level).
	 */
	@Test
	public void testFieldDependingOnAVarResolvesCorrectly() throws Exception {
		IProject project = importProjectOnce("maven/salut-java11", "foo.bar-salut-java11");
		String uri = project.getLocationURI().toString() + "/VarFieldDependency.jsh";

		JshDocumentManager manager = new JshDocumentManager();
		manager.setClientConnection(new JavaClientConnection(client));
		try {
			String content = "var n = 2;\nint m = n;\nSystem.out.println(m);\n";
			manager.didOpen(uri, content);

			List<PublishDiagnosticsParams> publishes = getClientRequests("publishDiagnostics");
			assertFalse(publishes.isEmpty(), "Expected at least one publishDiagnostics call after didOpen");
			PublishDiagnosticsParams last = publishes.get(publishes.size() - 1);
			assertTrue(last.getDiagnostics().isEmpty(),
					"Expected m = n to resolve correctly, got: " + last.getDiagnostics());
		} finally {
			manager.didClose(uri);
		}
	}

	/**
	 * The residual gap the full-demotion fix left open (documented, unfixed, on issue #3978): a method
	 * declared after a var-dependent field couldn't see it, since fully demoting the field left it a
	 * {@code __run__}-local rather than a field. Splitting instead of fully demoting closes this -
	 * {@code m} is now a real field (default-initialized until its assignment runs), so {@code useM()}
	 * can see it.
	 */
	@Test
	public void testFieldDependingOnAVarIsVisibleToALaterDeclaredMethod() throws Exception {
		IProject project = importProjectOnce("maven/salut-java11", "foo.bar-salut-java11");
		String uri = project.getLocationURI().toString() + "/VarFieldDependencyMethodVisibility.jsh";

		JshDocumentManager manager = new JshDocumentManager();
		manager.setClientConnection(new JavaClientConnection(client));
		try {
			String content = "var n = 2;\nint m = n;\nint useM() { return m; }\n";
			manager.didOpen(uri, content);

			List<PublishDiagnosticsParams> publishes = getClientRequests("publishDiagnostics");
			assertFalse(publishes.isEmpty(), "Expected at least one publishDiagnostics call after didOpen");
			PublishDiagnosticsParams last = publishes.get(publishes.size() - 1);
			assertTrue(last.getDiagnostics().isEmpty(),
					"Expected useM() to resolve the split field m, got: " + last.getDiagnostics());
		} finally {
			manager.didClose(uri);
		}
	}

	/**
	 * Regression test for the scope-widening fix that replaced v1's whole-buffer-as-one-method-body
	 * wrapping with per-chunk classification ({@link JshSnippetSplitter}/{@link
	 * JshSnippetClassifier}): a realistic script with imports and a helper method interleaved with
	 * statements - the exact shape that produced a wall of spurious syntax errors under v1, since
	 * import declarations and free-standing method declarations are both illegal directly inside a
	 * method body - must now produce zero diagnostics.
	 * <p>
	 * Deliberately uses {@code org.apache.commons.lang3.StringUtils} and {@code Arrays.asList(...)}
	 * rather than e.g. {@code java.time.LocalDate} or {@code List.of(...)} - this test project's
	 * configured JRE/compliance level doesn't resolve those (confirmed independently of any .jsh
	 * machinery, via a plain non-.jsh compilation unit hitting the same "cannot be resolved" errors)
	 * - a pre-existing fixture limitation, not something this test is trying to exercise.
	 */
	@Test
	public void testRealisticScriptWithImportsAndMethodProducesNoSpuriousDiagnostics() throws Exception {
		IProject project = importProjectOnce("maven/salut", "foo.bar-salut");
		String uri = project.getLocationURI().toString() + "/Realistic.jsh";

		JshDocumentManager manager = new JshDocumentManager();
		manager.setClientConnection(new JavaClientConnection(client));
		try {
			// org.apache.commons.lang3.StringUtils isn't covered by any default import, so it
			// genuinely needs this explicit import to resolve.
			String content = "import org.apache.commons.lang3.StringUtils;\n"
					+ "import java.util.Arrays;\n"
					+ "import java.util.List;\n"
					+ "\n"
					+ "String greeting = \"Hello from JShell!\";\n"
					+ "List<String> items = Arrays.asList(\"Apple\", \"Banana\", \"Cherry\");\n"
					+ "\n"
					+ "void printSummary(String msg, List<String> list) {\n"
					+ "    System.out.println(StringUtils.upperCase(msg));\n"
					+ "    for (String item : list) {\n"
					+ "        System.out.println(\" - \" + item);\n"
					+ "    }\n"
					+ "}\n"
					+ "\n"
					+ "printSummary(greeting, items);\n";
			manager.didOpen(uri, content);

			List<PublishDiagnosticsParams> publishes = getClientRequests("publishDiagnostics");
			assertFalse(publishes.isEmpty(), "Expected at least one publishDiagnostics call after didOpen");
			PublishDiagnosticsParams last = publishes.get(publishes.size() - 1);
			assertTrue(last.getDiagnostics().isEmpty(),
					"Expected no diagnostics for a realistic script with imports/a method/statements, got: " + last.getDiagnostics());
		} finally {
			manager.didClose(uri);
		}
	}

	/**
	 * Characterization test for a known, real gap found while adding Phase 8 coverage - tracked on
	 * https://github.com/eclipse-jdtls/eclipse.jdt.ls/issues/3973, not yet understood well enough to
	 * fix: a genuine, unambiguous syntax error (unterminated string literal) present on the very
	 * first {@code didOpen} of a `.jsh` document produces <b>no diagnostic at all</b>. Confirmed this
	 * isn't the offset-translation/filtering logic dropping a found problem - the exact same
	 * {@code CoreASTProvider.getInstance().getAST(cu, WAIT_YES, ...)} call, re-run moments later
	 * against the identical working copy, does find the problem (plus a harmless, separately
	 * surprising one: every `.jsh` file's generated header always triggers "the import
	 * java.util.prefs cannot be resolved", filtered out only because it lands inside the header).
	 * This smells like a JDT-internal timing/caching quirk specific to the very first reconcile of a
	 * freshly created working copy, not a bug in this wrapper's own logic - needs more investigation
	 * before attempting a fix. If this test starts failing because a real diagnostic now comes
	 * through, that's progress - update/remove this test and the linked plan note accordingly.
	 */
	@Test
	public void testDiagnosticForUnterminatedStringIsKnownToBeMissingOnFirstOpen() throws Exception {
		IProject project = importProjectOnce("maven/salut", "foo.bar-salut");
		String uri = project.getLocationURI().toString() + "/IncompleteStatement.jsh";

		JshDocumentManager manager = new JshDocumentManager();
		manager.setClientConnection(new JavaClientConnection(client));
		try {
			// Missing the closing quote - a real, unambiguous syntax error - but see the javadoc
			// above: this currently produces no diagnostic at all on first open.
			manager.didOpen(uri, "String s = \"abc");

			List<PublishDiagnosticsParams> publishes = getClientRequests("publishDiagnostics");
			assertFalse(publishes.isEmpty(), "Expected at least one publishDiagnostics call after didOpen");
			PublishDiagnosticsParams last = publishes.get(publishes.size() - 1);
			assertTrue(last.getDiagnostics().isEmpty(),
					"Known gap (see javadoc): the unterminated string literal's diagnostic is currently lost on first open");
		} finally {
			manager.didClose(uri);
		}
	}

	@Test
	public void testDiagnosticsClearedOnClose() throws Exception {
		IProject project = importProjectOnce("maven/salut", "foo.bar-salut");
		String uri = project.getLocationURI().toString() + "/ClearedOnClose.jsh";

		JshDocumentManager manager = new JshDocumentManager();
		manager.setClientConnection(new JavaClientConnection(client));
		manager.didOpen(uri, "int x = undefinedVariable;");
		assertFalse(getClientRequests("publishDiagnostics").isEmpty());

		manager.didClose(uri);

		List<PublishDiagnosticsParams> publishes = getClientRequests("publishDiagnostics");
		PublishDiagnosticsParams last = publishes.get(publishes.size() - 1);
		assertEquals(uri, last.getUri());
		assertTrue(last.getDiagnostics().isEmpty(), "Closing a .jsh document should clear its diagnostics");
	}

}
