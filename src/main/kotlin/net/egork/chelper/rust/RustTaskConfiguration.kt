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
import java.nio.file.Files
import javax.swing.Icon
import javax.swing.JComponent

/** Run configuration type for the task crates of a rust-competitive-helper workspace. */
class RustTaskConfigurationType : ConfigurationType {
    val factory: ConfigurationFactory = object : ConfigurationFactory(this) {
        override fun getId(): String = ID

        override fun createTemplateConfiguration(project: Project): RunConfiguration =
            RustTaskConfiguration(project, this, "CHelper Task")
    }

    override fun getDisplayName(): String = "CHelper Task (Rust, C++, Python)"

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
    @Volatile
    var taskName: String = ""

    /**
     * The tests to run, comma separated: the names of stored ones, and `extra/<number>` for the ones a program
     * of the task makes; null runs everything.
     */
    var tests: String? = null

    /**
     * Settings of the task changed in the editor of this configuration and not saved to the task yet. The
     * editor leaves them here; they are saved by [saveEdited] once the configuration itself is applied,
     * which the copies the IDE makes of it while it is being edited never are.
     */
    @Volatile
    internal var edited: Edited? = null

    internal class Edited(val from: RustTaskSettings.Settings, val to: RustTaskSettings.Settings, val saved: () -> Unit) {
        /** Changes what was changed in the editor, and leaves the rest as it is now. */
        fun applyTo(settings: RustTaskSettings.Settings) {
            if (to.name != from.name) settings.name = to.name
            if (to.group != from.group) settings.group = to.group
            if (to.url != from.url) settings.url = to.url
            if (to.timeLimit != from.timeLimit) settings.timeLimit = to.timeLimit
            if (to.release != from.release) settings.release = to.release
            if (to.cargoArguments != from.cargoArguments) settings.cargoArguments = to.cargoArguments
            // how the task is interacted with is one choice: the way, and the command of the way that has one
            if (to.interaction != from.interaction || (to.interaction == RustTaskSettings.Interaction.EXTERNAL &&
                    to.externalInteractor != from.externalInteractor)) {
                settings.interaction = to.interaction
                settings.externalInteractor = to.externalInteractor
            }
        }

        override fun toString(): String =
            listOf(to.name, to.group, to.url, to.timeLimit, to.release, to.cargoArguments, to.interaction.name,
                if (to.interaction == RustTaskSettings.Interaction.EXTERNAL) to.externalInteractor else "").joinToString("|")
    }

    /**
     * Saves the settings of the task that were changed in the editor to its task.json. Called when the
     * configuration is applied; the files are written in the background. The editor is told that they
     * were saved only once they were; what could not be done is shown.
     */
    fun saveEdited() {
        val change = edited ?: return
        edited = null
        val workspace = RustWorkspace.of(project) ?: return
        val task = taskName
        val application = com.intellij.openapi.application.ApplicationManager.getApplication()
        val save = Runnable {
            val problems = try {
                // read, changed and written in one step: what is changed elsewhere meanwhile is not lost
                synchronized(workspace.tasksLock) {
                    if (!workspace.hasTask(task)) {
                        throw java.io.IOException("there is no such task")
                    }
                    val settings = RustTaskSettings.read(workspace, task)
                    change.applyTo(settings)
                    RustTaskSettings.writeLocked(workspace, task, settings)
                }
            } catch (e: Exception) {
                net.egork.chelper.util.Messenger.publishMessage("Could not save the settings of $task: " +
                    net.egork.chelper.util.Messenger.escape(e.message), com.intellij.notification.NotificationType.ERROR)
                return@Runnable
            }
            for (problem in problems) {
                net.egork.chelper.util.Messenger.publishMessage(net.egork.chelper.util.Messenger.escape(problem),
                    com.intellij.notification.NotificationType.WARNING)
            }
            // the editor is the UI thread's
            if (application.isDispatchThread) change.saved() else application.invokeLater { change.saved() }
            workspace.virtualFile(workspace.taskDirectory(task))?.let { VfsUtil.markDirtyAndRefresh(true, true, true, it) }
        }
        if (application.isUnitTestMode) save.run() else application.executeOnPooledThread(save)
    }

