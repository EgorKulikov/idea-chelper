package net.egork.chelper.rust

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.build.BuildViewManager
import com.intellij.build.DefaultBuildDescriptor
import com.intellij.build.FilePosition
import com.intellij.build.events.MessageEvent
import com.intellij.build.progress.BuildProgress
import com.intellij.build.progress.BuildProgressDescriptor
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.RunnerSettings
import com.intellij.execution.configurations.WrappingRunConfiguration
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessEvent
import com.intellij.execution.process.ProcessListener
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.runners.AsyncProgramRunner
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionUtil
import com.intellij.execution.runners.RunContentBuilder
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.execution.wsl.WslPath
import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.io.FileUtil
import org.jetbrains.concurrency.AsyncPromise
import org.jetbrains.concurrency.Promise
import org.jetbrains.concurrency.resolvedPromise
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The build of a Rust task before it is run, shown where the IDE shows builds: in the Build window, with
 * the warnings and the errors of the compiler as a tree that leads to their places in the code. The
 * console of the run is left to the tests.
 */
object RustBuild {
    /** What a line cargo wrote for tools says to the one who reads the build. */
    class Message(
        /** The message as the compiler draws it, with its colours; empty if there is nothing to show. */
        val rendered: String,
        /** Null for what is no warning and no error of its own: a note, the count of the warnings. */
        val kind: MessageEvent.Kind?,
        val title: String,
        /** The file as cargo names it: from the root of the workspace, or from the root of the disk. */
        val file: String?,
        val line: Int,
        val column: Int,
        val endLine: Int,
        val endColumn: Int,
    )

    /** How a line of the output of cargo is to be taken. */
    sealed class Line {
        /** Not for tools: shown as it is. */
        class Text(val text: String) : Line()

        class Compiler(val message: Message) : Line()

        /** For tools only: a program that was built, or is there from an earlier build. */
        class Program(val name: String, val file: String) : Line()

        /** For tools only: what else was built, and that the build has ended. */
        object Silent : Line()
    }

    /**
     * Reads a line of `cargo build --message-format=json-diagnostic-rendered-ansi`. Lines and columns are
     * counted from 0 here, as the Build window counts them; cargo counts from 1. A line that is not what
     * cargo is known to write is shown as it is.
     */
    fun parse(line: String): Line = try {
        read(line)
    } catch (e: Exception) {
        Line.Text(line)
    }

