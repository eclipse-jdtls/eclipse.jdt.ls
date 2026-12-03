/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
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
package org.eclipse.jdt.ls.core.internal.jsh;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.WorkingCopyOwner;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.manipulation.CoreASTProvider;
import org.eclipse.jdt.ls.core.internal.JavaClientConnection;
import org.eclipse.jdt.ls.core.internal.JavaLanguageServerPlugin;
import org.eclipse.jdt.ls.core.internal.ProjectUtils;
import org.eclipse.jdt.ls.core.internal.ResourceUtils;
import org.eclipse.jdt.ls.core.internal.handlers.BaseDiagnosticsHandler;
import org.eclipse.jdt.ls.core.internal.handlers.JsonRpcHelpers;
import org.eclipse.jdt.ls.core.internal.jsh.JshSnippetWrapper.JshWrapResult;
import org.eclipse.jdt.ls.core.internal.managers.ProjectsManager;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.Document;
import org.eclipse.jface.text.IDocument;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentContentChangeEvent;
import org.eclipse.text.edits.DeleteEdit;
import org.eclipse.text.edits.InsertEdit;
import org.eclipse.text.edits.MalformedTreeException;
import org.eclipse.text.edits.ReplaceEdit;
import org.eclipse.text.edits.TextEdit;

/**
 * Owns the lifecycle of the synthetic working copies backing open .jsh files: one per URI,
 * created on open, re-wrapped and reconciled on change, discarded on close.
 * <p>
 * Production code should go through {@link #getInstance()}; tests construct their own instance
 * directly to avoid cross-test interference.
 */
public class JshDocumentManager {

	private static final JshDocumentManager INSTANCE = new JshDocumentManager();

	public static JshDocumentManager getInstance() {
		return INSTANCE;
	}

	private static final WorkingCopyOwner OWNER = new WorkingCopyOwner() {
	};

	/**
	 * Explicitly set only by tests, which construct their own {@code JshDocumentManager} instance
	 * (rather than using {@link #getInstance()}) precisely so they can observe published
	 * diagnostics without depending on {@link JavaLanguageServerPlugin}'s real, server-wide
	 * connection - which is only wired once an actual LSP client has connected, not in most unit
	 * test setups. Production code (the singleton instance) leaves this unset and falls back to
	 * that real connection.
	 */
	private volatile JavaClientConnection clientConnection;

	public void setClientConnection(JavaClientConnection clientConnection) {
		this.clientConnection = clientConnection;
	}

	private JavaClientConnection getClientConnection() {
		return clientConnection != null ? clientConnection : JavaLanguageServerPlugin.getInstance().getClientConnection();
	}

	/**
	 * Every open .jsh file gets its own synthetic compilation unit name so concurrently open .jsh
	 * files never collide in the same package.
	 */
	private static final AtomicLong COUNTER = new AtomicLong();

	private final ConcurrentHashMap<String, JshDocument> documents = new ConcurrentHashMap<>();

	/**
	 * The last content a {@link #didOpen} call for a given URI was asked to open, kept around only
	 * for as long as that open hasn't yet produced a {@link JshDocument} - see
	 * {@link #didChange(String, List)}'s fallback for why.
	 */
	private final ConcurrentHashMap<String, String> pendingOpenContent = new ConcurrentHashMap<>();

