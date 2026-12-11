/*******************************************************************************
 * Copyright (c) 2017 David Gileadi and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     David Gileadi - initial API and implementation
 *******************************************************************************/
package org.eclipse.jdt.ls.core.internal.managers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.util.Arrays;

import org.eclipse.core.resources.IProject;
import org.eclipse.jdt.core.IClassFile;
import org.eclipse.jdt.ls.core.internal.ClassFileUtil;
import org.eclipse.jdt.ls.core.internal.DecompilerResult;
import org.eclipse.jdt.ls.core.internal.FakeContentProvider;
import org.eclipse.jdt.ls.core.internal.JDTUtils;
import org.eclipse.jdt.ls.core.internal.WorkspaceHelper;
import org.eclipse.jdt.ls.core.internal.decompiler.FernFlowerDecompiler;
import org.eclipse.jdt.ls.core.internal.preferences.PreferenceManager;
import org.eclipse.jdt.ls.core.internal.preferences.Preferences;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

// Note: this test depends on the contentProvider extensions configured in plugin.xml

public class ContentProviderManagerTest extends AbstractProjectsManagerBasedTest {

	private static final String FAKE_DECOMPILED_SOURCE = "This is decompiled";

	private URI sourcelessURI;
	private IClassFile sourcelessClassFile;
	private URI sourceAvailableURI;
	private IClassFile sourceAvailableClassFile;
	private PreferenceManager preferenceManager;
	private Preferences preferences;
	private ContentProviderManager provider;
	private IProject project;

	private static boolean existingDebugFlag = false;

	@BeforeAll
	public static void setupOnce() throws Exception {
		existingDebugFlag = Boolean.getBoolean("jdt.ls.debug");
		System.setProperty("jdt.ls.debug", "true");
	}

	@AfterAll
	public static void cleanUpOnce() throws Exception {
		System.setProperty("jdt.ls.debug", Boolean.toString(existingDebugFlag));
		WorkspaceHelper.deleteAllProjects();
		java.io.File workspaceDir = new java.io.File("target", "workingProjects");
		org.apache.commons.io.FileUtils.deleteQuietly(workspaceDir);
		org.junit.jupiter.api.Assertions.assertFalse(workspaceDir.exists(), "Failed to delete " + workspaceDir);
	}

	// All tests only read from "foo.bar-salut" (and one also imports its own separate "reference"
	// project); import it once and reuse it instead of reimporting/deleting it (a real Maven
	// resolution) before and after every test. See issue #3621.
	@Override
	protected boolean reuseProjectsAcrossTests() {
		return true;
	}

	@BeforeEach
	public void createURIs() throws Exception {
		IProject existing = WorkspaceHelper.getProject("foo.bar-salut");
		if (existing == null || !existing.exists()) {
			importProjects("maven/salut");
		}
		project = WorkspaceHelper.getProject("foo.bar-salut");
		sourcelessURI = JDTUtils.toURI(ClassFileUtil.getURI(project, "java.math.BigDecimal"));
		sourcelessClassFile = JDTUtils.resolveClassFile(sourcelessURI);
		sourceAvailableURI = JDTUtils.toURI(ClassFileUtil.getURI(project, "org.apache.commons.lang3.text.WordUtils"));
		sourceAvailableClassFile = JDTUtils.resolveClassFile(sourceAvailableURI);
	}

	@BeforeEach
	public void buildContentProviderManager() {
		preferenceManager = mock(PreferenceManager.class);
		preferences = mock(Preferences.class);
		when(preferences.getPreferredContentProviderIds()).thenReturn(null);
		when(preferenceManager.getPreferences()).thenReturn(preferences);
		provider = new ContentProviderManager(preferenceManager);
	}

	@BeforeEach
	@AfterEach
	public void resetFakeContentProvider() {
		FakeContentProvider.preferences = null;
		FakeContentProvider.returnValue = null;
	}

	@BeforeEach
	public void resetMonitor() {
		monitor.setCanceled(false);
	}

	// begin tests:

	@Test
	public void testOpenSourceCode() throws Exception {
		String result = provider.getContent(sourceAvailableURI, monitor);
		assertNotNull(result);
		assertTrue(result.contains("Operations on Strings that contain words."), "unexpected body content " + result);
	}

	@Test
	public void testDecompileSourceCode() throws Exception {
		String result = provider.getSource(sourceAvailableClassFile, monitor);
		assertNotNull(result);
		assertTrue(result.contains("Operations on Strings that contain words."), "unexpected body content " + result);
	}

