/*******************************************************************************
 * Copyright (c) 2019 Red Hat Inc. and others.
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
package org.eclipse.jdt.ls.core.internal;

import static org.eclipse.jdt.ls.core.internal.ResourceUtils.toGlobPattern;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Platform;
import org.eclipse.lsp4j.RelativePattern;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

public class ResourceUtilsTest {

	@Test
	public void testToGlobPattern() {
		assertNull(toGlobPattern(null));
		assertEquals(Either.forLeft("/foo/bar/**"), toGlobPattern(Path.forPosix("/foo/bar")));
		assertEquals(Either.forLeft("/foo/bar/**"), toGlobPattern(Path.forPosix("/foo/bar/")));
		assertEquals(Either.forLeft("**/foo/bar/**"), toGlobPattern(Path.forWindows("c:/foo/bar/")));
		assertEquals(Either.forLeft("**/foo/bar/**"), toGlobPattern(Path.forWindows("c:\\foo\\bar")));
		assertEquals(Either.forRight(new RelativePattern(Either.forRight("file:/foo/bar"), "foo.jar")), toGlobPattern(Path.forPosix("/foo/bar/foo.jar")));
	}

	@Test
	public void testGetLongestCommonPath() {
		assertNull(ResourceUtils.getLongestCommonPath(new IPath[0]));
		IPath[] input = new IPath[] {
			new Path("C:", "/test/test1.java"),
			new Path("D:", "/test/test2.java")
		};
		assertNull(ResourceUtils.getLongestCommonPath(input));

		input = new IPath[] {
			new Path("C:", "/work/src/org/eclipse/test1.java"),
			new Path("C:", "/work/src/org/eclipse/test2.java"),
			new Path("C:", "/work/src/org/eclipse/test3.java"),
		};
		IPath commonPath = ResourceUtils.getLongestCommonPath(input);
		assertNotNull(commonPath);
		assertEquals("C:/work/src/org/eclipse", commonPath.toPortableString());

		input = new IPath[] {
			new Path("/work/src/org/eclipse/jdt/ls/test1.java"),
			new Path("/work/src/org/eclipse/jdt/core/test2.java"),
			new Path("/work/src/org/eclipse/test3.java"),
		};
		commonPath = ResourceUtils.getLongestCommonPath(input);
		assertNotNull(commonPath);
		assertEquals("/work/src/org/eclipse", commonPath.toPortableString());
	}

	@Test
	public void testURIWithQuery() {
		String uriStr = "file:///home/user/vscode?windowId=_blank";
		IPath path = ResourceUtils.canonicalFilePathFromURI(uriStr);
		String expected = Path.fromOSString("/home/user/vscode").toString();
		String result = path.toString();
		String os = Platform.getOS();
		if (Platform.OS_WIN32.equals(os) || Platform.OS_MACOSX.equals(os)) {
			assertTrue(result.endsWith(expected));
		} else {
			assertEquals(expected, result);
		}
	}

	@Test
	public void testUncUriPreservesAuthority() {
		Assumptions.assumeTrue(Platform.OS_WIN32.equals(Platform.getOS()));
		IPath path = ResourceUtils.canonicalFilePathFromURI("file://server/share/project?windowId=_blank");
		assertNotNull(path);
		assertTrue(path.isUNC());
		assertEquals("//server/share/project", path.toPortableString());

		IPath fourSlashPath = ResourceUtils.canonicalFilePathFromURI("file:////server/share/project");
		assertNotNull(fourSlashPath);
		assertTrue(fourSlashPath.isUNC());
		assertEquals("//server/share/project", fourSlashPath.toPortableString());
	}
}
