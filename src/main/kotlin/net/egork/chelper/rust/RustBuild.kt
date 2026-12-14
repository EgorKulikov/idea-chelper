package net.egork.chelper.rust

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.build.BuildViewManager
import com.intellij.build.DefaultBuildDescriptor
import com.intellij.build.FilePosition
import com.intellij.build.events.MessageEvent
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
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.io.FileUtil
import org.jetbrains.concurrency.AsyncPromise
import org.jetbrains.concurrency.Promise
import org.jetbrains.concurrency.resolvedPromise
import java.nio.file.Path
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
        fun number(of: JsonObject, name: String): Int = (of.get(name)?.takeIf { it.isJsonPrimitive }?.asInt ?: 1).coerceAtLeast(1) - 1
        val level = text(message, "level") ?: ""
        val title = text(message, "message") ?: ""
        val spans = message.get("spans")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it as? JsonObject } ?: emptyList()
        var place = spans.firstOrNull { it.get("is_primary")?.takeIf { p -> p.isJsonPrimitive }?.asBoolean == true }
        // what a macro of another crate expands to is in a file of that crate: the place is where it is used
        var depth = 0
        while (place != null && depth++ < 64 && text(place, "file_name")?.let { foreign(it) } != false) {
            place = ((place.get("expansion") as? JsonObject)?.get("span") as? JsonObject) ?: break
        }
        if (place != null && text(place, "file_name") == null) {
            place = null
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
    private fun foreign(file: String): Boolean = file.startsWith("/") || file.startsWith("\\") || Regex("^[A-Za-z]:").containsMatchIn(file)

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

    /**
     * Builds, showing the build in the Build window, and waits for it. Not for the UI thread. The build is
     * stopped by its Stop button, by [stopped] becoming true, and when [lifetime] ends.
     *
     * @param build the cargo command, `cargo build` with its arguments
     * @return the programs that were built, each by its name and where cargo says it is, if everything was
     * built; null if not, and for a build that was stopped too
     * @throws ExecutionException if cargo could not be started
     */
    @Throws(ExecutionException::class)
    fun build(workspace: RustWorkspace, title: String, build: List<String>, lifetime: Disposable,
              stopped: () -> Boolean = { false }): Map<String, String>? {
        val project = workspace.project
        val id = Any()
        // only what cargo takes for a reason to build anew is to be as it is for the run; the colours are
        // asked for as the run asks for them all the same
        val handler = OSProcessHandler(workspace.commandLine(command(build), mapOf("CARGO_TERM_COLOR" to "always")))
        val asked = AtomicBoolean()
        val stop = {
            asked.set(true)
            handler.destroyProcess()
        }
        val ended = Disposable { stop() }
        if (!Disposer.tryRegister(lifetime, ended)) {
            stop()
            return null
        }
        val action = object : AnAction("Stop", "Stop the build", AllIcons.Actions.Suspend) {
            override fun actionPerformed(event: AnActionEvent) = stop()

            override fun update(event: AnActionEvent) {
                event.presentation.isEnabled = !handler.isProcessTerminated
            }

            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
        }
        val descriptor = DefaultBuildDescriptor(id, title, workspace.rootPath, System.currentTimeMillis()).withAction(action)
        val progress = BuildViewManager.createBuildProgress(project)
        var shown = false
        try {
            progress.start(object : BuildProgressDescriptor {
                override fun getTitle(): String = title

                override fun getBuildDescriptor(): com.intellij.build.BuildDescriptor = descriptor
            })
            shown = true
            var errors = 0
            val programs = LinkedHashMap<String, String>()
            val lines = Lines { line, standardOutput ->
                when (val read = if (standardOutput) parse(line) else Line.Text(line)) {
                    is Line.Text -> progress.output(read.text + "\n", true)
                    is Line.Compiler -> {
                        val message = read.message
                        if (message.rendered.isNotEmpty()) {
                            progress.output(message.rendered, true)
                        }
                        if (message.kind == MessageEvent.Kind.ERROR) {
                            errors++
                        }
                        val place = message.file?.let { location(workspace, it) }
                        val told = plain(message.rendered).ifEmpty { message.title }
                        if (message.kind != null && place != null) {
                            progress.fileMessage(message.title, told, message.kind,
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
            // the output comes in pieces that end where they end, each stream on a thread of its own
            handler.addProcessListener(object : ProcessListener {
                override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                    if (outputType == ProcessOutputTypes.STDOUT || outputType == ProcessOutputTypes.STDERR) {
                        synchronized(lines) { lines.feed(event.text, outputType == ProcessOutputTypes.STDOUT) }
                    }
                }
            })
            handler.startNotify()
            while (!handler.waitFor(100)) {
                if (stopped()) {
                    stop()
                }
            }
            val built = synchronized(lines) {
                lines.end()
                handler.exitCode == 0 && !asked.get() && !stopped()
            }
            shown = false
            if (built) {
                progress.finish()
            } else if (asked.get() || stopped()) {
                progress.cancel()
            } else {
                if (synchronized(lines) { errors } == 0) {
                    // nothing of the compiler says why: cargo could not get as far as it
                    progress.output("cargo ended with the exit code ${handler.exitCode}\n", true)
                }
                progress.fail()
            }
            return if (built) synchronized(lines) { LinkedHashMap(programs) } else null
        } finally {
            if (shown) {
                // something went wrong here, and not in the build: the build is not left as one that is going on
                handler.destroyProcess()
                runCatching { progress.fail() }
            }
            Disposer.dispose(ended)
        }
    }

    private val COLOURS = Regex("\u001B\\[[0-9;]*[A-Za-z]")

    /** The text without what colours it. */
    fun plain(text: String): String = COLOURS.replace(text, "")
}

/**
 * Runs a Rust task: builds it first, in the Build window, and starts its tests only if it was built. The
 * tests that failed, run once more, are a run of the task too. A task is built for one run at a time.
 */
class RustBuildRunner : AsyncProgramRunner<RunnerSettings>() {
    override fun getRunnerId(): String = "CHelperRustBuild"

    override fun canRun(executorId: String, profile: RunProfile): Boolean =
        executorId == DefaultRunExecutor.EXECUTOR_ID && profile is RustTaskConfiguration &&
            RustWorkspace.of(profile.project)?.language == Language.RUST

    override fun execute(environment: ExecutionEnvironment, state: RunProfileState): Promise<RunContentDescriptor?> {
        // the tests that failed are run once more by the runner of the run they failed in, whatever it can
        // run: the profile is one that stands for the configuration then
        val configuration = configuration(environment.runProfile)
        val workspace = configuration?.let { RustWorkspace.of(it.project) }
        if (configuration == null || workspace == null || workspace.language != Language.RUST || state !is RustTaskConfiguration.PreBuilt) {
            return resolvedPromise(show(environment, state))
        }
        val task = configuration.taskName
        if (!workspace.hasTask(task)) {
            throw ExecutionException("No task $task")
        }
        val project = configuration.project
        FileDocumentManager.getInstance().saveAllDocuments()
        val key = project.locationHash + "/" + task
        if (!BUILDING.add(key)) {
            throw ExecutionException("$task is being built for a run already: see the Build window")
        }
        val promise = AsyncPromise<RunContentDescriptor?>()
        val lifetime = Disposer.newDisposable("the build of $task")
        // however this ends, by the project being closed too, the run is not left as one that is starting
        val done = Disposable {
            BUILDING.remove(key)
            promise.setResult(null)
        }
        Disposer.register(lifetime, done)
        if (!Disposer.tryRegister(project.getService(RustWorkspace.Holder::class.java), lifetime)) {
            Disposer.dispose(lifetime)
            return promise
        }
        object : Task.Backgroundable(project, "Building $task", true) {
            override fun run(indicator: ProgressIndicator) {
                val launch: RustTaskConfiguration.Launch
                val programs = try {
                    launch = configuration.launch(workspace)
                    RustBuild.build(workspace, "Build $task", launch.build, lifetime) { indicator.isCanceled }
                } catch (e: Throwable) {
                    promise.setError(e)
                    Disposer.dispose(lifetime)
                    return
                }
                if (programs == null) {
                    Disposer.dispose(lifetime)
                    return
                }
                ApplicationManager.getApplication().invokeLater({
                    try {
                        state.built = RustTaskConfiguration.Built(launch.run, programs)
                        promise.setResult(show(environment, state))
                    } catch (e: Throwable) {
                        promise.setError(e)
                    } finally {
                        Disposer.dispose(lifetime)
                    }
                }, ModalityState.nonModal())
            }
        }.queue()
        return promise
    }

    private fun show(environment: ExecutionEnvironment, state: RunProfileState): RunContentDescriptor? =
        state.execute(environment.executor, this)?.let { RunContentBuilder(it, environment).showRunContent(environment.contentToReuse) }

    companion object {
        /** The tasks that are being built for a run, each with its project. */
        private val BUILDING: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /** The configuration a profile is, or stands for. */
        fun configuration(profile: RunProfile): RustTaskConfiguration? =
            profile as? RustTaskConfiguration
                ?: (profile as? WrappingRunConfiguration<*>)?.peer as? RustTaskConfiguration
    }
}