	@Test
	public void testOpenMissingFile() throws Exception {
		URI noSuchURI = JDTUtils.toURI("file:///this/is/Missing.class");

		String result = provider.getContent(noSuchURI, monitor);
		assertNotNull(result);
		assertTrue(result.isEmpty(), "not empty: " + result);
	}

	@Test
	public void testOpenThingy() throws Exception {
		FakeContentProvider.returnValue = FAKE_DECOMPILED_SOURCE;
		URI noSuchURI = JDTUtils.toURI("file://this/is/Some.thingy");

		assertEquals(FAKE_DECOMPILED_SOURCE, provider.getContent(noSuchURI, monitor));
	}

	@Test
	public void testOpenNothing() throws Exception {
		String result = provider.getContent(null, monitor);
		assertNull(result);
	}

	@Test
	public void testDecompileNothing() throws Exception {
		String result = provider.getSource(null, monitor);
		assertNull(result);
	}

	@Test
	public void testThrowsException() throws Exception {
		FakeContentProvider.returnValue = new Exception("Something bad happened here");

		String result = provider.getContent(sourcelessURI, monitor);

		assertNotNull(result);
		assertTrue(result.startsWith(FernFlowerDecompiler.DECOMPILER_HEADER), "disassembler header is missing from " + result);
		expectLoggedError("Something bad happened here");
	}

	@Test
	public void testDecompileThrowsException() throws Exception {
		FakeContentProvider.returnValue = new Exception("Something bad happened here");

		String result = provider.getSource(sourcelessClassFile, monitor);

		assertNotNull(result);
		assertTrue(result.startsWith(FernFlowerDecompiler.DECOMPILER_HEADER), "disassembler header is missing from " + result);
		expectLoggedError("Something bad happened here");
	}

	@Test
	public void testDefaultOrder() throws Exception {
		String result = provider.getContent(sourcelessURI, monitor);
		assertNotNull(result);
		assertTrue(result.startsWith(FernFlowerDecompiler.DECOMPILER_HEADER), "disassembler header is missing from " + result);
		expectLoggedError("You have more than one content provider installed:");
	}

	@Test
	public void testDecompileDefaultOrder() throws Exception {
		String result = provider.getSource(sourcelessClassFile, monitor);
		assertNotNull(result);
		assertTrue(result.startsWith(FernFlowerDecompiler.DECOMPILER_HEADER), "disassembler header is missing from " + result);
		expectLoggedError("You have more than one content provider installed:");
	}

	@Test
	public void testPreferExistingProviderClass() {
		FakeContentProvider.returnValue = FAKE_DECOMPILED_SOURCE;
		when(preferences.getPreferredContentProviderIds()).thenReturn(Arrays.asList("fakeContentProvider", "placeholderContentProvider"));

		assertEquals(FAKE_DECOMPILED_SOURCE, provider.getContent(sourcelessURI, monitor));
		assertTrue(logListener.getErrors().isEmpty(), logListener.getErrors().toString());
	}

	@Test
	public void testDecompilePreferExistingProviderClass() {
		FakeContentProvider.returnValue = FAKE_DECOMPILED_SOURCE;
		when(preferences.getPreferredContentProviderIds()).thenReturn(Arrays.asList("fakeContentProvider", "placeholderContentProvider"));

		assertEquals(FAKE_DECOMPILED_SOURCE, provider.getSource(sourcelessClassFile, monitor));
		assertTrue(logListener.getErrors().isEmpty(), logListener.getErrors().toString());
	}

	@Test
	public void testPreferNonExistingProviderClass() {
		when(preferences.getPreferredContentProviderIds()).thenReturn(Arrays.asList("placeholderContentProvider"));

		String result = provider.getContent(sourcelessURI, monitor);
		assertNotNull(result);
		assertTrue(result.startsWith(FernFlowerDecompiler.DECOMPILER_HEADER), "disassembler header is missing from " + result);
		expectLoggedInfo("placeholderContentProvider doesn't match IContentProvider. Skipping.");
	}

	@Test
	public void testDecompilePreferNonExistingProviderClass() {
		when(preferences.getPreferredContentProviderIds()).thenReturn(Arrays.asList("placeholderContentProvider"));

		String result = provider.getSource(sourcelessClassFile, monitor);
		assertNotNull(result);
		assertTrue(result.startsWith(FernFlowerDecompiler.DECOMPILER_HEADER), "disassembler header is missing from " + result);
		expectLoggedInfo("placeholderContentProvider doesn't match IDecompiler. Skipping.");
	}