	/**
	 * Opens (or re-opens) the .jsh document at the given URI, creating its backing synthetic
	 * working copy against the nearest enclosing real project's classpath (falling back to the
	 * shared default project if the file isn't under any real project).
	 */
	public void didOpen(String uri, String content) {
		// Recorded unconditionally, before project resolution can throw, so a failed open's content
		// isn't simply lost - see didChange's fallback below for why that matters.
		pendingOpenContent.put(uri, content == null ? "" : content);
		try {
			IJavaProject project = resolveProject(uri);
			IPackageFragment pkg = findScratchpadPackage(project);
			if (pkg == null) {
				JavaLanguageServerPlugin.logError("Could not find a source package fragment to host .jsh scratchpad for " + uri);
				return;
			}
			// The class name inside the wrapped source must match this unit's file name exactly
			// (minus ".java"), same as any other top-level public type - otherwise every .jsh file
			// would carry a permanent, wrapper-induced "type must match file name" diagnostic.
			String className = JshSnippetWrapper.SCRATCHPAD_CLASS_NAME + "_" + COUNTER.incrementAndGet();
			ICompilationUnit cu = pkg.getCompilationUnit(className + ".java").getWorkingCopy(OWNER, new NullProgressMonitor());
			JshDocument document = new JshDocument(cu, className, uri, this);
			document.setContent(content);
			// A duplicate didOpen for the same URI (or a didChange-without-prior-didOpen fallback
			// racing with a real didOpen) would otherwise leak the previous working copy forever -
			// discard just its working copy, not a full dispose(), since dispose() also clears
			// diagnostics for uri and setContent(content) above already published the new document's.
			JshDocument previous = documents.put(uri, document);
			if (previous != null) {
				previous.discardWorkingCopyQuietly();
			}
			pendingOpenContent.remove(uri);
		} catch (CoreException e) {
			JavaLanguageServerPlugin.logException("Failed to open .jsh document " + uri, e);
		}
	}

	/**
	 * Applies a batch of (possibly incremental, range-based) content changes to the .jsh document
	 * at the given URI, the same way changes to a normal open Java file are applied - necessary
	 * since the LSP client negotiates one text-document sync mode for the whole server, so .jsh
	 * files get the same incremental change events real .java files do, not whole-file replacements.
	 */
	public void didChange(String uri, List<TextDocumentContentChangeEvent> changes) {
		JshDocument document = documents.get(uri);
		if (document == null) {
			// Shouldn't normally happen in the simple out-of-order/duplicate-notification case this
			// was originally written for - but it also covers a didOpen that failed (e.g. a transient
			// CoreException resolving the project): since that didOpen never stored a JshDocument, the
			// content it was given would otherwise be silently lost here, leaving this retry's base
			// empty instead of whatever the client's buffer actually held before this change - and
			// since changes can be incremental (range-based), applying them to the wrong base produces
			// wrong content, not just a missing one. pendingOpenContent is exactly that content, kept
			// around by didOpen for precisely as long as it hasn't yet produced a document.
			didOpen(uri, pendingOpenContent.getOrDefault(uri, ""));
			document = documents.get(uri);
			if (document == null) {
				return;
			}
		}
		document.applyChanges(changes);
	}

	public void didClose(String uri) {
		pendingOpenContent.remove(uri);
		JshDocument document = documents.remove(uri);
		if (document != null) {
			document.dispose();
		}
	}

	/**
	 * @return the current synthetic document for the given URI, or {@code null} if it isn't open
	 *         (or isn't a .jsh document at all). {@code null} itself is a valid, non-throwing input
	 *         (returns {@code null}) - {@link ConcurrentHashMap} doesn't tolerate a null key, and
	 *         callers like {@code JDTUtils.resolveCompilationUnit}/{@code isJshDocument} are
	 *         sometimes invoked with a null or not-yet-validated URI.
	 */
	public JshDocument get(String uri) {
		return uri == null ? null : documents.get(uri);
	}

	/**
	 * The reverse of {@link #get(String)}: resolves the original .jsh URI backing a given
	 * synthetic working copy. Used so generic, URI-based machinery (e.g. completion item resolve,
	 * which re-looks-up a compilation unit from a URI round-tripped through {@code toURI(cu)})
	 * transparently works for .jsh files without every call site needing its own .jsh branch.
	 *
	 * @return the URI of the .jsh document backed by {@code cu}, or {@code null} if {@code cu}
	 *         isn't currently backing any open .jsh document
	 */
	public String findUri(ICompilationUnit cu) {
		for (Map.Entry<String, JshDocument> entry : documents.entrySet()) {
			if (entry.getValue().getWorkingCopy().equals(cu)) {
				return entry.getKey();
			}
		}
		return null;
	}

