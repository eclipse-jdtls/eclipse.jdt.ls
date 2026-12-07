/*******************************************************************************
* Copyright (c) 2018 Microsoft Corporation and others.
* All rights reserved. This program and the accompanying materials
* are made available under the terms of the Eclipse Public License 2.0
* which accompanies this distribution, and is available at
* https://www.eclipse.org/legal/epl-2.0/
*
* SPDX-License-Identifier: EPL-2.0
*
* Contributors:
*     Microsoft Corporation - initial API and implementation
*******************************************************************************/

package org.eclipse.jdt.ls.core.internal.handlers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.ls.core.internal.JDTUtils;
import org.eclipse.jdt.ls.core.internal.managers.AbstractProjectsManagerBasedTest;
import org.eclipse.jdt.ls.core.internal.preferences.ClientPreferences;
import org.eclipse.jdt.ls.core.internal.preferences.Preferences;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PrepareRenameResult;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentPositionParams;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
public class PrepareRenameHandlerTest extends AbstractProjectsManagerBasedTest {

	private PrepareRenameHandler handler;

	private ClientPreferences clientPreferences;

	private IPackageFragmentRoot sourceFolder;

	@BeforeEach
	public void setup() throws Exception {
		IJavaProject javaProject = newEmptyProject();
		sourceFolder = javaProject.getPackageFragmentRoot(javaProject.getProject().getFolder("src"));
		this.clientPreferences = preferenceManager.getClientPreferences();
		when(clientPreferences.isResourceOperationSupported()).thenReturn(false);
		Preferences p = mock(Preferences.class);
		Mockito.lenient().when(preferenceManager.getPreferences()).thenReturn(p);
		Mockito.lenient().when(p.isRenameEnabled()).thenReturn(true);
		handler = new PrepareRenameHandler(preferenceManager);
	}


	@Test
	public void testRenameParameter() throws JavaModelException, BadLocationException {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);

		String[] codes = {
			"package test1;\n",
			"public class E {\n",
			"   public int foo(String str) {\n",
			"  		str|*.length();\n",
			"   }\n",
			"   public int bar(String str) {\n",
			"   	str.length();\n",
			"   }\n",
			"}\n"
		};
		StringBuilder builder = new StringBuilder();
		Position pos = mergeCode(builder, codes);
		ICompilationUnit cu = pack1.createCompilationUnit("E.java", builder.toString(), false, null);

		Either<Range, PrepareRenameResult> result = prepareRename(cu, pos, "newname");