	@Test
	public void testPreferUnknownExtension() {
		when(preferences.getPreferredContentProviderIds()).thenReturn(Arrays.asList("unknownContentProvider"));

		String result = provider.getContent(sourcelessURI, monitor);
		assertNotNull(result);
		assertTrue(result.startsWith(FernFlowerDecompiler.DECOMPILER_HEADER), "disassembler header is missing from " + result);
	}

	@Test
	public void testPreferDisassembler() throws Exception {
		when(preferences.getPreferredContentProviderIds()).thenReturn(Arrays.asList("disassemblerContentProvider"));

		String result = provider.getContent(sourcelessURI, monitor);
		assertNotNull(result);
		assertTrue(result.startsWith(FernFlowerDecompiler.DECOMPILER_HEADER), "disassembler header is missing from " + result);
		assertTrue(result.contains("public class BigDecimal extends Number implements Comparable"), "unexpected body content " + result);
	}

	@Test
	public void testDisassembleInnerClass() throws Exception {
		when(preferences.getPreferredContentProviderIds()).thenReturn(Arrays.asList("disassemblerContentProvider"));

		sourcelessURI = JDTUtils.toURI(ClassFileUtil.getURI(project, "java.util.Map"));
		sourcelessClassFile = JDTUtils.resolveClassFile(sourcelessURI);

		String result = provider.getContent(sourcelessURI, monitor);
		assertNotNull(result);
		assertTrue(result.startsWith(FernFlowerDecompiler.DECOMPILER_HEADER), "disassembler header is missing from " + result);
		assertTrue(result.contains("interface Entry"), "unexpected body content " + result);

		sourcelessURI = JDTUtils.toURI(ClassFileUtil.getURI(project, "java.util.Map$Entry"));
		// Decompiling the inner class directly should include the outer class code
		result = provider.getContent(sourcelessURI, monitor);
		assertNotNull(result);
		assertTrue(result.startsWith(FernFlowerDecompiler.DECOMPILER_HEADER), "disassembler header is missing from " + result);
		assertTrue(result.contains("public interface Map<"), "unexpected body content " + result);

	}

	@Test
	public void testDecompileLineMappings() throws Exception {
		importProjects("eclipse/reference");
		IProject project = WorkspaceHelper.getProject("reference");
		URI sourcelessURI = JDTUtils.toURI(ClassFileUtil.getURI(project, "org.sample.Foo"));
		IClassFile classFile = JDTUtils.resolveClassFile(sourcelessURI);
		when(preferences.getPreferredContentProviderIds()).thenReturn(Arrays.asList("fernflowerContentProvider"));

		DecompilerResult result = provider.getSourceResult(classFile, monitor);
		assertNotNull(result);
		assertNotNull(result.getOriginalLineMappings());
		assertEquals(6, result.getOriginalLineMappings().length);
		assertEquals(11, result.getOriginalLineMappings()[0]);
		assertEquals(12, result.getOriginalLineMappings()[1]);
		assertNotNull(result.getDecompiledLineMappings());
		assertEquals(6, result.getDecompiledLineMappings().length);
	}

	@Test
	public void testCancelMonitor() {
		FakeContentProvider.returnValue = monitor;

		String result = provider.getContent(sourcelessURI, monitor);
		assertTrue(monitor.isCanceled());
		assertNotNull(result);
		assertTrue(result.isEmpty(), "not empty");
	}

	@Test
	public void testExpectPreferences() {
		provider.getContent(sourcelessURI, monitor);
		assertEquals(preferences, FakeContentProvider.preferences, "preferences not set");
	}

	@Test
	public void testNoCaching() {
		FakeContentProvider.returnValue = "some value";
		assertEquals(FakeContentProvider.returnValue, provider.getContent(sourcelessURI, monitor));

		FakeContentProvider.returnValue = "something else";
		assertEquals(FakeContentProvider.returnValue, provider.getContent(sourcelessURI, monitor));
	}

	private void expectLoggedError(String expected) {
		assertTrue(logListener.getErrors().stream().filter(e -> e.contains(expected)).findAny().isPresent(), "expected error " + expected);
	}

	private void expectLoggedInfo(String expected) {
		assertTrue(logListener.getInfos().stream().filter(e -> e.contains(expected)).findAny().isPresent(), "expected info " + expected);
	}
}
