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
 * A Rust project of tasks: a cargo workspace with a crate per task, templates the tasks are made from, and
 * a file into which the build script of a task writes the single-file submission. Where those are is in
 * the project's chelper.properties, see [RustSettings]; the defaults are the layout of a
 * rust-competitive-helper workspace (https://github.com/rust-competitive-helper/rust-competitive-helper).
 */
class RustWorkspace private constructor(val project: Project, val rootPath: String, val settings: RustSettings,
                                        /**
                                         * Held while the workspace manifest, the task directories and the description of a task
                                         * are being changed. It is the lock of the project, see [Holder.tasksLock]: the workspace
                                         * object is made anew when the settings change, and what was started with the old one
                                         * and what is started with the new one must not run at once. Nothing that holds it takes
                                         * a read or write action or shows anything.
                                         */
                                        val tasksLock: Any,
                                        /**
                                         * Held while a task is built and the submission its build script wrote is read. The
                                         * lock of the project as well, see [Holder.buildLock]: every task of the project
                                         * writes its submission to the one file, whichever workspace object started the build.
                                         */
                                        val buildLock: java.util.concurrent.locks.ReentrantLock) {
    val root: Path = Path.of(rootPath)
    val language: Language get() = settings.language

    /** The extension of the source files, with its dot. */
    val sourceExtension: String get() = "." + language.extension
    val inputExtension: String get() = settings.inputExtension
    val answerExtension: String get() = settings.answerExtension

    val tasks: Path get() = root.resolve(settings.tasksDirectory)
    val templates: Path get() = root.resolve(settings.templatesDirectory)
    val archive: Path get() = root.resolve(settings.archiveDirectory)

    /** Directory where a task archived "with tests" becomes a test, or null if that is switched off. */
    val libraryTests: Path?
        get() = if (settings.enableUnitTests && settings.testDirectory.isNotEmpty()) root.resolve(settings.testDirectory) else null

    /** A task as the workspace manifest names it among its members. */
    fun member(task: String): String = "${settings.tasksDirectory}/$task"

    fun taskDirectory(task: String): Path = tasks.resolve(task)

    /** Where the source files of a task are: the src of its crate, or its directory itself. */
    fun sourceDirectory(task: String): Path =
        if (language == Language.RUST) taskDirectory(task).resolve("src") else taskDirectory(task)

    fun mainFile(task: String): Path = sourceDirectory(task).resolve("main$sourceExtension")

    fun hasTask(task: String): Boolean = task.isNotEmpty() && Files.isRegularFile(mainFile(task))

    /**
     * Whether the tester of a Rust project is a program that runs a solution as a process of its own, on
     * the standard streams, as the testers of the other languages do. The parts of a task are programs
     * too then. In an older project, and in one of the command line tool, the tester is a library the
     * task calls, with its parts as modules.
     */
    val processTester: Boolean
        get() = language == Language.RUST && Files.isRegularFile(root.resolve("tester").resolve("src").resolve("main.rs"))

    val submissionFile: Path
        get() = root.resolve(settings.outputFile)

    /** Name of the task whose directory contains the file, if any. */
    fun taskOf(file: VirtualFile): String? {
        val prefix = "$rootPath/${settings.tasksDirectory}/"
        val path = file.path
        if (!path.startsWith(prefix)) {
            return null
        }
        val rest = path.substring(prefix.length)
        val end = rest.indexOf('/')
        return if (end <= 0) null else rest.substring(0, end)
    }

    /** Task and test name for an input file of a stored test, `<tasks>/<task>/tests/<test>.in`. */
    fun testOf(file: VirtualFile): Pair<String, String>? {
        val task = taskOf(file) ?: return null
        val name = file.name
        if (file.parent?.path != "$rootPath/${settings.tasksDirectory}/$task/tests" || !name.endsWith(inputExtension)) {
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
     * Has the IDE reload the Cargo or CMake project. Rust: the build scripts are run again; a part of a
     * task is a condition of the build its build script sets when the file is there, so until then the
     * IDE takes a part that was just created for a file outside the crate: no completion, no errors.
     * C++: a new task or part is a new program of the project. Does nothing in an IDE that does not
     * know the language.
     */
    fun reloadCargo() {
        val application = com.intellij.openapi.application.ApplicationManager.getApplication()
        application.invokeLater({
            val id = when (language) {
                Language.RUST -> RELOAD_CARGO
                Language.CPP -> RELOAD_CMAKE
                // a Python project has nothing to reload
                Language.PYTHON -> return@invokeLater
            }
            val action = com.intellij.openapi.actionSystem.ActionManager.getInstance().getAction(id)
                ?: return@invokeLater
            if (language == Language.CPP && loadCMake(action.javaClass.classLoader)) {
                return@invokeLater
            }
            com.intellij.openapi.actionSystem.ex.ActionUtil.invokeAction(action,
                com.intellij.openapi.actionSystem.impl.SimpleDataContext.getProjectContext(project), "CHelper", null, null)
        }, project.disposed)
    }

    /**
     * Has CLion load the CMake project if it has not: a project that got its CMakeLists.txt after it was
     * opened is not one for CLion until then, and reloading does nothing to it. CLion is not something the
     * plugin is built against, so it is asked by name.
     */
    private fun loadCMake(clion: ClassLoader): Boolean = try {
        val type = Class.forName("com.jetbrains.cidr.cpp.cmake.workspace.CMakeWorkspace", true, clion)
        val cmake = type.getMethod("getInstance", Project::class.java).invoke(null, project)
        if (type.getMethod("isInitialized").invoke(cmake) == true) {
            false
        } else {
            type.getMethod("linkCMakeProjectAsync", java.io.File::class.java).invoke(cmake, root.toFile())
            true
        }
    } catch (e: Throwable) {
        // a CLion that has changed is a LinkageError, not an Exception: the project is reloaded the usual way
        false
    }

    /** Whether the project is inside WSL while the IDE runs on Windows. */
    val isInWsl: Boolean get() = WslPath.parseWindowsUncPath(FileUtil.toSystemDependentName(rootPath)) != null

    /**
     * The command that runs Python for a Python project: what the settings say, split the way a shell
     * splits it, or the name Python has where the project is.
     */
    fun pythonCommand(): List<String> {
        val given = com.intellij.util.execution.ParametersListUtil.parse(settings.cargoArguments)
        return given.ifEmpty { listOf(if (com.intellij.openapi.util.SystemInfo.isWindows && !isInWsl) "python" else "python3") }
    }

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

    /**
     * A command to run on the machine of the IDE, in the workspace root. The submitter is run this way even
     * when the workspace lives inside WSL: it opens pages in the browser, which a process inside WSL cannot do.
     */
    fun localCommandLine(command: List<String>, environment: Map<String, String> = emptyMap()): GeneralCommandLine =
        GeneralCommandLine(net.egork.chelper.submit.Submissions.onThisMachine(command))
            .withCharset(StandardCharsets.UTF_8)
            .withEnvironment(environment)
            .withWorkDirectory(root.toFile())

    @Service(Service.Level.PROJECT)
    class Holder(private val project: Project) : com.intellij.openapi.Disposable {
        @Volatile
        private var found: RustWorkspace? = null

        @Volatile
        private var checked = 0L

        /** The lock of every workspace object the project has had and will have, see [RustWorkspace.tasksLock]. */
        val tasksLock = Any()

        /** The lock of the builds of every workspace object of the project, see [RustWorkspace.buildLock]. */
        val buildLock = java.util.concurrent.locks.ReentrantLock()

        /** Counts the times the settings were forgotten: what was read before the last one is not what is there. */
        private val generation = java.util.concurrent.atomic.AtomicLong()

        /** For tests: called once the project was looked at and before what was found is kept. */
        internal var detected: (() -> Unit)? = null

        init {
            // the settings are read again when their file changes, edited by hand or by another tool
            project.messageBus.connect(this).subscribe(com.intellij.openapi.vfs.VirtualFileManager.VFS_CHANGES,
                object : com.intellij.openapi.vfs.newvfs.BulkFileListener {
                    override fun after(events: List<com.intellij.openapi.vfs.newvfs.events.VFileEvent>) {
                        val file = (project.basePath ?: return) + "/" + RustSettings.FILE
                        if (events.any { it.path == file }) {
                            forget()
                        }
                    }
                })
        }

        /**
         * A workspace stays one until its settings change; a project that is not a workspace is looked at
         * again now and then.
         */
        val workspace: RustWorkspace?
            get() {
                found?.let { return it }
                val now = System.nanoTime()
                if (checked != 0L && now - checked <= 5_000_000_000L) {
                    return found
                }
                // What is read is kept only if the settings were not forgotten while it was read: a look
                // that lost to forget() has read what was there before, and is taken again.
                var looked: RustWorkspace? = null
                for (attempt in 1..3) {
                    val started = generation.get()
                    looked = detect(project, tasksLock, buildLock)
                    detected?.invoke()
                    val kept = synchronized(generation) {
                        if (generation.get() == started) {
                            found = looked
                            checked = now
                            true
                        } else {
                            false
                        }
                    }
                    if (kept) {
                        if (looked != null && looked.settings.problems.isNotEmpty()) {
                            net.egork.chelper.util.Messenger.publishMessage(RustSettings.FILE + ": " +
                                net.egork.chelper.util.Messenger.escape(looked.settings.problems.joinToString("; ")) +
                                ". The default is used instead.", com.intellij.notification.NotificationType.WARNING)
                        }
                        break
                    }
                }
                return looked
            }

        fun forget() {
            synchronized(generation) {
                generation.incrementAndGet()
                found = null
                checked = 0L
            }
        }

        override fun dispose() {
        }
    }

    companion object {
        /** The action of the Rust plugin that reloads the Cargo project; not there in an IDE without it. */
        const val RELOAD_CARGO = "Cargo.RefreshCargoProject"

        /** The action of CLion that reloads the CMake project. */
        const val RELOAD_CMAKE = "CMake.ReloadCMakeProject"

        /** The workspace the project is, or null. Reads a couple of files the first time it is asked. */
        @JvmStatic
        fun of(project: Project?): RustWorkspace? {
            if (project == null || project.isDisposed) {
                return null
            }
            return project.service<Holder>().workspace
        }

        /**
         * A project with `language=rust`, `language=cpp` or `language=python` in its chelper.properties is
         * a project of that language, if it has the manifest of one. One without that file is taken for a Rust project, with
         * the default settings, if it is laid out as those say.
         */
        private fun detect(project: Project, tasksLock: Any, buildLock: java.util.concurrent.locks.ReentrantLock): RustWorkspace? {
            val base = project.basePath ?: return null
            return try {
                val root = Path.of(base)
                val properties = RustSettings.properties(root)
                val settings = if (properties == null) {
                    val manifest = readOrNull(root.resolve(Language.RUST.manifest)) ?: return null
                    RustSettings().takeIf {
                        manifest.contains("[workspace]") && Files.isRegularFile(root.resolve(it.templatesDirectory).resolve("main.rs"))
                    }
                } else {
                    RustSettings.languageOf(properties)?.takeIf { Files.isRegularFile(root.resolve(it.manifest)) }
                        ?.let { RustSettings(properties) }
                } ?: return null
                RustWorkspace(project, base.trimEnd('/'), settings, tasksLock, buildLock)
            } catch (e: Exception) {
                null
            }
        }

        /** Whether the project has a chelper.properties, by what the IDE knows already. */
        fun hasSettingsFile(project: Project): Boolean {
            val base = project.basePath ?: return false
            return LocalFileSystem.getInstance().findFileByPath("$base/${RustSettings.FILE}") != null
        }

        /** Whether the tasks directory has a task in it. */
        fun hasTasks(workspace: RustWorkspace): Boolean = try {
            Files.isDirectory(workspace.tasks) && Files.newDirectoryStream(workspace.tasks).use { directories ->
                directories.any { workspace.hasTask(it.fileName.toString()) }
            }
        } catch (e: Exception) {
            false
        }

        /** Whether the project could be a Rust or C++ project: it has a cargo manifest or a CMake one. */
        fun hasManifest(project: Project): Boolean = manifestLanguage(project) != null

        /** The language the project has the manifest of, by what the IDE knows already. */
        fun manifestLanguage(project: Project): Language? {
            val base = project.basePath ?: return null
            return Language.values().firstOrNull { LocalFileSystem.getInstance().findFileByPath("$base/${it.manifest}") != null }
        }

        /** Makes the project a Rust project with these settings, or changes the settings of one. */
        fun configure(project: Project, settings: RustSettings) {
            settings.save(Path.of(project.basePath!!))
            project.service<Holder>().forget()
        }

        fun readOrNull(path: Path): String? = try {
            if (Files.isRegularFile(path)) Files.readString(path) else null
        } catch (e: Exception) {
            null
        }
    }
}
