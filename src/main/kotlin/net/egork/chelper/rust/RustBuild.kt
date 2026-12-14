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
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.io.FileUtil
import org.jetbrains.concurrency.AsyncPromise
import org.jetbrains.concurrency.Promise
import java.nio.file.Path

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

        /** For tools only: what was built, and that the build has ended. */
        object Silent : Line()
    }

    /**
     * Reads a line of `cargo build --message-format=json-diagnostic-rendered-ansi`. Lines and columns are
     * counted from 0 here, as the Build window counts them; cargo counts from 1.
     */
    fun parse(line: String): Line {
        val json = try {
            if (!line.trimStart().startsWith("{")) null else JsonParser.parseString(line) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: return Line.Text(line)
        val reason = (json.get("reason") ?: return Line.Text(line)).takeIf { it.isJsonPrimitive }?.asString
        if (reason != "compiler-message") {
            return Line.Silent
        }
        val message = json.get("message") as? JsonObject ?: return Line.Silent
        fun text(of: JsonObject, name: String): String? = of.get(name)?.takeIf { it.isJsonPrimitive }?.asString
        fun number(of: JsonObject, name: String): Int = of.get(name)?.takeIf { it.isJsonPrimitive }?.asInt ?: 1
        val level = text(message, "level") ?: ""
        val spans = message.get("spans")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it as? JsonObject } ?: emptyList()
        val primary = spans.firstOrNull { it.get("is_primary")?.takeIf { p -> p.isJsonPrimitive }?.asBoolean == true }
        val kind = when {
            primary == null -> null
            level.startsWith("error") -> MessageEvent.Kind.ERROR
            level == "warning" -> MessageEvent.Kind.WARNING
            else -> null
        }
        return Line.Compiler(Message(
            text(message, "rendered") ?: "",
            kind,
            text(message, "message") ?: "",
            primary?.let { text(it, "file_name") },
            (primary?.let { number(it, "line_start") } ?: 1) - 1,
            (primary?.let { number(it, "column_start") } ?: 1) - 1,
            (primary?.let { number(it, "line_end") } ?: 1) - 1,
            (primary?.let { number(it, "column_end") } ?: 1) - 1,
        ))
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
     * Builds, showing the build in the Build window, and waits for it. Not for the UI thread.
     *
     * @param build the cargo command, `cargo build` with its arguments
     * @return whether everything was built
     * @throws ExecutionException if cargo could not be started
     */
    @Throws(ExecutionException::class)
    fun build(workspace: RustWorkspace, title: String, build: List<String>): Boolean {
        val project = workspace.project
        val id = Any()
        // the colours are asked for as the run asks for them: cargo builds anew what was built otherwise
        val handler = OSProcessHandler(workspace.commandLine(command(build), mapOf("CARGO_TERM_COLOR" to "always")))
        val stop = object : AnAction("Stop", "Stop the build", AllIcons.Actions.Suspend) {
            override fun actionPerformed(event: AnActionEvent) = handler.destroyProcess()

            override fun update(event: AnActionEvent) {
                event.presentation.isEnabled = !handler.isProcessTerminated
            }

            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
        }
        val descriptor = DefaultBuildDescriptor(id, title, workspace.rootPath, System.currentTimeMillis()).withAction(stop)
        val progress = BuildViewManager.createBuildProgress(project)
        progress.start(object : BuildProgressDescriptor {
            override fun getTitle(): String = title

            override fun getBuildDescriptor(): com.intellij.build.BuildDescriptor = descriptor
        })
        val output = { text: String -> progress.output(text, true) }
        var errors = 0
        val show = { line: String, tools: Boolean ->
            when (val read = if (tools) parse(line) else Line.Text(line)) {
                is Line.Text -> output(read.text + "\n")
                is Line.Compiler -> {
                    val message = read.message
                    if (message.rendered.isNotEmpty()) {
                        output(message.rendered)
                    }
                    if (message.kind == MessageEvent.Kind.ERROR) {
                        errors++
                    }
                    val place = message.file?.let { location(workspace, it) }
                    if (message.kind != null && place != null) {
                        progress.fileMessage(message.title, plain(message.rendered), message.kind,
                            FilePosition(place, message.line, message.column, message.endLine, message.endColumn))
                    }
                }
                Line.Silent -> Unit
            }
        }
        // the output comes in pieces that end where they end: lines are put together here
        val pending = HashMap<Key<*>, StringBuilder>()
        handler.addProcessListener(object : ProcessListener {
            override fun onTextAvailable(event: ProcessEvent, outputType: Key<*>) {
                if (outputType != ProcessOutputTypes.STDOUT && outputType != ProcessOutputTypes.STDERR) {
                    return
                }
                synchronized(pending) {
                    val text = pending.getOrPut(outputType) { StringBuilder() }.append(event.text)
                    while (true) {
                        val end = text.indexOf("\n")
                        if (end < 0) {
                            break
                        }
                        val line = text.substring(0, end).removeSuffix("\r")
                        text.delete(0, end + 1)
                        show(line, outputType == ProcessOutputTypes.STDOUT)
                    }
                }
            }
        })
        handler.startNotify()
        handler.waitFor()
        synchronized(pending) {
            for ((type, text) in pending) {
                if (text.isNotEmpty()) {
                    show(text.toString(), type == ProcessOutputTypes.STDOUT)
                }
            }
        }
        val built = handler.exitCode == 0
        if (built) {
            progress.finish()
        } else {
            if (errors == 0) {
                // nothing of the compiler says why: cargo could not get as far as it
                output("cargo ended with the exit code ${handler.exitCode}\n")
            }
            progress.fail()
        }
        return built
    }

    private val COLOURS = Regex("\u001B\\[[0-9;]*[A-Za-z]")

    /** The text without what colours it. */
    fun plain(text: String): String = COLOURS.replace(text, "")

    /** Set on a run whose task was built by [build]: its tester need not show the build once more. */
    val BUILT: Key<Boolean> = Key.create("chelper.rust.built")
}