	private static IJavaProject resolveProject(String uri) throws CoreException {
		IPath filePath = ResourceUtils.canonicalFilePathFromURI(uri);
		IProject bestMatch = null;
		if (filePath != null) {
			for (IProject project : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
				if (Objects.equals(project, ProjectsManager.getDefaultProject()) || !ProjectUtils.isJavaProject(project)) {
					continue;
				}
				IPath projectLocation = project.getLocation();
				if (projectLocation != null && projectLocation.isPrefixOf(filePath)
						&& (bestMatch == null || projectLocation.segmentCount() > bestMatch.getLocation().segmentCount())) {
					bestMatch = project;
				}
			}
		}
		if (bestMatch != null) {
			return JavaCore.create(bestMatch);
		}
		// Unlike a real project (already created by whatever imported it), the shared default
		// project is only ever a lazily-created fallback for files outside any real project - see
		// JDTUtils.getFakeCompilationUnit, which creates it the same way for a standalone .java
		// file. Nothing else creates it on the .jsh didOpen path, since that path intentionally
		// bypasses BaseDocumentLifeCycleHandler#didOpen's normal unmanaged-file handling (see
		// JDTUtils#useJshHandling's javadoc) - without this, getPackageFragmentRoots() below throws
		// "jdt.ls-java-project does not exist" for every .jsh file opened outside a real project.
		IProject defaultProject = ProjectsManager.getDefaultProject();
		if (!defaultProject.exists() || !ProjectUtils.isJavaProject(defaultProject)) {
			// ProjectsManager.createJavaProject calls project.create()/project.open() before the
			// steps that actually make it a Java project (setting the nature, creating the src/bin
			// folders, setRawClasspath) - so a prior call that failed partway through one of those
			// later steps (e.g. a transient CoreException from setRawClasspath) leaves the project
			// resource behind, existing but not a Java project. createJavaProject itself exits early
			// whenever the project already exists, so it would otherwise keep reusing that same
			// broken project forever instead of retrying - delete it first so setup runs from scratch.
			if (defaultProject.exists()) {
				defaultProject.delete(true, true, new NullProgressMonitor());
			}
			ProjectsManager.createJavaProject(defaultProject, new NullProgressMonitor());
			ProjectsManager.cleanupResources(defaultProject);
		}
		return JavaCore.create(defaultProject);
	}

	private static IPackageFragment findScratchpadPackage(IJavaProject project) throws JavaModelException {
		for (IPackageFragmentRoot root : project.getPackageFragmentRoots()) {
			if (root.getKind() == IPackageFragmentRoot.K_SOURCE) {
				return root.getPackageFragment("");
			}
		}
		return null;
	}

	/**
	 * A single open .jsh file's synthetic working copy plus the offset mapping for its current
	 * content.
	 */
	public static final class JshDocument {

		private final ICompilationUnit workingCopy;
		private final String className;
		private final String uri;
		private final JshDocumentManager owner;
		private final IDocument rawDocument = new Document();
		private volatile JshWrapResult wrapResult;

		private JshDocument(ICompilationUnit workingCopy, String className, String uri, JshDocumentManager owner) {
			this.workingCopy = workingCopy;
			this.className = className;
			this.uri = uri;
			this.owner = owner;
		}

		void setContent(String content) {
			rawDocument.set(content == null ? "" : content);
			pushToSyntheticBuffer();
		}

		/**
		 * Applies each change event to {@link #rawDocument} in order - mirroring
		 * {@code BaseDocumentLifeCycleHandler.handleChanged}'s handling for real Java files - then
		 * pushes the resulting raw content, re-wrapped, into the synthetic working copy's buffer.
		 */
		void applyChanges(List<TextDocumentContentChangeEvent> changes) {
			try {
				for (TextDocumentContentChangeEvent changeEvent : changes) {
					Range range = changeEvent.getRange();
					int startOffset;
					int length;
					if (range != null) {
						Position start = range.getStart();
						Position end = range.getEnd();
						startOffset = JsonRpcHelpers.toOffset(rawDocument, start.getLine(), start.getCharacter());
						int endOffset = JsonRpcHelpers.toOffset(rawDocument, end.getLine(), end.getCharacter());
						length = endOffset - startOffset;
					} else {
						// No range means the whole document was replaced.
						startOffset = 0;
						length = rawDocument.getLength();
					}

					String text = changeEvent.getText();
					TextEdit edit;
					if (length == 0) {
						edit = new InsertEdit(startOffset, text);
					} else if (text.isEmpty()) {
						edit = new DeleteEdit(startOffset, length);
					} else {
						edit = new ReplaceEdit(startOffset, length, text);
					}
					edit.apply(rawDocument, TextEdit.NONE);
				}
				pushToSyntheticBuffer();
			} catch (BadLocationException | MalformedTreeException e) {
				JavaLanguageServerPlugin.logException("Failed to apply .jsh document changes", e);
			}
		}

