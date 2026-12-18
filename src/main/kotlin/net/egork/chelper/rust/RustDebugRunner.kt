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
            // (a Debug of the task that debugs its runs one by one is over with this one)
            configuration?.let { chains(it.project).remove(it.taskName)?.end() }
            ProgramRunnerUtil.executeConfiguration(handOver(environment), false, true)
            return
        }
        val project = configuration.project
        val task = configuration.taskName
        // the runs are recorded of what is in the editors, as they are debugged
        com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().saveAllDocuments()
        // One Debug of a task at a time, whatever the configuration of it: what the runs were sent is kept
        // by task. The one before starts no session any more.
        val chain = Chain { chains(project).remove(task, it) }
        val before = chains(project).put(task, chain)
        before?.end()
        object : com.intellij.openapi.progress.Task.Backgroundable(project, "Running $task on test $test for what its runs read", true) {
            private var recorded = Recorded(emptyList(), 0, "")
            private var headers = emptyList<String>()
            /** Whether the tester of the project is older than what is asked of it here. */
            private var older = false
            /** Whether a debugged run says by a file that it came to its end, see [marksEnd]. */
            private var marks = false

            override fun run(indicator: com.intellij.openapi.progress.ProgressIndicator) {
                chain.indicator = indicator
                try {
                    // the run of the Debug before this one is over first: the two would build the same task
                    before?.recorded?.await(1, java.util.concurrent.TimeUnit.MINUTES)
                    if (chain.over) {
                        indicator.cancel()
                    }
                    indicator.checkCanceled()
                    older = !leavesRuns(workspace)
                    if (older) {
                        return
                    }
                    marks = marksEnd(workspace)
                    recorded = recordRuns(configuration, workspace, test, indicator)
                    // a run that was cancelled is not followed by a debug session
                    indicator.checkCanceled()
                    // (what the consoles start with is read here, and not where the sessions are started)
                    headers = recorded.inputs.mapIndexed { index, input ->
                        runHeader(workspace, task, test, input, index + 1, isChecked(index, recorded.inputs.size))
                    }
                } finally {
                    chain.recorded.countDown()
                }
            }

            override fun onCancel() {
                chain.end()
            }

            override fun onSuccess() {
                if (chain.over) {
                    return
                }
                val printed = if (recorded.text.isBlank()) "" else
                    "<br><br>" + com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(tail(recorded.text)).replace("\n", "<br>")
                if (older) {
                    chain.end()
                    warn(project, "$task is debugged reading test $test as it is, and not what each of its runs is sent: " +
                        "the files of the project are older than this plugin. Tools | CHelper | Update Project Files brings them up to date.")
                    start(handOver(environment))
                } else if (recorded.inputs.isEmpty()) {
                    chain.end()
                    warn(project, "The run of $task on test $test left nothing of what its runs read" +
                        (if (recorded.exitCode != 0) " (it ended with ${recorded.exitCode})" else "") +
                        ": the solution is debugged reading the test as it is." + printed)
                    start(handOver(environment))
                } else {
                    if (recorded.inputs.size == 1) {
                        // (a first run that failed is the usual reason, and the run says it)
                        warn(project, "The run of $task on test $test left what only its first run read" +
                            (if (recorded.exitCode != 0) " (it ended with ${recorded.exitCode})" else "") +
                            ": that run is debugged, and no second one." + printed)
                    }
                    debugRuns(0)
                }
            }

            override fun onThrowable(error: Throwable) {
                chain.end()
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
            private fun debugRuns(index: Int) {
                val inputs = recorded.inputs
                val handed = try {
                    handOver(environment, inputs[index], index + 1, headers[index], chain, test)
                } catch (e: ExecutionException) {
                    onThrowable(e)
                    return
                }
                if (index + 1 < inputs.size) {
                    chain.await(project, handed.runnerAndConfigurationSettings?.name ?: "", handed.runProfile, {
                        com.intellij.notification.Notification("chelper", "CHelper",
                            "Run ${index + 1} of $task has not started in $WAITED minutes: run ${index + 2} is not debugged after it.",
                            com.intellij.notification.NotificationType.INFORMATION).notify(project)
                    }) { debugged ->
                        // (the process as the listener is given it: the session does not have it yet)
                        val handler = debugged.processHandler
                        val once = java.util.concurrent.atomic.AtomicBoolean()
                        fun ended(code: Int?) {
                            if (!once.compareAndSet(false, true) || chain.over) {
                                // (a run of a Debug that another took the place of is its last)
                                return
                            }
                            com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater({
                                if (chain.over) {
                                    return@invokeLater
                                }
                                if (follows(code) && (!marks || hasEnded(inputs[index]))) {
                                    debugRuns(index + 1)
                                } else {
                                    chain.end()
                                    com.intellij.notification.Notification("chelper", "CHelper",
                                        "Run ${index + 1} of $task " + (if (follows(code)) "was stopped" else "ended with ${code ?: "no exit code"}") +
                                            ": run ${index + 2} is not debugged.",
                                        com.intellij.notification.NotificationType.INFORMATION).notify(project)
                                }
                            }, project.disposed)
                        }
                        handler.addProcessListener(object : com.intellij.execution.process.ProcessListener {
                            // (How it ended is all that tells a run that was stopped from one that ended: a
                            // debugger destroys the process of a program that has ended by itself as well.)
                            override fun processTerminated(event: com.intellij.execution.process.ProcessEvent) = ended(event.exitCode)
                        })
                        // one that had ended before it was listened to tells nothing any more
                        if (handler.isProcessTerminated) {
                            ended(handler.exitCode)
                        }
                    }
                } else {
                    // nothing comes after this one: the Debug is over but for its last session
                    chain.end()
                }
                start(handed)
            }
        }.queue()
    }

    /**
     * A Debug of a run twice task, from the run of the test to the last of its sessions. There is one for
     * a configuration at a time: a later one ends the one before it, which starts no session any more.
     */
    private class Chain(private val forget: (Chain) -> Unit) {
        @Volatile var over = false
        @Volatile var indicator: com.intellij.openapi.progress.ProgressIndicator? = null
        /** Down once the run that has what the runs were sent is over, however it ended. */
        val recorded = java.util.concurrent.CountDownLatch(1)
        private val connections = java.util.concurrent.CopyOnWriteArrayList<com.intellij.util.messages.MessageBusConnection>()

        fun end() {
            over = true
            indicator?.cancel()
            connections.forEach { it.disconnect() }
            connections.clear()
            forget(this)
        }

        /**
         * [whenStarted], for as long as this Debug goes on.
         *
         * @param late what is done if the session has not started in the time it is waited for: the Debug is over then
         */
        fun await(project: com.intellij.openapi.project.Project, name: String, profile: RunProfile, late: (() -> Unit)?,
                  then: (com.intellij.xdebugger.XDebugProcess) -> Unit) {
            if (over) {
                return
            }
            connections.add(whenStarted(project, name, profile, late?.let { { if (!over) { end(); it() } } }, then))
            if (over) {
                end()
            }
        }
    }

    /**
     * The debug run of the configuration of the language's plugin that stands for the task.
     *
     * @param given what the solution reads, in the place of the test: what a run of it was sent
     * @param run the number of that run, from 1; 0 if the solution reads the test
     * @param header what the console of that run starts with, see [runHeader]
     * @param chain the Debug the run is of, if it is one of several
     * @param chosen the test of that Debug: the one it started with, whatever the task says of its tests by now
     */
    @Throws(ExecutionException::class)
    fun handOver(environment: ExecutionEnvironment): ExecutionEnvironment = handOver(environment, null, 0, null, null, null)

    @Throws(ExecutionException::class)
    private fun handOver(environment: ExecutionEnvironment, given: java.nio.file.Path?, run: Int, header: String?,
                         chain: Chain?, chosen: String? = null): ExecutionEnvironment {
        val configuration = environment.runProfile as? RustTaskConfiguration
            ?: throw ExecutionException("Not a task of a Rust, C++ or Python project")
        val project = configuration.project
        val workspace = RustWorkspace.of(project) ?: throw ExecutionException("The project is not a Rust, C++ or Python project")
        if (!workspace.hasTask(configuration.taskName)) {
            throw ExecutionException("No task ${configuration.taskName}")
        }
        val name = "${configuration.name} (debug${if (run > 0) ", run $run" else ""})"
        val settings = if (workspace.language == Language.CPP) {
            cmakeApplication(configuration, workspace, name, given, chosen)
        } else if (workspace.language == Language.PYTHON) {
            pythonScript(configuration, workspace, name, given, chosen)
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
                val test = chosen ?: debuggedTest(configuration, workspace)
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
        synchronized(HANDED) {
            HANDED.add(settings.configuration)
        }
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
        val test = (if (alone) chosen ?: debuggedTest(configuration, workspace) else null) ?: return builder.build()
        announce(project, settings.name, settings.configuration, header ?: testHeader(workspace, configuration.taskName, test), chain)
        return builder.build()
    }

    /**
     * Prints the text into the console of the debug session of the configuration, once that has started.
     * The session is waited for some minutes: a build comes before it.
     */
    private fun announce(project: com.intellij.openapi.project.Project, name: String, profile: RunProfile, text: String, chain: Chain?) {
        val print = { debugged: com.intellij.xdebugger.XDebugProcess ->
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
        if (chain != null) {
            chain.await(project, name, profile, null, print)
        } else {
            whenStarted(project, name, profile, null, print)
        }
    }

    /**
     * The CMake application of CLion that is the program of the task, with a test for its input. What it
     * is made of is what CLion keeps of such a configuration in the workspace file.
     */
    @Throws(ExecutionException::class)
    private fun cmakeApplication(configuration: RustTaskConfiguration, workspace: RustWorkspace, name: String,
                                 given: java.nio.file.Path?, chosen: String?): RunnerAndConfigurationSettings {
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
        val test = chosen ?: debuggedTest(configuration, workspace)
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
                             given: java.nio.file.Path?, chosen: String?): RunnerAndConfigurationSettings {
        val type = pythonType() ?: throw ExecutionException("Debugging a Python task needs PyCharm or the Python plugin")
        val task = configuration.taskName
        val settings = RunManager.getInstance(configuration.project)
            .createConfiguration(name, type.configurationFactories[0])
        val element = org.jdom.Element("configuration")
        for ((option, value) in pythonOptions(workspace, task, chosen ?: debuggedTest(configuration, workspace), given)) {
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

    /** What every run of the solution was sent, and how the run of the test that left it ended. */
    class Recorded(val inputs: List<java.nio.file.Path>, val exitCode: Int, val text: String)

    companion object {
        private val CHAINS = com.intellij.openapi.util.Key.create<java.util.concurrent.ConcurrentHashMap<String, Chain>>("chelper.debug.chains")

        /** The Debugs of run twice tasks that go on in the project, by the names of their configurations. */
        private fun chains(project: com.intellij.openapi.project.Project): java.util.concurrent.ConcurrentHashMap<String, Chain> =
            (project as com.intellij.openapi.util.UserDataHolderEx).putUserDataIfAbsent(CHAINS, java.util.concurrent.ConcurrentHashMap())

        private fun warn(project: com.intellij.openapi.project.Project, text: String) {
            com.intellij.notification.Notification("chelper", "CHelper", text,
                com.intellij.notification.NotificationType.WARNING).notify(project)
        }

        /**
         * The configurations that were handed to the debuggers from here, for as long as they are there: a
         * session of one of them is that one's, and no other's that is called the same.
         */
        private val HANDED: MutableSet<RunProfile> = java.util.Collections.newSetFromMap(java.util.WeakHashMap())

        /** For how many minutes a session is waited for: a build comes before it. */
        private const val WAITED = 10L

        /**
         * Has what is debugged in the session of the configuration, once it has started. The session is
         * waited for some minutes: a build comes before it. What waits is the connection, which is
         * disconnected to wait no longer.
         *
         * @param late what is done if the session has not started in that time
         */
        private fun whenStarted(project: com.intellij.openapi.project.Project, name: String, profile: RunProfile, late: (() -> Unit)?,
                                then: (com.intellij.xdebugger.XDebugProcess) -> Unit): com.intellij.util.messages.MessageBusConnection {
            val connection = project.messageBus.connect()
            val found = java.util.concurrent.atomic.AtomicBoolean()
            connection.subscribe(com.intellij.xdebugger.XDebuggerManager.TOPIC, object : com.intellij.xdebugger.XDebuggerManagerListener {
                override fun processStarted(debugProcess: com.intellij.xdebugger.XDebugProcess) {
                    val session = debugProcess.session
                    val its = session.runProfile
                    // The session is of the configuration, or of a copy of it that its runner made, which is
                    // known by its name: but one of another configuration that was handed over from here, by
                    // a Debug before this one, say, is that one's, called the same as it is.
                    val another = its !== profile && its != null && synchronized(HANDED) { its in HANDED }
                    if (another || (its !== profile && session.sessionName != name && its?.name != name)) {
                        return
                    }
                    if (found.compareAndSet(false, true)) {
                        connection.disconnect()
                        then(debugProcess)
                    }
                }
            })
            com.intellij.util.concurrency.AppExecutorUtil.getAppScheduledExecutorService().schedule({
                if (found.compareAndSet(false, true)) {
                    connection.disconnect()
                    late?.invoke()
                }
            }, WAITED, java.util.concurrent.TimeUnit.MINUTES)
            return connection
        }

        /** Whether the run after one that ended so is debugged: one that failed is the last. */
        fun follows(exitCode: Int?): Boolean = exitCode == 0

        /**
         * Whether the debugged run that read the file came to its end, as far as its exit code does not
         * tell: PyCharm ends a program it is told to stop with 0. The tool of a Python project, which is
         * what is debugged, leaves a file by the one it read when the solution has ended, see
         * `action_debug` there; the debuggers of the other languages end a stopped program with an error.
         */
        fun endedItself(workspace: RustWorkspace, input: java.nio.file.Path): Boolean = !marksEnd(workspace) || hasEnded(input)

        /** Whether a debugged run of the project leaves a file at its end: one of a Python project whose tool does. */
        fun marksEnd(workspace: RustWorkspace): Boolean = workspace.language == Language.PYTHON &&
            RustWorkspace.readOrNull(workspace.root.resolve(RustTaskConfiguration.PYTHON_SCRIPT))?.contains("ENDED = \".ended\"") == true

        private fun hasEnded(input: java.nio.file.Path): Boolean =
            java.nio.file.Files.exists(input.resolveSibling(input.fileName.toString() + ".ended"))

        /**
         * Whether the output of the run of that index is what the test is checked by: the last of the
         * runs, if the first did not fail and there was a second.
         */
        fun isChecked(index: Int, runs: Int): Boolean = runs > 1 && index + 1 == runs

        /** The end of what a run printed, for a notification. */
        fun tail(text: String): String =
            text.replace("\r\n", "\n").replace(Regex("\u001B\\[[0-9;]*[A-Za-z]"), "").trimEnd().lines().takeLast(12).joinToString("\n").takeLast(1500)

        /** The file of the tester of the project that sends the runs of a solution what an interactor says. */
        private fun dialogueSource(workspace: RustWorkspace): java.nio.file.Path = workspace.root.resolve(when (workspace.language) {
            Language.CPP -> "tools/tester.cpp"
            Language.PYTHON -> RustTaskConfiguration.PYTHON_SCRIPT
            else -> "tester/src/interactive.rs"
        })

        /**
         * Whether the tester of the project leaves what the runs of a solution were sent when it is told
         * to by CHELPER_RUN_INPUTS: one of a project whose files are older than that does not.
         */
        fun leavesRuns(workspace: RustWorkspace): Boolean =
            RustWorkspace.readOrNull(dialogueSource(workspace))?.contains("CHELPER_RUN_INPUTS") == true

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
                    listOfNotNull("debug", task, test, given?.takeIf { test != null }?.let { file ->
                        // from the root of the project, where the tool is run, wherever its Python has the project
                        if (file.startsWith(workspace.root)) workspace.root.relativize(file).joinToString("/") else file.toString()
                    }))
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
        fun runHeader(workspace: RustWorkspace, task: String, test: String, given: java.nio.file.Path, run: Int, checked: Boolean): String {
            fun shown(text: String): String {
                val cut = if (text.length > SHOWN) text.substring(0, SHOWN).trimEnd() + "\n..." else text.trimEnd()
                return cut.replace("\r\n", "\n") + "\n"
            }
            // (a run may have been sent a lot: no more is read than is shown)
            val start = try {
                java.nio.file.Files.newInputStream(given).use { String(it.readNBytes(4 * SHOWN + 4), Charsets.UTF_8) }
            } catch (e: java.io.IOException) {
                ""
            }
            val header = StringBuilder("Test $test, run $run\nInput:\n").append(shown(start))
            val answer = RustWorkspace.readOrNull(workspace.taskDirectory(task).resolve("tests").resolve(test + workspace.answerExtension))
            if (checked && answer != null) {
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

        /**
         * Where, from the root of the project, the tester leaves what the runs of a task were sent: every
         * Debug has a directory of its own there.
         */
        fun recordDirectory(workspace: RustWorkspace, task: String): String =
            (if (workspace.language == Language.RUST) "target" else "build") + "/chelper_debug/" + task

        private val RECORDINGS = java.util.concurrent.atomic.AtomicLong()

        /**
         * Runs the task on the test, with the tester, in the build that is debugged, to have what every
         * run of the solution is sent: the files, in the order of the runs. None if the tester of the
         * project does not leave them, or if the task could not be run; fewer than there are runs if a run
         * failed. They are in a directory of their own, so that a Debug that is still going on keeps what
         * it reads; what Debugs before this one left is removed, as far as it lets itself.
         *
         * @param extra what the run is told through its environment besides, for a test
         */
        fun recordRuns(configuration: RustTaskConfiguration, workspace: RustWorkspace, test: String,
                       indicator: com.intellij.openapi.progress.ProgressIndicator? = null,
                       extra: Map<String, String> = emptyMap()): Recorded {
            val task = configuration.taskName
            val all = workspace.root.resolve(recordDirectory(workspace, task))
            val own = java.lang.Long.toString(System.currentTimeMillis(), 36) + "_" + RECORDINGS.incrementAndGet()
            if (java.nio.file.Files.isDirectory(all)) {
                // (a file that a debugged program still reads stays where the system does not let it go)
                java.nio.file.Files.list(all).use { left -> left.forEach { com.intellij.openapi.util.io.FileUtil.delete(it.toFile()) } }
            }
            val relative = recordDirectory(workspace, task) + "/" + own
            val directory = workspace.root.resolve(relative)
            val (_, variables) = configuration.runCommand(workspace, test, false, null)
            val told = variables.filterKeys { it != "CHELPER_TEAMCITY" } + extra + ("CHELPER_RUN_INPUTS" to relative)
            val handler = com.intellij.execution.process.CapturingProcessHandler(
                workspace.commandLine(configuration.cargoCommand(workspace, false), told))
            val output = if (indicator != null) handler.runProcessWithProgressIndicator(indicator) else handler.runProcess()
            val inputs = generateSequence(1) { it + 1 }.map { directory.resolve("$test.$it.in") }
                .takeWhile { java.nio.file.Files.isRegularFile(it) }.toList()
            return Recorded(inputs, output.exitCode, output.stdout + output.stderr)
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
