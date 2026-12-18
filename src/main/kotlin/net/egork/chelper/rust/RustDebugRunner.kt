package net.egork.chelper.rust

import com.intellij.execution.CommonProgramRunConfigurationParameters
import com.intellij.execution.ExecutionException
import com.intellij.execution.ExecutionTargetManager
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.InputRedirectAware
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunnerSettings
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.runners.ProgramRunner

/**
 * Debug for a task. Debugging is the business of the plugin of the language, so the task is handed to it
 * as a run configuration of its own kind, which it knows how to build and start under the debugger.
 *
 * A Rust task becomes a cargo configuration of the Rust plugin: the tests are the ones a run would take,
 * and their results go to the console, as plain text.
 *
 * A C++ task becomes a CMake application of CLion: the program of the task, which is the solution itself,
 * reading the first of the tests a run would take as its input. CLion builds it its own way, in its own
 * build directory, from the same CMakeLists.txt.
 *
 * A Python task becomes a Python configuration of PyCharm, or of the Python plugin: the solution, run
 * from the project so that it finds the modules it imports, reading the first of the tests.
 *
 * A run twice task whose solution is debugged by itself is first run on the test by the tester, which
 * leaves what every run of the solution was sent ([recordRuns]); the runs are then debugged one after the
 * other, each a session of its own that reads what that run was sent. The next one starts when the one
 * before has ended with 0.
 */
class RustDebugRunner : ProgramRunner<RunnerSettings> {
    override fun getRunnerId(): String = "CHelperRustDebug"

    override fun canRun(executorId: String, profile: RunProfile): Boolean =
        executorId == DefaultDebugExecutor.EXECUTOR_ID && profile is RustTaskConfiguration &&
            when (RustWorkspace.of(profile.project)?.language) {
                Language.RUST -> cargoType() != null
                Language.CPP -> cmakeType() != null
                Language.PYTHON -> hasPython()
                else -> false
            }

    override fun execute(environment: ExecutionEnvironment) {
        val configuration = environment.runProfile as? RustTaskConfiguration
        val workspace = configuration?.let { RustWorkspace.of(it.project) }
        val test = if (configuration != null && workspace != null && workspace.hasTask(configuration.taskName) &&
            runsApart(configuration, workspace)) debuggedTest(configuration, workspace) else null
        if (configuration == null || workspace == null || test == null) {
            ProgramRunnerUtil.executeConfiguration(handOver(environment), false, true)
            return
        }
        val project = configuration.project
        val task = configuration.taskName
        object : com.intellij.openapi.progress.Task.Backgroundable(project, "Running $task on test $test for what its runs read", true) {
            private var inputs = emptyList<java.nio.file.Path>()

            override fun run(indicator: com.intellij.openapi.progress.ProgressIndicator) {
                inputs = recordRuns(configuration, workspace, test, indicator)
                // a run that was cancelled is not followed by a debug session
                indicator.checkCanceled()
            }

            override fun onSuccess() {
                if (inputs.isEmpty()) {
                    com.intellij.notification.Notification("chelper", "CHelper",
                        "What the runs of $task read on test $test could not be had: the solution is debugged " +
                            "reading the test as it is. (A project whose files are older than this plugin needs " +
                            "Tools | CHelper | Update Project Files.)",
                        com.intellij.notification.NotificationType.WARNING).notify(project)
                    start(handOver(environment))
                } else {
                    debugRuns(environment, inputs, 0)
                }
            }

            override fun onThrowable(error: Throwable) {
                com.intellij.notification.Notification("chelper", "CHelper", "Could not debug $task: ${error.message}",
                    com.intellij.notification.NotificationType.ERROR).notify(project)
            }

            private fun start(environment: ExecutionEnvironment) {
                try {
                    ProgramRunnerUtil.executeConfiguration(environment, false, true)
                } catch (e: Exception) {
                    onThrowable(e)
                }
            }

            /** Debugs the run of that index, and the ones after it once it has ended with 0. */
            private fun debugRuns(environment: ExecutionEnvironment, inputs: List<java.nio.file.Path>, index: Int) {
                val handed = try {
                    handOver(environment, inputs[index], index + 1, index + 1 == inputs.size)
                } catch (e: ExecutionException) {
                    onThrowable(e)
                    return
                }
                if (index + 1 < inputs.size) {
                    whenStarted(project, handed.runnerAndConfigurationSettings?.name ?: "", handed.runProfile) { debugged ->
                        // (the process as the listener is given it: the session does not have it yet)
                        debugged.processHandler.addProcessListener(object : com.intellij.execution.process.ProcessListener {
                            override fun processTerminated(event: com.intellij.execution.process.ProcessEvent) {
                                // a run that failed, or was stopped, is the last
                                if (event.exitCode == 0) {
                                    com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater({
                                        debugRuns(environment, inputs, index + 1)
                                    }, project.disposed)
                                }
                            }
                        })
                    }
                }
                start(handed)
            }
        }.queue()
    }