/**
 * Runs a Rust task: builds it first, in the Build window, and starts its tests only if it was built. What
 * runs a task some other way, the tests that failed once more, builds it as before, in its console.
 */
class RustBuildRunner : AsyncProgramRunner<RunnerSettings>() {
    override fun getRunnerId(): String = "CHelperRustBuild"

    override fun canRun(executorId: String, profile: RunProfile): Boolean =
        executorId == DefaultRunExecutor.EXECUTOR_ID && profile is RustTaskConfiguration &&
            RustWorkspace.of(profile.project)?.language == Language.RUST

    override fun execute(environment: ExecutionEnvironment, state: RunProfileState): Promise<RunContentDescriptor?> {
        val configuration = environment.runProfile as RustTaskConfiguration
        val workspace = RustWorkspace.of(configuration.project)
            ?: throw ExecutionException("The project is not a Rust project of CHelper")
        if (!workspace.hasTask(configuration.taskName)) {
            throw ExecutionException("No task ${configuration.taskName}")
        }
        FileDocumentManager.getInstance().saveAllDocuments()
        val promise = AsyncPromise<RunContentDescriptor?>()
        val application = ApplicationManager.getApplication()
        application.executeOnPooledThread {
            val built = try {
                RustBuild.build(workspace, "Build ${configuration.taskName}", configuration.buildCommand(workspace))
            } catch (e: Throwable) {
                promise.setError(e)
                return@executeOnPooledThread
            }
            application.invokeLater {
                try {
                    if (!built || configuration.project.isDisposed) {
                        promise.setResult(null)
                    } else {
                        environment.putUserData(RustBuild.BUILT, true)
                        val result = state.execute(environment.executor, this)
                        promise.setResult(result?.let { RunContentBuilder(it, environment).showRunContent(environment.contentToReuse) })
                    }
                } catch (e: Throwable) {
                    promise.setError(e)
                }
            }
        }
        return promise
    }
}
