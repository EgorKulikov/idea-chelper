package net.egork.chelper.smoke

import com.intellij.driver.client.Remote
import com.intellij.driver.sdk.Project
import com.intellij.driver.sdk.VirtualFile

// What the walk needs of the IDE and the SDK of the driver does not have: the driver calls these by name,
// by reflection, in the IDE. All of it is the platform's but for TaskConfigurationRef.

@Remote("com.intellij.execution.RunManager")
interface RunManagerRef {
    fun getSelectedConfiguration(): RunSettingsRef?
    fun getAllSettings(): List<RunSettingsRef>
}

@Remote("com.intellij.execution.RunnerAndConfigurationSettings")
interface RunSettingsRef {
    fun getName(): String
    fun getType(): ConfigurationTypeRef
    fun getConfiguration(): RunConfigurationRef
}

@Remote("com.intellij.execution.configurations.RunConfiguration")
interface RunConfigurationRef {
    fun getName(): String
}

/**
 * The one class of CHelper the walk calls: the run configuration of a task, to say which of its tests it
 * runs, as its field "Only tests" does. (A test that a program of the task makes is chosen so, or from the
 * test tree, which the driver cannot click.)
 */
@Remote("net.egork.chelper.rust.RustTaskConfiguration", plugin = "CHelper")
interface TaskConfigurationRef {
    fun getTests(): String?
    fun setTests(tests: String?)
}

@Remote("com.intellij.execution.configurations.ConfigurationType")
interface ConfigurationTypeRef {
    fun getId(): String
    fun getDisplayName(): String
}

@Remote("com.intellij.execution.ui.RunContentManager")
interface RunContentManagerRef {
    fun getAllDescriptors(): List<RunDescriptorRef>
}

@Remote("com.intellij.execution.ui.RunContentDescriptor")
interface RunDescriptorRef {
    fun getDisplayName(): String?
    fun getProcessHandler(): ProcessRef?
    fun getExecutionConsole(): ConsoleRef?
}

@Remote("com.intellij.execution.process.ProcessHandler")
interface ProcessRef {
    fun isProcessTerminated(): Boolean
    fun getExitCode(): Int?
    fun destroyProcess()
}

/** Where the test runner is: a module of a plugin of its own since 2026.x, as `<plugin>/<module>`. */
const val SM_RUNNER = "com.intellij.platform.testRunner/intellij.platform.smRunner"

/** The console of a CHelper run is the test runner's. */
@Remote("com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView", plugin = SM_RUNNER)
interface ConsoleRef {
    fun getResultsViewer(): ResultsRef
    fun getConsole(): TextConsoleRef
}

@Remote("com.intellij.execution.testframework.sm.runner.ui.SMTestRunnerResultsForm", plugin = SM_RUNNER)
interface ResultsRef {
    fun getTestsRootNode(): TestRef
}

@Remote("com.intellij.execution.testframework.sm.runner.SMTestProxy", plugin = SM_RUNNER)
interface TestRef {
    fun getName(): String
    fun isLeaf(): Boolean
    fun isPassed(): Boolean
    fun isDefect(): Boolean
    fun isInProgress(): Boolean
    fun getAllTests(): List<TestRef>
}

/** The module of the platform the debugger is in. */
const val DEBUGGER = "com.intellij/intellij.platform.debugger"

@Remote("com.intellij.xdebugger.XDebuggerManager", plugin = DEBUGGER)
interface DebuggerManagerRef {
    fun getCurrentSession(): DebugSessionRef?
    fun getDebugSessions(): Array<DebugSessionRef>
}

@Remote("com.intellij.xdebugger.XDebugSession", plugin = DEBUGGER)
interface DebugSessionRef {
    fun getSessionName(): String
    fun isSuspended(): Boolean
    fun isPaused(): Boolean
    fun isStopped(): Boolean
    fun getCurrentPosition(): SourcePositionRef?
    fun resume()
    fun stop()
    fun getConsoleView(): TextConsoleRef?
}

/** The console of a run or of a debug session, where it is the console of the platform. */
@Remote("com.intellij.execution.impl.ConsoleViewImpl")
interface TextConsoleRef {
    fun flushDeferredText()
    fun getText(): String
}

@Remote("com.intellij.xdebugger.XSourcePosition", plugin = DEBUGGER)
interface SourcePositionRef {
    fun getLine(): Int
    fun getFile(): VirtualFile
}

@Remote("com.intellij.openapi.vfs.LocalFileSystem")
interface LocalFileSystemRef {
    fun getInstance(): LocalFileSystemRef
    fun refreshAndFindFileByPath(path: String): VirtualFile?
    fun refresh(asynchronous: Boolean)
}

@Remote("com.intellij.openapi.fileEditor.FileDocumentManager")
interface DocumentManagerRef {
    fun getDocument(file: VirtualFile): com.intellij.driver.sdk.Document?
}

@Remote("com.intellij.openapi.application.ex.ClipboardUtil")
interface ClipboardUtilRef {
    fun getTextInClipboard(): String?
}

@Remote("com.intellij.openapi.roots.ModuleRootManager")
interface ModuleRootsRef {
    fun getInstance(module: com.intellij.driver.sdk.Module): ModuleRootsRef
    fun getSdk(): com.intellij.driver.sdk.Sdk?
}

/** CLion's model of the CMake project. */
@Remote("com.jetbrains.cidr.cpp.cmake.workspace.CMakeWorkspace", plugin = "com.intellij.cmake/intellij.cmake.core")
interface CMakeWorkspaceRef {
    fun getInstance(project: Project): CMakeWorkspaceRef
    fun isInitialized(): Boolean
    fun getModelTargets(): List<CMakeTargetRef>
}

@Remote("com.jetbrains.cidr.cpp.cmake.model.CMakeTarget", plugin = "com.intellij.cmake/intellij.cmake.core")
interface CMakeTargetRef {
    fun getName(): String
}

@Remote("com.intellij.openapi.wm.ToolWindowManager")
interface ToolWindowManagerRef {
    fun getInstance(project: Project): ToolWindowManagerRef
    fun getToolWindow(id: String): ToolWindowRef?
}

@Remote("com.intellij.openapi.wm.ToolWindow")
interface ToolWindowRef {
    fun getContentManager(): ContentManagerRef
}

@Remote("com.intellij.ui.content.ContentManager")
interface ContentManagerRef {
    fun getContents(): Array<ContentRef>
}

@Remote("com.intellij.ui.content.Content")
interface ContentRef {
    fun getDisplayName(): String?
    fun getTabName(): String?
}