    override fun getConfigurationEditor(): SettingsEditor<out RunConfiguration> = Editor()

    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState =
        State(environment, tests, environment.getUserData(STRESS) == true)

    override fun checkConfiguration() {
        val workspace = RustWorkspace.of(project)
            ?: throw RuntimeConfigurationError("The project is not a Rust, C++ or Python project of CHelper")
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
        // settings of the task not saved yet make the configuration a changed one for the IDE
        edited?.let { element.setAttribute("edited", it.toString()) }
    }

    fun createState(environment: ExecutionEnvironment, tests: String?): RunProfileState =
        State(environment, tests, false)

    /**
     * The arguments for cargo of a run or a build, from the switch and from what was typed for cargo, split
     * the way a shell splits it, quotes keep an argument with spaces together. Which build it is is the
     * switch's to say: `--release` among the arguments is dropped, and a `--profile` there is the build
     * whatever the switch says.
     */
    private class Arguments(release: Boolean, typed: String) {
        val extra: List<String> = com.intellij.util.execution.ParametersListUtil.parse(typed).filter { it != "--release" && it != "-r" }
        val release: List<String> =
            if (release && extra.none { it == "--profile" || it.startsWith("--profile=") }) listOf("--release") else emptyList()
    }

    /**
     * The command that runs the task: optimized if the task says so, with the arguments for cargo of the
     * project settings and then of the task, see [Arguments].
     */
    fun cargoCommand(release: Boolean, arguments: String = "", task: String = taskName): List<String> {
        val given = Arguments(release, arguments)
        return listOf("cargo", "run") + given.release + given.extra + listOf("--package", task, "--bin", task)
    }

    /**
     * The command for the task as its settings are now; debugging takes the debug build whatever they say.
     * A Rust task is run by cargo, a C++ one by the script of the project that builds it and starts its
     * tester, see [cmakeCommand], a Python one by the tool of the project, see [pythonCommand].
     */
    fun cargoCommand(workspace: RustWorkspace, mayBeRelease: Boolean): List<String> =
        taskName.let { task -> cargoCommand(workspace, mayBeRelease, RustTaskSettings.read(workspace, task), task) }

    private fun cargoCommand(workspace: RustWorkspace, mayBeRelease: Boolean, settings: RustTaskSettings.Settings, task: String): List<String> {
        if (workspace.language == Language.CPP) {
            return cmakeCommand(workspace, task, "run", mayBeRelease && settings.release)
        }
        if (workspace.language == Language.PYTHON) {
            return pythonCommand(workspace, task, "run")
        }
        val arguments = workspace.settings.cargoArguments + " " + settings.cargoArguments
        if (workspace.processTester) {
            return testerCommand(mayBeRelease && settings.release, arguments, task)
        }
        return cargoCommand(mayBeRelease && settings.release, arguments, task)
    }

    /**
     * The command of a project whose tester is a program: the tester is run, and builds the task itself,
     * with the arguments for cargo after a `--` of their own.
     */
    fun testerCommand(release: Boolean, arguments: String = "", task: String = taskName): List<String> {
        val given = Arguments(release, arguments)
        return listOf("cargo", "run", "--quiet", "--package", "tester", "--", "run", task) + given.release +
            (if (given.extra.isEmpty()) emptyList() else listOf("--") + given.extra)
    }

    /**
     * What `cargo build` is to build for the run of the task to find nothing left to build: the arguments
     * the tester gives to cargo. Of a project whose tester is a program: no other is built before its run.
     */
    fun buildCommand(workspace: RustWorkspace): List<String> =
        taskName.let { task -> buildCommand(workspace, RustTaskSettings.read(workspace, task), task) }

    private fun buildCommand(workspace: RustWorkspace, settings: RustTaskSettings.Settings, task: String): List<String> {
        val given = Arguments(settings.release, workspace.settings.cargoArguments + " " + settings.cargoArguments)
        return listOf("cargo", "build", "--package", task, "--bins") + given.release + given.extra
    }

    /**
     * A build and the run it is for, of the settings of the task as they were read once: what is changed
     * between the two changes neither.
     */
    class Launch(val task: String, val build: List<String>, val run: List<String>)

