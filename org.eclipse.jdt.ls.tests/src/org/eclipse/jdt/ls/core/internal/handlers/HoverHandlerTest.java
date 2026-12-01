/*******************************************************************************
 * Copyright (c) 2016-2026 Red Hat Inc. and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package org.eclipse.jdt.ls.core.internal.handlers;

import static org.eclipse.jdt.ls.core.internal.JsonMessageHelper.getParams;
import static org.eclipse.jdt.ls.core.internal.WorkspaceHelper.getProject;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.net.URI;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.IClassFile;
import org.eclipse.jdt.core.IClasspathAttribute;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.manipulation.CoreASTProvider;
import org.eclipse.jdt.internal.core.JavaModelManager;
import org.eclipse.jdt.internal.core.search.processing.IJob;
import org.eclipse.jdt.ls.core.internal.ClassFileUtil;
import org.eclipse.jdt.ls.core.internal.DependencyUtil;
import org.eclipse.jdt.ls.core.internal.JDTUtils;
import org.eclipse.jdt.ls.core.internal.JavaLanguageServerPlugin;
import org.eclipse.jdt.ls.core.internal.ResourceUtils;
import org.eclipse.jdt.ls.core.internal.javadoc.HtmlToMarkdownConverter;
import org.eclipse.jdt.ls.core.internal.WorkspaceHelper;
import org.eclipse.jdt.ls.core.internal.managers.AbstractProjectsManagerBasedTest;
import org.eclipse.jdt.ls.core.internal.preferences.PreferenceManager;
import org.eclipse.jdt.ls.core.internal.preferences.Preferences;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.FindReplaceDocumentAdapter;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.IRegion;
import org.eclipse.lsp4j.Hover;
import org.eclipse.lsp4j.MarkedString;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentPositionParams;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * @author Fred Bricon
 */
public class HoverHandlerTest extends AbstractProjectsManagerBasedTest {

	private static String HOVER_TEMPLATE = """
			{
			    "id": "1",
			    "method": "textDocument/hover",
			    "params": {
			        "textDocument": {
			            "uri": "${file}"
			        },
			        "position": {
			            "line": ${line},
			            "character": ${char}
			        }
			    },
			    "jsonrpc": "2.0"
			}""";

	private HoverHandler handler;

	private IProject project;

	private IPackageFragmentRoot sourceFolder;

	private PreferenceManager preferenceManager;

	@BeforeEach
	public void setup() throws Exception {
		importProjects("eclipse/hello");
		project = WorkspaceHelper.getProject("hello");
		IJavaProject javaProject = JavaCore.create(project);
		sourceFolder = javaProject.getPackageFragmentRoot(javaProject.getProject().getFolder("src"));
		preferenceManager = mock(PreferenceManager.class);
		when(preferenceManager.getPreferences()).thenReturn(new Preferences());
		handler = new HoverHandler(preferenceManager);
	}

	@Test
	public void testHover() throws Exception {
		//given
		//Hovers on the System.out
		String payload = createHoverRequest("src/java/Foo.java", 5, 15);
		TextDocumentPositionParams position = getParams(payload);

		//when
		Hover hover = handler.hover(position, monitor);

		//then
		assertNotNull(hover);
		assertNotNull(hover.getContents());
		MarkedString signature = hover.getContents().getLeft().get(0).getRight();
		assertEquals("java", signature.getLanguage(), "Unexpected hover " + signature);
		assertEquals("java.Foo", signature.getValue(), "Unexpected hover " + signature);
		String doc = hover.getContents().getLeft().get(1).getLeft();
		assertEquals("This is foo", doc, "Unexpected hover " + doc);
	}

