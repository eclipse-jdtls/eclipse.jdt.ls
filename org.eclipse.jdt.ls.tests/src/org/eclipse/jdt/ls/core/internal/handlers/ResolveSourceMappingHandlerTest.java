/*******************************************************************************
 * Copyright (c) 2020 Microsoft Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 *     Microsoft Corporation - initial API and implementation
*******************************************************************************/

package org.eclipse.jdt.ls.core.internal.handlers;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.eclipse.jdt.ls.core.internal.managers.AbstractProjectsManagerBasedTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

public class ResolveSourceMappingHandlerTest extends AbstractProjectsManagerBasedTest {

	// All tests only read from "quickstart-quickstart2"; import it once and reuse it instead of
	// reimporting/deleting it before and after every test. See issue #3621.
	@Override
	protected boolean reuseProjectsAcrossTests() {
		return true;
	}

	@org.junit.jupiter.api.AfterAll
	public static void tearDownSharedProject() throws Exception {
		org.eclipse.jdt.ls.core.internal.WorkspaceHelper.deleteAllProjects();
		java.io.File workspaceDir = new java.io.File("target", "workingProjects");
		org.apache.commons.io.FileUtils.deleteQuietly(workspaceDir);
		org.junit.jupiter.api.Assertions.assertFalse(workspaceDir.exists(), "Failed to delete " + workspaceDir);
	}

	@BeforeEach
	public void setup() throws Exception {
		importProjectOnce("maven/quickstart2", "quickstart-quickstart2");
	}

	@Test
	public void testResolveSourceUri() {
		String uri = ResolveSourceMappingHandler.resolveStackTraceLocation("at quickstart.AppTest.shouldAnswerWithTrue(AppTest.java:10)", Arrays.asList("quickstart-quickstart2"));
		assertTrue(uri.startsWith("file://"));
		assertTrue(uri.contains("quickstart2/src/test/java/quickstart/AppTest.java"));
	}

	@Test
	public void testResolveKotlinDerivedSources() {
		String uri = ResolveSourceMappingHandler.resolveStackTraceLocation("at okhttp3.OkHttpClient.<init>(OkHttpClient.kt)", Arrays.asList("quickstart-quickstart2"));
		assertTrue(uri.startsWith("jdt://contents/okhttp-jvm-5.3.2.jar/okhttp3/OkHttpClient.kt"), "Unexpected URI: " + uri);
		assertTrue(uri.contains("com%5C/squareup%5C/okhttp3%5C/okhttp-jvm%5C/5.3.2%5C/okhttp-jvm-5.3.2.jar"));
	}

	@Test
	public void testResolveScalaDerivedSources() {
		String uri = ResolveSourceMappingHandler.resolveStackTraceLocation("at akka.actor.Actor.$init$(Actor.scala:492)", Arrays.asList("quickstart-quickstart2"));
		assertTrue(uri.startsWith("jdt://contents/akka-actor_2.13-2.8.8.jar/akka.actor/Actor.scala"), "Unexpected URI: " + uri);
		assertTrue(uri.contains("com%5C/typesafe%5C/akka%5C/akka-actor_2.13%5C/2.8.8%5C/akka-actor_2.13-2.8.8.jar"));
	}

	@Test
	public void testResolveDependencyUri() {
		String uri = ResolveSourceMappingHandler.resolveStackTraceLocation("at org.junit.Assert.assertEquals(Assert.java:117)", Arrays.asList("quickstart-quickstart2"));
		assertTrue(uri.startsWith("jdt://contents/junit-4.13.jar/org.junit/Assert.java"));
		assertTrue(uri.contains(
				"junit%5C/junit%5C/4.13%5C/junit-4.13.jar=/maven.pomderived=/true=/=/test=/true=/=/maven.groupId=/junit=/=/maven.artifactId=/junit=/=/maven.version=/4.13=/=/maven.scope=/test=/=/maven.pomderived=/true=/%3Corg.junit%28Assert.class"));
	}

	@Test
	public void testResolveDependencyUriWithoutGivingProjectNames() {
		String uri = ResolveSourceMappingHandler.resolveStackTraceLocation("at org.junit.Assert.assertEquals(Assert.java:117)", null);
		assertTrue(uri.startsWith("jdt://contents/junit-4.13.jar/org.junit/Assert.java"));
		assertTrue(uri.contains(
				"junit%5C/4.13%5C/junit-4.13.jar=/maven.pomderived=/true=/=/test=/true=/=/maven.groupId=/junit=/=/maven.artifactId=/junit=/=/maven.version=/4.13=/=/maven.scope=/test=/=/maven.pomderived=/true=/%3Corg.junit%28Assert.class"));
	}
}