    /**
     * @param task the task the run was asked for
     * @throws ExecutionException if the configuration is of another task by now
     */
    fun launch(workspace: RustWorkspace, task: String = taskName): Launch {
        val settings = RustTaskSettings.read(workspace, task)
        val launch = Launch(task, buildCommand(workspace, settings, task), cargoCommand(workspace, true, settings, task))
        if (taskName != task) {
            throw ExecutionException("The run configuration was given another task while $task was being started")
        }
        return launch
    }

    /** A build that was done and shown: the run it was done for, and the programs it left, by their names. */
    class Built(val task: String, val run: List<String>, val programs: Map<String, String>)

    /** The state of a run that may be told of the build that was done for it. */
    interface PreBuilt {
        /** Set once [Launch.build] was done: the run is [Built.run], and neither builds nor shows a build again. */
        var built: Built?
    }

    /**
     * The command of a run and what it is told through its environment. After a build that was done for
     * it, [built], the run is the one that build was for and is told of the programs it left.
     *
     * @throws ExecutionException if the configuration is of another task than the one that was built
     */
    fun runCommand(workspace: RustWorkspace, tests: String?, stress: Boolean, built: Built?): Pair<List<String>, Map<String, String>> {
        if (built != null && built.task != taskName) {
            throw ExecutionException("The run configuration was given another task while ${built.task} was being built")
        }
        if (!stress && hasExtra(tests) && (!RustDebugRunner.leavesExtra(workspace) ||
                workspace.language == Language.RUST && !workspace.processTester)) {
            // (a tester that does not know of it would run every test of the task, and say nothing)
            throw ExecutionException(if (workspace.language == Language.RUST && !workspace.processTester)
                "A generated test is run by itself by a tester that is a program: the tester of this project is a library, which runs them with the task."
            else "A generated test is run by itself by a tester that knows CHELPER_EXTRA_TESTS: the tester of this project is older " +
                "than this plugin, or was changed. Tools | CHelper | Update Project Files brings one that is older up to date.")
        }
        val variables = LinkedHashMap(testerEnvironment(workspace, tests, stress, built?.programs))
        if (workspace.language == Language.RUST && built == null) {
            // no build was done for this run: what the IDE itself may have been told of one is not for it
            variables["CHELPER_BUILT"] = ""
            variables["CHELPER_PROGRAMS"] = ""
        }
        if (workspace.language == Language.PYTHON) {
            // what Python prints is seen as it is printed, and not when its buffer is full
            variables["PYTHONUNBUFFERED"] = "1"
        }
        return (built?.run ?: cargoCommand(workspace, true)) to variables
    }

    /**
     * What the tester of the task is told through its environment: to report to the IDE, and then either
     * that this is a stress run, or which tests to run, or which tests are switched off.
     */
    fun testerEnvironment(workspace: RustWorkspace, tests: String?, stress: Boolean,
                          built: Map<String, String>? = null): Map<String, String> {
        val variables = LinkedHashMap<String, String>()
        if (built != null) {
            // the build was shown in the Build window: the tester does not show it once more
            variables["CHELPER_BUILT"] = "1"
            // and it need not build at all, told where the programs are: every build of a task is one that
            // has something to do, its build script writes the submission anew. (A name that cannot be
            // written here is rare enough for the tester to build then.)
            variables["CHELPER_PROGRAMS"] =
                if (built.isNotEmpty() && built.none { ',' in it.key || '=' in it.key || ',' in it.value }) {
                    built.entries.joinToString(",") { it.key + "=" + it.value }
                } else {
                    // none that are this run's: not the ones the IDE itself may have been told of either
                    ""
                }
        }
        variables["CHELPER_TEAMCITY"] = "1"
        variables["CARGO_TERM_COLOR"] = "always"
        // a panic in the solution is reported with its stack trace
        variables["RUST_BACKTRACE"] = "1"
        if (stress) {
            variables["CHELPER_STRESS"] = "1"
        } else if (tests != null) {
            // (the generated tests among them are told by their numbers, and the stored ones by their names)
            val names = tests.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            // (what is written for a number and is none is told as it is: the tester says that there is no such test)
            val extra = names.mapNotNull { extraEntry(it) }
            if (extra.isEmpty()) {
                variables["CHELPER_TESTS"] = tests
            } else {
                // (an entry that has nothing for a number is told as one that is none: the tester passes what is empty over)
                variables["CHELPER_EXTRA_TESTS"] = extra.joinToString(",") { it.ifEmpty { "?" } }
                // (said also where there is none: the stored tests are those and no others, whatever the IDE itself was started with)
                variables["CHELPER_TESTS"] = names.filter { extraEntry(it) == null }.joinToString(",")
            }
        } else {
            val skipped = RustTaskSettings.disabledTests(workspace, taskName)
            if (skipped.isNotEmpty()) {
                variables["CHELPER_SKIP_TESTS"] = skipped.joinToString(",")
            }
        }
        return variables
    }

