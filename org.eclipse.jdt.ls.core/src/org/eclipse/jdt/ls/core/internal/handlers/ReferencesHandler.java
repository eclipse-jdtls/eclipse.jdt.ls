/*******************************************************************************
 * Copyright (c) 2016-2017 Red Hat Inc. and others.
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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.IAnnotation;
import org.eclipse.jdt.core.IClassFile;
import org.eclipse.jdt.core.IClasspathContainer;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IMemberValuePair;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeRoot;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchMatch;
import org.eclipse.jdt.core.search.SearchParticipant;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.core.search.SearchRequestor;
import org.eclipse.jdt.internal.corext.codemanipulation.GetterSetterUtil;
import org.eclipse.jdt.ls.core.internal.JDTUtils;
import org.eclipse.jdt.ls.core.internal.JavaLanguageServerPlugin;
import org.eclipse.jdt.ls.core.internal.SearchUtils;
import org.eclipse.jdt.ls.core.internal.preferences.PreferenceManager;
import org.eclipse.jdt.ls.core.internal.preferences.Preferences.SearchScope;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.ReferenceParams;

public final class ReferencesHandler {

	private final PreferenceManager preferenceManager;

	public ReferencesHandler(PreferenceManager preferenceManager) {
		this.preferenceManager = preferenceManager;
	}

	private IJavaSearchScope createSearchScope(IJavaElement elementToSearch) throws JavaModelException {
		IJavaProject[] projects = JavaCore.create(ResourcesPlugin.getWorkspace().getRoot()).getJavaProjects();
		SearchScope searchScope = preferenceManager.getPreferences().getSearchScope();
		int includeMask = IJavaSearchScope.SOURCES | IJavaSearchScope.REFERENCED_PROJECTS;
		if (searchScope != SearchScope.projectOnly) {
			includeMask |= IJavaSearchScope.APPLICATION_LIBRARIES;
			if (isInsideJRE(elementToSearch)) {
				includeMask |= IJavaSearchScope.SYSTEM_LIBRARIES;
			}
		}
		if (searchScope == SearchScope.main) {
			return SearchEngine.createJavaSearchScope(true, projects, includeMask);
		}
		return SearchEngine.createJavaSearchScope(projects, includeMask);
	}

	public List<Location> findReferences(ReferenceParams param, IProgressMonitor monitor) {
		final List<Location> locations = new ArrayList<>();
		ITypeRoot typeRoot = null;
		try {
			boolean returnCompilationUnit = preferenceManager == null ? false : preferenceManager.isClientSupportsClassFileContent() && (preferenceManager.getPreferences().isIncludeDecompiledSources());
			typeRoot = JDTUtils.resolveTypeRoot(param.getTextDocument().getUri(), returnCompilationUnit, monitor);
			if (typeRoot == null) {
				return locations;
			}
			IJavaElement elementToSearch = JDTUtils.findElementAtSelection(typeRoot, param.getPosition().getLine(), param.getPosition().getCharacter(), this.preferenceManager, monitor);
			if (elementToSearch == null) {
				int offset = JsonRpcHelpers.toOffset(typeRoot.getBuffer(), param.getPosition().getLine(), param.getPosition().getCharacter());
				elementToSearch = typeRoot.getElementAt(offset);
			}
			if (elementToSearch == null) {
				return locations;
			}
			search(elementToSearch, locations, monitor, param.getContext().isIncludeDeclaration());
			if (monitor.isCanceled()) {
				return Collections.emptyList();
			}
			if (preferenceManager.getPreferences().isIncludeAccessors() && elementToSearch instanceof IField field) { // IField
				IMethod getter = GetterSetterUtil.getGetter(field);
				if (getter != null) {
					search(getter, locations, monitor, false);
				}
				if (monitor.isCanceled()) {
					return Collections.emptyList();
				}
				IMethod setter = GetterSetterUtil.getSetter(field);
				if (setter != null) {
					search(setter, locations, monitor, false);
				}
				if (monitor.isCanceled()) {
					return Collections.emptyList();
				}
				String builderName = getBuilderName(field);
				IType builder = field.getJavaProject().findType(builderName);
				if (monitor.isCanceled()) {
					return Collections.emptyList();
				}
				if (builder != null) {
					String fieldSignature = field.getTypeSignature();
					for (IMethod method : builder.getMethods()) {
						String[] parameters = method.getParameterTypes();
						if (parameters.length == 1 && field.getElementName().equals(method.getElementName()) && fieldSignature.equals(parameters[0])) {
							search(method, locations, monitor, false);
						}
					}
				}
				if (monitor.isCanceled()) {
					return Collections.emptyList();
				}
				IType declaringType = field.getDeclaringType();
				if (declaringType != null) {
					String fieldName = field.getElementName();
					List<IMethod> fluentMethods = new ArrayList<>();
					for (IMethod method : declaringType.getMethods()) {
						if (method.getElementName().equals(fieldName) && JDTUtils.isGenerated(method)) {
							fluentMethods.add(method);
						}
					}
					if (!fluentMethods.isEmpty()) {
						searchFluentAccessor(fluentMethods, field, locations, monitor);
						if (monitor.isCanceled()) {
							return Collections.emptyList();
						}
					}
				}
			}
		} catch (CoreException e) {
			JavaLanguageServerPlugin.logException("Find references failure ", e);
		} finally {
			JDTUtils.discardClassFileWorkingCopy(typeRoot);
		}
		return locations;
	}

	private void searchFluentAccessor(List<IMethod> fluentMethods, IField field, List<Location> locations, IProgressMonitor monitor) throws CoreException, JavaModelException {
		boolean includeClassFiles = preferenceManager.isClientSupportsClassFileContent();
		boolean includeDecompiledSources = preferenceManager.getPreferences().isIncludeDecompiledSources();
		SearchPattern pattern = null;
		for (IMethod method : fluentMethods) {
			SearchPattern methodPattern = SearchPattern.createPattern(method, IJavaSearchConstants.REFERENCES);
			if (methodPattern != null) {
				pattern = (pattern == null) ? methodPattern : SearchPattern.createOrPattern(pattern, methodPattern);
			}
		}
		if (pattern == null) {
			return;
		}
		SearchEngine engine = new SearchEngine();
		Set<IClassFile> processedClassFiles = new HashSet<>();
		engine.search(pattern, new SearchParticipant[] { SearchEngine.getDefaultSearchParticipant() }, createSearchScope(fluentMethods.get(0)), new SearchRequestor() {
			@Override
			public void acceptSearchMatch(SearchMatch match) throws CoreException {
				if (match.getAccuracy() == SearchMatch.A_INACCURATE) {
					return;
				}
				Object o = match.getElement();
				if (o instanceof IJavaElement element) {
					ICompilationUnit compilationUnit = (ICompilationUnit) element.getAncestor(IJavaElement.COMPILATION_UNIT);
					if (compilationUnit != null) {
						Location location = JDTUtils.toLocation(compilationUnit, match.getOffset(), match.getLength());
						locations.add(location);
					} else if (includeClassFiles) {
						IClassFile cf = (IClassFile) element.getAncestor(IJavaElement.CLASS_FILE);
						if (cf != null && cf.getSourceRange() != null) {
							Location location = JDTUtils.toLocation(cf, match.getOffset(), match.getLength());
							locations.add(location);
						} else if (includeDecompiledSources && cf != null && processedClassFiles.add(cf)) {
							if (element instanceof IMember member) {
								Location location = SearchUtils.searchOtherSources(member);
								if (location != null) {
									locations.add(location);
								}
							}
							List<Location> result = JDTUtils.searchDecompiledSources(cf, field.getElementName(), monitor);
							locations.addAll(result);
						}
					}
				}
			}
		}, monitor);
		if (includeClassFiles && includeDecompiledSources) {
			searchDecompiledFluentReferences(field, processedClassFiles, locations, monitor);
		}
	}

	private void searchDecompiledFluentReferences(IField field, Set<IClassFile> processedClassFiles, List<Location> locations, IProgressMonitor monitor) throws JavaModelException {
		IType declaringType = field.getDeclaringType();
		byte[] typeNameBytes = declaringType.getFullyQualifiedName().replace('.', '/').getBytes(StandardCharsets.UTF_8);
		IJavaProject javaProject = field.getJavaProject();
		for (IPackageFragmentRoot root : javaProject.getPackageFragmentRoots()) {
			if (monitor.isCanceled()) {
				return;
			}
			if (root.getKind() != IPackageFragmentRoot.K_BINARY || !root.isArchive()) {
				continue;
			}
			try {
				IClasspathEntry entry = root.getRawClasspathEntry();
				if (entry != null && entry.getEntryKind() == IClasspathEntry.CPE_CONTAINER) {
					IClasspathContainer container = JavaCore.getClasspathContainer(entry.getPath(), javaProject);
					if (container != null && container.getKind() == IClasspathContainer.K_DEFAULT_SYSTEM) {
						continue;
					}
				}
			} catch (JavaModelException e) {
				continue;
			}
			for (IJavaElement child : root.getChildren()) {
				if (monitor.isCanceled()) {
					return;
				}
				if (child instanceof IPackageFragment pkg) {
					try {
						for (IClassFile cf : pkg.getClassFiles()) {
							if (processedClassFiles.contains(cf)) {
								continue;
							}
							byte[] bytes = cf.getBytes();
							if (bytes != null && containsBytes(bytes, typeNameBytes)) {
								processedClassFiles.add(cf);
								List<Location> result = JDTUtils.searchDecompiledSources(cf, field.getElementName(), monitor);
								locations.addAll(result);
							}
						}
					} catch (JavaModelException e) {
						// skip unreadable class files
					}
				}
			}
		}
	}

	private static boolean containsBytes(byte[] haystack, byte[] needle) {
		for (int i = 0, end = haystack.length - needle.length; i <= end; i++) {
			boolean match = true;
			for (int j = 0; j < needle.length; j++) {
				if (haystack[i + j] != needle[j]) {
					match = false;
					break;
				}
			}
			if (match) {
				return true;
			}
		}
		return false;
	}

	private String getBuilderName(IField field) {
		IType declaringType = field.getDeclaringType();
		IAnnotation annotation = declaringType.getAnnotation("Builder");
		if (annotation == null || !annotation.exists()) {
			annotation = declaringType.getAnnotation("lombok.Builder");
		}
		if (annotation != null && annotation.exists()) {
			try {
				for (IMemberValuePair pair : annotation.getMemberValuePairs()) {
					if (pair.getValueKind() == IMemberValuePair.K_STRING) {
						String memberName = pair.getMemberName();
						Object value = pair.getValue();
						if ("builderClassName".equals(memberName) && value instanceof String stringValue && !stringValue.isEmpty()) {
							return declaringType.getFullyQualifiedName() + "." + stringValue;
						}
					}
				}
			} catch (JavaModelException e) {
				JavaLanguageServerPlugin.logException(e.getMessage(), e);
			}
		}
		return declaringType.getFullyQualifiedName() + "." + declaringType.getElementName() + "Builder";
	}

	// copied from org.eclipse.jdt.internal.ui.search.JavaSearchScopeFactory.isInsideJRE(IJavaElement)
	private boolean isInsideJRE(IJavaElement element) {
		IPackageFragmentRoot root = (IPackageFragmentRoot) element.getAncestor(IJavaElement.PACKAGE_FRAGMENT_ROOT);
		if (root != null) {
			try {
				IClasspathEntry entry = root.getRawClasspathEntry();
				if (entry.getEntryKind() == IClasspathEntry.CPE_CONTAINER) {
					IClasspathContainer container = JavaCore.getClasspathContainer(entry.getPath(), root.getJavaProject());
					return container != null && container.getKind() == IClasspathContainer.K_DEFAULT_SYSTEM;
				}
				return false;
			} catch (JavaModelException e) {
				JavaLanguageServerPlugin.logException(e);
			}
		}
		return true; // include JRE in doubt
	}

	// for test purpose only
	public void search(IJavaElement elementToSearch, final List<Location> locations, IProgressMonitor monitor, boolean isIncludeDeclaration) throws CoreException, JavaModelException {
		boolean includeClassFiles = preferenceManager.isClientSupportsClassFileContent();
		boolean includeDecompiledSources = preferenceManager.getPreferences().isIncludeDecompiledSources();
		SearchEngine engine = new SearchEngine();
		SearchPattern pattern = SearchPattern.createPattern(elementToSearch, IJavaSearchConstants.REFERENCES);
		if (isIncludeDeclaration) {
			SearchPattern patternDecl = SearchPattern.createPattern(elementToSearch, IJavaSearchConstants.DECLARATIONS);
			pattern = SearchPattern.createOrPattern(pattern, patternDecl);
		}
		engine.search(pattern, new SearchParticipant[] { SearchEngine.getDefaultSearchParticipant() }, createSearchScope(elementToSearch), new SearchRequestor() {

			@Override
			public void acceptSearchMatch(SearchMatch match) throws CoreException {
				if (match.getAccuracy() == SearchMatch.A_INACCURATE) {
					return;
				}
				Object o = match.getElement();
				if (o instanceof IJavaElement element) {
					ICompilationUnit compilationUnit = (ICompilationUnit) element.getAncestor(IJavaElement.COMPILATION_UNIT);
					if (compilationUnit != null) {
						Location location = JDTUtils.toLocation(compilationUnit, match.getOffset(), match.getLength());
						locations.add(location);
					} else if (includeClassFiles) {
						IClassFile cf = (IClassFile) element.getAncestor(IJavaElement.CLASS_FILE);
						if (cf != null && cf.getSourceRange() != null) {
							Location location = JDTUtils.toLocation(cf, match.getOffset(), match.getLength());
							locations.add(location);
						} else if (includeDecompiledSources && cf != null) {
							List<Location> result = JDTUtils.searchDecompiledSources(element, cf, false, false, monitor);
							locations.addAll(result);
						}
					}

				}
			}
		}, monitor);
	}

}
