/*******************************************************************************
 * Copyright (c) 2016-2019 Red Hat Inc. and others.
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
package org.eclipse.jdt.ls.core.internal.managers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.MalformedURLException;
import java.net.URI;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Hashtable;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

import org.apache.commons.io.FileUtils;
import org.codehaus.plexus.util.StringUtils;
import org.eclipse.buildship.core.internal.CorePlugin;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IWorkspaceRunnable;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IRegistryChangeEvent;
import org.eclipse.core.runtime.IRegistryChangeListener;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jdt.core.IBuffer;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.WorkingCopyOwner;
import org.eclipse.jdt.core.formatter.DefaultCodeFormatterConstants;
import org.eclipse.jdt.core.manipulation.CoreASTProvider;
import org.eclipse.jdt.launching.IVMInstall;
import org.eclipse.jdt.launching.IVMInstallType;
import org.eclipse.jdt.launching.JavaRuntime;
import org.eclipse.jdt.launching.environments.IExecutionEnvironment;
import org.eclipse.jdt.launching.environments.IExecutionEnvironmentsManager;
import org.eclipse.jdt.ls.core.internal.DocumentAdapter;
import org.eclipse.jdt.ls.core.internal.JDTUtils;
import org.eclipse.jdt.ls.core.internal.JavaClientConnection.JavaLanguageClient;
import org.eclipse.jdt.ls.core.internal.JavaLanguageServerPlugin;
import org.eclipse.jdt.ls.core.internal.JobHelpers;
import org.eclipse.jdt.ls.core.internal.ProgressReport;
import org.eclipse.jdt.ls.core.internal.ProjectUtils;
import org.eclipse.jdt.ls.core.internal.ResourceUtils;
import org.eclipse.jdt.ls.core.internal.SimpleLogListener;
import org.eclipse.jdt.ls.core.internal.TestVMType;
import org.eclipse.jdt.ls.core.internal.WorkspaceHelper;
import org.eclipse.jdt.ls.core.internal.handlers.BundleUtils;
import org.eclipse.jdt.ls.core.internal.handlers.ProgressReporterManager;
import org.eclipse.jdt.ls.core.internal.preferences.ClientPreferences;
import org.eclipse.jdt.ls.core.internal.preferences.PreferenceManager;
import org.eclipse.jdt.ls.core.internal.preferences.Preferences;
import org.eclipse.jdt.ls.core.internal.preferences.StandardPreferenceManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.Mock;
import org.mockito.Mockito;

/**
 * @author Fred Bricon
 *
 */
public abstract class AbstractProjectsManagerBasedTest {

	public static final String TEST_PROJECT_NAME = "TestProject";

	private static final java.lang.String REFERENCE_PREFIX = "reference:";

	private static final String GENERATES_METADATA_FILES_AT_PROJECT_ROOT = "java.import.generatesMetadataFilesAtProjectRoot";

	protected IProgressMonitor monitor;
	protected StandardProjectsManager projectsManager;
	@Mock
	protected PreferenceManager preferenceManager;

	private PreferenceManager oldPreferenceManager;

	private ClientPreferences clientPreferences;

	protected Preferences preferences;

	protected SimpleLogListener logListener;

	protected Map<String, List<Object>> clientRequests = new ConcurrentHashMap<>();