    /**
     * The debug run of the configuration of the language's plugin that stands for the task.
     *
     * @param given what the solution reads, in the place of the test: what a run of it was sent
     * @param run the number of that run, from 1; 0 if the solution reads the test
     * @param last whether that run is the last one, whose output is the output of the test
     */
    @Throws(ExecutionException::class)
    fun handOver(environment: ExecutionEnvironment, given: java.nio.file.Path? = null, run: Int = 0, last: Boolean = true): ExecutionEnvironment {
        val configuration = environment.runProfile as? RustTaskConfiguration
            ?: throw ExecutionException("Not a task of a Rust, C++ or Python project")
        val project = configuration.project
        val workspace = RustWorkspace.of(project) ?: throw ExecutionException("The project is not a Rust, C++ or Python project")
        if (!workspace.hasTask(configuration.taskName)) {
            throw ExecutionException("No task ${configuration.taskName}")
        }
        val name = "${configuration.name} (debug${if (run > 0) ", run $run" else ""})"
        val settings = if (workspace.language == Language.CPP) {
            cmakeApplication(configuration, workspace, name, given)
        } else if (workspace.language == Language.PYTHON) {
            pythonScript(configuration, workspace, name, given)
        } else {
            val type = cargoType() ?: throw ExecutionException("Debugging needs the Rust plugin")
            val settings = RunManager.getInstance(project)
                .createConfiguration(name, type.configurationFactories[0])
            val cargo = settings.configuration as? CommonProgramRunConfigurationParameters
                ?: throw ExecutionException("The Rust plugin's cargo configuration is not what it used to be")
            cargo.workingDirectory = workspace.rootPath
            if (workspace.processTester) {
                // the solution itself is debugged, reading its test from the standard input as it does under the tester
                val arguments = workspace.settings.cargoArguments + " " + RustTaskSettings.read(workspace, configuration.taskName).cargoArguments
                cargo.programParameters = com.intellij.util.execution.ParametersListUtil.join(configuration.cargoCommand(false, arguments).drop(1))
                val test = debuggedTest(configuration, workspace)
                if (test != null) {
                    val input = (settings.configuration as? InputRedirectAware.InputRedirectOptions)
                        ?: (settings.configuration as? InputRedirectAware)?.inputRedirectOptions
                        ?: throw ExecutionException("The Rust plugin's cargo configuration takes no input file any more")
                    input.isRedirectInput = true
                    input.redirectInputPath = (given ?: workspace.taskDirectory(configuration.taskName).resolve("tests")
                        .resolve(test + workspace.inputExtension)).toString()
                }
            } else {
                cargo.programParameters = com.intellij.util.execution.ParametersListUtil.join(configuration.cargoCommand(workspace, false).drop(1))
                // stress testing is started by its button, which runs and does not debug
                cargo.envs = debugEnvironment(configuration, workspace)
            }
            settings
        }
        settings.isTemporary = true
        // The cargo configuration runs on targets of its own (its build profiles), not on the one that is
        // selected for the task, so it is given the first of its targets it accepts.
        val executor = DefaultDebugExecutor.getDebugExecutorInstance()
        val builder = ExecutionEnvironmentBuilder.createOrNull(executor, settings)
            ?: throw ExecutionException("There is no debugger for ${settings.type.displayName} here")
        val target = ExecutionTargetManager.getInstance(project).getTargetsFor(settings.configuration)
            .firstOrNull { ExecutionTargetManager.canRun(settings.configuration, it) }
        if (target != null) {
            builder.target(target)
        }
        // the solution is debugged by itself and prints only what it prints: the console is told the test
        // first, as the tester would have told it
        val alone = workspace.language != Language.RUST || workspace.processTester
        val test = (if (alone) debuggedTest(configuration, workspace) else null) ?: return builder.build()
        announce(project, settings.name, settings.configuration,
            if (given == null) testHeader(workspace, configuration.taskName, test) else runHeader(workspace, configuration.taskName, test, given, run, last))
        return builder.build()
    }

