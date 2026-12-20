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

    override fun execute(environment: ExecutionEnvironment) = debug(environment, false)

    /**
     * @param anyway whether the task is debugged though an earlier Debug of it is still starting: that one
     *     is given up on then
     */
    private fun debug(environment: ExecutionEnvironment, anyway: Boolean) {
        val configuration = environment.runProfile as? RustTaskConfiguration
        val workspace = configuration?.let { RustWorkspace.of(it.project) }
        // A generated test, one the part extra_tests makes, where the solution is debugged by itself: there is
        // no file of it, and the tester is run first to leave it, as it is to leave what the runs are sent.
        val generated = if (configuration != null && workspace != null && workspace.hasTask(configuration.taskName) &&
            (workspace.language != Language.RUST || workspace.processTester)) RustTaskConfiguration.firstExtra(configuration.tests) else null
        val entry = configuration?.let { RustTaskConfiguration.firstExtraEntry(it.tests) }
        val library = workspace != null && workspace.language == Language.RUST && !workspace.processTester
        if (configuration != null && entry != null && generated == null &&
            (library || RustTaskConfiguration.firstExtra(configuration.tests) == null)) {
            // (a tester that does not know of such a test would run every test of the task under the debugger;
            // a task that is not there is told of where it is handed over)
            warn(configuration.project, com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(configuration.taskName) +
                " is not debugged on a generated test: " + (if (library) "the tester of this project is a library, with which a task is debugged whole."
                else com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(
                    if (entry.isEmpty()) "extra/ names none, it is extra/ and the number of the test."
                    else if (entry.all { it in '0'..'9' } && entry.trimStart('0').isNotEmpty()) "$entry is too large a number for a debugger here (the largest is ${Int.MAX_VALUE})."
                    else "$entry is not the number of one.")))
            return
        }
        val test = if (generated != null) GENERATED
            else if (configuration != null && workspace != null && workspace.hasTask(configuration.taskName) &&
                runsApart(configuration, workspace)) debuggedTest(configuration, workspace) else null
        if (configuration != null && !anyway && preparing(configuration.project)[configuration.taskName]?.starting == true) {
            val project = configuration.project
            val task = configuration.taskName
            // One Debug of a task is started at a time: the IDE starts a configuration once while it is
            // being started, and a session that starts is of the Debug that is waiting for it. The one who
            // knows that nothing will come of the earlier one says so.
            val refused = com.intellij.notification.Notification("chelper", "CHelper",
                "A Debug of ${com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(task)} is still starting: " +
                    "this one is not started. (Once its session is there, Debug starts the task anew.)",
                com.intellij.notification.NotificationType.WARNING)
            refused.addAction(com.intellij.notification.NotificationAction.createSimpleExpiring("Debug anyway") { debug(environment, true) })
            refused.notify(project)
            return
        }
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
        val others = live(project).computeIfAbsent(task) { java.util.concurrent.ConcurrentHashMap.newKeySet() }
        // A Debug that is started though another is starting is called otherwise, and so is one that comes
        // while a session an earlier one asked for has not been heard of, however long ago: the IDE starts
        // what is called the same once at a time, and says nothing of what it does not start.
        val again = if (anyway || others.any { it.launching }) ANYWAY.incrementAndGet() else 0
        val chain = Chain(project) {
            chains(project).remove(task, it)
            if (it.settled) {
                // (nothing of it is waited for by a Debug that comes later)
                preparing(project).remove(task, it)
            }
            if (it.gone) {
                others.remove(it)
            }
        }
        others.add(chain)
        chains(project).put(task, chain)?.end()
        // (the Debug before this one that may still be running the test: also one that is not the Debug of
        // the task any more, having been cancelled while it waited for the one before it)
        chain.previous = preparing(project).put(task, chain)
        // (what is said of the task is text, and a notification takes it for HTML)
        val shown = com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(
            if (generated != null) "$task on extra test $generated" else "$task on test $test")
        val named = com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(task)
        // (the task is run as the configuration is now: one that is given another task meanwhile is not read again)
        val asked = configuration.clone() as RustTaskConfiguration
        object : com.intellij.openapi.progress.Task.Backgroundable(project, 
            if (generated != null) "Running $task on extra test $generated for the debugger to have it" else "Running $task on test $test for what its runs read", true) {
            /** What the console of the one session starts with, where the solution reads a generated test as it is. */
            private var whole: String? = null
            /** Whether the runs of the task are debugged one by one. */
            private var twice = false
            private var recorded = Recorded(emptyList(), 0, "")
            private var headers = emptyList<String>()
            /** Whether the tester of the project is older than what is asked of it here. */
            private var older = false
            /** Whether a debugged run says by a file that it came to its end, see [marksEnd]. */
            private var marks = false

            override fun run(indicator: com.intellij.openapi.progress.ProgressIndicator) {
                chain.indicator = indicator
                try {
                    if (chain.over) {
                        indicator.cancel()
                    }
                    // The runs of the Debugs before this one are over first: the two would build the same
                    // task. Every one of them, also where the one right before this was itself still waiting.
                    var earlier = chain.previous
                    while (earlier != null) {
                        while (!earlier.recorded.await(200, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                            indicator.checkCanceled()
                        }
                        earlier = earlier.previous
                    }
                    chain.previous = null
                    if (chain.over) {
                        indicator.cancel()
                    }
                    indicator.checkCanceled()
                    twice = runsApart(asked, workspace)
                    older = if (generated != null) !leavesExtra(workspace) || (twice && !leavesRuns(workspace))
                        else !leavesRuns(workspace)
                    if (older) {
                        return
                    }
                    marks = marksEnd(workspace)
                    recorded = try {
                        recordRuns(asked, workspace, test, indicator, emptyMap(), generated) { chain.keep(it) }
                    } catch (e: ExecutionException) {
                        // what runs the task could not be started: the debugger may fare better with what it starts
                        Recorded(emptyList(), NOT_RUN, e.message ?: e.javaClass.simpleName)
                    }
                    // a run that was cancelled is not followed by a debug session
                    indicator.checkCanceled()
                    // (what the consoles start with is read here, and not where the sessions are started)
                    headers = recorded.inputs.mapIndexed { index, input ->
                        runHeader(workspace, task, test, input, index + 1, isChecked(index, recorded.inputs.size),
                            generated?.let { "Extra test $it, run ${index + 1}" }, recorded.answer)
                    }
                    whole = recorded.whole?.let { runHeader(workspace, task, test, it, 0, true, "Extra test $generated", recorded.answer) }
                } finally {
                    chain.ran()
                }
            }

            override fun onCancel() {
                chain.end()
                chain.preparing = false
                // (what it waited for is waited for by the Debug after it still: through this one)
            }

            override fun onSuccess() {
                if (project.isDisposed) {
                    chain.end()
                }
                if (chain.over) {
                    chain.preparing = false
                    return
                }
                try {
                    debugged()
                } catch (e: Throwable) {
                    chain.end()
                    failed(e)
                } finally {
                    chain.preparing = false
                }
            }

            /** What is made of the run of the test: the sessions. */
            private fun debugged() {
                val printed = if (recorded.text.isBlank()) "" else
                    "<br><br>" + com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(recorded.text).replace("\n", "<br>")
                // A generated test is read as it is where the task is not run twice, whatever its interactor
                // was sent, as a stored one is; there is nothing to read it from but what the tester left.
                val made = if (generated != null) ofGenerated(older, twice, recorded.inputs.size, recorded.whole != null) else OfGenerated.RUNS
                if (made != OfGenerated.RUNS) {
                    val left = recorded.whole
                    if (made == OfGenerated.OLDER) {
                        warn(project, "$named is not debugged on a generated test: the tester of the project is older than this plugin, " +
                            "or was changed, and does not leave such a test for a debugger. Tools | CHelper | Update Project Files brings one that is older up to date.")
                        chain.end()
                    } else if (made == OfGenerated.NOTHING || left == null) {
                        warn(project, (if (recorded.exitCode == NOT_RUN) "$named could not be run before it is debugged"
                            else "The run of $shown that comes before the debugger left no test" +
                                (if (recorded.exitCode != 0) " (it ended with ${recorded.exitCode})" else "")) +
                            ": nothing is debugged." + printed)
                        chain.end()
                    } else {
                        if (made == OfGenerated.TEST_FOR_RUNS) {
                            // (as with a stored test whose run left nothing of what its runs read)
                            warn(project, "The run of $shown that comes before the debugger left nothing of what its runs read" +
                                (if (recorded.exitCode != 0) " (it ended with ${recorded.exitCode})" else "") +
                                ": the solution is debugged reading the test as it is." + printed)
                        }
                        if (made == OfGenerated.TEST && recorded.answer == null && Regex("brute\\S* failed").containsMatchIn(recorded.text)) {
                            // (the test is there, and its answer is not: why is in what the run printed)
                            warn(project, "The slow solution of $named failed on that test, which has no answer for it: the solution is debugged on it all the same." + printed)
                        }
                        asItIs(left, whole)
                    }
                    return
                }
                val what = left(older, recorded.inputs.size)
                if (what == Left.OLDER) {
                    // (said once in a project: it is so for every task of it)
                    if (project.getUserData(OLDER_SAID) != true) {
                        project.putUserData(OLDER_SAID, true)
                        warn(project, "$named is debugged reading its test as it is, and not what each of its runs is sent: " +
                            "the tester of the project is older than this plugin, or was changed. Tools | CHelper | Update Project Files brings one that is older up to date.")
                    }
                    asItIs()
                } else if (what == Left.NOTHING) {
                    warn(project, (if (recorded.exitCode == NOT_RUN) "$named could not be run before it is debugged"
                        else if (recorded.exitCode != 0) "The run of $shown that comes before the debugger ended with ${recorded.exitCode} " +
                            "and left nothing of what its runs read (a task that does not build, as a rule: see what it printed, below)"
                        else "The run of $shown left nothing of what its runs read") +
                        ": the solution is debugged reading the test as it is." + printed)
                    asItIs()
                } else {
                    if (what == Left.ONE_RUN) {
                        // (a first run that failed is the usual reason, and the run says it)
                        warn(project, "The run of $shown left what only its first run read" +
                            (if (recorded.exitCode != 0) " (it ended with ${recorded.exitCode})" else "") +
                            ": that run is debugged, and no second one." +
                            (if (recorded.printed.contains("stopped after") || recorded.errors.contains("stopped after"))
                                " (The run before the debugger is of the build that is debugged, and is stopped at twice the time limit.)" else "") + printed)
                    }
                    val inputs = recorded.inputs
                    val sequence = RunSequence<ExecutionEnvironment>(
                        inputs.size,
                        // A copy of what was handed over that its runner made is the same execution, of a
                        // configuration that is called the same: what is run before it as a part of that
                        // execution, another configuration say, is called otherwise.
                        ::sameExecution,
                        { index ->
                            try {
                                // (the configuration is still of the task whose runs these are)
                                if ((environment.runProfile as? RustTaskConfiguration)?.taskName != task) {
                                    throw ExecutionException("the run configuration was given another task while $task was debugged")
                                }
                                handOver(environment, inputs[index], index + 1, headers[index], test, again, chain.announced)
                            } catch (e: Exception) {
                                failed(e)
                                null
                            }
                        },
                        { handed ->
                            try {
                                ProgramRunnerUtil.executeConfiguration(handed, false, true)
                                true
                            } catch (e: Exception) {
                                failed(e)
                                false
                            }
                        },
                        // (How it ended is all that tells a run that was stopped from one that ended: a
                        // debugger destroys the process of a program that has ended by itself as well.)
                        { index, code -> after(code, marks, hasEnded(inputs[index])) },
                        { then -> com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater(then, project.disposed) },
                        { index, how, code ->
                            com.intellij.notification.Notification("chelper", "CHelper",
                                "Run ${index + 1} of $named " +
                                    (if (how == After.STOPPED) "was stopped, or did not say that it came to its end (a solution that ends with os._exit does not)"
                                    else "ended with $code") +
                                    ": run ${index + 2} is not debugged.",
                                com.intellij.notification.NotificationType.INFORMATION).notify(project)
                        },
                        { chain.release() })
                    if (chain.follow(sequence)) {
                        sequence.debug()
                    }
                }
            }

            override fun onThrowable(error: Throwable) {
                chain.end()
                chain.preparing = false
                failed(error)
            }

            private fun failed(error: Throwable) {
                com.intellij.notification.Notification("chelper", "CHelper",
                    "Could not debug $named: " + com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(error.message ?: error.javaClass.simpleName),
                    com.intellij.notification.NotificationType.ERROR).notify(project)
            }

            /**
             * The solution is debugged reading the test, as that of a task that is not run twice is: the one
             * run of a Debug that is starting until its session is there, as any is.
             */
            private fun asItIs(given: java.nio.file.Path? = null, header: String? = null) {
                val sequence = RunSequence<ExecutionEnvironment>(1, ::sameExecution,
                    {
                        try {
                            // (the configuration is still of the task that was asked for)
                            if ((environment.runProfile as? RustTaskConfiguration)?.taskName != task) {
                                throw ExecutionException("the run configuration was given another task while $task was debugged")
                            }
                            handOver(environment, given, 0, header, test, again, chain.announced)
                        } catch (e: Exception) {
                            failed(e)
                            null
                        }
                    },
                    { handed ->
                        try {
                            ProgramRunnerUtil.executeConfiguration(handed, false, true)
                            true
                        } catch (e: Exception) {
                            failed(e)
                            false
                        }
                    },
                    { _, _ -> After.FAILED }, { it() }, { _, _, _ -> }, { chain.release() })
                if (chain.follow(sequence)) {
                    sequence.debug()
                }
            }
        }.queue()
    }

    /**
     * A Debug of a run twice task, from the run of the test to the last of its sessions. There is one for
     * a task at a time: a later one ends the one before it, which starts no session any more. What the
     * runs read is kept for as long as a session of it is there, or is still to start. The order of the
     * runs is the business of its [RunSequence], which this tells what the IDE says of them.
     */
    internal class Chain(private val project: com.intellij.openapi.project.Project, private val forget: (Chain) -> Unit) {
        /** Set when no run is started any more. */
        @Volatile var over = false
        @Volatile var indicator: com.intellij.openapi.progress.ProgressIndicator? = null
        /** Down once the run that has what the runs were sent is over, however it ended. */
        val recorded = java.util.concurrent.CountDownLatch(1)
        /** The Debug this one took the place of, while its run before the sessions may still be going. */
        @Volatile var previous: Chain? = null
        /** Whether the run that comes before the sessions, and what is made of it, is not over yet. */
        @Volatile var preparing = true
        /** What waits for the sessions of this Debug to print what they read: it waits no longer than the Debug goes on. */
        val announced = java.util.concurrent.CopyOnWriteArrayList<com.intellij.util.messages.MessageBusConnection>()

        /** Whether the Debug is still starting: its test is being run, or a session of it is to start. */
        val starting: Boolean
            get() = preparing || synchronized(lock) { sequence }?.starting == true

        /** Whether a session this Debug asked for has not been heard of: the IDE may still be starting it. */
        val launching: Boolean
            get() = synchronized(lock) { sequence }?.launching == true

        /** Whether the Debug is over, with its sessions: nothing of it is there any more. */
        val gone: Boolean
            get() = synchronized(lock) { released }

        /** Whether no Debug that comes later has anything of this one to wait for: its run of the test is over, as are those before it. */
        val settled: Boolean
            get() = recorded.count == 0L && previous == null

        private val lock = Any()
        private var sequence: RunSequence<ExecutionEnvironment>? = null
        private var directory: java.nio.file.Path? = null
        private var released = false
        // (of the project: a project that is closed has no Debug left, whatever it was at)
        private var connection: com.intellij.util.messages.MessageBusConnection? = project.messageBus.connect().also {
            com.intellij.openapi.util.Disposer.register(it) {
                // (what it runs before its sessions is told to end, as its runs are told no more of)
                indicator?.cancel()
                synchronized(lock) { sequence }?.end()
                release()
            }
        }

        /** The directory with what the runs of this Debug read: it stays until the Debug is over, with its sessions. */
        fun keep(directory: java.nio.file.Path) {
            synchronized(lock) {
                if (released) {
                    return
                }
                this.directory = directory
            }
            // (said with the lock let go: what asks whether the Debug is starting does not wait for a file)
            keepRecording(directory)
            if (synchronized(lock) { released }) {
                // it was let go of meanwhile
                freeRecording(directory)
            }
        }

        fun end() {
            over = true
            indicator?.cancel()
            forget(this)
            val sequence = synchronized(lock) { sequence }
            if (sequence != null) {
                // (it releases this once its runs are over)
                sequence.end()
            } else {
                // nothing was made of the run before the sessions, and nothing will be
                preparing = false
                if (recorded.count == 0L) {
                    release()
                }
                // (a run that is still going, though told to end, may write to its directory still: what it
                // is kept by goes when the run has, see [ran])
            }
        }

        /** The run that comes before the sessions is over, however it ended: a Debug that was over before it lets go of what it kept. */
        fun ran() {
            recorded.countDown()
            if (over && synchronized(lock) { sequence } == null) {
                release()
            }
        }

        /**
         * The runs of this Debug are debugged from now on: the sequence is told what the IDE says of them,
         * that one started, how it ended, that it did not start. Not if the Debug is over.
         */
        fun follow(sequence: RunSequence<ExecutionEnvironment>): Boolean {
            synchronized(lock) {
                val connection = connection
                if (released || over || connection == null) {
                    return false
                }
                this.sequence = sequence
                connection.subscribe(com.intellij.execution.ExecutionManager.EXECUTION_TOPIC, object : com.intellij.execution.ExecutionListener {
                    override fun processStarted(executorId: String, env: ExecutionEnvironment, handler: com.intellij.execution.process.ProcessHandler) =
                        sequence.begun(env)

                    override fun processNotStarted(executorId: String, env: ExecutionEnvironment) = sequence.finished(env, 0, false)

                    override fun processTerminated(executorId: String, env: ExecutionEnvironment,
                                                   handler: com.intellij.execution.process.ProcessHandler, exitCode: Int) =
                        sequence.finished(env, exitCode, true)
                })
            }
            return true
        }

        /** The Debug is over and none of its runs is there: it listens no more, and what the runs read may go. */
        fun release() {
            val connection = synchronized(lock) {
                if (released) {
                    return
                }
                released = true
                connection.also { connection = null }
            }
            synchronized(lock) { directory }?.let { freeRecording(it) }
            over = true
            forget(this)
            announced.forEach { it.disconnect() }
            announced.clear()
            connection?.disconnect()
        }
    }

    /**
     * The debug run of the configuration of the language's plugin that stands for the task.
     *
     */
    @Throws(ExecutionException::class)
    fun handOver(environment: ExecutionEnvironment): ExecutionEnvironment = handOver(environment, null, 0, null, null)

    /**
     * [handOver] of a run of a run twice task, if `given` is there.
     *
     * @param given what the solution reads, in the place of the test: what a run of it was sent
     * @param run the number of that run, from 1; 0 if the solution reads the test
     * @param header what the console of that run starts with, see [runHeader]
     * @param chosen the test of that Debug: the one it started with, whatever the task says of its tests by now
     * @param again not 0 for a Debug that was started though another one was starting: what it is called has that number
     * @param announced is given what waits for the session to print the header, to end the wait where the session never comes
     */
    @Throws(ExecutionException::class)
    internal fun handOver(environment: ExecutionEnvironment, given: java.nio.file.Path?, run: Int, header: String?,
                         chosen: String?, again: Int = 0,
                         announced: MutableList<com.intellij.util.messages.MessageBusConnection>? = null): ExecutionEnvironment {
        val configuration = environment.runProfile as? RustTaskConfiguration
            ?: throw ExecutionException("Not a task of a Rust, C++ or Python project")
        val project = configuration.project
        val workspace = RustWorkspace.of(project) ?: throw ExecutionException("The project is not a Rust, C++ or Python project")
        if (!workspace.hasTask(configuration.taskName)) {
            throw ExecutionException("No task ${configuration.taskName}")
        }
        val name = "${configuration.name} (debug${if (run > 0) ", run $run" else ""}${if (again > 0) ", anew $again" else ""})"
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
        announce(project, settings.name, settings.configuration, header ?: testHeader(workspace, configuration.taskName, test))
            .let { announced?.add(it) }
        return builder.build()
    }

    /**
     * Prints the text into the console of the debug session of the configuration, once that has started.
     * The session is waited for some minutes: a build comes before it.
     */
    private fun announce(project: com.intellij.openapi.project.Project, name: String, profile: RunProfile,
                         text: String): com.intellij.util.messages.MessageBusConnection =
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
    class Recorded(val inputs: List<java.nio.file.Path>, val exitCode: Int, val printed: String, val errors: String = "",
                   /** The generated test that was run, as the tester left it, and its answer if it has one. */
                   val whole: java.nio.file.Path? = null, val answer: java.nio.file.Path? = null) {
        /** The end of what the run printed, for a notification: of its output and of its errors, each. */
        val text: String
            get() = listOf(printed, errors).filter { it.isNotBlank() }.joinToString("\n") { tail(it) }
    }

    companion object {
        private val CHAINS = com.intellij.openapi.util.Key.create<java.util.concurrent.ConcurrentHashMap<String, Chain>>("chelper.debug.chains")

        private val LIVE = com.intellij.openapi.util.Key.create<java.util.concurrent.ConcurrentHashMap<String, MutableSet<Chain>>>("chelper.debug.live")

        /** The Debugs of the tasks of the project that are not over, with their sessions, by task. */
        private fun live(project: com.intellij.openapi.project.Project): java.util.concurrent.ConcurrentHashMap<String, MutableSet<Chain>> =
            (project as com.intellij.openapi.util.UserDataHolderEx).putUserDataIfAbsent(LIVE, java.util.concurrent.ConcurrentHashMap())

        private val PREPARING = com.intellij.openapi.util.Key.create<java.util.concurrent.ConcurrentHashMap<String, Chain>>("chelper.debug.preparing")

        /**
         * The Debug of a task of the project that was the last to start the run that comes before its
         * sessions, by task: the one a later Debug waits for, whatever became of it since.
         */
        private fun preparing(project: com.intellij.openapi.project.Project): java.util.concurrent.ConcurrentHashMap<String, Chain> =
            (project as com.intellij.openapi.util.UserDataHolderEx).putUserDataIfAbsent(PREPARING, java.util.concurrent.ConcurrentHashMap())

        /** What the run that comes before the sessions of a Debug of a run twice task left of what the runs read. */
        enum class Left {
            /** Nothing, and it was not asked: the tester of the project is older than that. The solution is debugged reading the test. */
            OLDER,
            /** Nothing, though it was asked. The solution is debugged reading the test, and a warning says what the run printed. */
            NOTHING,
            /** What the first run read, and no other: that run is debugged, and a warning says so. */
            ONE_RUN,
            /** What the runs read: they are debugged one after the other. */
            RUNS,
        }

        /**
         * @param older whether the tester of the project is older than what is asked of it
         * @param inputs how many runs it left the input of
         */
        fun left(older: Boolean, inputs: Int): Left =
            if (older) Left.OLDER else if (inputs == 0) Left.NOTHING else if (inputs == 1) Left.ONE_RUN else Left.RUNS

        /** The Debugs of run twice tasks that go on in the project, by their tasks. */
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
         * waited for some minutes: a build comes before it.
         */
        private fun whenStarted(project: com.intellij.openapi.project.Project, name: String, profile: RunProfile,
                                then: (com.intellij.xdebugger.XDebugProcess) -> Unit): com.intellij.util.messages.MessageBusConnection {
            val connection = project.messageBus.connect()
            val found = java.util.concurrent.atomic.AtomicBoolean()
            val late = com.intellij.util.concurrency.AppExecutorUtil.getAppScheduledExecutorService().schedule({
                if (found.compareAndSet(false, true)) {
                    connection.disconnect()
                }
            }, WAITED, java.util.concurrent.TimeUnit.MINUTES)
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
                        late.cancel(false)
                        connection.disconnect()
                        then(debugProcess)
                    }
                }
            })
            return connection
        }

        /**
         * Whether what the IDE tells of is the run that was handed over as that environment: a copy of it
         * that its runner made is the same execution, of a configuration that is called the same. What is
         * run before it as a part of that execution, another configuration say, is called otherwise.
         */
        fun sameExecution(handed: ExecutionEnvironment, told: ExecutionEnvironment): Boolean =
            told.executionId != 0L && handed.executionId == told.executionId && told.runProfile.name == handed.runProfile.name

        /** How a run of the test that could not be started is said to have ended. */
        const val NOT_RUN = Int.MIN_VALUE

        /** How many Debugs were started though another one of the task was starting. */
        private val ANYWAY = java.util.concurrent.atomic.AtomicInteger()

        /** What the directory of one Debug is called, among those of its task: only such a one is removed. */
        private val RECORDING = Regex("[0-9a-z]+_[0-9]+")

        /**
         * Whether the name is one a task can have where what its runs read is kept: a directory by that
         * name, and nothing that leads elsewhere.
         */
        fun isPlainName(task: String): Boolean =
            task.isNotEmpty() && task != "." && task != ".." && task.none { it == '/' || it == '\\' || it == ':' || it.code < 32 }

        /** What comes after a debugged run of a run twice task that is not its last. */
        enum class After {
            /** The next run is debugged. */
            NEXT,
            /** Nothing: the run was stopped, though its program is said to have ended well. */
            STOPPED,
            /** Nothing: the run failed. */
            FAILED,
        }

        /**
         * What comes after a debugged run that ended so: the next run after one that ended with 0, and
         * nothing after one that failed. PyCharm ends a program it is told to stop with 0 as well, so where
         * a debugged run says by a file that it came to its end ([marksEnd]), a run that has left none
         * ([hasEnded]) was stopped.
         *
         * @param marks whether a run that came to its end has said so
         * @param ended whether this one has
         */
        fun after(code: Int, marks: Boolean, ended: Boolean): After =
            if (code != 0) After.FAILED else if (marks && !ended) After.STOPPED else After.NEXT

        /**
         * Whether a debugged run of the project leaves a file at its end, by the one it read: one of a
         * Python project whose tool does, see `action_debug` there.
         */
        fun marksEnd(workspace: RustWorkspace): Boolean = workspace.language == Language.PYTHON &&
            RustWorkspace.readOrNull(workspace.root.resolve(RustTaskConfiguration.PYTHON_SCRIPT))?.contains("ENDED = \".ended\"") == true

        /** Whether the debugged run that read the file has left the file that says it came to its end. */
        fun hasEnded(input: java.nio.file.Path): Boolean =
            java.nio.file.Files.exists(input.resolveSibling(input.fileName.toString() + ".ended"))

        /** The directories of what the runs of the Debugs that go on read: they are not removed. */
        private val IN_USE: MutableSet<java.nio.file.Path> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        /**
         * The directory is read from by a Debug that goes on: [recordRuns] leaves it where it is. Here, and
         * in another IDE or editor that has the project open, which is told by a file beside the directory.
         */
        fun keepRecording(directory: java.nio.file.Path) {
            IN_USE.add(directory)
            try {
                // (the first Debug of a task: nothing of the task is there yet)
                java.nio.file.Files.createDirectories(marker(directory).parent)
                java.nio.file.Files.writeString(marker(directory), "")
            } catch (e: java.io.IOException) {
                // (kept here all the same)
            }
        }

        /** The file that says, to whoever has the project open, that the directory of a Debug is read from. */
        private fun marker(directory: java.nio.file.Path): java.nio.file.Path = directory.resolveSibling(directory.fileName.toString() + IN_USE_MARK)

        /** What the name of that file has after the name of the directory. */
        const val IN_USE_MARK = ".in_use"

        /** For how long such a file is believed: one that is left by an IDE that is gone does not keep its directory for good. */
        private val MARK_BELIEVED = java.time.Duration.ofHours(24)

        /** Whether another IDE or editor says that the directory is read from: its file is there, and not old. */
        private fun isMarked(directory: java.nio.file.Path): Boolean = try {
            java.nio.file.Files.getLastModifiedTime(marker(directory)).toInstant().isAfter(java.time.Instant.now().minus(MARK_BELIEVED))
        } catch (e: java.io.IOException) {
            false
        }

        /** Whether the directory is one a Debug that goes on reads from. */
        fun isRecordingKept(directory: java.nio.file.Path): Boolean = directory in IN_USE

        /** No Debug reads from the directory any more: the next [recordRuns] of its task removes it. */
        fun freeRecording(directory: java.nio.file.Path) {
            IN_USE.remove(directory)
            try {
                java.nio.file.Files.deleteIfExists(marker(directory))
            } catch (e: java.io.IOException) {
                // (it grows old)
            }
        }

        /** Set in a project once it was said that its files are older than what Debug of a run twice task asks for. */
        private val OLDER_SAID = com.intellij.openapi.util.Key.create<Boolean>("chelper.debug.older")

        /**
         * Whether the output of the run of that index is what the test is checked by: the last of the
         * runs, if the first did not fail and there was a second.
         */
        fun isChecked(index: Int, runs: Int): Boolean = runs > 1 && index + 1 == runs

        /** The end of what a run printed, for a notification. */
        fun tail(text: String): String =
            text.replace("\r\n", "\n").replace(Regex("\u001B\\[[0-9;]*[A-Za-z]"), "").trimEnd().lines().takeLast(25).joinToString("\n").takeLast(3000)

        /** The file of the tester of the project that sends the runs of a solution what an interactor says. */
        fun dialogueSource(workspace: RustWorkspace): java.nio.file.Path = workspace.root.resolve(when (workspace.language) {
            Language.CPP -> "tools/tester.cpp"
            Language.PYTHON -> RustTaskConfiguration.PYTHON_SCRIPT
            else -> "tester/src/interactive.rs"
        })

        /** What a generated test is called where the tester leaves it and what its runs were sent: `extra.in`, `extra.1.in`. */
        const val GENERATED = "extra"

        /** What the run that comes before the debugger left of a generated test, and so what is debugged. */
        enum class OfGenerated {
            /** The tester does not leave such a test: nothing is debugged. */
            OLDER,
            /** What the runs of a run twice task read: they are debugged one by one. */
            RUNS,
            /** The test, which the solution reads as it is. */
            TEST,
            /** The test, and nothing of what the runs of a run twice task read: it is read as it is, and that is said. */
            TEST_FOR_RUNS,
            /** No test: nothing is debugged. */
            NOTHING
        }

        /**
         * [OfGenerated] of a run.
         *
         * @param older whether the tester of the project is older than what is asked of it
         * @param twice whether the runs of the task are debugged one by one
         * @param runs how many runs left what they read
         * @param whole whether the test itself was left
         */
        fun ofGenerated(older: Boolean, twice: Boolean, runs: Int, whole: Boolean): OfGenerated =
            if (older) OfGenerated.OLDER
            else if (twice && runs > 0) OfGenerated.RUNS
            else if (!whole) OfGenerated.NOTHING
            else if (twice) OfGenerated.TEST_FOR_RUNS
            else OfGenerated.TEST

        /**
         * Whether the tester of the project runs a generated test by its number and leaves it for a debugger
         * (CHELPER_EXTRA_TESTS): one of a project whose files are older than that does not.
         */
        fun leavesExtra(workspace: RustWorkspace): Boolean =
            RustWorkspace.readOrNull(workspace.root.resolve(when (workspace.language) {
                Language.CPP -> "tools/tester.cpp"
                Language.PYTHON -> RustTaskConfiguration.PYTHON_SCRIPT
                else -> "tester/src/test_set.rs"
            }))?.contains("CHELPER_EXTRA_TESTS") == true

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
        fun runHeader(workspace: RustWorkspace, task: String, test: String, given: java.nio.file.Path, run: Int, checked: Boolean,
                      title: String? = null, answerFile: java.nio.file.Path? = null): String {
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
            val header = StringBuilder((title ?: "Test $test, run $run") + "\nInput:\n").append(shown(start))
            // (a generated test has its answer where the tester left it, and no other)
            val answer = if (title != null) answerFile?.let { RustWorkspace.readOrNull(it) }
                else RustWorkspace.readOrNull(workspace.taskDirectory(task).resolve("tests").resolve(test + workspace.answerExtension))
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
         * it reads; what the Debugs that are over left is removed, as far as it lets itself.
         *
         * @param extra what the run is told through its environment besides, for a test
         * @param kept is told the directory before anything is in it
         */
        fun recordRuns(configuration: RustTaskConfiguration, workspace: RustWorkspace, test: String,
                       indicator: com.intellij.openapi.progress.ProgressIndicator? = null,
                       extra: Map<String, String> = emptyMap(), generated: Int? = null,
                       kept: (java.nio.file.Path) -> Unit = {}): Recorded {
            val task = configuration.taskName
            if (!isPlainName(task)) {
                // (the directory of what its runs read is made of the name, and cleared of what was there)
                throw ExecutionException("$task is not the name of a directory: what its runs read is not kept")
            }
            val all = workspace.root.resolve(recordDirectory(workspace, task))
            if (java.nio.file.Files.isDirectory(all)) {
                // (a file that a debugged program still reads stays where the system does not let it go)
                try {
                    java.nio.file.Files.list(all).use { left ->
                        // (the directories of Debugs, and nothing else that is there; not what is read from)
                        left.filter { java.nio.file.Files.isDirectory(it, java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                            RECORDING.matches(it.fileName.toString()) && it !in IN_USE && !isMarked(it) }
                            .forEach {
                                com.intellij.openapi.util.io.FileUtil.delete(it.toFile())
                                java.nio.file.Files.deleteIfExists(marker(it))
                            }
                    }
                    // (and the files that say of a directory that is not there that it is read from, once they
                    // are old: of a Debug whose IDE was gone before anything was in its directory)
                    java.nio.file.Files.list(all).use { left ->
                        left.filter { says ->
                            val name = says.fileName.toString()
                            name.endsWith(IN_USE_MARK) && RECORDING.matches(name.removeSuffix(IN_USE_MARK)) &&
                                java.nio.file.Files.isRegularFile(says, java.nio.file.LinkOption.NOFOLLOW_LINKS) &&
                                says.resolveSibling(name.removeSuffix(IN_USE_MARK)).let { !java.nio.file.Files.exists(it) && it !in IN_USE && !isMarked(it) }
                        }.forEach { java.nio.file.Files.deleteIfExists(it) }
                    }
                } catch (e: java.io.IOException) {
                    // what cannot be listed stays
                } catch (e: java.io.UncheckedIOException) {
                    // (nor what went while it was listed: another IDE may be at the same)
                }
            }
            // (named by the moment, by chance and by its number here: another IDE or editor that has the
            // project open does not come to the same name)
            val own = java.lang.Long.toString(System.currentTimeMillis(), 36) +
                java.lang.Long.toString(java.util.concurrent.ThreadLocalRandom.current().nextLong(36L * 36 * 36 * 36 * 36 * 36), 36) +
                "_" + RECORDINGS.incrementAndGet()
            val relative = recordDirectory(workspace, task) + "/" + own
            val directory = workspace.root.resolve(relative)
            kept(directory)
            // (a generated test is asked for by its number, and is called the same whatever its number)
            val (_, variables) = configuration.runCommand(workspace, generated?.let { RustTaskConfiguration.extraTest(it) } ?: test, false, null)
            val told = variables.filterKeys { it != "CHELPER_TEAMCITY" } + extra + ("CHELPER_RUN_INPUTS" to relative)
            val handler = com.intellij.execution.process.CapturingProcessHandler(
                workspace.commandLine(configuration.cargoCommand(workspace, false), told))
            val output = if (indicator != null) handler.runProcessWithProgressIndicator(indicator) else handler.runProcess()
            // one that was cancelled is gone before the next one of the task is started (as far as it goes at all)
            var waited = 0
            while (!handler.isProcessTerminated && waited < 30) {
                handler.waitFor(1000)
                waited++
            }
            val inputs = generateSequence(1) { it + 1 }.map { directory.resolve("$test.$it.in") }
                .takeWhile { java.nio.file.Files.isRegularFile(it) }.toList()
            val whole = directory.resolve("$GENERATED.in").takeIf { generated != null && java.nio.file.Files.isRegularFile(it) }
            val answer = directory.resolve("$GENERATED.ans").takeIf { generated != null && java.nio.file.Files.isRegularFile(it) }
            return Recorded(inputs, output.exitCode, output.stdout, output.stderr, whole, answer)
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