	protected JavaLanguageClient client = (JavaLanguageClient) Proxy.newProxyInstance(getClass().getClassLoader(), new Class[] { JavaLanguageClient.class }, new InvocationHandler() {

		@Override
		public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
			if (args != null && args.length == 1) {
				clientRequests.computeIfAbsent(method.getName(), k -> new CopyOnWriteArrayList<>()).add(args[0]);
			}
			return null;
		}
	});

	@BeforeAll
	public static void initJVMs() {
		JobHelpers.waitForLookupJDKToolchainsJob(600000);
		CorePlugin.publishedGradleVersions().getVersions();
		// see https://github.com/eclipse-jdtls/eclipse.jdt.ls/issues/3261
		IVMInstallType[] vmInstallTypes = JavaRuntime.getVMInstallTypes();
		for (IVMInstallType vmInstallType : vmInstallTypes) {
			if (vmInstallType instanceof TestVMType) {
				for (IVMInstall vm : vmInstallType.getVMInstalls()) {
					IExecutionEnvironmentsManager manager = JavaRuntime.getExecutionEnvironmentsManager();
					IExecutionEnvironment[] environments = manager.getExecutionEnvironments();
					for (IExecutionEnvironment environment : environments) {
						if (environment.isStrictlyCompatible(vm)) {
							environment.setDefaultVM(vm);
							break;
						}
					}
				}
			}
		}
	}

	@BeforeEach
	public void initProjectManager() throws Exception {
		clientRequests.clear();

		logListener = new SimpleLogListener();
		Platform.addLogListener(logListener);
		preferences = new Preferences();
		initPreferences(preferences);
		if (preferenceManager == null) {
			preferenceManager = mock(StandardPreferenceManager.class);
		}
		if (clientPreferences == null) {
			clientPreferences = mock(ClientPreferences.class);
		}
		initPreferenceManager(true);

		oldPreferenceManager = JavaLanguageServerPlugin.getPreferencesManager();
		JavaLanguageServerPlugin.setPreferencesManager(preferenceManager);
		projectsManager = new StandardProjectsManager(preferenceManager, new TelemetryManager());
		ProgressReporterManager progressManager = new ProgressReporterManager(this.client, preferenceManager);
		progressManager.setReportThrottle(0);//disable throttling to ensure we capture all events
		Job.getJobManager().setProgressProvider(progressManager);
		monitor = progressManager.getDefaultMonitor();
		WorkingCopyOwner.setPrimaryBufferProvider(new WorkingCopyOwner() {
			@Override
			public IBuffer createBuffer(ICompilationUnit workingCopy) {
				ICompilationUnit original= workingCopy.getPrimary();
				IResource resource= original.getResource();
				if (resource instanceof IFile) {
					return new DocumentAdapter(workingCopy, (IFile)resource);
				}
				return DocumentAdapter.Null;
			}
		});
	}

	protected void initPreferences(Preferences preferences) throws IOException {
		preferences.setRootPaths(Collections.singleton(new Path(getWorkingProjectDirectory().getAbsolutePath())));
		preferences.setCodeGenerationTemplateGenerateComments(true);
		preferences.setMavenDownloadSources(true);
		preferences.setJavaQuickFixShowAt("problem");
	}

	protected ClientPreferences initPreferenceManager(boolean supportClassFileContents) {
		StandardPreferenceManager.initialize();
		Hashtable<String, String> javaCoreOptions = JavaCore.getOptions();
		javaCoreOptions.put(DefaultCodeFormatterConstants.FORMATTER_TAB_CHAR, JavaCore.TAB);
		javaCoreOptions.put(DefaultCodeFormatterConstants.FORMATTER_TAB_SIZE, "4");
		JavaCore.setOptions(javaCoreOptions);
		Mockito.lenient().when(preferenceManager.getPreferences()).thenReturn(preferences);
		Mockito.lenient().when(preferenceManager.getPreferences(any())).thenReturn(preferences);
		Mockito.lenient().when(preferenceManager.isClientSupportsClassFileContent()).thenReturn(supportClassFileContents);
		Mockito.lenient().when(clientPreferences.isProgressReportSupported()).thenReturn(true);
		Mockito.lenient().when(preferenceManager.getClientPreferences()).thenReturn(clientPreferences);
		Mockito.lenient().when(clientPreferences.isSupportedCodeActionKind(anyString())).thenReturn(true);
		Mockito.lenient().when(clientPreferences.isOverrideMethodsPromptSupported()).thenReturn(true);
		Mockito.lenient().when(clientPreferences.isHashCodeEqualsPromptSupported()).thenReturn(true);
		Mockito.lenient().when(clientPreferences.isGenerateToStringPromptSupported()).thenReturn(true);
		Mockito.lenient().when(clientPreferences.isAdvancedGenerateAccessorsSupported()).thenReturn(true);
		Mockito.lenient().when(clientPreferences.isGenerateConstructorsPromptSupported()).thenReturn(true);
		Mockito.lenient().when(clientPreferences.isGenerateDelegateMethodsPromptSupported()).thenReturn(true);
		return clientPreferences;
	}

	protected IJavaProject newEmptyProject() throws Exception {
		IProject testProject = ResourcesPlugin.getWorkspace().getRoot().getProject(TEST_PROJECT_NAME);
		assertEquals(false, testProject.exists());
		ProjectsManager.createJavaProject(testProject, new Path(getWorkingProjectDirectory().getAbsolutePath()).append(TEST_PROJECT_NAME), "src", "bin", new NullProgressMonitor());
		waitForBackgroundJobs();
		return JavaCore.create(testProject);
	}

	protected IJavaProject newEmptyProject(String projectName) throws Exception {
		IProject testProject = ResourcesPlugin.getWorkspace().getRoot().getProject(projectName);
		assertEquals(false, testProject.exists());
		ProjectsManager.createJavaProject(testProject, new Path(getWorkingProjectDirectory().getAbsolutePath()).append(projectName), "src", "bin", new NullProgressMonitor());
		waitForBackgroundJobs();
		return JavaCore.create(testProject);
	}

	protected IJavaProject newDefaultProject() throws Exception {
		IProject testProject = ProjectsManager.getDefaultProject();
		ProjectsManager.createJavaProject(testProject, new NullProgressMonitor());
		waitForBackgroundJobs();
		return JavaCore.create(testProject);
	}

	protected IFile linkFilesToDefaultProject(String path) throws Exception {
		try {
			ProjectsManager.createJavaProject(ProjectsManager.getDefaultProject(), new NullProgressMonitor());
			ProjectsManager.cleanupResources(ProjectsManager.getDefaultProject());
		} catch (OperationCanceledException e) {
		} catch (CoreException e) {
		}
		IProject testProject = ProjectsManager.getDefaultProject();
		String fullpath = copyFiles(path, true).getAbsolutePath().replace('\\', '/');
		String fileName = fullpath.substring(fullpath.lastIndexOf("/") + 1);
		IPath filePath = new Path("src").append(fileName);
		final IFile file = testProject.getFile(filePath);
		URI uri = Paths.get(fullpath).toUri();
		JDTUtils.createFolders(file.getParent(), monitor);
		waitForBackgroundJobs();
		file.createLink(uri, IResource.REPLACE, monitor);
		waitForBackgroundJobs();
		return file;
	}

	protected List<IProject> importProjects(String path) throws Exception {
		return importProjects(Collections.singleton(path));
	}

	protected List<IProject> importExistingProjects(String path) throws Exception {
		return importProjects(Collections.singleton(path), false);
	}

	protected List<IProject> importProjects(Collection<String> paths) throws Exception {
		return importProjects(paths, true);
	}

	protected List<IProject> importProjects(Collection<String> paths, boolean deleteExistingFiles) throws Exception {
		final List<IPath> roots = new ArrayList<>();
		for (String path : paths) {
			File file = copyFiles(path, deleteExistingFiles);
			roots.add(Path.fromOSString(file.getAbsolutePath()));
		}
		waitForBackgroundJobs();
		IWorkspaceRunnable runnable = new IWorkspaceRunnable() {
			@Override
			public void run(IProgressMonitor monitor) throws CoreException {
				projectsManager.initializeProjects(roots, monitor);
			}
		};
		JavaCore.run(runnable, null, monitor);
		waitForBackgroundJobs();
		return WorkspaceHelper.getAllProjects();
	}

	protected void waitForBackgroundJobs() throws Exception {
		JobHelpers.waitForJobsToComplete(monitor);
		Job.getJobManager().join(CorePlugin.GRADLE_JOB_FAMILY, monitor);
		JobHelpers.waitUntilIndexesReady();
	}

	protected File getSourceProjectDirectory() {
		return new File("projects");
	}

	protected File getWorkingProjectDirectory() throws IOException {
		File dir = new File("target", "workingProjects");
		FileUtils.forceMkdir(dir);
		return dir;
	}

	@AfterEach
	public void cleanUp() throws Exception {
		JavaLanguageServerPlugin.setPreferencesManager(oldPreferenceManager);
		projectsManager = null;
		Platform.removeLogListener(logListener);
		logListener = null;
		Job.getJobManager().setProgressProvider(null);
		try {
			waitForBackgroundJobs();
		} catch (Exception e) {
			JavaLanguageServerPlugin.logException(e);
		}
		if (!reuseProjectsAcrossTests()) {
			WorkspaceHelper.deleteAllProjects();
			try {
				waitForBackgroundJobs();
			} catch (Exception e) {
				JavaLanguageServerPlugin.logException(e);
			}
			File workspaceDir = new File("target", "workingProjects");
			try {
				// https://github.com/eclipse/eclipse.jdt.ls/issues/996
				FileUtils.forceDelete(workspaceDir);
			} catch (IOException e) {
				JavaLanguageServerPlugin.logException(e);
				workspaceDir.deleteOnExit();
			}
			assertFalse(workspaceDir.exists());
			try {
				waitForBackgroundJobs();
			} catch (Exception e) {
				JavaLanguageServerPlugin.logException(e);
			}
		}
		ResourcesPlugin.getWorkspace().save(true/*full save*/, null/*no progress*/);
		CoreASTProvider.getInstance().disposeAST();
		System.clearProperty(GENERATES_METADATA_FILES_AT_PROJECT_ROOT);
	}

	/**
	 * Lets a subclass keep its imported project(s) and the on-disk working copy alive across test
	 * methods in the same class, instead of reimporting from scratch before every test. Safe for
	 * tests that treat the imported project as read-only, or that clean up whatever they added to
	 * it themselves (e.g. an {@code @AfterEach} deleting the file(s) a test created). The subclass
	 * is also responsible for a final cleanup (e.g. an {@code @AfterAll}) once its tests are done.
	 */
	protected boolean reuseProjectsAcrossTests() {
		return false;
	}

	/**
	 * Imports {@code fixturePath} only if {@code projectName} isn't already present, letting a
	 * {@link #reuseProjectsAcrossTests()} subclass skip reimporting at an individual per-test
	 * import call site without repeating the same existence check inline. See issue #3621.
	 */
	protected IProject importProjectOnce(String fixturePath, String projectName) throws Exception {
		IProject existing = WorkspaceHelper.getProject(projectName);
		if (existing == null || !existing.exists()) {
			importProjects(fixturePath);
		}
		return WorkspaceHelper.getProject(projectName);
	}

	protected void assertIsJavaProject(IProject project) {
		assertNotNull(project);
		assertTrue(ProjectUtils.isJavaProject(project), project.getName() +" is missing the Java nature");
	}

	protected void assertHasErrors(IProject project) {
		try {
			assertNotEquals(0, ResourceUtils.getErrorMarkers(project).size(), project.getName() + " has no errors");
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	protected void assertHasErrors(IProject project, String... expectedErrorsLike) {
		try {
			List<IMarker> markers = ResourceUtils.getErrorMarkers(project);
			String allErrors = ResourceUtils.toString(markers);
			for (String expectedError : expectedErrorsLike) {
				boolean hasError = markers.stream().map(ResourceUtils::getMessage).filter(Objects::nonNull).filter(m -> m.contains(expectedError)).findFirst().isPresent();
				assertTrue(hasError, expectedError + " was not found in: \n" + allErrors);
			}
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	protected IMarker getWarningMarker(IProject project, String message) {
		if (message == null) {
			return null;
		}
		try {
			List<IMarker> markers = ResourceUtils.getWarningMarkers(project);
			for (IMarker marker : markers) {
				if (Objects.equals(message, marker.getAttribute(IMarker.MESSAGE))) {
					return marker;
				}
			}
		} catch (Exception e) {
			// Do nothing and return null
		}
		return null;
	}

	protected void assertNoErrors(IResource resource) {
		try {
			List<IMarker> markers = ResourceUtils.getErrorMarkers(resource);
			assertEquals(0, markers.size(), resource.getName() + " has errors: \n" + ResourceUtils.toString(markers));
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	protected File copyFiles(String path, boolean reimportIfExists) throws IOException {
		File from = new File(getSourceProjectDirectory(), path);
		File to = new File(getWorkingProjectDirectory(), path);
		if (to.exists()) {
			if (!reimportIfExists) {
				return to;
			}
			FileUtils.forceDelete(to);
		}

		if (from.isDirectory()) {
			FileUtils.copyDirectory(from, to);
		} else {
			FileUtils.copyFile(from, to);
		}

		return to;
	}

	protected void assertTaskCompleted(String taskName) {
		List<Object> progressReports = clientRequests.get("sendProgressReport");
		assertNotNull(progressReports, "No progress report were sent to the client");
		boolean completedTask = false;
		Set<String> tasks = new LinkedHashSet<>(progressReports.size());
		String taskId = null;
		for (Object o : progressReports) {
			ProgressReport report = (ProgressReport) o;
			assertNotNull(report.getId());
			tasks.add(report.getTask());
			if (taskName.equals(report.getTask())) {
				taskId = report.getId();
			}
			if (report.getId().equals(taskId) && report.isComplete()) {
				completedTask = true;
			}
		}
		assertNotNull(taskId, "'" + taskName + "' was not found among " + tasks);
		assertTrue(completedTask, "'" + taskName + "' was not completed");
	}

	protected void assertMatches(String pattern, String value) {
		assertTrue(Pattern.matches(pattern, value), value + "\n doesn't match pattern:\n" + pattern);
	}

	protected String getBundle(String folder, String bundleName) {
		return (new File(folder, bundleName)).getAbsolutePath();
	}

	protected String getBundleLocation(String location, boolean useReference) {
		File f = new File(location);
		String bundleLocation = null;
		try {
			bundleLocation = f.toURI().toURL().toString();
			if (useReference) {
				bundleLocation = REFERENCE_PREFIX + bundleLocation;
			}
		} catch (MalformedURLException e) {
			JavaLanguageServerPlugin.logException("Get bundle location failure ", e);
		}
		return bundleLocation;
	}

	protected void loadBundles(List<String> bundles) throws Exception {
		RegistryChangeListener listener = new RegistryChangeListener(false);
		try {
			Platform.getExtensionRegistry().addRegistryChangeListener(listener);
			BundleUtils.loadBundles(bundles);
			while (!listener.isChanged()) {
				Thread.sleep(100);
			}
		} finally {
			Platform.getExtensionRegistry().removeRegistryChangeListener(listener);
		}
	}

	private class RegistryChangeListener implements IRegistryChangeListener {
		private boolean changed;

		private RegistryChangeListener(boolean changed) {
			this.setChanged(changed);
		}

		/* (non-Javadoc)
		 * @see org.eclipse.core.runtime.IRegistryChangeListener#registryChanged(org.eclipse.core.runtime.IRegistryChangeEvent)
		 */
		@Override
		public void registryChanged(IRegistryChangeEvent event) {
			setChanged(true);
		}

		public boolean isChanged() {
			return changed;
		}

		public void setChanged(boolean changed) {
			this.changed = changed;
		}
	}

	protected IProject copyAndImportFolder(String folder, String triggerFile) throws Exception {
		File projectFolder = copyFiles(folder, true);
		return importRootFolder(projectFolder, triggerFile);
	}

	protected IProject importRootFolder(File projectFolder, String triggerFile) throws Exception {
		IPath rootPath = Path.fromOSString(projectFolder.getAbsolutePath());
		return importRootFolder(rootPath, triggerFile);
	}

	protected IProject importRootFolder(IPath rootPath, String triggerFile) throws Exception {
		if (StringUtils.isNotBlank(triggerFile)) {
			IPath triggerFilePath = rootPath.append(triggerFile);
			Preferences preferences = preferenceManager.getPreferences();
			preferences.setTriggerFiles(Arrays.asList(triggerFilePath));
		}
		final List<IPath> roots = Arrays.asList(rootPath);
		IWorkspaceRunnable runnable = new IWorkspaceRunnable() {
			@Override
			public void run(IProgressMonitor monitor) throws CoreException {
				projectsManager.initializeProjects(roots, monitor);
			}
		};
		JavaCore.run(runnable, null, monitor);
		waitForBackgroundJobs();
		String invisibleProjectName = ProjectUtils.getWorkspaceInvisibleProjectName(rootPath);
		return ResourcesPlugin.getWorkspace().getRoot().getProject(invisibleProjectName);
	}
}