		private void pushToSyntheticBuffer() {
			JshWrapResult result = JshSnippetWrapper.wrap(rawDocument.get(), className);
			try {
				workingCopy.getBuffer().setContents(result.getWrappedSource());
				workingCopy.makeConsistent(new NullProgressMonitor());
				this.wrapResult = result;
			} catch (JavaModelException e) {
				JavaLanguageServerPlugin.logException("Failed to update .jsh synthetic working copy", e);
				return;
			}
			publishDiagnostics();
		}

		/**
		 * Reconciles the synthetic unit and publishes its problems against the original .jsh URI,
		 * with ranges translated back to that document's coordinates. Problems that fall entirely
		 * inside the generated header/footer (i.e. {@link JshWrapResult#toOriginalOffset} returns
		 * {@code -1} for one of their endpoints) are wrapper-induced noise and dropped rather than
		 * surfaced - the only case this is currently known to actually happen is if the synthetic
		 * class/file naming were ever wrong again (see the file-name/class-name mismatch this class
		 * already fixed once), so an empty result here most likely means a real naming regression,
		 * not an absence of problems to filter.
		 */
		private void publishDiagnostics() {
			JavaClientConnection connection = owner.getClientConnection();
			if (connection == null) {
				return;
			}
			CompilationUnit astRoot = CoreASTProvider.getInstance().getAST(workingCopy, CoreASTProvider.WAIT_YES, new NullProgressMonitor());
			if (astRoot == null) {
				return;
			}
			List<IProblem> problems = Arrays.asList(astRoot.getProblems());
			boolean isDiagnosticTagSupported = JavaLanguageServerPlugin.getPreferencesManager() != null
					&& JavaLanguageServerPlugin.getPreferencesManager().getClientPreferences().isDiagnosticTagSupported();
			List<Diagnostic> diagnostics = BaseDiagnosticsHandler.toDiagnosticsArray(workingCopy, problems, isDiagnosticTagSupported);
			List<Diagnostic> translated = new ArrayList<>();
			for (Diagnostic diagnostic : diagnostics) {
				Range originalRange = toOriginalRange(diagnostic.getRange());
				if (originalRange == null) {
					continue;
				}
				diagnostic.setRange(originalRange);
				translated.add(diagnostic);
			}
			connection.publishDiagnostics(new PublishDiagnosticsParams(ResourceUtils.toClientUri(uri), translated));
		}

		private void clearDiagnostics() {
			JavaClientConnection connection = owner.getClientConnection();
			if (connection != null) {
				connection.publishDiagnostics(new PublishDiagnosticsParams(ResourceUtils.toClientUri(uri), Collections.emptyList()));
			}
		}

		void dispose() {
			clearDiagnostics();
			discardWorkingCopyQuietly();
		}

		/**
		 * Discards the working copy without touching diagnostics - unlike {@link #dispose()}, for use
		 * when a document is being replaced (not closed) and another, already-published set of
		 * diagnostics for the same uri must not be clobbered with an empty one.
		 */
		void discardWorkingCopyQuietly() {
			try {
				workingCopy.discardWorkingCopy();
			} catch (JavaModelException e) {
				JavaLanguageServerPlugin.logException("Failed to discard .jsh synthetic working copy", e);
			}
		}

		public ICompilationUnit getWorkingCopy() {
			return workingCopy;
		}

		public JshWrapResult getWrapResult() {
			return wrapResult;
		}

