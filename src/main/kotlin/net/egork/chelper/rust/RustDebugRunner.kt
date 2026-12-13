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
        ProgramRunnerUtil.executeConfiguration(handOver(environment), false, true)
    }

    /** The debug run of the cargo configuration that stands for the task. */
    @Throws(ExecutionException::class)
    fun handOver(environment: ExecutionEnvironment): ExecutionEnvironment {
        val configuration = environment.runProfile as? RustTaskConfiguration
            ?: throw ExecutionException("Not a task of a Rust, C++ or Python project")
        val project = configuration.project
        val workspace = RustWorkspace.of(project) ?: throw ExecutionException("The project is not a Rust, C++ or Python project")
        if (!workspace.hasTask(configuration.taskName)) {
            throw ExecutionException("No task ${configuration.taskName}")
        }
        val settings = if (workspace.language == Language.CPP) {
            cmakeApplication(configuration, workspace)
        } else if (workspace.language == Language.PYTHON) {
            pythonScript(configuration, workspace)
        } else {
            val type = cargoType() ?: throw ExecutionException("Debugging needs the Rust plugin")
            val settings = RunManager.getInstance(project)
                .createConfiguration("${configuration.name} (debug)", type.configurationFactories[0])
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
                    input.redirectInputPath = workspace.taskDirectory(configuration.taskName).resolve("tests")
                        .resolve(test + workspace.inputExtension).toString()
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
        announce(project, settings.name, settings.configuration, testHeader(workspace, configuration.taskName, test))
        return builder.build()
    }

    /**
     * Prints the text into the console of the debug session of the configuration, once that has started.
     * The session is waited for some minutes: a build comes before it.
     */
    private fun announce(project: com.intellij.openapi.project.Project, name: String, profile: RunProfile, text: String) {
        val connection = project.messageBus.connect()
        connection.subscribe(com.intellij.xdebugger.XDebuggerManager.TOPIC, object : com.intellij.xdebugger.XDebuggerManagerListener {
            override fun processStarted(debugProcess: com.intellij.xdebugger.XDebugProcess) {
                val session = debugProcess.session
                // the session is of the configuration, or of a copy of it that its runner made
                if (session.runProfile !== profile && session.sessionName != name && session.runProfile?.name != name) {
                    return
                }
                connection.disconnect()
                com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater({
                    val console = session.consoleView ?: return@invokeLater
                    // the names of the parts are in the colour that the tester prints them in
                    text.removeSuffix("\n").split("\n").forEachIndexed { index, line ->
                        val label = index == 0 || line in LABELS
                        console.print(line + "\n", if (label) LABEL else com.intellij.execution.ui.ConsoleViewContentType.NORMAL_OUTPUT)
                    }
                }, project.disposed)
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
    private fun cmakeApplication(configuration: RustTaskConfiguration, workspace: RustWorkspace): RunnerAndConfigurationSettings {
        val type = cmakeType() ?: throw ExecutionException("Debugging a C++ task needs CLion")
        val task = configuration.taskName
        val settings = RunManager.getInstance(configuration.project)
            .createConfiguration("${configuration.name} (debug)", type.configurationFactories[0])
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
            input.redirectInputPath = workspace.taskDirectory(task).resolve("tests").resolve(test + workspace.inputExtension).toString()
        }
        return settings
    }

    /**
     * The Python configuration that runs the solution of the task, with a test for its input. What it is
     * made of is what PyCharm keeps of such a configuration in the workspace file.
     */
    @Throws(ExecutionException::class)
    private fun pythonScript(configuration: RustTaskConfiguration, workspace: RustWorkspace): RunnerAndConfigurationSettings {
        val type = pythonType() ?: throw ExecutionException("Debugging a Python task needs PyCharm or the Python plugin")
        val task = configuration.taskName
        val settings = RunManager.getInstance(configuration.project)
            .createConfiguration("${configuration.name} (debug)", type.configurationFactories[0])
        val element = org.jdom.Element("configuration")
        for ((name, value) in pythonOptions(workspace, task, debuggedTest(configuration, workspace))) {
            element.addContent(org.jdom.Element("option").setAttribute("name", name).setAttribute("value", value))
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
        fun pythonOptions(workspace: RustWorkspace, task: String, test: String?): Map<String, String> {
            val tool = workspace.root.resolve(RustTaskConfiguration.PYTHON_SCRIPT)
            val common = linkedMapOf(
                "WORKING_DIRECTORY" to workspace.rootPath,
                "PARENT_ENVS" to "true",
                "IS_MODULE_SDK" to "true",
                "ADD_CONTENT_ROOTS" to "true",
                "ADD_SOURCE_ROOTS" to "true")
            if (RustWorkspace.readOrNull(tool)?.contains("action == \"debug\"") == true) {
                common["SCRIPT_NAME"] = tool.toString()
                common["PARAMETERS"] = com.intellij.util.execution.ParametersListUtil.join(listOfNotNull("debug", task, test))
                return common
            }
            common["SCRIPT_NAME"] = workspace.mainFile(task).toString()
            common["REDIRECT_INPUT"] = (test != null).toString()
            common["INPUT_FILE"] = if (test == null) "" else
                workspace.taskDirectory(task).resolve("tests").resolve(test + workspace.inputExtension).toString()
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
