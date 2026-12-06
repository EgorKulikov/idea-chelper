package net.egork.chelper.rust

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.wsl.WSLCommandLineOptions
import com.intellij.execution.wsl.WslPath
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * A rust-competitive-helper workspace (https://github.com/rust-competitive-helper/rust-competitive-helper):
 * a cargo workspace with a crate per task under `tasks/`, task templates under `templates/`, and a `main`
 * crate into which the build script of a task writes the single-file submission.
 */
class RustWorkspace private constructor(val project: Project, val rootPath: String) {
    val root: Path = Path.of(rootPath)
    val inputExtension: String
    val answerExtension: String

    /**
     * Directory, relative to the workspace, where a task archived "with tests" becomes a test: the
     * library_tests setting of config.toml. Null if the workspace has no such thing.
     */
    val libraryTests: String?

    init {
        val config = readOrNull(root.resolve("config.toml")) ?: ""
        inputExtension = setting(config, "input_file_extension") ?: ".in"
        answerExtension = setting(config, "output_file_extension") ?: ".ans"
        libraryTests = setting(config, "library_tests")?.trim('/')?.takeIf { it.isNotEmpty() && !it.contains("..") }
    }

    /** Held while the workspace manifest and the task directories are being changed. */
    val tasksLock = Any()

    /** Held while a task is built and the submission its build script wrote is read. */
    val buildLock = java.util.concurrent.locks.ReentrantLock()

    fun taskDirectory(task: String): Path = root.resolve("tasks").resolve(task)

    fun mainFile(task: String): Path = taskDirectory(task).resolve("src").resolve("main.rs")

    fun hasTask(task: String): Boolean = task.isNotEmpty() && Files.isRegularFile(mainFile(task))

    val submissionFile: Path
        get() = root.resolve("main").resolve("src").resolve("main.rs")

    /** Name of the task whose directory contains the file, if any. */
    fun taskOf(file: VirtualFile): String? {
        val prefix = "$rootPath/tasks/"
        val path = file.path
        if (!path.startsWith(prefix)) {
            return null
        }
        val rest = path.substring(prefix.length)
        val end = rest.indexOf('/')
        return if (end <= 0) null else rest.substring(0, end)
    }

    /** Task and test name for an input file of a stored test, `tasks/<task>/tests/<test>.in`. */
    fun testOf(file: VirtualFile): Pair<String, String>? {
        val task = taskOf(file) ?: return null
        val name = file.name
        if (file.parent?.path != "$rootPath/tasks/$task/tests" || !name.endsWith(inputExtension)) {
            return null
        }
        val test = name.removeSuffix(inputExtension)
        return if (test.isEmpty() || test.startsWith(".")) null else task to test
    }

    /** Looks at the disk if it has to: not for the UI thread, and not under a read action. */
    fun virtualFile(path: Path): VirtualFile? = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)

    /** The file as the IDE knows it already; never waits for the disk to be re-read. */
    fun knownFile(path: Path): VirtualFile? = LocalFileSystem.getInstance().findFileByNioFile(path)

    /** [hasTask] by what the IDE knows already, for the UI thread. */
    fun isKnownTask(task: String): Boolean = task.isNotEmpty() && knownFile(mainFile(task)) != null

    /**
     * A command to run in the workspace root. When the workspace lives inside WSL and the IDE runs on
     * Windows, the command is run inside that distribution, in a login shell so that cargo is on the PATH.
     */
    fun commandLine(command: List<String>, environment: Map<String, String> = emptyMap()): GeneralCommandLine {
        val line = GeneralCommandLine(command)
            .withCharset(StandardCharsets.UTF_8)
            .withEnvironment(environment)
        val wsl = WslPath.parseWindowsUncPath(FileUtil.toSystemDependentName(rootPath))
        if (wsl != null) {
            val options = WSLCommandLineOptions()
                .setExecuteCommandInLoginShell(true)
                .setRemoteWorkingDirectory(wsl.linuxPath)
            return wsl.distribution.patchCommandLine(line, project, options)
        }
        return line.withWorkDirectory(root.toFile())
    }

    @Service(Service.Level.PROJECT)
    class Holder(private val project: Project) {
        @Volatile
        private var found: RustWorkspace? = null

        @Volatile
        private var checked = 0L

        /** A workspace stays one; a project that is not a workspace is looked at again now and then. */
        val workspace: RustWorkspace?
            get() {
                found?.let { return it }
                val now = System.nanoTime()
                if (checked == 0L || now - checked > 5_000_000_000L) {
                    found = detect(project)
                    checked = now
                }
                return found
            }

        fun forget() {
            found = null
            checked = 0L
        }
    }

    companion object {
        /** The workspace the project is, or null. Reads a couple of files the first time it is asked. */
        @JvmStatic
        fun of(project: Project?): RustWorkspace? {
            if (project == null || project.isDisposed) {
                return null
            }
            return project.service<Holder>().workspace
        }

        private fun detect(project: Project): RustWorkspace? {
            val base = project.basePath ?: return null
            return try {
                val root = Path.of(base)
                val manifest = readOrNull(root.resolve("Cargo.toml")) ?: return null
                if (!manifest.contains("[workspace]") || !Files.isRegularFile(root.resolve("templates").resolve("main.rs"))) {
                    return null
                }
                RustWorkspace(project, base.trimEnd('/'))
            } catch (e: Exception) {
                null
            }
        }

        fun readOrNull(path: Path): String? = try {
            if (Files.isRegularFile(path)) Files.readString(path) else null
        } catch (e: Exception) {
            null
        }

        private fun setting(config: String, key: String): String? {
            for (line in config.lines()) {
                val at = line.indexOf('=')
                if (at != -1 && line.substring(0, at).trim() == key) {
                    return line.substring(at + 1).trim().trim('"', '\'')
                }
            }
            return null
        }
    }
}