    private fun read(line: String): Line {
        if (!line.trimStart().startsWith("{")) {
            return Line.Text(line)
        }
        val json = JsonParser.parseString(line) as? JsonObject ?: return Line.Text(line)
        fun text(of: JsonObject, name: String): String? = of.get(name)?.takeIf { it.isJsonPrimitive }?.asString
        val reason = text(json, "reason") ?: return Line.Text(line)
        if (reason == "compiler-artifact") {
            val target = json.get("target") as? JsonObject
            val program = target?.get("kind")?.takeIf { it.isJsonArray }?.asJsonArray?.any { it.isJsonPrimitive && it.asString == "bin" } == true
            val name = target?.let { text(it, "name") }
            val file = text(json, "executable")
            return if (program && name != null && file != null) Line.Program(name, file) else Line.Silent
        }
        if (reason != "compiler-message") {
            return Line.Silent
        }
        val message = json.get("message") as? JsonObject ?: return Line.Silent
        // a number that is none is the first line: the message is one of the compiler all the same
        fun number(of: JsonObject, name: String): Int =
            (of.get(name)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asInt }.getOrNull() } ?: 1).coerceAtLeast(1) - 1
        val level = text(message, "level") ?: ""
        val title = text(message, "message") ?: ""
        val spans = message.get("spans")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it as? JsonObject } ?: emptyList()
        val primary = spans.firstOrNull { it.get("is_primary")?.takeIf { p -> p.isJsonPrimitive }?.asBoolean == true }
        var place = primary
        // what a macro of another crate expands to is in a file of that crate: the place is where it is used
        var depth = 0
        while (place != null && depth++ < 64 && text(place, "file_name")?.let { foreign(it) } != false) {
            place = ((place.get("expansion") as? JsonObject)?.get("span") as? JsonObject) ?: break
        }
        if (place != null && text(place, "file_name")?.let { foreign(it) } != false) {
            // used in no file of the workspace: the place is the one the compiler names first
            place = primary?.takeIf { text(it, "file_name") != null }
        }
        if (title.isEmpty() && text(message, "rendered").isNullOrEmpty()) {
            // a message that says nothing is not one of the compiler as it is known: shown as it came
            return Line.Text(line)
        }
        val kind = when {
            // what the compiler says at the end of all it said, which cargo mostly keeps to itself
            place == null && SUMMARY.containsMatchIn(title) -> null
            level.startsWith("error") -> MessageEvent.Kind.ERROR
            level == "warning" -> MessageEvent.Kind.WARNING
            else -> null
        }
        return Line.Compiler(Message(
            text(message, "rendered") ?: "",
            kind,
            title,
            place?.let { text(it, "file_name") },
            place?.let { number(it, "line_start") } ?: 0,
            place?.let { number(it, "column_start") } ?: 0,
            place?.let { number(it, "line_end") } ?: 0,
            place?.let { number(it, "column_end") } ?: 0,
        ))
    }

    private val SUMMARY = Regex("^(aborting due to|\\d+ warnings? emitted)")

    /** Whether cargo names the file from the root of the disk: it is none of the workspace then. */
    private fun foreign(file: String): Boolean = file.startsWith("/") || file.startsWith("\\") || DRIVE.containsMatchIn(file)

    private val DRIVE = Regex("^[A-Za-z]:")

    /**
     * Puts the pieces the output of a process comes in together to lines, for each of its two streams by
     * itself. Not for two threads at once.
     */
    class Lines(private val line: (text: String, standardOutput: Boolean) -> Unit) {
        private val pending = arrayOf(StringBuilder(), StringBuilder())

        fun feed(piece: String, standardOutput: Boolean) {
            val text = pending[if (standardOutput) 0 else 1].append(piece)
            while (true) {
                val end = text.indexOf("\n")
                if (end < 0) {
                    break
                }
                val whole = text.substring(0, end).removeSuffix("\r")
                text.delete(0, end + 1)
                line(whole, standardOutput)
            }
        }

        /** What was written last and not ended. */
        fun end() {
            for ((index, text) in pending.withIndex()) {
                if (text.isNotEmpty()) {
                    line(text.toString().removeSuffix("\r"), index == 0)
                    text.setLength(0)
                }
            }
        }
    }

    /**
     * Where the IDE finds a file cargo names. Cargo names the files of the workspace from its root, and
     * the others, of the registry and of the standard library, from the root of the disk it runs on:
     * inside WSL that is not the disk of the IDE.
     */
    fun location(workspace: RustWorkspace, file: String): Path? = try {
        val wsl = WslPath.parseWindowsUncPath(FileUtil.toSystemDependentName(workspace.rootPath))
        when {
            !file.startsWith("/") && !Path.of(file).isAbsolute -> workspace.root.resolve(file)
            wsl != null -> Path.of(wsl.distribution.getWindowsPath(file))
            else -> Path.of(file)
        }
    } catch (e: Exception) {
        null
    }

    /** The command that builds what `cargo build` with these arguments builds, and says it to tools. */
    fun command(build: List<String>): List<String> = build + "--message-format=json-diagnostic-rendered-ansi"

    /** Where a build is shown. Told from the threads of the build, one at a time. */
    interface Window {
        /** A build begins; [stop] is what its Stop button does, enabled while [running]. */
        fun start(title: String, directory: String, stop: () -> Unit, running: () -> Boolean)

        fun output(text: String)

        /** A warning or an error, at its place in the code if it has one. */
        fun message(title: String, text: String, kind: MessageEvent.Kind, place: FilePosition?)

        fun finish()

        fun cancel()

        fun fail()
    }

    /** The Build window of the IDE. */
    class BuildWindow(private val project: com.intellij.openapi.project.Project) : Window {
        private var progress: BuildProgress<BuildProgressDescriptor>? = null

        override fun start(title: String, directory: String, stop: () -> Unit, running: () -> Boolean) {
            val action = object : AnAction("Stop", "Stop the build", AllIcons.Actions.Suspend) {
                override fun actionPerformed(event: AnActionEvent) {
                    stop()
                }

                override fun update(event: AnActionEvent) {
                    event.presentation.isEnabled = running()
                }

                override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
            }
            val descriptor = DefaultBuildDescriptor(Any(), title, directory, System.currentTimeMillis()).withAction(action)
            // a build that failed starts no tests: the window that says why comes forward
            descriptor.isActivateToolWindowWhenFailed = true
            progress = BuildViewManager.createBuildProgress(project).also {
                it.start(object : BuildProgressDescriptor {
                    override fun getTitle(): String = title

                    override fun getBuildDescriptor(): com.intellij.build.BuildDescriptor = descriptor
                })
            }
        }

        override fun output(text: String) {
            progress?.output(text, true)
        }

        override fun message(title: String, text: String, kind: MessageEvent.Kind, place: FilePosition?) {
            if (place != null) progress?.fileMessage(title, text, kind, place) else progress?.message(title, text, kind, null)
        }

        override fun finish() {
            progress?.finish()
        }

        override fun cancel() {
            progress?.cancel()
        }

        override fun fail() {
            progress?.fail()
        }
    }

    /** What the build is given as the run is: a program that asks what it was built with is told the same. */
    val ENVIRONMENT: Map<String, String> = mapOf("CARGO_TERM_COLOR" to "always", "RUST_BACKTRACE" to "1")

    /**
     * Builds, showing the build in the Build window, and waits for it. Not for the UI thread. The build is
     * stopped by its Stop button, by [stopped] becoming true, and when [lifetime] ends. What cargo wrote to
     * its two streams is shown in the order it was read in, which between the two is not the order it was
     * written in.
     *
     * @param build the cargo command, `cargo build` with its arguments
     * @param window where the build is shown: the Build window, unless a test looks at it
     * @return the programs that were built, each by its name and where cargo says it is, if everything was
     * built; null if not, and for a build that was stopped too
     * @throws ExecutionException if cargo could not be started; the Build window says so as well
     */
    @Throws(ExecutionException::class)
    fun build(workspace: RustWorkspace, title: String, build: List<String>, lifetime: Disposable,
              window: Window = BuildWindow(workspace.project), stopped: () -> Boolean = { false }): Map<String, String>? {
        val asked = AtomicBoolean()
        val started = AtomicReference<OSProcessHandler?>()
        val stop: () -> Unit = {
            asked.set(true)
            started.get()?.destroyProcess()
        }
        val ended = Disposable { stop() }
        if (!Disposer.tryRegister(lifetime, ended)) {
            // what the build is for is over already
            return null
        }
        // whether the window has a build that was not ended yet
        var shown = false
        val progress = window
        var spawned: OSProcessHandler? = null
        try {
            progress.start(title, workspace.rootPath, stop) { started.get()?.isProcessTerminated == false }
            shown = true
            var errors = 0
            val programs = LinkedHashMap<String, String>()
            // what cargo itself said last: why it ended, if the compiler never came to say anything
            val said = ArrayDeque<String>()
            val lines = Lines { line, standardOutput ->
                when (val read = if (standardOutput) parse(line) else Line.Text(line)) {
                    is Line.Text -> {
                        progress.output(read.text + "\n")
                        if (read.text.isNotBlank()) {
                            said.addLast(plain(read.text))
                            if (said.size > 20) {
                                said.removeFirst()
                            }
                        }
                    }
                    is Line.Compiler -> {
                        val message = read.message
                        if (message.rendered.isNotEmpty()) {
                            progress.output(message.rendered)
                        }
                        if (message.kind == MessageEvent.Kind.ERROR) {
                            errors++
                        }
                        // a file that is not there, of the standard library as the compiler names it, is no place
                        val place = message.file?.let { location(workspace, it) }?.takeIf { runCatching { Files.isRegularFile(it) }.getOrDefault(false) }
                        val told = plain(message.rendered).ifEmpty { message.title }
                        if (message.kind != null && place != null) {
                            progress.message(message.title, told, message.kind,
                                FilePosition(place, message.line, message.column, message.endLine, message.endColumn))
                        } else if (message.kind != null) {
                            // an error of the linker, say: it has no place in the code
                            progress.message(message.title, told, message.kind, null)
                        }
                    }
                    is Line.Program -> programs[read.name] = read.file
                    Line.Silent -> Unit
                }
            }
            if (asked.get() || stopped()) {
                // stopped before there was anything to stop: nothing is started
                progress.cancel()
                shown = false
                return null
            }
            val handler = try {
                OSProcessHandler(workspace.commandLine(command(build), ENVIRONMENT))
            } catch (e: ExecutionException) {
                progress.message("cargo could not be started", "${command(build).joinToString(" ")}\nin ${workspace.rootPath}\n${e.message}",
                    MessageEvent.Kind.ERROR, null)
                throw e
            }
            spawned = handler
            // the output comes in pieces that end where they end, each stream on a thread of its own
            handler.addProcessListener(object : ProcessListener {
                override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                    if (outputType == ProcessOutputTypes.STDOUT || outputType == ProcessOutputTypes.STDERR) {
                        synchronized(lines) { lines.feed(event.text, outputType == ProcessOutputTypes.STDOUT) }
                    }
                }
            })
            // a handler ends its process, with what the process started, only once it was told to start:
            // it is told so before anybody who would stop it knows of it
            handler.startNotify()
            started.set(handler)
            if (asked.get()) {
                // asked to stop while the process was being started
                handler.destroyProcess()
            }
            var askedAt = 0L
            while (!handler.waitFor(100)) {
                if (stopped()) {
                    stop()
                }
                if (asked.get()) {
                    // a process that does not end when it is asked to is not waited for for ever: the builds
                    // of the project wait for this one
                    val now = System.currentTimeMillis()
                    if (askedAt == 0L) {
                        askedAt = now
                    } else if (now - askedAt > STOP_WAIT) {
                        runCatching { handler.process.destroyForcibly() }
                        if (now - askedAt > 2 * STOP_WAIT) {
                            break
                        }
                    }
                }
            }
            val built = synchronized(lines) {
                lines.end()
                handler.exitCode == 0 && !asked.get() && !stopped()
            }
            if (built) {
                progress.finish()
            } else if (asked.get() || stopped()) {
                progress.cancel()
            } else {
                if (synchronized(lines) { errors } == 0) {
                    // nothing of the compiler says why: cargo could not get as far as it
                    val why = "cargo ended with the exit code ${handler.exitCode}"
                    progress.output(why + "\n")
                    progress.message(why, synchronized(lines) { said.joinToString("\n") }.ifEmpty { why }, MessageEvent.Kind.ERROR, null)
                }
                progress.fail()
            }
            shown = false
            return if (built) synchronized(lines) { LinkedHashMap(programs) } else null
        } finally {
            if (shown) {
                // something went wrong here, and not in the build: the build is not left as one that is going on
                runCatching { progress.fail() }
            }
            spawned?.let {
                if (!it.isStartNotified) {
                    // never told to start: it would only take note of being asked to end its process
                    runCatching { it.process.destroyForcibly() }
                } else if (!it.isProcessTerminated) {
                    it.destroyProcess()
                }
            }
            Disposer.dispose(ended)
        }
    }

    /** How long a build that was asked to stop is given to do so before it is ended the hard way, in milliseconds. */
    private const val STOP_WAIT = 5000L

    private val COLOURS = Regex("\u001B\\[[0-9;]*[A-Za-z]")

    /** The text without what colours it. */
    fun plain(text: String): String = COLOURS.replace(text, "")
}