    /**
     * Prints the text into the console of the debug session of the configuration, once that has started.
     * The session is waited for some minutes: a build comes before it.
     */
    private fun announce(project: com.intellij.openapi.project.Project, name: String, profile: RunProfile, text: String) {
        whenStarted(project, name, profile) { debugged ->
            val session = debugged.session
            com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater({
                val console = session.consoleView ?: return@invokeLater
                // the names of the parts are in the colour that the tester prints them in
                text.removeSuffix("\n").split("\n").forEachIndexed { index, line ->
                    val label = index == 0 || line in LABELS
                    console.print(line + "\n", if (label) LABEL else com.intellij.execution.ui.ConsoleViewContentType.NORMAL_OUTPUT)
                }
            }, project.disposed)
        }
    }

    /**
     * Has what is debugged in the session of the configuration of that name, once it has started. The session is waited
     * for some minutes: a build comes before it.
     */
    private fun whenStarted(project: com.intellij.openapi.project.Project, name: String, profile: RunProfile,
                            then: (com.intellij.xdebugger.XDebugProcess) -> Unit) {
        val connection = project.messageBus.connect()
        connection.subscribe(com.intellij.xdebugger.XDebuggerManager.TOPIC, object : com.intellij.xdebugger.XDebuggerManagerListener {
            override fun processStarted(debugProcess: com.intellij.xdebugger.XDebugProcess) {
                val session = debugProcess.session
                // the session is of the configuration, or of a copy of it that its runner made
                if (session.runProfile !== profile && session.sessionName != name && session.runProfile?.name != name) {
                    return
                }
                connection.disconnect()
                then(debugProcess)
            }
        })
        com.intellij.util.concurrency.AppExecutorUtil.getAppScheduledExecutorService()
            .schedule({ connection.disconnect() }, 10, java.util.concurrent.TimeUnit.MINUTES)
    }