    private inner class State(environment: ExecutionEnvironment, private val tests: String?,
                              private val stress: Boolean) : CommandLineState(environment), PreBuilt {
        @Volatile
        override var built: Built? = null

        override fun startProcess(): ProcessHandler {
            val workspace = RustWorkspace.of(project)
                ?: throw ExecutionException("The project is not a Rust, C++ or Python project of CHelper")
            if (!workspace.hasTask(taskName)) {
                throw ExecutionException("No task $taskName")
            }
            if (workspace.language == Language.CPP && !Files.isRegularFile(workspace.root.resolve(CMAKE_SCRIPT))) {
                throw ExecutionException("The project has no $CMAKE_SCRIPT, the script that builds and runs a task")
            }
            if (workspace.language == Language.PYTHON && !Files.isRegularFile(workspace.root.resolve(PYTHON_SCRIPT))) {
                throw ExecutionException("The project has no $PYTHON_SCRIPT, the tool that runs a task")
            }
            val (command, variables) = runCommand(workspace, tests, stress, built)
            val handler = ColoredProcessHandler(workspace.commandLine(command, variables))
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
            // a run is started on the UI thread, and a process of a project inside WSL must not be: the
            // platform refuses to wait for the distribution there
            val application = com.intellij.openapi.application.ApplicationManager.getApplication()
            val handler = if (application.isDispatchThread && !application.isUnitTestMode) {
                com.intellij.openapi.progress.ProgressManager.getInstance().runProcessWithProgressSynchronously(
                    com.intellij.openapi.util.ThrowableComputable<ProcessHandler, ExecutionException> { startProcess() },
                    "Starting $taskName", false, project)
            } else {
                startProcess()
            }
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
        /** The console takes input: an interactive task with no interactor reads what is typed there. */
        override fun isEditable(): Boolean = true

        override fun getTestLocator(): SMTestLocator = LOCATOR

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

        private fun names(tests: List<AbstractTestProxy>): String =
            tests.filter { it.isLeaf }.mapNotNull { failedTest(it.locationUrl, it.name, it.parent?.name) }.distinct().joinToString(",")
    }

    /**
     * The task and its settings, the same ones Edit Task shows. As with a Java or Kotlin task, the
     * settings belong to the task: they are saved to it when the configuration is applied. Nothing is
     * written while the dialog is open, so Cancel leaves the task as it was. Parts are only shown here.
     */
    internal inner class Editor : SettingsEditor<RustTaskConfiguration>() {
        private val task = JBTextField()
        private val tests = JBTextField()
        private val holder = javax.swing.JPanel(java.awt.BorderLayout())
        internal var form: RustTaskForm? = null
        private var shown: String? = null

        /** The settings the form started from, or was last saved with. */
        private var settings: RustTaskSettings.Settings? = null

        private fun show(name: String) {
            val workspace = RustWorkspace.of(project)
            holder.removeAll()
            form = null
            settings = null
            shown = name
            if (workspace != null && workspace.hasTask(name)) {
                val read = RustTaskSettings.read(workspace, name)
                settings = read
                form = RustTaskForm(read, false).also {
                    holder.add(it.panel, java.awt.BorderLayout.CENTER)
                    it.onChange { fireEditorStateChanged() }
                }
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
            configuration.edited = null
            val form = form ?: return
            val from = settings ?: return
            if (configuration.taskName != shown) {
                // the settings shown are of another task
                return
            }
            form.validate()?.let { throw com.intellij.openapi.options.ConfigurationException(it.message) }
            val to = form.result()
            if (!RustTaskSettings.same(to, from)) {
                configuration.edited = Edited(from, to) { settings = to }
            }
        }

        override fun createEditor(): JComponent = FormBuilder.createFormBuilder()
            .addLabeledComponent("Task (its directory):", task)
            .addLabeledComponent("Only tests (comma separated, empty for all; extra/N is generated test N):", tests)
            .addComponent(holder)
            .panel
    }

    companion object {
        /** Where the tests of the test tree are: a stored one its input file, a generated one the program that makes it. */
        val LOCATOR: SMTestLocator = object : SMTestLocator {
            override fun getLocation(protocol: String, path: String, project: Project,
                                     scope: GlobalSearchScope): List<Location<*>> {
                if (protocol == EXTRA_PROTOCOL) {
                    // a generated test is no file: it is where the program that makes it is
                    val task = path.substringBeforeLast('/').removePrefix("./")
                    val workspace = RustWorkspace.of(project) ?: return emptyList()
                    val file = workspace.knownFile(RustTaskSettings.partFile(workspace, task, "extra_tests")) ?: return emptyList()
                    val psiFile = PsiManager.getInstance(project).findFile(file) ?: return emptyList()
                    return listOf(PsiLocation(project, psiFile))
                }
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

        const val PROTOCOL = "chelper-rust"

        /** How a generated test is said to be located: `chelper-extra://<task>/<number>`. */
        const val EXTRA_PROTOCOL = "chelper-extra"

        /** What a generated test is called among the tests of a configuration: no stored test is called so, a file has no `/` in its name. */
        fun extraTest(number: Int): String = "extra/$number"

        /** The number of the generated test that is called so, if it is one. */
        fun extraNumber(test: String): Int? =
            extraEntry(test)?.takeIf { entry -> entry.isNotEmpty() && entry.all { it in '0'..'9' } }?.toIntOrNull()?.takeIf { it > 0 }

        /**
         * The number of the generated test a configuration is debugged on: the first of its tests, if that
         * is a generated one. (A debugger takes one test, the first, as it does of stored ones.)
         */
        fun firstExtra(tests: String?): Int? =
            tests?.split(',')?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }?.let { extraNumber(it) }

        /** What is written for the number of a generated test in a test that is called as one is, `extra/...`: also what is no number. */
        fun extraEntry(test: String): String? = if (test.startsWith("extra/")) test.removePrefix("extra/").trim() else null

        /** [extraEntry] of the first of the tests of a configuration. */
        fun firstExtraEntry(tests: String?): String? =
            tests?.split(',')?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }?.let { extraEntry(it) }

        /** Whether generated tests are among the tests of a configuration. */
        fun hasExtra(tests: String?): Boolean =
            tests?.split(',')?.any { extraEntry(it.trim()) != null } == true

        /** The task and the test, as a configuration names it, that a test of the test tree is by where it is said to be. */
        fun testAt(url: String?): Pair<String, String>? {
            val extra = url?.startsWith("$EXTRA_PROTOCOL://") == true
            if (url == null || !extra && !url.startsWith("$PROTOCOL://")) {
                return null
            }
            val path = url.substringAfter("://")
            val task = path.substringBeforeLast('/', "").removePrefix("./")
            val test = path.substringAfterLast('/')
            if (task.isEmpty() || test.isEmpty()) {
                return null
            }
            // (a number as the tester said it, also one there is no test of: it is asked for again as it was)
            return task to (if (extra) "extra/" + (test.takeIf { number -> number.all { it in '0'..'9' } } ?: return null) else test)
        }

        /** The script of a C++ project that builds a task and runs it, or writes its submission. */
        const val CMAKE_SCRIPT = "tools/chelper.cmake"

        /**
         * What is run for a C++ task: `cmake -P tools/chelper.cmake`, told the task, what to do with it
         * ("run" or "submission"), the build, and the arguments the project is to be configured with.
         */
        fun cmakeCommand(workspace: RustWorkspace, task: String, action: String, release: Boolean): List<String> {
            val command = arrayListOf("cmake", "-DTASK=$task", "-DACTION=$action",
                "-DCONFIG=" + (if (release) "Release" else "Debug"))
            if (workspace.settings.cargoArguments.isNotBlank()) {
                command.add("-DCONFIGURE=" + workspace.settings.cargoArguments)
            }
            command.addAll(listOf("-P", CMAKE_SCRIPT))
            return command
        }

        /** The tool of a Python project that runs a task and writes its submission. */
        const val PYTHON_SCRIPT = "tools/chelper.py"

        /** What is run for a Python task: the tool of the project, told what to do ("run" or "submission"). */
        fun pythonCommand(workspace: RustWorkspace, task: String, action: String): List<String> =
            workspace.pythonCommand() + listOf(PYTHON_SCRIPT, action, task)

        /**
         * The failed tests as a configuration names them, comma separated: a stored test is the one
         * reported with the location `chelper-rust://<task>/<test>`, whatever it is called in the tree,
         * and a generated one, `extra/<number>`, the one reported with `chelper-extra://<task>/<number>`.
         */
        fun failedTests(locations: List<String?>): String =
            locations.mapNotNull { testAt(it)?.second }.distinct().joinToString(",")

        /**
         * A failed test of the tree as a configuration names it: by where it is said to be, or, where that is
         * not said, a generated one by what it is called among the tests that are made, "Extra test <entry>".
         * That is how a tester that is older reports all of them, and any tester one whose number is none: it
         * is asked for again as it was, and the run says what is wrong with it.
         */
        fun failedTest(location: String?, name: String?, suite: String?): String? =
            testAt(location)?.second ?: name?.takeIf { location == null && suite == "Extra tests" }
                ?.let { Regex("Extra test ([^,]+)").matchEntire(it) }?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { "extra/$it" }

        /** Set on the execution environment of a run started by Stress Test. */
        val STRESS: com.intellij.openapi.util.Key<Boolean> = com.intellij.openapi.util.Key.create("chelper.rust.stress")
    }
}

/** "Run" on a test in the test tree, or on a test input file, runs that test alone. */
class RustSingleTestProducer : LazyRunConfigurationProducer<RustTaskConfiguration>() {
    override fun getConfigurationFactory(): ConfigurationFactory = RustTaskConfigurationType.instance().factory

    private fun testOf(context: ConfigurationContext): Pair<String, String>? {
        // A generated test is no file: it is known by what the test tree has of it. (A stored one is known
        // by its file, as it is where it is not the tree that it is run from.)
        val proxy = try {
            AbstractTestProxy.DATA_KEY.getData(context.dataContext)
        } catch (e: com.intellij.openapi.progress.ProcessCanceledException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val generated = RustTaskConfiguration.testAt(proxy?.locationUrl)
            ?.takeIf { RustTaskConfiguration.extraEntry(it.second) != null }
        if (generated != null) {
            return generated.takeIf { RustWorkspace.of(context.project)?.isKnownTask(it.first) == true }
        }
        // (a tester that is older says no more of a generated test than what it is called, among the tests
        // that are made: it is of the task whose run this is, and running it says what the tester lacks)
        val named = proxy?.takeIf { it.locationUrl == null }?.let { RustTaskConfiguration.failedTest(null, it.name, it.parent?.name) }
            ?.takeIf { RustTaskConfiguration.extraNumber(it) != null }
        if (named != null) {
            val of = (context.getOriginalConfiguration(RustTaskConfigurationType.instance()) as? RustTaskConfiguration)?.taskName
            if (of != null && RustWorkspace.of(context.project)?.isKnownTask(of) == true) {
                return of to named
            }
        }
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

    // A generated test is where the program that makes it is, a file that other kinds of configurations are
    // made of as well: the test of the tree it was asked on is what is meant.
    override fun isPreferredConfiguration(self: com.intellij.execution.actions.ConfigurationFromContext,
                                          other: com.intellij.execution.actions.ConfigurationFromContext): Boolean =
        RustTaskConfiguration.hasExtra((self.configuration as? RustTaskConfiguration)?.tests) || super.isPreferredConfiguration(self, other)

    override fun shouldReplace(self: com.intellij.execution.actions.ConfigurationFromContext,
                               other: com.intellij.execution.actions.ConfigurationFromContext): Boolean =
        RustTaskConfiguration.hasExtra((self.configuration as? RustTaskConfiguration)?.tests) || super.shouldReplace(self, other)

    override fun isConfigurationFromContext(configuration: RustTaskConfiguration,
                                            context: ConfigurationContext): Boolean {
        val (task, test) = testOf(context) ?: return false
        return configuration.taskName == task && configuration.tests == test
    }
}