	/**
	 * Keeps the indexer busy until the returned latch is released: a search
	 * with WAIT_UNTIL_READY_TO_SEARCH waits for it.
	 */
	private static CountDownLatch keepIndexerBusy() throws InterruptedException {
		CountDownLatch running = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		JavaModelManager.getIndexManager().request(new IJob() {

			@Override
			public boolean belongsTo(String jobFamily) {
				return false;
			}

			@Override
			public void cancel() {
				release.countDown();
			}

			@Override
			public void ensureReadyToRun() {
				// nothing to prepare
			}

			@Override
			public boolean execute(IProgressMonitor progressMonitor) {
				running.countDown();
				try {
					release.await(60, TimeUnit.SECONDS);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
				return true;
			}

			@Override
			public String getJobFamily() {
				return "HoverHandlerTest";
			}
		});
		boolean started = false;
		try {
			started = running.await(30, TimeUnit.SECONDS);
		} finally {
			if (!started) {
				// the caller never gets the latch: do not leave the job blocking the indexer
				release.countDown();
			}
		}
		assertTrue(started, "The blocking indexer job did not start");
		return release;
	}

	/**
	 * Hovers while the indexer is busy, and fails if the hover waits for it.
	 */
	private Hover hoverWhileIndexing(TextDocumentPositionParams position) throws Exception {
		CountDownLatch release = keepIndexerBusy();
		try {
			return CompletableFuture.supplyAsync(() -> handler.hover(position, monitor)).get(10, TimeUnit.SECONDS);
		} finally {
			release.countDown();
		}
	}

	private String getTitleHoverWhileIndexing(ICompilationUnit cu, int line, int character) throws Exception {
		Hover hover = hoverWhileIndexing(getParams(createHoverRequest(cu, line, character)));
		assertNotNull(hover);
		assertFalse(hover.getContents().getLeft().isEmpty(), "Unexpected empty hover");
		return hover.getContents().getLeft().get(0).getRight().getValue();
	}

	@Test
	public void testHoverOnResolvedTypeDoesNotWaitForIndexing() throws Exception {
		// Hovers on String in main(String[] args)
		Hover hover = hoverWhileIndexing(getParams(createHoverRequest("src/java/Foo.java", 7, 26)));
		assertNotNull(hover);
		MarkedString signature = hover.getContents().getLeft().get(0).getRight();
		assertEquals("java.lang.String", signature.getValue(), "Unexpected hover " + signature);
	}

	@Test
	public void testHoverOnGenericAndNestedTypesDoesNotWaitForIndexing() throws Exception {
		IPackageFragment pack = sourceFolder.createPackageFragment("hover", false, null);
		//@formatter:off
		String content = "package hover;\n"
				+ "public class Outer {\n"
				+ "	static class Inner {}\n"
				+ "	java.util.List<String> list;\n"
				+ "	java.util.Map.Entry<String, Integer> entry;\n"
				+ "	Inner inner;\n"
				+ "}\n";
		//@formatter:on
		ICompilationUnit cu = pack.createCompilationUnit("Outer.java", content, false, null);
		assertEquals("java.util.List<String>", getTitleHoverWhileIndexing(cu, 3, 12));
		assertEquals("java.util.Map.Entry<String, Integer>", getTitleHoverWhileIndexing(cu, 4, 17));
		assertEquals("hover.Outer.Inner", getTitleHoverWhileIndexing(cu, 5, 3));
	}

	/**
	 * The search finds no reference to a type that is only inferred, so the hover
	 * on such a var used to be empty.
	 */
	@Test
	public void testHoverOnVarWithInferredTypeNotInFile() throws Exception {
		importProjects("eclipse/java11");
		project = WorkspaceHelper.getProject("java11");
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragment pack = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java")).createPackageFragment("hover", false, null);
		//@formatter:off
		String content = "package hover;\n"
				+ "public class Chars {\n"
				+ "	void chars() {\n"
				+ "		var chars = \"a\".chars();\n"
				+ "	}\n"
				+ "}\n";
		//@formatter:on
		ICompilationUnit cu = pack.createCompilationUnit("Chars.java", content, false, null);
		assertEquals("java.util.stream.IntStream", getTitleHover(cu, 3, 3));
	}

	/**
	 * A hover in a unit other than the active one neither waits for the indexer
	 * nor replaces the shared AST of the active unit.
	 */
	@Test
	public void testHoverInActiveAndNonActiveUnits() throws Exception {
		IPackageFragment pack = sourceFolder.createPackageFragment("hover", false, null);
		ICompilationUnit active = pack.createCompilationUnit("Active.java", "package hover;\npublic class Active {\n	Other other;\n}\n", false, null);
		ICompilationUnit other = pack.createCompilationUnit("Other.java", "package hover;\npublic class Other {\n	Active active;\n}\n", false, null);
		CoreASTProvider astProvider = CoreASTProvider.getInstance();
		try {
			astProvider.setActiveJavaElement(active);
			CompilationUnit ast = astProvider.getAST(active, CoreASTProvider.WAIT_YES, monitor);
			assertNotNull(ast);
			assertEquals("hover.Active", getTitleHoverWhileIndexing(other, 2, 3));
			assertSame(ast, astProvider.getCachedAST());
			assertEquals("hover.Other", getTitleHoverWhileIndexing(active, 2, 3));
			assertSame(ast, astProvider.getCachedAST());
		} finally {
			astProvider.setActiveJavaElement(null);
			astProvider.disposeAST();
		}
	}

	@Test
	public void testHoverStandalone() throws Exception {
		//given
		//Hovers on the System.out
		URI standalone = Paths.get("projects", "maven", "salut", "src", "main", "java", "java", "Foo.java").toUri();
		String payload = createHoverRequest(standalone, 10, 71);
		TextDocumentPositionParams position = getParams(payload);

		//when
		Hover hover = handler.hover(position, monitor);

		//then
		assertNotNull(hover);
		assertNotNull(hover.getContents());
		MarkedString signature = hover.getContents().getLeft().get(0).getRight();
		assertEquals("java", signature.getLanguage(), "Unexpected hover " + signature);
		assertEquals("java.Foo", signature.getValue(), "Unexpected hover " + signature);
		String doc = hover.getContents().getLeft().get(1).getLeft();
		assertEquals("This is foo", doc, "Unexpected hover " + doc);
	}

	@Test
	public void testHoverPackage() throws Exception {
		// given
		// Hovers on the java.internal package
		String payload = createHoverRequest("src/java/Baz.java", 2, 16);
		TextDocumentPositionParams position = getParams(payload);

		// when
		Hover hover = handler.hover(position, monitor);

		// then
		assertNotNull(hover);
		String signature = hover.getContents().getLeft().get(0).getRight().getValue();//
		assertEquals("java.internal", signature, "Unexpected signature ");
		String result = hover.getContents().getLeft().get(1).getLeft();//
		assertEquals("this is a **bold** package!", result, "Unexpected hover ");
	}

	@Test
	public void testEmptyHover() throws Exception {
		//given
		//Hovers on the System.out
		URI standalone = Paths.get("projects", "maven", "salut", "src", "main", "java", "java", "Foo.java").toUri();
		String payload = createHoverRequest(standalone, 1, 2);
		TextDocumentPositionParams position = getParams(payload);

		//when
		Hover hover = handler.hover(position, monitor);

		//then
		assertNotNull(hover);
		assertNotNull(hover.getContents());
		assertEquals(1, hover.getContents().getLeft().size());
		assertEquals("", hover.getContents().getLeft().get(0).getLeft(), "Should find empty hover for " + payload);
	}

	@Test
	public void testMissingUnit() throws Exception {
		URI uri = Paths.get("projects", "maven", "salut", "src", "main", "java", "java", "Missing.java").toUri();
		String payload = createHoverRequest(uri, 0, 0);
		TextDocumentPositionParams position = getParams(payload);

		//when
		Hover hover = handler.hover(position, monitor);

		//then
		assertNotNull(hover);
		assertNotNull(hover.getContents());
		assertEquals(1, hover.getContents().getLeft().size());
		assertEquals("", hover.getContents().getLeft().get(0).getLeft(), "Should find empty hover for " + payload);
	}

	@Test
	public void testInvalidJavadoc() throws Exception {
		importProjects("maven/aspose");
		IProject project = null;
		ICompilationUnit unit = null;
		try {
			project = ResourcesPlugin.getWorkspace().getRoot().getProject("aspose-aspose");
			IJavaProject javaProject = JavaCore.create(project);
			IType type = javaProject.findType("org.sample.TestJavadoc");
			unit = type.getCompilationUnit();
			unit.becomeWorkingCopy(null);
			String uri = JDTUtils.toURI(unit);
			TextDocumentIdentifier textDocument = new TextDocumentIdentifier(uri);
			TextDocumentPositionParams position = new TextDocumentPositionParams(textDocument, new Position(8, 24));
			Hover hover = handler.hover(position, monitor);
			assertNotNull(hover);
			assertNotNull(hover.getContents());
			assertEquals(2, hover.getContents().getLeft().size());
			assertEquals("com.aspose.words.Document.Document(String fileName) throws Exception", hover.getContents().getLeft().get(0).getRight().getValue());
			String source = hover.getContents().getLeft().get(1).getLeft();
			String prefix = "Source: *[aspose-words-15.12.0-jdk16.jar](jdt://contents/aspose-words-15.12.0-jdk16.jar/com.aspose.words/Document.class?";
			assertTrue(source.startsWith(prefix), "Unexpected Source from " + source);
			assertFalse(source.substring(prefix.length()).contains("("), "Source URL is not sanitized: " + source);
		} finally {
			if (unit != null) {
				unit.discardWorkingCopy();
			}
		}
	}

	String createHoverRequest(String file, int line, int kar) {
		URI uri = project.getFile(file).getRawLocationURI();
		return createHoverRequest(uri, line, kar);
	}

	String createHoverRequest(ICompilationUnit cu, int line, int kar) {
		URI uri = cu.getResource().getRawLocationURI();
		return createHoverRequest(uri, line, kar);
	}

	public static String createHoverRequest(URI file, int line, int kar) {
		String fileURI = ResourceUtils.fixURI(file);
		return HOVER_TEMPLATE.replace("${file}", fileURI)
				.replace("${line}", String.valueOf(line))
				.replace("${char}", String.valueOf(kar));
	}

	@Test
	public void testHoverVariable() throws Exception {
		//given
		//Hover on args parameter
		String argParam = createHoverRequest("src/java/Foo.java", 7, 37);
		TextDocumentPositionParams position = getParams(argParam);

		//when
		Hover hover = handler.hover(position, monitor);

		//then
		assertNotNull(hover);
		assertNotNull(hover.getContents());
		MarkedString signature = hover.getContents().getLeft().get(0).getRight();
		assertEquals("java", signature.getLanguage(), "Unexpected hover " + signature);
		assertEquals("String[] args - java.Foo.main(String[])", signature.getValue(), "Unexpected hover " + signature);
	}

	@Test
	public void testHoverMethod() throws Exception {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);
		StringBuilder buf = new StringBuilder();
		buf.append("package test1;\n");
		buf.append("import java.util.Vector;\n");
		buf.append("public class E {\n");
		buf.append("   public int foo(String s) { }\n");
		buf.append("   public static void foo2(String s, String s2) { }\n");
		buf.append("}\n");
		ICompilationUnit cu = pack1.createCompilationUnit("E.java", buf.toString(), false, null);

		assertEquals("int test1.E.foo(String s)", getTitleHover(cu, 3, 15));
		assertEquals("void test1.E.foo2(String s, String s2)", getTitleHover(cu, 4, 24));
	}