    /**
     * The CMake application of CLion that is the program of the task, with a test for its input. What it
     * is made of is what CLion keeps of such a configuration in the workspace file.
     */
    @Throws(ExecutionException::class)
    private fun cmakeApplication(configuration: RustTaskConfiguration, workspace: RustWorkspace, name: String,
                                 given: java.nio.file.Path?): RunnerAndConfigurationSettings {
        val type = cmakeType() ?: throw ExecutionException("Debugging a C++ task needs CLion")
        val task = configuration.taskName
        val settings = RunManager.getInstance(configuration.project)
            .createConfiguration(name, type.configurationFactories[0])
        val application = settings.configuration
        val element = org.jdom.Element("configuration")
        val cmakeProject = cmakeProject(workspace)
        element.setAttribute("PROJECT_NAME", cmakeProject)
        element.setAttribute("TARGET_NAME", task)
        element.setAttribute("RUN_TARGET_PROJECT_NAME", cmakeProject)
        element.setAttribute("RUN_TARGET_NAME", task)
        try {
            application.readExternal(element)
        } catch (e: Exception) {
            throw ExecutionException("CLion's CMake application is not what it used to be: ${e.message}", e)
        }
        (application as? CommonProgramRunConfigurationParameters)?.workingDirectory = workspace.taskDirectory(task).toString()
        // the solution reads its test from the standard input, as it does under the tester
        val test = debuggedTest(configuration, workspace)
        if (test != null) {
            // CLion's configuration is the options itself; others hand them out
            val input = (application as? InputRedirectAware.InputRedirectOptions)
                ?: (application as? InputRedirectAware)?.inputRedirectOptions
                ?: throw ExecutionException("CLion's CMake application takes no input file any more")
            input.isRedirectInput = true
            input.redirectInputPath = (given ?: workspace.taskDirectory(task).resolve("tests").resolve(test + workspace.inputExtension)).toString()
        }
        return settings
    }

    /**
     * The Python configuration that runs the solution of the task, with a test for its input. What it is
     * made of is what PyCharm keeps of such a configuration in the workspace file.
     */
    @Throws(ExecutionException::class)
    private fun pythonScript(configuration: RustTaskConfiguration, workspace: RustWorkspace, name: String,
                             given: java.nio.file.Path?): RunnerAndConfigurationSettings {
        val type = pythonType() ?: throw ExecutionException("Debugging a Python task needs PyCharm or the Python plugin")
        val task = configuration.taskName
        val settings = RunManager.getInstance(configuration.project)
            .createConfiguration(name, type.configurationFactories[0])
        val element = org.jdom.Element("configuration")
        for ((option, value) in pythonOptions(workspace, task, debuggedTest(configuration, workspace), given)) {
            element.addContent(org.jdom.Element("option").setAttribute("name", option).setAttribute("value", value))
        }
        // the solution finds the modules of the project, and knows that it is not on the judge
        val variables = org.jdom.Element("envs")
        for ((name, value) in mapOf("PYTHONUNBUFFERED" to "1", "CHELPER_LOCAL" to "1", "PYTHONPATH" to workspace.rootPath)) {
            variables.addContent(org.jdom.Element("env").setAttribute("name", name).setAttribute("value", value))
        }
        element.addContent(variables)
        // the interpreter is the one of the module, which the configuration has to be told
        com.intellij.openapi.module.ModuleManager.getInstance(configuration.project).modules.firstOrNull()?.let {
            element.addContent(org.jdom.Element("module").setAttribute("name", it.name))
        }
        try {
            settings.configuration.readExternal(element)
        } catch (e: Exception) {
            throw ExecutionException("The Python configuration is not what it used to be: ${e.message}", e)
        }
        return settings
    }