/**
 * Runs a Rust task: builds it first, in the Build window, and starts its tests only if it was built. The
 * tests that failed, run once more, are a run of the task too. A task is built for one run at a time.
 *
 * The tester is told where the programs are that the build left, and builds nothing. A tester that takes
 * no such word, of a project made before there was one, would build everything once more, as every build
 * of a task has something to do: such a project is run as it always was, building in the console of the run.
 */
open class RustBuildRunner : AsyncProgramRunner<RunnerSettings>() {
    override fun getRunnerId(): String = "CHelperRustBuild"

    override fun canRun(executorId: String, profile: RunProfile): Boolean =
        executorId == DefaultRunExecutor.EXECUTOR_ID &&
            configuration(profile)?.let { RustWorkspace.of(it.project)?.language == Language.RUST } == true

    public override fun execute(environment: ExecutionEnvironment, state: RunProfileState): Promise<RunContentDescriptor?> {
        // the tests that failed are run once more as a profile that stands for the configuration
        val configuration = configuration(environment.runProfile)
        val workspace = configuration?.let { RustWorkspace.of(it.project) }
        if (configuration == null || workspace == null || workspace.language != Language.RUST || state !is RustTaskConfiguration.PreBuilt) {
            // not a run this runner was chosen for by what it says it can run: run as any other runner would
            return resolvedPromise(show(environment, state))
        }
        // the task as it is now: the run is of this one, whatever the configuration is given meanwhile
        val task = configuration.taskName
        val project = configuration.project
        FileDocumentManager.getInstance().saveAllDocuments()
        val key = project.locationHash + "/" + task
        if (!BUILDING.add(key)) {
            throw ExecutionException("A run of $task is being started already")
        }
        val promise = AsyncPromise<RunContentDescriptor?>()
        val over = AtomicBoolean()
        val lifetime = Disposer.newDisposable("the start of $task")
        // however this ends, by the project being closed too, the run is not left as one that is starting
        Disposer.register(lifetime) {
            over.set(true)
            BUILDING.remove(key)
            promise.setResult(null)
        }
        try {
            if (!Disposer.tryRegister(project.getService(RustWorkspace.Holder::class.java), lifetime)) {
                Disposer.dispose(lifetime)
                return promise
            }
            object : Task.Backgroundable(project, "Building $task", true) {
                override fun run(indicator: ProgressIndicator) {
                    // what the build came to: the programs, with the run they are for; nothing, of a project
                    // whose tester builds for itself and shows that in its console; or why there is no run
                    var built: RustTaskConfiguration.Built? = null
                    var failure: ExecutionException? = null
                    var started = true
                    try {
                        // (looked at here: a project inside WSL is not asked for its files on the UI thread)
                        if (!workspace.hasTask(task)) {
                            throw ExecutionException("No task $task")
                        }
                        if (takesPrograms(workspace)) {
                            val launch = configuration.launch(workspace, task)
                            // one build of the project at a time: the submission a build writes is read by
                            // the one that asked for it
                            indicator.text = "Waiting for another build"
                            var locked = false
                            while (!locked && !indicator.isCanceled && !over.get()) {
                                locked = workspace.buildLock.tryLock(200, TimeUnit.MILLISECONDS)
                            }
                            val programs = if (!locked) null else try {
                                indicator.text = "Building $task"
                                builder(workspace, "Build $task", launch.build, lifetime) { indicator.isCanceled || over.get() }
                            } finally {
                                workspace.buildLock.unlock()
                            }
                            if (programs == null) {
                                started = false
                            } else {
                                built = RustTaskConfiguration.Built(task, launch.run, programs)
                            }
                        }
                    } catch (e: ProcessCanceledException) {
                        started = false
                    } catch (e: ExecutionException) {
                        failure = e
                    } catch (e: Throwable) {
                        // whatever it is, it is why this run did not start, and is told as that
                        failure = ExecutionException("Could not build $task: ${e.message ?: e.javaClass.simpleName}", e)
                    }
                    if (!started || over.get()) {
                        Disposer.dispose(lifetime)
                        return
                    }
                    // the rest is the UI thread's: the tests are started there, and what kept them from
                    // starting is told there
                    try {
                        ApplicationManager.getApplication().invokeLater({
                            try {
                                when {
                                    // over: the project was closed since, and the run with it; cancelled: after the build
                                    over.get() || indicator.isCanceled -> Unit
                                    // cargo is not there, say: told as what keeps any run from starting is told
                                    failure != null -> failed(environment, failure)
                                    // the run that was asked for is of a task the configuration is not of any more
                                    configuration.taskName != task -> failed(environment,
                                        ExecutionException("The run configuration was given another task while $task was being started"))
                                    else -> {
                                        state.built = built
                                        promise.setResult(show(environment, state))
                                    }
                                }
                            } catch (e: Throwable) {
                                promise.setError(e)
                            } finally {
                                Disposer.dispose(lifetime)
                            }
                        }, ModalityState.nonModal(), project.disposed)
                    } catch (e: Throwable) {
                        Disposer.dispose(lifetime)
                        throw e
                    }
                }

                // cancelled, before it was run at all too: the run is over
                override fun onCancel() {
                    Disposer.dispose(lifetime)
                }

                override fun onThrowable(error: Throwable) {
                    Disposer.dispose(lifetime)
                    super.onThrowable(error)
                }
            }.queue()
        } catch (e: Throwable) {
            Disposer.dispose(lifetime)
            throw e
        }
        return promise
    }