		assertNotNull(result.getLeft());
		assertTrue(result.getLeft().getStart().getLine() > 0);
	}

	@Test
	public void testRenameLocalVariable() throws JavaModelException, BadLocationException {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);

		String[] codes = {
			"package test1;\n",
			"public class E {\n",
			"   public int bar() {\n",
			"		String str = new String();\n",
			"   	str.length();\n",
			"   }\n",
			"   public int foo() {\n",
			"		String str = new String();\n",
			"   	str|*.length()\n",
			"   }\n",
			"}\n"
		};
		StringBuilder builder = new StringBuilder();
		Position pos = mergeCode(builder, codes);
		ICompilationUnit cu = pack1.createCompilationUnit("E.java", builder.toString(), false, null);

		Either<Range, PrepareRenameResult> result = prepareRename(cu, pos, "newname");
		assertNotNull(result.getLeft());
		assertTrue(result.getLeft().getStart().getLine() > 0);
	}

	@Test
	public void testRenameField() throws JavaModelException, BadLocationException {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);

		String[] codes = {
				"package test1;\n",
				"public class E {\n",
				"	private int myValue = 2;\n",
				"   public void bar() {\n",
				"		myValue|* = 3;\n",
				"   }\n",
				"}\n"
		};
		StringBuilder builder = new StringBuilder();
		Position pos = mergeCode(builder, codes);
		ICompilationUnit cu = pack1.createCompilationUnit("E.java", builder.toString(), false, null);

		Either<Range, PrepareRenameResult> result = prepareRename(cu, pos, "newname");
		assertNotNull(result.getLeft());
		assertTrue(result.getLeft().getStart().getLine() > 0);
	}

	@Test
	public void testRenameMethod() throws JavaModelException, BadLocationException {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);

		String[] codes = {
			"package test1;\n",
			"public class E {\n",
			"   public int bar() {\n",
			"   }\n",
			"   public int foo() {\n",
			"		this.bar|*();\n",
			"   }\n",
			"}\n"
		};
		StringBuilder builder = new StringBuilder();
		Position pos = mergeCode(builder, codes);
		ICompilationUnit cu = pack1.createCompilationUnit("E.java", builder.toString(), false, null);

		Either<Range, PrepareRenameResult> result = prepareRename(cu, pos, "newname");
		assertNotNull(result.getLeft());
		assertTrue(result.getLeft().getStart().getLine() > 0);
	}

	@Test
	public void testRenameTypeWithResourceChanges() throws JavaModelException, BadLocationException {
		Mockito.lenient().when(clientPreferences.isResourceOperationSupported()).thenReturn(true);

		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);

		String[] codes = { "package test1;\n",
				           "public class E|* {\n",
				           "   public E() {\n",
				           "   }\n",
				           "   public int bar() {\n", "   }\n",
				           "   public int foo() {\n",
				           "		this.bar();\n",
				           "   }\n",
				           "}\n" };
		StringBuilder builder = new StringBuilder();
		Position pos = mergeCode(builder, codes);
		ICompilationUnit cu = pack1.createCompilationUnit("E.java", builder.toString(), false, null);

		Either<Range, PrepareRenameResult> result = prepareRename(cu, pos, "Newname");
		assertNotNull(result.getLeft());
		assertTrue(result.getLeft().getStart().getLine() > 0);
	}

	@Test
	public void testRenameTypeParameter() throws JavaModelException, BadLocationException {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);

		String[] codes= {
				"package test1;\n",
				"public class A<T|*> {\n",
				"	private T t;\n",
				"	public T get() { return t; }\n",
				"}\n"
		};

		StringBuilder builder = new StringBuilder();
		Position pos = mergeCode(builder, codes);
		ICompilationUnit cu = pack1.createCompilationUnit("A.java", builder.toString(), false, null);


		Either<Range, PrepareRenameResult> result = prepareRename(cu, pos, "TT");
		assertNotNull(result.getLeft());
		assertTrue(result.getLeft().getStart().getLine() > 0);
	}


	@Test
	public void testRenameTypeParameterInMethod() throws JavaModelException, BadLocationException {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);

		String[] codes = {
				"package test1;\n",
				"public class B<T> {\n",
				"	private T t;\n",
				"	public <U|* extends Number> U inspect(U u) { return u; }\n",
				"}\n"
		};

		StringBuilder builder = new StringBuilder();
		Position pos = mergeCode(builder, codes);
		ICompilationUnit cu = pack1.createCompilationUnit("B.java", builder.toString(), false, null);

		Either<Range, PrepareRenameResult> result = prepareRename(cu, pos, "UU");
		assertNotNull(result.getLeft());
		assertTrue(result.getLeft().getStart().getLine() > 0);
	}

	@Test
	public void testRenameLambdaParameter() throws JavaModelException, BadLocationException {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);

		// @formatter:off
		String[] codes =
			{
				"package test1;\n",
				"import java.util.function.Function;\n",
				"public class Test {\n",
				"    Function<Integer, String> f = i|* -> \"\" + i;\n",
				"}\n"
			};
		// @formatter:on
		StringBuilder builder = new StringBuilder();
		Position pos = mergeCode(builder, codes);
		ICompilationUnit cu = pack1.createCompilationUnit("Test.java", builder.toString(), false, null);

		Either<Range, PrepareRenameResult> result = prepareRename(cu, pos, "j");
		assertNotNull(result.getLeft());
		assertTrue(result.getLeft().getStart().getLine() > 0);
	}

	@Test
	public void testRenameJavadoc() throws JavaModelException, BadLocationException {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);

		String[] codes = {
				"package test1;\n",
				"public class E {\n",
				"	/**\n",
				"	 *@param i int\n",
				"	 */\n",
				"   public int foo(int i|*) {\n",
				"		E e = new E();\n",
				"		e.foo();\n",
				"   }\n",
				"}\n"
		};
		StringBuilder builder = new StringBuilder();
		Position pos = mergeCode(builder, codes);
		ICompilationUnit cu = pack1.createCompilationUnit("E.java", builder.toString(), false, null);

		Either<Range, PrepareRenameResult> result = prepareRename(cu, pos, "i2");
		assertNotNull(result.getLeft());
		assertTrue(result.getLeft().getStart().getLine() > 0);
	}

	@Test
	void testRenamePackage() throws JavaModelException, BadLocationException {
		Mockito.lenient().when(clientPreferences.isResourceOperationSupported()).thenReturn(true);
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);
		IPackageFragment pack2 = sourceFolder.createPackageFragment("parent.test2", false, null);

		String[] codes1= {
				"package test1;\n",
				"import parent.test2.B;\n",
				"public class A {\n",
				"   public void foo(){\n",
				"		B b = new B();\n",
				"		b.foo();\n",
				"	}\n",
				"}\n"
		};

		String[] codes2 = {
				"package parent.test2|*;\n",
				"public class B {\n",
				"	public B() {}\n",
				"   public void foo() {}\n",
				"}\n"
		};
		StringBuilder builderA = new StringBuilder();
		mergeCode(builderA, codes1);
		pack1.createCompilationUnit("A.java", builderA.toString(), false, null);

		StringBuilder builderB = new StringBuilder();
		Position pos = mergeCode(builderB, codes2);
		ICompilationUnit cuB = pack2.createCompilationUnit("B.java", builderB.toString(), false, null);

		Either<Range, PrepareRenameResult> result = prepareRename(cuB, pos, "parent.newpackage");

		assertNotNull(result.getLeft());
	}

	@Test
	void testRenameMiddleOfPackage() throws JavaModelException, BadLocationException {
		Mockito.lenient().when(clientPreferences.isResourceOperationSupported()).thenReturn(true);
		IPackageFragment pack1 = sourceFolder.createPackageFragment("ex.amples", false, null);

		//@formatter:off
		String[] content = {
			"package |*ex.amples;\n",
			"public class A {}\n"
		};
		//@formatter:on
		StringBuilder builder = new StringBuilder();
		Position pos = mergeCode(builder, content);
		ICompilationUnit cu = pack1.createCompilationUnit("A.java", builder.toString(), false, null);

		Either<Range, PrepareRenameResult> result = prepareRename(cu, pos, "ex.am.ple");
		assertNotNull(result.getLeft());

		//@formatter:off
		String[] content2 = {
			"package ex.|*amples;\n",
			"public class A {}\n"
		};
		//@formatter:on
		builder = new StringBuilder();
		pos = mergeCode(builder, content2);
		cu = pack1.createCompilationUnit("B.java", builder.toString().replace("class A", "class B"), false, null);

		result = prepareRename(cu, pos, "ex.am.ple");
		assertNotNull(result.getLeft());
	}

	@Test
	void testRenamePackageWithoutResourceOperationSupport() {
		// clientPreferences.isResourceOperationSupported() is false by default (see setup())
		assertThrows(ResponseErrorException.class, () -> {
			IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);

			String[] codes = {
					"package test1|*;\n",
					"public class A {}\n"
			};
			StringBuilder builder = new StringBuilder();
			Position pos = mergeCode(builder, codes);
			ICompilationUnit cu = pack1.createCompilationUnit("A.java", builder.toString(), false, null);

			prepareRename(cu, pos, "test2");
		});
	}

	@Test
	void testRenameClassFile() {
		assertThrows(ResponseErrorException.class, () -> {
			testRenameClassFile("Ex|*ception");
		});
	}

	@Test
	void testRenameFQCNClassFile() {
		assertThrows(ResponseErrorException.class, () -> {
			testRenameClassFile("java.lang.Ex|*ception");
		});
	}

	@Test
	void testRenameBinaryPackage() {
		assertThrows(ResponseErrorException.class, () -> {
			testRenameClassFile("java.net|*.URI");
		});
	}

	@Test
	void testRenameImportDeclaration() {
		Mockito.lenient().when(clientPreferences.isResourceOperationSupported()).thenReturn(true);
		assertThrows(ResponseErrorException.class, () -> {
			IPackageFragment pack1 = sourceFolder.createPackageFragment("ex.amples", false, null);

			{
			//@formatter:off
			String[] content = {
				"package ex.amples;\n",
				"import java.ne|*t.URI;\n",
				"public class A {}\n"
			};
			//@formatter:on
				StringBuilder builder = new StringBuilder();
				Position pos = mergeCode(builder, content);
				ICompilationUnit cu = pack1.createCompilationUnit("A.java", builder.toString(), false, null);

				prepareRename(cu, pos, "");
			}
		});
	}

	private void testRenameClassFile(String type) throws JavaModelException, BadLocationException {
		Mockito.lenient().when(clientPreferences.isResourceOperationSupported()).thenReturn(true);

		IPackageFragment pack1 = sourceFolder.createPackageFragment("ex.amples", false, null);

		{
		//@formatter:off
		String[] content = {
			"package ex.amples;\n",
			"public class A extends "+type+"{}\n"
		};
		//@formatter:on
		StringBuilder builder = new StringBuilder();
		Position pos = mergeCode(builder, content);
		ICompilationUnit cu = pack1.createCompilationUnit("A.java", builder.toString(), false, null);

		prepareRename(cu, pos, "MyException");
		}
	}

	@Test
	public void testRenameRecordExplicitAccessor() throws Exception {
		String code = """
			package test1;
			public record R(int value) {
				public int value|*() {
					return value;
				}
			}
			""";
		assertPrepareRenameOfRecord(code);
	}

	@Test
	public void testRenameRecordImplicitAccessorCall() throws Exception {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);
		String record = """
			package test1;
			public record R(int value) {
			}
			""";
		pack1.createCompilationUnit("R.java", record, false, null);
		String code = """
			package test1;
			public class User {
				int get(R r) {
					return r.value|*();
				}
			}
			""";
		assertPrepareRenameOfRecord(code);
	}

	@Test
	public void testRenameRecordCompactConstructorParameter() throws Exception {
		String code = """
			package test1;
			public record R(int value) {
				public R {
					if (value|* < 0) {
						value = 0;
					}
				}
			}
			""";
		assertPrepareRenameOfRecord(code);
	}

	/**
	 * Prepares the rename at the marker |* of the code, which is the record R or
	 * a user of it, and checks that the range is on the line of the marker.
	 */
	private void assertPrepareRenameOfRecord(String code) throws Exception {
		IPackageFragment pack1 = sourceFolder.createPackageFragment("test1", false, null);
		int offset = code.indexOf("|*");
		String before = code.substring(0, offset);
		Position pos = new Position((int) before.chars().filter(c -> c == '\n').count(), offset - (before.lastIndexOf('\n') + 1));
		String name = code.contains("public record") ? "R.java" : "User.java";
		ICompilationUnit cu = pack1.createCompilationUnit(name, code.replace("|*", ""), false, null);

		Either<Range, PrepareRenameResult> result = prepareRename(cu, pos, "amount");

		assertNotNull(result.getLeft());
		assertEquals(pos.getLine(), result.getLeft().getStart().getLine());
	}

	private Position mergeCode(StringBuilder builder, String[] codes) {
		Position pos = null;
		for (int i = 0; i < codes.length; i++) {
			int ind = codes[i].indexOf("|*");
			if (ind > 0) {
				pos = new Position(i, ind);
				codes[i] = codes[i].replace("|*", "");
			}
			builder.append(codes[i]);
		}
		return pos;
	}

	private Either<Range, PrepareRenameResult> prepareRename(ICompilationUnit cu, Position pos, String newName) {
		TextDocumentIdentifier identifier = new TextDocumentIdentifier(JDTUtils.toURI(cu));

		TextDocumentPositionParams params = new TextDocumentPositionParams(identifier, pos);
		return Either.forLeft(handler.prepareRename(params, monitor));
	}
}
