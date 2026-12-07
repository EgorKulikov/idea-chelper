package net.egork.chelper.rust

import com.intellij.execution.DefaultExecutionResult
import com.intellij.execution.ExecutionException
import com.intellij.execution.ExecutionResult
import com.intellij.execution.Executor
import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.execution.actions.ConfigurationContext
import com.intellij.execution.actions.LazyRunConfigurationProducer
import com.intellij.execution.configurations.CommandLineState
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.configurations.LocatableConfigurationBase
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.process.ColoredProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessTerminatedListener
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ProgramRunner
import com.intellij.execution.testframework.AbstractTestProxy
import com.intellij.execution.testframework.actions.AbstractRerunFailedTestsAction
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties
import com.intellij.execution.testframework.sm.runner.SMTestLocator
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
import com.intellij.execution.ui.ConsoleView
import com.intellij.openapi.module.Module
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.util.Ref
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import org.jdom.Element
import javax.swing.Icon
import javax.swing.JComponent

/** Run configuration type for the task crates of a rust-competitive-helper workspace. */
class RustTaskConfigurationType : ConfigurationType {
    val factory: ConfigurationFactory = object : ConfigurationFactory(this) {
        override fun getId(): String = ID

        override fun createTemplateConfiguration(project: Project): RunConfiguration =
            RustTaskConfiguration(project, this, "Rust Task")
    }

    override fun getDisplayName(): String = "Rust Task"

    override fun getConfigurationTypeDescription(): String = "CHelper Rust task"

    override fun getIcon(): Icon = ICON

    override fun getId(): String = ID

    override fun getConfigurationFactories(): Array<ConfigurationFactory> = arrayOf(factory)

    companion object {
        const val ID = "CHelperRustTask"
        private val ICON = IconLoader.getIcon("/icons/taskIcon.png", RustTaskConfigurationType::class.java)

        fun instance(): RustTaskConfigurationType =
            ConfigurationTypeUtil.findConfigurationType(RustTaskConfigurationType::class.java)
    }
}

/**
 * Runs a task crate with cargo. The tester of the workspace reports its tests to the IDE, which shows
 * them in the test runner window.
 */