    /** Starts the tests and shows them. */
    protected open fun show(environment: ExecutionEnvironment, state: RunProfileState): RunContentDescriptor? =
        state.execute(environment.executor, this)?.let { RunContentBuilder(it, environment).showRunContent(environment.contentToReuse) }

    /** What builds; a test has another. */
    protected open val builder: (RustWorkspace, String, List<String>, Disposable, () -> Boolean) -> Map<String, String>?
        get() = { workspace, title, build, lifetime, stopped -> RustBuild.build(workspace, title, build, lifetime, stopped = stopped) }

    /** Says why the run did not start, as the IDE says it of any run. */
    protected open fun failed(environment: ExecutionEnvironment, why: ExecutionException) {
        ExecutionUtil.handleExecutionError(environment, why)
    }

    companion object {
        /** The tasks that are being built for a run, each with its project. */
        private val BUILDING: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /** The configuration a profile is, or stands for. */
        fun configuration(profile: RunProfile): RustTaskConfiguration? =
            profile as? RustTaskConfiguration
                ?: (profile as? WrappingRunConfiguration<*>)?.peer as? RustTaskConfiguration

        /**
         * Whether the tester of the project is a program that runs the programs it is told of, see
         * `CHELPER_PROGRAMS`: its source says so. Reads files: not for the UI thread of a project inside WSL.
         */
        fun takesPrograms(workspace: RustWorkspace): Boolean {
            if (!workspace.processTester) {
                return false
            }
            // where the tester reads it, the name written as a program writes one, and not where it only
            // tells of it; the tester is the project's to change, so in whichever of its files that is
            val source = workspace.root.resolve("tester").resolve("src")
            return runCatching {
                Files.list(source).use { files ->
                    files.filter { it.fileName.toString().endsWith(".rs") }
                        .anyMatch { runCatching { Files.readString(it).contains("\"CHELPER_PROGRAMS\"") }.getOrDefault(false) }
                }
            }.getOrDefault(false)
        }
    }
}