    companion object {
        /** The id of the run configuration type of a Python script, in PyCharm and in the Python plugin. */
        const val PYTHON = "PythonConfigurationType"

        private fun pythonType(): ConfigurationType? = ConfigurationTypeUtil.findConfigurationType(PYTHON)

        /** Whether the IDE runs Python scripts. */
        fun hasPython(): Boolean = pythonType() != null

        /**
         * The options of the Python configuration that debugs a task, reading a test if there is one. The
         * debugger is started on the tool of the project, which runs the solution in its own process with
         * the test for its input: a debugger does not always redirect the input itself. A project whose
         * tool is older than that is debugged as a script, with the input redirected by the IDE.
         */
        fun pythonOptions(workspace: RustWorkspace, task: String, test: String?, given: java.nio.file.Path? = null): Map<String, String> {
            val tool = workspace.root.resolve(RustTaskConfiguration.PYTHON_SCRIPT)
            val common = linkedMapOf(
                "WORKING_DIRECTORY" to workspace.rootPath,
                "PARENT_ENVS" to "true",
                "IS_MODULE_SDK" to "true",
                "ADD_CONTENT_ROOTS" to "true",
                "ADD_SOURCE_ROOTS" to "true")
            if (RustWorkspace.readOrNull(tool)?.contains("action == \"debug\"") == true) {
                common["SCRIPT_NAME"] = tool.toString()
                // (a tool that leaves what a run was sent is one that reads it)
                common["PARAMETERS"] = com.intellij.util.execution.ParametersListUtil.join(
                    listOfNotNull("debug", task, test, given?.takeIf { test != null }?.toString()))
                return common
            }
            common["SCRIPT_NAME"] = workspace.mainFile(task).toString()
            common["REDIRECT_INPUT"] = (test != null).toString()
            common["INPUT_FILE"] = if (test == null) "" else
                (given ?: workspace.taskDirectory(task).resolve("tests").resolve(test + workspace.inputExtension)).toString()
            return common
        }

        /** The id of CLion's run configuration type for a program of a CMake project. */
        const val CMAKE = "CMakeRunConfiguration"

        private fun cmakeType(): ConfigurationType? = ConfigurationTypeUtil.findConfigurationType(CMAKE)

        private val CMAKE_PROJECT = Regex("(?im)^\\s*project\\s*\\(\\s*\"?([A-Za-z0-9_.+-]+)")

        /** What the CMakeLists.txt of the project calls it. */
        fun cmakeProject(workspace: RustWorkspace): String {
            val text = RustWorkspace.readOrNull(workspace.root.resolve(Language.CPP.manifest)) ?: return "tasks"
            return CMAKE_PROJECT.find(text)?.groupValues?.get(1) ?: "tasks"
        }

        /** The test a debugged C++ task reads: the first of those a run would take, if there is any. */
        fun debuggedTest(configuration: RustTaskConfiguration, workspace: RustWorkspace): String? {
            val task = configuration.taskName
            val all = RustTaskSettings.testNames(workspace, task)
            val chosen = configuration.tests?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            if (chosen != null) {
                return all.firstOrNull { it in chosen }
            }
            val skipped = RustTaskSettings.disabledTests(workspace, task)
            return all.firstOrNull { it !in skipped }
        }

        /** How much of an input or an answer the console of a debugged task is shown. */
        private const val SHOWN = 4000

        /**
         * What the console of a debugged solution starts with: the test it reads, its input and the answer
         * it is expected to print, each cut where it is long, and the heading of what the solution prints.
         */
        fun testHeader(workspace: RustWorkspace, task: String, test: String): String {
            val tests = workspace.taskDirectory(task).resolve("tests")
            fun shown(text: String): String {
                val cut = if (text.length > SHOWN) text.substring(0, SHOWN).trimEnd() + "\n..." else text.trimEnd()
                return cut.replace("\r\n", "\n") + "\n"
            }
            val header = StringBuilder("Test $test\nInput:\n")
            header.append(shown(RustWorkspace.readOrNull(tests.resolve(test + workspace.inputExtension)) ?: ""))
            val answer = RustWorkspace.readOrNull(tests.resolve(test + workspace.answerExtension))
            if (answer != null) {
                header.append("\nExpected:\n").append(shown(answer))
            }
            return header.append("\nOutput:\n").toString()
        }

        /**
         * What the console of a debugged run of a run twice task starts with: the test and the run, what
         * the run reads, the answer of the test if the run is the one whose output is checked.
         */
        fun runHeader(workspace: RustWorkspace, task: String, test: String, given: java.nio.file.Path, run: Int, last: Boolean): String {
            fun shown(text: String): String {
                val cut = if (text.length > SHOWN) text.substring(0, SHOWN).trimEnd() + "\n..." else text.trimEnd()
                return cut.replace("\r\n", "\n") + "\n"
            }
            val header = StringBuilder("Test $test, run $run\nInput:\n").append(shown(RustWorkspace.readOrNull(given) ?: ""))
            val answer = RustWorkspace.readOrNull(workspace.taskDirectory(task).resolve("tests").resolve(test + workspace.answerExtension))
            if (last && answer != null) {
                header.append("\nExpected:\n").append(shown(answer))
            }
            return header.append("\nOutput:\n").toString()
        }

        /**
         * Whether the runs of the solution are debugged one by one, each reading what it was sent: a run
         * twice task whose solution is debugged by itself. (With a tester that is a library the task is
         * debugged with its tester, which runs it as often as it takes.)
         */
        fun runsApart(configuration: RustTaskConfiguration, workspace: RustWorkspace): Boolean =
            (workspace.language != Language.RUST || workspace.processTester) &&
                RustTaskSettings.read(workspace, configuration.taskName).interaction == RustTaskSettings.Interaction.RUN_TWICE

        /** Where, from the root of the project, the tester leaves what the runs of a task were sent. */
        fun recordDirectory(workspace: RustWorkspace, task: String): String =
            (if (workspace.language == Language.RUST) "target" else "build") + "/chelper_debug/" + task

        /**
         * Runs the task on the test, with the tester, to have what every run of the solution is sent: the
         * files, in the order of the runs. None if the tester of the project does not leave them, or if
         * the task could not be run; fewer than there are runs if a run failed.
         *
         * @param extra what the run is told through its environment besides, for a test
         */
        fun recordRuns(configuration: RustTaskConfiguration, workspace: RustWorkspace, test: String,
                       indicator: com.intellij.openapi.progress.ProgressIndicator? = null,
                       extra: Map<String, String> = emptyMap()): List<java.nio.file.Path> {
            val task = configuration.taskName
            val relative = recordDirectory(workspace, task)
            val directory = workspace.root.resolve(relative)
            fun file(run: Int) = directory.resolve("$test.$run.in")
            // what an earlier run left is not what this one reads
            val left = Regex(Regex.escape(test) + "\\.[0-9]+\\.in")
            if (java.nio.file.Files.isDirectory(directory)) {
                java.nio.file.Files.list(directory).use { files ->
                    files.filter { left.matches(it.fileName.toString()) }.forEach { java.nio.file.Files.deleteIfExists(it) }
                }
            }
            val (command, variables) = configuration.runCommand(workspace, test, false, null)
            val told = variables.filterKeys { it != "CHELPER_TEAMCITY" } + extra + ("CHELPER_RUN_INPUTS" to relative)
            val handler = com.intellij.execution.process.CapturingProcessHandler(workspace.commandLine(command, told))
            if (indicator != null) {
                handler.runProcessWithProgressIndicator(indicator)
            } else {
                handler.runProcess()
            }
            return generateSequence(1) { it + 1 }.map { file(it) }.takeWhile { java.nio.file.Files.isRegularFile(it) }.toList()
        }

        private val LABELS = setOf("Input:", "Expected:", "Output:")

        /** How a name of a part of the header looks: the cyan of the tester. */
        private val LABEL = com.intellij.execution.ui.ConsoleViewContentType(
            "CHELPER_TEST_LABEL", com.intellij.execution.process.ConsoleHighlighter.CYAN
        )

        /** The id of the Rust plugin's cargo run configuration type. */
        const val CARGO = "CargoCommandRunConfiguration"

        private fun cargoType(): ConfigurationType? = ConfigurationTypeUtil.findConfigurationType(CARGO)

        /**
         * What a run tells the tester, less the request to report to the test runner window. Never a
         * stress run: that is started by its button, which runs and does not debug.
         */
        fun debugEnvironment(configuration: RustTaskConfiguration, workspace: RustWorkspace): Map<String, String> =
            configuration.testerEnvironment(workspace, configuration.tests, false)
                .filterKeys { it != "CHELPER_TEAMCITY" && it != "CARGO_TERM_COLOR" }
    }
}