	@Test
	public void testHoverTypeParameters() throws Exception {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);
		StringBuilder buf = new StringBuilder();
		buf.append("package test1;\n");
		buf.append("import java.util.Vector;\n");
		buf.append("public class E<T> {\n");
		buf.append("   public T foo(T s) { }\n");
		buf.append("   public <U> U bar(U s) { }\n");
		buf.append("}\n");
		ICompilationUnit cu = pack1.createCompilationUnit("E.java", buf.toString(), false, null);

		assertEquals("T", getTitleHover(cu, 3, 10));
		assertEquals("T test1.E.foo(T s)", getTitleHover(cu, 3, 13));
		assertEquals("<U> U test1.E.bar(U s)", getTitleHover(cu, 4, 17));
	}

	@Test
	public void testHoverInheritedJavadoc() throws Exception {
		// given
		// Hovers on the overriding foo()
		String payload = createHoverRequest("src/java/Bar.java", 22, 19);
		TextDocumentPositionParams position = getParams(payload);

		// when
		Hover hover = handler.hover(position, monitor);

		// then
		assertNotNull(hover);
		String result = hover.getContents().getLeft().get(1).getLeft();//
		result = ResourceUtils.dos2Unix(result);
		// @formatter:off
		String expected = """
				This method comes from Foo\s\s
				**Overrides:** foo(...) in Foo

				* **Parameters:**
				  * **input** an input String""";
		// @formatter:on
		assertEquals(expected, result, "Unexpected hover ");
	}

	@Test
	public void testHoverOverNullElement() throws Exception {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);
		StringBuilder buf = new StringBuilder();
		buf.append("package test1;\n");
		buf.append("import javax.xml.bind.Binder;\n");
		buf.append("public class E {}\n");
		ICompilationUnit cu = pack1.createCompilationUnit("E.java", buf.toString(), false, null);
		Hover hover = getHover(cu, 1, 8);
		assertNotNull(hover);
		assertEquals(2, hover.getContents().getLeft().size());
		assertEquals("javax", hover.getContents().getLeft().get(0).getRight().getValue(), "Unexpected hover ");
	}

	@Test
	public void testHoverOnPackageWithJavadoc() throws Exception {
		importProjects("maven/salut2");
		project = WorkspaceHelper.getProject("foo.bar-salut2");
		handler = new HoverHandler(preferenceManager);
		//given
		//Hovers on the org.apache.commons import
		String payload = createHoverRequest("src/main/java/foo/Bar.java", 2, 22);
		TextDocumentPositionParams position = getParams(payload);

		//when
		Hover hover = handler.hover(position, monitor);
		assertNotNull(hover);
		String result = hover.getContents().getLeft().get(0).getRight().getValue();//
		assertEquals("org.apache.commons", result, "Unexpected hover ");

		String source = hover.getContents().getLeft().get(1).getLeft();
		//Package source should have no link
		assertEquals("Source: *commons-cli-1.4.jar*", source, "Unexpected source");

		assertEquals(0, logListener.getErrors().size(), logListener.getErrors().toString());
	}

	@Test
	public void testHoverThrowable() throws Exception {
		String uriString = ClassFileUtil.getURI(project, "java.lang.Exception");
		IClassFile classFile = JDTUtils.resolveClassFile(uriString);
		String contents = JavaLanguageServerPlugin.getContentProviderManager().getSource(classFile, monitor);
		IDocument document = new Document(contents);
		IRegion region = new FindReplaceDocumentAdapter(document).find(0, "Throwable", true, false, false, false);
		int offset = region.getOffset();
		int line = document.getLineOfOffset(offset);
		int character = offset - document.getLineOffset(line);
		TextDocumentIdentifier textDocument = new TextDocumentIdentifier(uriString);
		Position position = new Position(line, character);
		TextDocumentPositionParams params = new TextDocumentPositionParams(textDocument, position);
		Hover hover = handler.hover(params, monitor);
		assertNotNull(hover);
		assertFalse(hover.getContents().getLeft().isEmpty(), "Unexpected hover ");
	}

	@Test
	public void testHoverUnresolvedType() throws Exception {
		importProjects("eclipse/unresolvedtype");
		project = WorkspaceHelper.getProject("unresolvedtype");
		handler = new HoverHandler(preferenceManager);
		//given
		//Hovers on the IFoo
		String payload = createHoverRequest("src/pckg/Foo.java", 2, 31);
		TextDocumentPositionParams position = getParams(payload);

		// when
		Hover hover = handler.hover(position, monitor);
		assertNotNull(hover);
		assertTrue(hover.getContents().getLeft().isEmpty(), "Unexpected hover ");
	}

	/**
	 * The binding check never reports an unresolved type as resolved: the hover
	 * still uses the search, so it waits for the indexer and shows nothing.
	 */
	@Test
	public void testHoverUnresolvedTypeStillUsesTheSearch() throws Exception {
		importProjects("eclipse/unresolvedtype");
		project = WorkspaceHelper.getProject("unresolvedtype");
		handler = new HoverHandler(preferenceManager);
		TextDocumentPositionParams position = getParams(createHoverRequest("src/pckg/Foo.java", 2, 31));
		CountDownLatch release = keepIndexerBusy();
		try {
			CompletableFuture<Hover> hover = CompletableFuture.supplyAsync(() -> handler.hover(position, monitor));
			Thread.sleep(500);
			assertFalse(hover.isDone(), "an unresolved type must not be answered from the AST");
			release.countDown();
			Hover result = hover.get(30, TimeUnit.SECONDS);
			assertNotNull(result);
			assertTrue(result.getContents().getLeft().isEmpty(), "Unexpected hover " + result.getContents());
		} finally {
			release.countDown();
		}
	}

	@Test
	public void testHoverWithAttachedJavadoc() throws Exception {
		File commonPrimitivesJdoc = DependencyUtil.getJavadoc("commons-primitives", "commons-primitives", "1.0");
		assertNotNull(commonPrimitivesJdoc, "Unable to locate  commons-primitives-1.0-javadoc.jar");

		importProjects("maven/attached-javadoc");
		project = WorkspaceHelper.getProject("foo.bar-attached-javadoc");
		handler = new HoverHandler(preferenceManager);
		//given
		//Hovers on org.apache.commons.collections.primitives.ShortCollections which has no source but an attached javadoc
		String payload = createHoverRequest("src/main/java/org/sample/Bar.java", 2, 56);
		TextDocumentPositionParams position = getParams(payload);

		// when
		Hover hover = handler.hover(position, monitor);
		assertNotNull(hover, "Hover is null");
		assertEquals(3, hover.getContents().getLeft().size(), "Unexpected hover contents:\n" + hover.getContents());
		Either<String, MarkedString> javadoc = hover.getContents().getLeft().get(1);
		String content = null;
		assertTrue(javadoc != null && javadoc.getLeft() != null && (content = javadoc.getLeft()) != null, "javadoc has null content");
		assertTrue(content.contains("This class consists exclusively of static methods that operate on or\nreturn ShortCollections"), "Unexpected hover :\n" + content);
		assertTrue(content.contains("**Author:**"), "Unexpected hover :\n" + content);
	}

	@Test
	public void testHoverOnJavadocWithValueTag() throws Exception {
		importProjects("maven/salut");
		project = WorkspaceHelper.getProject("foo.bar-salut");
		handler = new HoverHandler(preferenceManager);
		//given
		String payload = createHoverRequest("src/main/java/java/Foo2.java", 12, 30);
		TextDocumentPositionParams position = getParams(payload);

		// when
		Hover hover = handler.hover(position, monitor);
		assertNotNull(hover, "Hover is null");
		assertEquals(3, hover.getContents().getLeft().size(), "Unexpected hover contents:\n" + hover.getContents());
		Either<String, MarkedString> javadoc = hover.getContents().getLeft().get(1);
		String content = null;
		assertTrue(javadoc != null && javadoc.getLeft() != null && (content = javadoc.getLeft()) != null, "javadoc has null content");
		assertMatches("\\[\"SimpleStringData\"\\]\\(file:/.*/salut/src/main/java/java/Foo2.java#13\\) is a simple String", content);
	}

	@Test
	public void testHoverOnJavadocWithLinkToMethodInClass() throws Exception {
		importProjects("maven/salut");
		project = WorkspaceHelper.getProject("foo.bar-salut");
		handler = new HoverHandler(preferenceManager);
		//given
		String payload = createHoverRequest("src/main/java/java/Foo2.java", 18, 25);
		TextDocumentPositionParams position = getParams(payload);

		// when
		Hover hover = handler.hover(position, monitor);
		assertNotNull(hover, "Hover is null");
		assertEquals(3, hover.getContents().getLeft().size(), "Unexpected hover contents:\n" + hover.getContents());
		Either<String, MarkedString> javadoc = hover.getContents().getLeft().get(1);
		String content = null;
		assertTrue(javadoc != null && javadoc.getLeft() != null && (content = javadoc.getLeft()) != null, "javadoc has null content");
		assertMatches("\\[newMethodBeingLinkedToo\\]\\(file:/.*/salut/src/main/java/java/Foo2.java#23\\)", content);
	}

	@Test
	public void testHoverOnJavadocWithLinkToMethodInOtherClass() throws Exception {
		importProjects("maven/salut");
		project = WorkspaceHelper.getProject("foo.bar-salut");
		handler = new HoverHandler(preferenceManager);

		//given
		String payload = createHoverRequest("src/main/java/java/Foo2.java", 29, 25);
		TextDocumentPositionParams position = getParams(payload);

		// when
		Hover hover = handler.hover(position, monitor);
		assertNotNull(hover, "Hover is null");
		assertEquals(3, hover.getContents().getLeft().size(), "Unexpected hover contents:\n" + hover.getContents());
		Either<String, MarkedString> javadoc = hover.getContents().getLeft().get(1);
		String content = null;
		assertTrue(javadoc != null && javadoc.getLeft() != null && (content = javadoc.getLeft()) != null, "javadoc has null content");
		assertMatches("\\[Foo.linkedFromFoo2\\(\\)\\]\\(file:/.*/salut/src/main/java/java/Foo.java#14\\)", content);

		String source = hover.getContents().getLeft().get(2).getLeft();
		//Project source should link to project file
		assertMatches("Source: \\*\\[foo.bar-salut\\]\\(file:/.*/salut/src/main/java/java/Foo2.java#30\\)\\*", source);

	}

	@Test
	public void testHoverOnJavadocWithMultipleDifferentTypesOfTags() throws Exception {
		importProjects("maven/salut");
		project = WorkspaceHelper.getProject("foo.bar-salut");
		handler = new HoverHandler(preferenceManager);
		//given
		String payload = createHoverRequest("src/main/java/java/Foo2.java", 44, 25);
		TextDocumentPositionParams position = getParams(payload);

		// when
		Hover hover = handler.hover(position, monitor);
		assertNotNull(hover, "Hover is null");
		assertEquals(3, hover.getContents().getLeft().size(), "Unexpected hover contents:\n" + hover.getContents());
		Either<String, MarkedString> javadoc = hover.getContents().getLeft().get(1);
		String content = null;
		assertTrue(javadoc != null && javadoc.getLeft() != null && (content = javadoc.getLeft()) != null, "javadoc has null content");

		//@formatter:off
		String expectedJavadoc =
				"""
			This Javadoc contains a link to \\[newMethodBeingLinkedToo\\]\\(file:/.*/salut/src/main/java/java/Foo2.java#23\\)

			\\* \\*\\*Parameters:\\*\\*
			  \\* \\*\\*someString\\*\\* the string to enter
			\\* \\*\\*Returns:\\*\\*
			  \\* String
			\\* \\*\\*Throws:\\*\\*
			  \\* \\[IOException\\]\\(jdt:/.*\\)
			\\* \\*\\*Since:\\*\\*
			  \\* 0.0.1
			\\* \\*\\*Version:\\*\\*
			  \\* 0.0.1
			\\* \\*\\*Author:\\*\\*
			  \\* jpinkney
			\\* \\*\\*See Also:\\*\\*
			  \\* \\[Online docs for java\\]\\(https://docs.oracle.com/javase/7/docs/api/\\)
			\\* \\*\\*API Note:\\*\\*
			  \\* This is a note""";


		//@formatter:on
		assertMatches(expectedJavadoc, ResourceUtils.dos2Unix(content));
	}

	@Test
	public void testHoverWhenLinkDoesNotExist() throws Exception {
		importProjects("maven/salut");
		project = WorkspaceHelper.getProject("foo.bar-salut");
		handler = new HoverHandler(preferenceManager);

		//given
		String payload = createHoverRequest("src/main/java/java/Foo2.java", 51, 26);
		TextDocumentPositionParams position = getParams(payload);

		// when
		Hover hover = handler.hover(position, monitor);
		assertNotNull(hover, "Hover is null");
		assertEquals(3, hover.getContents().getLeft().size(), "Unexpected hover contents:\n" + hover.getContents());
		Either<String, MarkedString> javadoc = hover.getContents().getLeft().get(1);
		String content = null;
		assertTrue(javadoc != null && javadoc.getLeft() != null && (content = javadoc.getLeft()) != null, "javadoc has null content");
		assertMatches("This link doesnt work LinkToSomethingNotFound", content);
	}

	@Test
	public void testHoverJavadocWithExtraTags() throws Exception {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);
		String content = """
				package test1;
				/**
				 * Some text.
				 *
				 * @uses java.sql.Driver
				 *
				 * @moduleGraph
				 * @since 9
				 */
				public class Meh {}
				""";
		//@formatter:on
		ICompilationUnit cu = pack1.createCompilationUnit("Meh.java", content, false, null);
		Hover hover = getHover(cu, 9, 15);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		//@formatter:off
		String expectedJavadoc = """
			Some text.

			* **Since:**
			  * 9
			* **Uses:**
			  * java.sql.Driver
			* **@moduleGraph**""";
		//@formatter:on
		String actual = hover.getContents().getLeft().get(1).getLeft();
		actual = ResourceUtils.dos2Unix(actual);
		assertEquals(expectedJavadoc, actual, "Unexpected hover ");
	}

	/**
	 * A simple program.
	 * {@snippet :
	 * class HelloWorld {
	 * 	public static void main(String... args) {
	 * 		System.out.println("Hello World!");      // @highlight substring="println"
	 * 	}
	 * }
	 * }
	 */
	@Test
	public void testHoverJavadocSnippet() throws Exception {
		String name = "java18";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test1", false, null);
		StringBuilder buf = new StringBuilder();
		//@formatter:off
		buf.append("""
			package test1;
			/**
			 * A simple program.
			 * {@snippet :
			 * class HelloWorld {
			 *     public static void main(String... args) {
			 *         System.out.println("Hello World!");    // @highlight substring="println"
			 *     }
			 * }
			 * }
			 */
			public class Test {
			}
			""");
		//@formatter:on
		ICompilationUnit cu = pack1.createCompilationUnit("Test.java", buf.toString(), false, null);
		Hover hover = getHover(cu, 11, 15);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		//@formatter:off
		String expectedJavadoc = """
			A simple program.

			class HelloWorld { \s
			public static void main(String... args) { \s
			System.out.**println**("Hello World!"); \s
			}\s\s
			} \s
			 \s
			""";
		//@formatter:on
		String actual = hover.getContents().getLeft().get(1).getLeft();
		actual = ResourceUtils.dos2Unix(actual);
		assertEquals(expectedJavadoc, actual, "Unexpected hover ");
	}

	@Test
	public void testHoverJavadocSnippet2() throws Exception {
		String name = "java18";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test1", false, null);
		StringBuilder buf = new StringBuilder();
		//@formatter:off
		buf.append("""
			package test1;
			/**
			 * A simple program.
			 * {@snippet :
			 *   int x = 1;
			 * }
			 */
			public class Test {
			}
			""");
		//@formatter:on
		ICompilationUnit cu = pack1.createCompilationUnit("Test.java", buf.toString(), false, null);
		Hover hover = getHover(cu, 7, 15);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		//@formatter:off
		String expectedJavadoc = """
			A simple program.

			int x = 1;\s\s
			 \s
			""";
		//@formatter:on
		String actual = hover.getContents().getLeft().get(1).getLeft();
		actual = ResourceUtils.dos2Unix(actual);
		assertEquals(expectedJavadoc, actual, "Unexpected hover ");
	}

	@Test
	public void testHoverJavadocLinkPlain() throws Exception {
		String name = "java18";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test1", false, null);
		StringBuilder buf = new StringBuilder();
		//@formatter:off
		buf.append("""
			package test1;
			/**
			 * <h4><a id="special_cases_constructor">Special cases</a></h4>
			 * A simple mention of {@linkplain ##special_cases_constructor Special Cases}.
			 * <p> A link to {@linkplain String}
			 */
			public class Test {
			}
			""");
		//@formatter:on
		ICompilationUnit cu = pack1.createCompilationUnit("Test.java", buf.toString(), false, null);
		Hover hover = getHover(cu, 6, 15);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		//@formatter:off
		String expectedJavadoc = """
			#### Special cases

			A simple mention of Special Cases.

			A link to [String](jdt://contents/rtstubs.jar/java.lang/String.class)""";
		//@formatter:on

		String actual = hover.getContents().getLeft().get(1).getLeft();

		// remove everything after the first .class in links, till the first closing parenthesis
		// so [String](jdt://contents/rtstubs.jar/java.lang/String.class?=...) would be converted to [String](jdt://contents/rtstubs.jar/java.lang/String.class)
		actual = actual.replaceAll("(\\]\\(jdt://[^\\)]*?\\.class)[^\\)]*\\)", "$1)");

		actual = ResourceUtils.dos2Unix(actual);
		assertEquals(expectedJavadoc, actual, "Unexpected hover ");
	}

	@Test
	public void testHoverJavadocDlDtDd() throws Exception {
		String name = "java18";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test1", false, null);
		StringBuilder buf = new StringBuilder();
		//@formatter:off
		buf.append("""
			package test1;
			/**
			 * <dl>
			 *   <dt><a id="def_language"><b>language</b></a></dt>
			 *
			 *   <dd>ISO 639 alpha-2 or alpha-3 language code, or registered
			 *   language subtags up to 8 alpha letters (for future enhancements).
			 *   When a language has both an alpha-2 code and an alpha-3 code, the
			 *   alpha-2 code must be used.  You can find a full list of valid
			 *   language codes in the IANA Language Subtag Registry (search for
			 *   "Type: language").  The language field is case insensitive, but
			 *   {@code Locale} always canonicalizes to lower case.</dd>
			 *
			 *   <dd>Well-formed language values have the form
			 *   <code>[a-zA-Z]{2,8}</code>.  Note that this is not the full
			 *   BCP47 language production, since it excludes extlang.  They are
			 *   not needed since modern three-letter language codes replace
			 *   them.</dd>
			 *
			 *   <dd>Example: "en" (English), "ja" (Japanese), "kok" (Konkani)</dd>
			 *
			 *   <dt><a id="def_script"><b>script</b></a></dt>
			 *
			 *   <dd>ISO 15924 alpha-4 script code.  You can find a full list of
			 *   valid script codes in the IANA Language Subtag Registry (search
			 *   for "Type: script").  The script field is case insensitive, but
			 *   {@code Locale} always canonicalizes to title case (the first
			 *   letter is upper case and the rest of the letters are lower
			 *   case).</dd>
			 *
			 *   <dd>Well-formed script values have the form
			 *   <code>[a-zA-Z]{4}</code></dd>
			 *
			 *   <dd>Example: "Latn" (Latin), "Cyrl" (Cyrillic)</dd>
			 *
			 * </dl>
			 */
			public class Test {
			}
			""");
		//@formatter:on
		ICompilationUnit cu = pack1.createCompilationUnit("Test.java", buf.toString(), false, null);
		Hover hover = getHover(cu, 37, 15);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		//@formatter:off
		String expectedJavadoc = """
			**language** \s
			ISO 639 alpha-2 or alpha-3 language code, or registered
			    language subtags up to 8 alpha letters (for future enhancements).
			    When a language has both an alpha-2 code and an alpha-3 code, the
			    alpha-2 code must be used. You can find a full list of valid
			    language codes in the IANA Language Subtag Registry (search for
			    "Type: language"). The language field is case insensitive, but
			    `Locale` always canonicalizes to lower case. \s
			Well-formed language values have the form
			    `[a-zA-Z]{2,8}`. Note that this is not the full
			    BCP47 language production, since it excludes extlang. They are
			    not needed since modern three-letter language codes replace
			    them. \s
			Example: "en" (English), "ja" (Japanese), "kok" (Konkani) \s

			**script** \s
			ISO 15924 alpha-4 script code. You can find a full list of
			    valid script codes in the IANA Language Subtag Registry (search
			    for "Type: script"). The script field is case insensitive, but
			    `Locale` always canonicalizes to title case (the first
			    letter is upper case and the rest of the letters are lower
			    case). \s
			Well-formed script values have the form
			    `[a-zA-Z]{4}` \s
			Example: "Latn" (Latin), "Cyrl" (Cyrillic) \s""";
		//@formatter:on
		String actual = hover.getContents().getLeft().get(1).getLeft();
		actual = ResourceUtils.dos2Unix(actual);
		assertEquals(expectedJavadoc, actual, "Unexpected hover ");
	}

	@Test
	public void testHoverOnPackageWithNewJavadoc() throws Exception {
		// See org.eclipse.jdt.ls.tests/testresources/java-doc/readme.txt to generate the remote javadoc
		importProjects("eclipse/remote-javadoc");
		project = WorkspaceHelper.getProject("remote-javadoc");

		// First we need to attach our custom Javadoc to java-doc-0.0.1-SNAPSHOT.jar
		IJavaProject javaProject = JavaCore.create(project);
		IClasspathEntry[] classpath = javaProject.getRawClasspath();
		List<IClasspathEntry> newClasspath = new ArrayList<>(classpath.length);

		for (IClasspathEntry cpe : classpath) {
			if (cpe.getEntryKind() == IClasspathEntry.CPE_LIBRARY && cpe.getPath().lastSegment().equals("java-doc-0.0.1-SNAPSHOT.jar")) {
				String javadocPath = new File("testresources/java-doc/apidocs").getAbsoluteFile().toURI().toString();
				IClasspathAttribute atts[] = new IClasspathAttribute[] { JavaCore.newClasspathAttribute("javadoc_location", javadocPath) };
				IClasspathEntry newCpe = JavaCore.newLibraryEntry(cpe.getPath(), null, null, null, atts, false);
				newClasspath.add(newCpe);
			} else {
				newClasspath.add(cpe);
			}
		}

		javaProject.setRawClasspath(newClasspath.toArray(new IClasspathEntry[classpath.length]), monitor);

		handler = new HoverHandler(preferenceManager);
		//given
		//Hovers on the java.sql import
		String payload = createHoverRequest("src/main/java/foo/bar/Bar.java", 2, 14);
		TextDocumentPositionParams position = getParams(payload);

		//when
		Hover hover = handler.hover(position, monitor);
		assertNotNull(hover);
		String javadoc = hover.getContents().getLeft().get(1).getLeft();
		//Javadoc was read from file://.../org.eclipse.jdt.ls.tests/testresources/java-doc/apidocs/bar/foo/package-summary.html
		assertTrue(javadoc.contains("this doc is powered by **HTML5**"));
		assertFalse(javadoc.contains("----"));//no table nonsense

	}

	@Test
	public void testHoverOnJava10var() throws Exception {
		importProjects("eclipse/java10");
		project = WorkspaceHelper.getProject("java10");
		assertNoErrors(project);

		handler = new HoverHandler(preferenceManager);
		//given
		//Hovers on name.toUpperCase()
		String payload = createHoverRequest("src/main/java/foo/bar/Foo.java", 8, 34);
		TextDocumentPositionParams position = getParams(payload);

		//when
		Hover hover = handler.hover(position, monitor);
		assertNotNull(hover);
		assertNotNull(hover.getContents().getLeft().get(0).getRight(), hover.toString());
		String javadoc = hover.getContents().getLeft().get(0).getRight().getValue();
		assertEquals("String java.lang.String.toUpperCase()", javadoc);

		String source = hover.getContents().getLeft().get(2).getLeft();
		//JDK source should link to java file
		assertMatches("Source: \\*\\[Java 10\\]\\(jdt:/.*\\)\\*", source);

	}

	@Test
	public void testHoverOnJava11var() throws Exception {
		importProjects("eclipse/java11");
		project = WorkspaceHelper.getProject("java11");
		assertNoErrors(project);

		handler = new HoverHandler(preferenceManager);
		//given
		//Hovers on the 1st var of (var i, var j)
		String payload = createHoverRequest("src/main/java/foo/bar/Foo.java", 15, 21);
		TextDocumentPositionParams position = getParams(payload);

		//when
		Hover hover = handler.hover(position, monitor);
		assertNotNull(hover);
		assertNotNull(hover.getContents().getLeft().get(0).getRight(), hover.toString());
		String type = hover.getContents().getLeft().get(0).getRight().getValue();
		assertEquals("foo.bar.Foo", type);
		String javadoc = hover.getContents().getLeft().get(1).getLeft();
		assertEquals("It's a Foo class", javadoc);

		//Hovers on the 2nd var of (var i, var j)
		payload = createHoverRequest("src/main/java/foo/bar/Foo.java", 15, 28);
		position = getParams(payload);

		//when
		hover = handler.hover(position, monitor);
		assertNotNull(hover);
		assertNotNull(hover.getContents().getLeft().get(0).getRight(), hover.toString());
		type = hover.getContents().getLeft().get(0).getRight().getValue();
		assertEquals("foo.bar.Foo.Bar", type);
		javadoc = hover.getContents().getLeft().get(1).getLeft();
		assertEquals("It's a Bar interface", javadoc);

	}

	@Test
	public void testNoLinkWhenClassContentUnsupported() throws Exception {
		initPreferenceManager(false);
		testClassContentSupport("Uses WordUtils");
	}

	@Test
	public void testLinkWhenClassContentSupported() throws Exception {
		assertNotNull(DependencyUtil.getSources("org.apache.commons", "commons-lang3", "3.5"));
		when(preferenceManager.isClientSupportsClassFileContent()).thenReturn(true);
		testClassContentSupport("Uses \\[WordUtils\\]\\(jdt:.*\\)");
	}

	private void testClassContentSupport(String expectedJavadoc) throws Exception {
		importProjects("maven/salut");
		project = WorkspaceHelper.getProject("foo.bar-salut");
		handler = new HoverHandler(preferenceManager);
		//given
		//Hovers on name.toUpperCase()
		String payload = createHoverRequest("src/main/java/org/sample/TestJavadoc.java", 17, 20);
		TextDocumentPositionParams position = getParams(payload);

		//when
		Hover hover = handler.hover(position, monitor);
		assertNotNull(hover);
		String javadoc = hover.getContents().getLeft().get(1).getLeft();
		assertMatches(expectedJavadoc, javadoc);
	}

	// https://github.com/eclipse/eclipse.jdt.ls/issues/1856
	@Test
	public void testEnum() throws Exception {
		String payload = createHoverRequest("src/org/sample/TestEnum.java", 5, 33);
		TextDocumentPositionParams position = getParams(payload);
		Hover hover = handler.hover(position, monitor);
		assertNotNull(hover);
		assertNotNull(hover.getContents());
		MarkedString signature = hover.getContents().getLeft().get(0).getRight();
		assertEquals("java", signature.getLanguage(), "Unexpected hover " + signature);
		assertEquals("ENUM1", signature.getValue(), "Unexpected hover " + signature);
	}

	@Test
	public void testHoverMarkdownComment() throws Exception {
		String name = "java23";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test", false, null);
		StringBuilder buf = new StringBuilder();
		//@formatter:off
		buf.append("package test;\n"
				+ "/// ## TestClass\n"
				+ "///\n"
				+ "/// Paragraph\n"
				+ "///\n"
				+ "/// - item 1\n"
				+ "/// - _item 2_\n"
				+ "    public class Test {\n"
				+ "    /// ### m()\n"
				+ "    ///\n"
				+ "    /// Paragraph with _emphasis_\n"
				+ "    /// - item 1\n"
				+ "    /// - item 2\n"
				+ "    /// @param i an _integer_ !\n"
				+ "    void m(int i) {\n"
				+ "    }\n"
				+ "}\n"
				+ "");
		//@formatter:on
		ICompilationUnit cu = pack1.createCompilationUnit("Test.java", buf.toString(), false, null);
		Hover hover = getHover(cu, 7, 18);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		//@formatter:off
		String expectedJavadoc = "## TestClass  \n"
				+ "Paragraph  \n"
				+ "- item 1\n"
				+ "- _item 2_";
		//@formatter:on
		String actual = hover.getContents().getLeft().get(1).getLeft();
		actual = ResourceUtils.dos2Unix(actual);
		assertEquals(expectedJavadoc, actual, "Unexpected hover ");
	}

	@Test
	public void testHoverPlainMarkdownMethodPreservesFormatting() throws Exception {
		String name = "java23";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test", false, null);
		String content = """
				package test;
				public class Test {
				    /// ## calculate()
				    ///
				    /// Paragraph
				    ///
				    /// - item 1
				    /// - _item 2_
				    void calculate() {}
				}
				""";
		ICompilationUnit cu = pack1.createCompilationUnit("Test.java", content, false, null);
		Hover hover = getHover(cu, 8, 10);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		String expectedJavadoc = "## calculate()  \n"
				+ "Paragraph  \n"
				+ "- item 1\n"
				+ "- _item 2_";
		String actual = ResourceUtils.dos2Unix(hover.getContents().getLeft().get(1).getLeft());
		assertEquals(expectedJavadoc, actual, "Unexpected hover ");
	}

	@Test
	public void testHoverInheritDocInMarkdownComment() throws Exception {
		String name = "java23";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test", false, null);
		String content = """
				package test;
				public class Test {
				    interface Calculator {
				        /**
				         * Adds two numbers.
				         *
				         * @param a the first number
				         * @param b the second number
				         * @return the sum
				         */
				        int add(int a, int b);
				    }
				    static class SimpleCalculator implements Calculator {
				        /// {@inheritDoc}
				        @Override
				        public int add(int a, int b) {
				            return a + b;
				        }
				    }
				}
				""";
		ICompilationUnit cu = pack1.createCompilationUnit("Test.java", content, false, null);
		Hover hover = getHover(cu, 15, 20);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		String actual = hover.getContents().getLeft().get(1).getLeft();
		assertTrue(actual.contains("Adds two numbers."), "Unexpected hover " + actual);
		assertTrue(actual.contains("the first number"), "Unexpected hover " + actual);
		assertTrue(actual.contains("the second number"), "Unexpected hover " + actual);
		assertTrue(actual.contains("the sum"), "Unexpected hover " + actual);
	}

	@Test
	public void testHoverValueTagInMarkdownComment() throws Exception {
		String name = "java23";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot root = javaProject.getPackageFragmentRoot(
				project.getFolder("src/main/java"));
		IPackageFragment pack = root.createPackageFragment("test", false, null);

		String content = """
				package test;
				/// The current API version is {@value #API_VERSION}.
				public class Apple {
					public static final String API_VERSION = "1.0.2";
				}
				""";

		ICompilationUnit cu = pack.createCompilationUnit(
				"Apple.java", content, false, null);
		Hover hover = getHover(cu, 2, 14);

		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		String actual = hover.getContents().getLeft().get(1).getLeft();
		assertTrue(actual.contains("The current API version is"), actual);
		assertTrue(actual.contains("\"1.0.2\""), actual);
	}

	@Test
	public void testHoverInlineLiteralTagInMarkdownComment() throws Exception {
		String name = "java23";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test", false, null);
		String content = """
				package test;
				/// {@literal List<String> <>*^&`[]}
				public class MarkdownLiteral {}
				""";
		ICompilationUnit cu = pack1.createCompilationUnit("MarkdownLiteral.java", content, false, null);
		Hover hover = getHover(cu, 2, 14);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		String actual = hover.getContents().getLeft().get(1).getLeft();
		assertEquals("List\\<String\\> \\<\\>\\*\\^\\&\\`\\[\\]", actual.stripTrailing(), "Unexpected hover ");
	}

	@Test
	public void testHoverMultilineCodeTagInMarkdownComment() throws Exception {
		String name = "java23";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test", false, null);
		String content = """
				package test;
				/// Here's some code {@code
				///     List<String> list = List.of("Hello World!");
				/// }
				/// that does something.
				public class MarkdownCode {}
				""";
		ICompilationUnit cu = pack1.createCompilationUnit("MarkdownCode.java", content, false, null);
		Hover hover = getHover(cu, 5, 14);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		String actual = ResourceUtils.dos2Unix(hover.getContents().getLeft().get(1).getLeft());
		assertEquals("Here's some code `List<String> list = List.of(\"Hello World!\");` that does something.",
				actual.stripTrailing(), "Unexpected hover ");
	}

	@Test
	public void testHoverMultilineLiteralTagInMarkdownComment() throws Exception {
		String name = "java23";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test", false, null);
		String content = """
				package test;
				/// Here's some code {@literal
				///     List<String> list = List.of("Hello World!");
				/// }
				/// that does something.
				public class MarkdownLiteral {}
				""";
		ICompilationUnit cu = pack1.createCompilationUnit("MarkdownLiteral.java", content, false, null);
		Hover hover = getHover(cu, 5, 14);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		String actual = ResourceUtils.dos2Unix(hover.getContents().getLeft().get(1).getLeft());
		assertEquals("Here's some code List\\<String\\> list = List.of(\"Hello World!\"); that does something.",
				actual.stripTrailing(), "Unexpected hover ");
	}

	@Test
	public void testHoverResolvedMethodAndConstructorLinksInMarkdown() throws Exception {
		String name = "java23";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test", false, null);
		String content = """
				package test;
				class Ball {
					Ball(int x) {}
					void abc() {}
				}
				/// Method: {@link Ball#abc()}
				/// Constructor: {@link Ball#Ball(int x)}
				public class Markdown {}
				""";
		ICompilationUnit cu = pack1.createCompilationUnit("Markdown.java", content, false, null);
		Hover hover = getHover(cu, 7, 14);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		String actual = ResourceUtils.dos2Unix(hover.getContents().getLeft().get(1).getLeft());
		assertTrue(actual.contains("[Ball.abc()]("), "Method link should include the full method signature: " + actual);
		assertTrue(actual.contains("[Ball.Ball(int x)]("),
				"Constructor link should include the full constructor signature: " + actual);
	}

	@Test
	public void testHoverImplicitlyInheritedTagsInMarkdownComment() throws Exception {
		String name = "java23";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test", false, null);
		String content = """
				package test;
				public class Test {
				    interface Calculator {
				        /**
				         * Calculates a difference.
				         *
				         * @param a the inherited first number
				         * @param b the inherited second number
				         * @return the inherited difference
				         */
				        int subtract(int a, int b);
				    }
				    static class SimpleCalculator implements Calculator {
				        /// Subtracts two numbers locally.
				        @Override
				        public int subtract(int a, int b) {
				            return a - b;
				        }
				    }
				}
				""";
		ICompilationUnit cu = pack1.createCompilationUnit("Test.java", content, false, null);
		Hover hover = getHover(cu, 15, 20);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		String actual = hover.getContents().getLeft().get(1).getLeft();
		assertTrue(actual.contains("Subtracts two numbers locally."), "Unexpected hover " + actual);
		assertTrue(actual.contains("the inherited first number"), "Unexpected hover " + actual);
		assertTrue(actual.contains("the inherited second number"), "Unexpected hover " + actual);
		assertTrue(actual.contains("the inherited difference"), "Unexpected hover " + actual);
	}

	@Test
	public void testHoverInlineCodeTagInMarkdownComment() throws Exception {
		String name = "java23";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test", false, null);
		String content = """
				package test;
				/// Use {@code List<String>} safely.
				public class MarkdownCode {}
				""";
		ICompilationUnit cu = pack1.createCompilationUnit("MarkdownCode.java", content, false, null);
		Hover hover = getHover(cu, 2, 14);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		String actual = hover.getContents().getLeft().get(1).getLeft();
		assertTrue(actual.contains("`List<String>`"), "Unexpected hover " + actual);
	}

	private String getTitleHover(ICompilationUnit cu, int line, int character) {
		// when
		Hover hover = getHover(cu, line, character);

		// then
		assertNotNull(hover);
		MarkedString result = hover.getContents().getLeft().get(0).getRight();
		return result.getValue();
	}

	private Hover getHover(ICompilationUnit cu, int line, int character) {
		String payload = createHoverRequest(cu, line, character);
		TextDocumentPositionParams position = getParams(payload);
		return handler.hover(position, monitor);
	}

	@Test
	public void testHoverJavadocDisabled() throws Exception {
		// given - preference is disabled via configuration
		Preferences prefs =  Preferences.createFrom(Map.of(Preferences.JAVA_HOVER_JAVADOC_ENABLED_KEY, false));
		assertFalse(prefs.isHoverJavadocEnabled(), "Javadoc should be disabled");
		when(preferenceManager.getPreferences()).thenReturn(prefs);
		handler = new HoverHandler(preferenceManager);

		// when - hover on a class with Javadoc
		String payload = createHoverRequest("src/java/Foo.java", 5, 15);
		TextDocumentPositionParams position = getParams(payload);
		Hover hoverResult = handler.hover(position, monitor);

		// then - hover should be null
		assertNull(hoverResult, "Hover should be null when Javadoc is disabled");

		// when - enable preference and hover again
		prefs =  Preferences.createFrom(Map.of(Preferences.JAVA_HOVER_JAVADOC_ENABLED_KEY, true));
		when(preferenceManager.getPreferences()).thenReturn(prefs);
		handler = new HoverHandler(preferenceManager);
		Hover hoverResultEnabled = handler.hover(position, monitor);

		// then - hover should now include Javadoc
		assertNotNull(hoverResultEnabled);
		assertTrue(hoverResultEnabled.getContents().getLeft().size() > 0, "Hover should contain content when Javadoc is enabled");
		if (hoverResultEnabled.getContents().getLeft().size() > 1) {
			String doc = hoverResultEnabled.getContents().getLeft().get(1).getLeft();
			assertEquals("This is foo", doc, "Unexpected hover " + doc);
		}
	}

	@Test
	public void testHoverJavadocWithIndexTag() throws Exception {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);
		String content = """
				package test1;
				/**
				 * Some <dfn>{@index "locale-sensitive"}</dfn> text.
				 */
				public class Meh {}
				""";
		//@formatter:on
		ICompilationUnit cu = pack1.createCompilationUnit("Meh.java", content, false, null);
		Hover hover = getHover(cu, 4, 14);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		//@formatter:off
		String expectedJavadoc = "Some _\"locale-sensitive\"_ text.";
		//@formatter:on
		String actual = hover.getContents().getLeft().get(1).getLeft();
		actual = ResourceUtils.dos2Unix(actual);
		assertEquals(expectedJavadoc, actual, "Unexpected hover ");
	}

	@Test
	public void testHoverInlineLinkTagInMarkdown_01() throws Exception {
		String name = "java25";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test", false, null);
		StringBuilder buf = new StringBuilder();
		//@formatter:off
		buf.append("package test;\n"
				+ "/// {@link #newMethodBeingLinkedToo}\n"
				+ "public class Markdown{}"
		);
		//@formatter:on
		ICompilationUnit cu = pack1.createCompilationUnit("Markdown.java", buf.toString(), false, null);
		Hover hover = getHover(cu, 2, 14);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		String uri = JDTUtils.toURI(cu) + "#3";
		//@formatter:off
		String expectedJavadoc = "[newMethodBeingLinkedToo](" + uri +")";
		//@formatter:on
		String actual = hover.getContents().getLeft().get(1).getLeft();
		actual = ResourceUtils.dos2Unix(actual);
		assertEquals(expectedJavadoc.toString(), actual.stripTrailing(), "Unexpected hover ");
	}

	@Test
	public void testHoverInlineLinkTagInMarkdown_02() throws Exception {
		String name = "java25";
		importProjects("eclipse/" + name);
		IProject project = getProject(name);
		IJavaProject javaProject = JavaCore.create(project);
		IPackageFragmentRoot packageFragmentRoot = javaProject.getPackageFragmentRoot(project.getFolder("src/main/java"));
		IPackageFragment pack1 = packageFragmentRoot.createPackageFragment("test", false, null);
		StringBuilder buf = new StringBuilder();
		//@formatter:off
		buf.append("package test;\n"
				+ "/// {@linkplain #newMethodBeingLinkedToo}\n"
				+ "public class Markdown{}"
		);
		//@formatter:on
		ICompilationUnit cu = pack1.createCompilationUnit("Markdown.java", buf.toString(), false, null);
		Hover hover = getHover(cu, 2, 14);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		String uri = JDTUtils.toURI(cu) + "#3";
		//@formatter:off
		String expectedJavadoc = "[newMethodBeingLinkedToo](" + uri +")";
		//@formatter:on
		String actual = hover.getContents().getLeft().get(1).getLeft();
		actual = ResourceUtils.dos2Unix(actual);
		assertEquals(expectedJavadoc.toString(), actual.stripTrailing(), "Unexpected hover ");
	}

	@Test
	public void testIncorrectJavadocRendering_3649() throws Exception {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);
		String content = """
				package test1;
				/**
				  * Some javadoc and then ...
				  * @jls 9.6.4.1 @Target
				  */
				public class Hover {}
				""";
		ICompilationUnit cu = pack1.createCompilationUnit("Hover.java", content, false, null);
		Hover hover = getHover(cu, 5, 14);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		//@formatter:off
		String expectedJavadoc = "Some javadoc and then ...\n"
				+ "\n"
				+ "* **@jls**\n"
				+ "  * 9.6.4.1 @Target";
		String actual = hover.getContents().getLeft().get(1).getLeft();
		actual = ResourceUtils.dos2Unix(actual);
		assertEquals(expectedJavadoc, actual, "Unexpected hover ");
	}

	/**
	 * Regression test for https://github.com/eclipse-jdtls/eclipse.jdt.ls/issues/3631 :
	 * a custom tag (e.g. "@jls") whose content contains an inline '@' token used to
	 * corrupt the already-rendered HTML once a recognized tag like "@see" was also
	 * present, collapsing the entire javadoc hover text to nothing.
	 */
	@Test
	public void testIncorrectJavadocRendering_seeAndCustomTag() throws Exception {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test2", false, null);
		String content = """
				package test2;
				/**
				  * Some javadoc and then ...
				  * @see String
				  * @jls 9.6.4.1 @Target
				  */
				public class Hover {}
				""";
		ICompilationUnit cu = pack1.createCompilationUnit("Hover.java", content, false, null);
		Hover hover = getHover(cu, 6, 14);
		assertNotNull(hover);
		assertEquals(3, hover.getContents().getLeft().size());

		String actual = hover.getContents().getLeft().get(1).getLeft();
		actual = ResourceUtils.dos2Unix(actual);
		assertTrue(actual.startsWith("Some javadoc and then ...\n\n* **See Also:**\n"), "Unexpected hover start: " + actual);
		assertTrue(actual.endsWith("* **@jls**\n  * 9.6.4.1 @Target"), "Unexpected hover end: " + actual);
	}

	/**
	 * No AST, no project, no hover machinery at all: feed HtmlToMarkdownConverter
	 * a hand-built, already-correctly-closed HTML string whose text content happens
	 * to contain a literal "@word" preceded by whitespace (exactly what
	 * JdtLsJavadocAccessImpl legitimately produces for "@jls 9.6.4.1 @Target").
	 * Since this converter has no javadoc-tag scanning of its own, the trailing
	 * closing tags must survive intact.
	 */
	@Test
	public void testHtmlToMarkdownConverter_alreadyRenderedHtmlWithEmbeddedAtWord() throws Exception {
		String html = "Some javadoc and then ...<ul><li><b>@jls</b><ul><li> 9.6.4.1 @Target</li></ul></li></ul>";
		String markdown = new HtmlToMarkdownConverter().convert(html);
		assertEquals("Some javadoc and then ...\n\n* **@jls**\n  * 9.6.4.1 @Target", markdown);
	}
}