		/**
		 * @return the per-document-unique synthetic class name backing this script (e.g.
		 *         {@code __JdtLsJshScratchpad___1}) - exposed so generic, element-label-based UI
		 *         (e.g. hover) can strip this implementation detail back out before it reaches the
		 *         user, the same way {@link JshDocumentManager#findUri} lets URI-based machinery
		 *         transparently resolve back to the original .jsh document.
		 */
		public String getClassName() {
			return className;
		}

		/**
		 * @param originalPosition a line/character position in the original .jsh document
		 * @return the corresponding offset into the synthetic wrapped source, for use with e.g.
		 *         {@link ICompilationUnit#codeComplete}, or {@code -1} if the position doesn't
		 *         resolve against the current content - e.g. a request computed against a document
		 *         state that a concurrent {@code didChange} has since replaced
		 */
		public int toSyntheticOffset(Position originalPosition) {
			int originalOffset = JsonRpcHelpers.toOffset(rawDocument, originalPosition.getLine(), originalPosition.getCharacter());
			JshWrapResult result = wrapResult;
			if (originalOffset < 0 || result == null) {
				return -1;
			}
			try {
				return result.toSyntheticOffset(originalOffset);
			} catch (IllegalArgumentException e) {
				return -1;
			}
		}

		/**
		 * @param syntheticOffset an offset into the synthetic wrapped source
		 * @return the corresponding line/character position in the original .jsh document, or
		 *         {@code null} if the offset falls inside the generated header/footer
		 */
		public Position toOriginalPosition(int syntheticOffset) {
			int originalOffset = wrapResult.toOriginalOffset(syntheticOffset);
			if (originalOffset < 0) {
				return null;
			}
			try {
				int line = rawDocument.getLineOfOffset(originalOffset);
				int character = originalOffset - rawDocument.getLineOffset(line);
				return new Position(line, character);
			} catch (BadLocationException e) {
				return null;
			}
		}

		/**
		 * @param syntheticPosition a line/character position in the synthetic wrapped source (as
		 *            returned by, e.g., a completion proposal's text edit)
		 * @return the corresponding position in the original .jsh document, or {@code null} if it
		 *         falls inside the generated header/footer
		 */
		public Position toOriginalPosition(Position syntheticPosition) {
			try {
				int syntheticOffset = JsonRpcHelpers.toOffset(workingCopy.getBuffer(), syntheticPosition.getLine(), syntheticPosition.getCharacter());
				return toOriginalPosition(syntheticOffset);
			} catch (JavaModelException e) {
				JavaLanguageServerPlugin.logException("Failed to translate .jsh completion position", e);
				return null;
			}
		}

		/**
		 * @param syntheticRange a range in the synthetic wrapped source
		 * @return the corresponding range in the original .jsh document, or {@code null} if either
		 *         endpoint falls outside the original content
		 */
		public Range toOriginalRange(Range syntheticRange) {
			Position start = toOriginalPosition(syntheticRange.getStart());
			Position end = toOriginalRangeEndPosition(syntheticRange.getEnd());
			if (start == null || end == null) {
				return null;
			}
			return new Range(start, end);
		}

		/**
		 * Like {@link #toOriginalPosition(Position)}, but for a range's end position specifically -
		 * see {@link JshWrapResult#toOriginalRangeEndOffset(int)} for why this needs to be more lenient
		 * than a single, standalone position (e.g. a hover or completion position) would be.
		 */
		private Position toOriginalRangeEndPosition(Position syntheticPosition) {
			try {
				int syntheticOffset = JsonRpcHelpers.toOffset(workingCopy.getBuffer(), syntheticPosition.getLine(), syntheticPosition.getCharacter());
				int originalOffset = wrapResult.toOriginalRangeEndOffset(syntheticOffset);
				if (originalOffset < 0) {
					return null;
				}
				int line = rawDocument.getLineOfOffset(originalOffset);
				int character = originalOffset - rawDocument.getLineOffset(line);
				return new Position(line, character);
			} catch (JavaModelException | BadLocationException e) {
				JavaLanguageServerPlugin.logException("Failed to translate .jsh range-end position", e);
				return null;
			}
		}

	}

}