class RustTaskConfiguration(project: Project, factory: ConfigurationFactory, name: String) :
    LocatableConfigurationBase<RunProfileState>(project, factory, name) {
    var taskName: String = ""

    /** Comma separated names of the stored tests to run; null runs everything. */
    var tests: String? = null

    override fun getConfigurationEditor(): SettingsEditor<out RunConfiguration> = Editor()

    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState =
        State(environment, tests, environment.getUserData(STRESS) == true)

    override fun checkConfiguration() {
        val workspace = RustWorkspace.of(project)
            ?: throw RuntimeConfigurationError("The project is not a rust-competitive-helper workspace")
        if (!workspace.hasTask(taskName)) {
            throw RuntimeConfigurationError("No task $taskName")
        }
    }

    override fun readExternal(element: Element) {
        super.readExternal(element)
        taskName = element.getAttributeValue("task") ?: ""
        tests = element.getAttributeValue("tests")
    }

    override fun writeExternal(element: Element) {
        super.writeExternal(element)
        element.setAttribute("task", taskName)
        tests?.let { element.setAttribute("tests", it) }
    }

    fun createState(environment: ExecutionEnvironment, tests: String?): RunProfileState =
        State(environment, tests, false)

    /**
     * The command that runs the task: optimized if the task says so, with the arguments for cargo of the
     * project settings and then of the task.
     */
    fun cargoCommand(release: Boolean, arguments: String = ""): List<String> =
        listOf("cargo", "run") + (if (release) listOf("--release") else emptyList()) +
            arguments.split(' ').filter { it.isNotEmpty() } + listOf("--package", taskName, "--bin", taskName)

    /** The command for the task as its settings are now; debugging takes the debug build whatever they say. */
    fun cargoCommand(workspace: RustWorkspace, mayBeRelease: Boolean): List<String> {
        val settings = RustTaskSettings.read(workspace, taskName)
        return cargoCommand(mayBeRelease && settings.release, workspace.settings.cargoArguments + " " + settings.cargoArguments)
    }

    /**
     * What the tester of the task is told through its environment: to report to the IDE, and then either
     * that this is a stress run, or which tests to run, or which tests are switched off.
     */
    fun testerEnvironment(workspace: RustWorkspace, tests: String?, stress: Boolean): Map<String, String> {
        val variables = LinkedHashMap<String, String>()
        variables["CHELPER_TEAMCITY"] = "1"
        variables["CARGO_TERM_COLOR"] = "always"
        // a panic in the solution is reported with its stack trace
        variables["RUST_BACKTRACE"] = "1"
        if (stress) {
            variables["CHELPER_STRESS"] = "1"
        } else if (tests != null) {
            variables["CHELPER_TESTS"] = tests
        } else {
            val skipped = RustTaskSettings.disabledTests(workspace, taskName)
            if (skipped.isNotEmpty()) {
                variables["CHELPER_SKIP_TESTS"] = skipped.joinToString(",")
            }
        }
        return variables
    }

    private inner class State(environment: ExecutionEnvironment, private val tests: String?,
                              private val stress: Boolean) : CommandLineState(environment) {
        override fun startProcess(): ProcessHandler {
            val workspace = RustWorkspace.of(project)
                ?: throw ExecutionException("The project is not a rust-competitive-helper workspace")
            if (!workspace.hasTask(taskName)) {
                throw ExecutionException("No task $taskName")
            }
            val variables = testerEnvironment(workspace, tests, stress)
            val handler = ColoredProcessHandler(
                workspace.commandLine(cargoCommand(workspace, true), variables))
            ProcessTerminatedListener.attach(handler)
            handler.addProcessListener(object : ProcessListener {
                override fun processTerminated(event: ProcessEvent) {
                    // the tester writes the outputs next to the tests, the build script the submission
                    val changed = listOf(workspace.taskDirectory(taskName), workspace.submissionFile)
                        .mapNotNull { workspace.virtualFile(it) }
                    VfsUtil.markDirtyAndRefresh(true, true, true, *changed.toTypedArray())
                }
            })
            return handler
        }

        override fun execute(executor: Executor, runner: ProgramRunner<*>): ExecutionResult {
            val handler = startProcess()
            val properties = ConsoleProperties(this@RustTaskConfiguration, executor)
            val console = SMTestRunnerConnectionUtil.createAndAttachConsole("CHelper", handler, properties)
            val result = DefaultExecutionResult(console, handler, *createActions(console, handler, executor))
            val rerunFailed = properties.createRerunFailedTestsAction(console)
            if (rerunFailed != null && console is SMTRunnerConsoleView) {
                rerunFailed.setModelProvider { console.resultsViewer }
                result.setRestartActions(rerunFailed)
            }
            return result
        }
    }

    private class ConsoleProperties(private val configuration: RustTaskConfiguration, executor: Executor) :
        SMTRunnerConsoleProperties(configuration, "CHelper", executor) {
        override fun getTestLocator(): SMTestLocator = object : SMTestLocator {
            override fun getLocation(protocol: String, path: String, project: Project,
                                     scope: GlobalSearchScope): List<Location<*>> {
                if (protocol != PROTOCOL) {
                    return emptyList()
                }
                // <task folder>/<test>, the folder possibly written as ./<task>
                val test = path.substringAfterLast('/')
                val task = path.substringBeforeLast('/').removePrefix("./")
                val workspace = RustWorkspace.of(project) ?: return emptyList()
                // called under a read action: only what the IDE knows already, no re-reading of the disk
                val file = workspace.knownFile(
                    workspace.taskDirectory(task).resolve("tests").resolve(test + workspace.inputExtension))
                    ?: return emptyList()
                val psiFile = PsiManager.getInstance(project).findFile(file) ?: return emptyList()
                return listOf(PsiLocation(project, psiFile))
            }
        }

        override fun createRerunFailedTestsAction(consoleView: ConsoleView): AbstractRerunFailedTestsAction {
            val action = object : AbstractRerunFailedTestsAction(consoleView) {
                override fun getRunProfile(environment: ExecutionEnvironment): MyRunProfile {
                    val failed = names(getFailedTests(configuration.project))
                    return object : MyRunProfile(configuration) {
                        override fun getModules(): Array<Module> = Module.EMPTY_ARRAY

                        override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState =
                            configuration.createState(environment, failed)
                    }
                }
            }
            action.init(this)
            return action
        }

        /** Stored tests are reported as "Test <name>". */
        private fun names(tests: List<AbstractTestProxy>): String =
            tests.filter { it.isLeaf && it.name.startsWith("Test ") && it.locationUrl != null }
                .joinToString(",") { it.name.removePrefix("Test ") }
    }

    /**
     * The task and all its settings, the same ones Edit Task shows. As with a Java or Kotlin task, the
     * settings belong to the task and are saved to it as they are applied.
     */
    private inner class Editor : SettingsEditor<RustTaskConfiguration>() {
        private val task = JBTextField()
        private val tests = JBTextField()
        private val holder = javax.swing.JPanel(java.awt.BorderLayout())
        private var form: RustTaskForm? = null
        private var shown: String? = null

        private fun show(name: String) {
            val workspace = RustWorkspace.of(project)
            holder.removeAll()
            form = null
            shown = name
            if (workspace != null && workspace.hasTask(name)) {
                form = RustTaskForm(RustTaskSettings.read(workspace, name)).also { holder.add(it.panel, java.awt.BorderLayout.CENTER) }
            }
            holder.revalidate()
            holder.repaint()
        }

        override fun resetEditorFrom(configuration: RustTaskConfiguration) {
            task.text = configuration.taskName
            tests.text = configuration.tests ?: ""
            show(configuration.taskName)
        }

        override fun applyEditorTo(configuration: RustTaskConfiguration) {
            configuration.taskName = task.text.trim()
            configuration.tests = tests.text.trim().ifEmpty { null }
            val workspace = RustWorkspace.of(project) ?: return
            val name = configuration.taskName
            val form = form ?: return
            if (name != shown || !workspace.hasTask(name) || !form.isValid()) {
                return
            }
            val edited = form.result()
            if (!RustTaskSettings.same(edited, RustTaskSettings.read(workspace, name))) {
                RustTaskSettings.write(workspace, name, edited)
                workspace.virtualFile(workspace.taskDirectory(name))?.let { VfsUtil.markDirtyAndRefresh(true, true, true, it) }
            }
        }

        override fun createEditor(): JComponent = FormBuilder.createFormBuilder()
            .addLabeledComponent("Task (its directory):", task)
            .addLabeledComponent("Only tests (comma separated, empty for all):", tests)
            .addComponent(holder)
            .panel
    }

    companion object {
        const val PROTOCOL = "chelper-rust"

        /** Set on the execution environment of a run started by Stress Test. */
        val STRESS: com.intellij.openapi.util.Key<Boolean> = com.intellij.openapi.util.Key.create("chelper.rust.stress")
    }
}

/** "Run" on a test in the test tree, or on a test input file, runs that test alone. */
class RustSingleTestProducer : LazyRunConfigurationProducer<RustTaskConfiguration>() {
    override fun getConfigurationFactory(): ConfigurationFactory = RustTaskConfigurationType.instance().factory

    private fun testOf(context: ConfigurationContext): Pair<String, String>? {
        val file = context.location?.virtualFile ?: return null
        return RustWorkspace.of(context.project)?.testOf(file)
    }

    override fun setupConfigurationFromContext(configuration: RustTaskConfiguration, context: ConfigurationContext,
                                               sourceElement: Ref<PsiElement>): Boolean {
        val (task, test) = testOf(context) ?: return false
        configuration.taskName = task
        configuration.tests = test
        configuration.name = "$task #$test"
        return true
    }

    override fun isConfigurationFromContext(configuration: RustTaskConfiguration,
                                            context: ConfigurationContext): Boolean {
        val (task, test) = testOf(context) ?: return false
        return configuration.taskName == task && configuration.tests == test
    }
}
