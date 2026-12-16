package net.egork.chelper.rust

import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import net.egork.chelper.ArchiveDialog
import net.egork.chelper.submit.Submissions
import net.egork.chelper.submit.Web
import net.egork.chelper.util.Messenger
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.nio.file.Files
import javax.swing.JComponent
import javax.swing.JSpinner
import javax.swing.SpinnerNumberModel

/** The CHelper toolbar actions for a rust-competitive-helper workspace. */
object RustActions {
    /** The task of the selected run configuration, else of the file being edited. */
    fun currentTask(workspace: RustWorkspace): String? {
        val project = workspace.project
        val selected = RunManager.getInstance(project).selectedConfiguration?.configuration
        if (selected is RustTaskConfiguration && workspace.isKnownTask(selected.taskName)) {
            return selected.taskName
        }
        val file = FileEditorManager.getInstance(project).selectedFiles.firstOrNull() ?: return null
        return workspace.taskOf(file)?.takeIf { workspace.isKnownTask(it) }
    }

    private fun requireTask(workspace: RustWorkspace): String? {
        val task = currentTask(workspace)
        if (task == null) {
            Messenger.publishMessage("Select a task first: open one of its files or pick its run configuration",
                NotificationType.WARNING)
        }
        return task
    }

    fun newTask(workspace: RustWorkspace) {
        val dialog = NewTaskDialog(workspace)
        if (!dialog.showAndGet()) {
            return
        }
        val interaction = dialog.interaction.chosen()
        val task = RustTasks.manualTask(dialog.name.text.trim(), dialog.testTypeId(),
            interaction != RustTaskSettings.Interaction.NONE && interaction != RustTaskSettings.Interaction.RUN_TWICE,
            dialog.tests.value as Int)
        val command = dialog.interaction.command.text.trim()
        ApplicationManager.getApplication().executeOnPooledThread { RustSupport.createAndOpen(workspace, task, interaction, command) }
    }

    /**
     * The variable that tells what writes a submission, the tool of a C++ or Python project and the build
     * script of a Rust task, where to write the one it is asked for.
     */
    const val SUBMISSION_VARIABLE = "CHELPER_SUBMISSION"

    /**
     * A file for the submission of one build, from the root of the project: in a directory of its own next
     * to where [submissionCopy] puts its copies, under what the build of the project makes. Every task of a
     * project writes its submission to the one file of the project, a run of another task too; what is
     * asked for here is written where nothing else is.
     */
    internal fun ownSubmission(workspace: RustWorkspace): String =
        "${if (workspace.language == Language.RUST) "target" else "build"}/chelper/" +
            "built-${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}/main${workspace.sourceExtension}"

    /**
     * Whether a file was written since the moment given, by its modification time. A file system that
     * keeps whole seconds, or every other one, is given that much: a time with no part of a second in it
     * is compared with the moment less what such a file system drops. A file that is not there was not written.
     */
    internal fun isWrittenSince(file: java.nio.file.Path, started: Long): Boolean = try {
        writtenSince(Files.getLastModifiedTime(file).toMillis(), started)
    } catch (e: Exception) {
        false
    }

    internal fun writtenSince(modified: Long, moment: Long): Boolean =
        modified >= (if (modified % 1000 == 0L) moment / 2000 * 2000 else moment)

    /**
     * Builds the task and hands its submission on, as text: a later build cannot change what gets
     * submitted. The continuation runs on a background thread.
     *
     * What writes the submission, the tool of a C++ or Python project and the build script of a Rust
     * task, is told to write it to a file of this build alone, [ownSubmission], and that file is read: the
     * file of the project, which every task writes, may hold the submission of another task that was run
     * meanwhile. One that does not know of the file of its own, in a project made by an earlier version,
     * has written the file of the project only, which is read then as it was before. For a Rust task
     * that is: building and reading happen under one lock, and the file has to have been written by this
     * build. Cargo does not run such a build script for a task nothing of which has changed, so a file
     * that was not written is asked for once more, with the build script of the task marked as changed
     * (its time, not its text).
     */
    private fun build(workspace: RustWorkspace, task: String, then: (source: String) -> Unit) {
        val project = workspace.project
        FileDocumentManager.getInstance().saveAllDocuments()
        ProgressManager.getInstance().run(object : Task.Backgroundable(project, "Building $task", true) {
            override fun run(indicator: ProgressIndicator) {
                // another build may be running: wait for it, but let Cancel work meanwhile
                indicator.text = "Waiting for another build"
                while (!workspace.buildLock.tryLock(200, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    if (indicator.isCanceled) {
                        return
                    }
                }
                val rust = workspace.language == Language.RUST
                val own = ownSubmission(workspace)
                val source = try {
                    indicator.text = "Building $task"
                    /** Whether the task was built: what went wrong is told here. */
                    fun built(): Boolean {
                        val output = try {
                            val command = when (workspace.language) {
                                Language.CPP -> RustTaskConfiguration.cmakeCommand(workspace, task, "submission",
                                    RustTaskSettings.isRelease(workspace, task))
                                Language.PYTHON -> RustTaskConfiguration.pythonCommand(workspace, task, "submission")
                                Language.RUST -> listOf("cargo", "build", "--package", task)
                            }
                            CapturingProcessHandler(workspace.commandLine(command, mapOf(SUBMISSION_VARIABLE to own))).runProcessWithProgressIndicator(indicator)
                        } catch (e: Exception) {
                            val tool = when (workspace.language) {
                                Language.CPP -> "cmake"
                                Language.PYTHON -> workspace.pythonCommand()[0]
                                Language.RUST -> "cargo"
                            }
                            Messenger.publishMessage("Could not run $tool: " +
                                Messenger.escape(e.message), NotificationType.ERROR)
                            return false
                        }
                        if (output.isCancelled) {
                            return false
                        }
                        if (output.exitCode != 0) {
                            // without the colours the tools print in
                            val tail = StringUtil.escapeXmlEntities((output.stdout.trim().lines().takeLast(5) +
                                output.stderr.trim().lines().takeLast(15)).filter { it.isNotBlank() }.joinToString("\n")
                                .replace(Regex("\u001B\\[[0-9;]*m"), ""))
                            Messenger.publishMessage("Building $task failed:<br>" + tail.replace("\n", "<br>"),
                                NotificationType.ERROR)
                            return false
                        }
                        return true
                    }
                    var started = System.currentTimeMillis()
                    if (!built()) {
                        return
                    }
                    /** What the build wrote to the file of its own, which is taken away; null if it wrote none. */
                    fun written(): String? {
                        val file = workspace.root.resolve(own)
                        val text = RustWorkspace.readOrNull(file)
                        try {
                            Files.deleteIfExists(file)
                            Files.deleteIfExists(file.parent)
                        } catch (ignored: Exception) {
                        }
                        return text
                    }
                    val mine = written()
                    if (mine != null) {
                        mine
                    } else if (!rust) {
                        RustWorkspace.readOrNull(workspace.submissionFile)
                    } else {
                        // a build script of an earlier version: it knows of the file of the project only
                        if (!isWrittenSince(workspace.submissionFile, started)) {
                            // cargo found nothing to do: the build script is to run all the same
                            try {
                                Files.setLastModifiedTime(workspace.taskDirectory(task).resolve("build.rs"),
                                    java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()))
                            } catch (ignored: Exception) {
                            }
                            started = System.currentTimeMillis()
                            if (!built()) {
                                return
                            }
                            if (!isWrittenSince(workspace.submissionFile, started)) {
                                Messenger.publishMessage("the submission of $task was not written by its build: build it again",
                                    NotificationType.ERROR)
                                return
                            }
                        }
                        // the second build is one of a build script that was changed meanwhile, if it wrote the file
                        written() ?: RustWorkspace.readOrNull(workspace.submissionFile)
                    }
                } finally {
                    workspace.buildLock.unlock()
                }
                workspace.virtualFile(workspace.submissionFile)?.let { VfsUtil.markDirtyAndRefresh(true, true, true, it) }
                if (source == null) {
                    Messenger.publishMessage("${workspace.settings.outputFile} was not generated: the build of " +
                        "the task is the one to write it", NotificationType.ERROR)
                    return
                }
                then(source)
            }
        })
    }

    fun copySource(workspace: RustWorkspace) {
        val task = requireTask(workspace) ?: return
        build(workspace, task) { source ->
            ApplicationManager.getApplication().invokeLater {
                val selection = StringSelection(source)
                Toolkit.getDefaultToolkit().systemClipboard.setContents(selection, selection)
                Messenger.publishMessage("Submission of $task copied to the clipboard", NotificationType.INFORMATION)
            }
        }
    }

    /**
     * Puts the submission into a file of its own, target/chelper/<time>/main.rs, and returns its path
     * relative to the workspace. Files of earlier days are removed.
     */
    internal fun submissionCopy(workspace: RustWorkspace, source: String): String {
        // where the build of the project keeps what it makes
        val built = if (workspace.language == Language.RUST) "target" else "build"
        val main = "main" + workspace.sourceExtension
        val holder = workspace.root.resolve(built).resolve("chelper")
        Files.createDirectories(holder)
        val now = System.currentTimeMillis()
        Files.newDirectoryStream(holder).use { old ->
            for (directory in old) {
                val time = directory.fileName.toString().toLongOrNull() ?: continue
                if (now - time > 24 * 60 * 60 * 1000L) {
                    try {
                        Files.deleteIfExists(directory.resolve(main))
                        Files.deleteIfExists(directory)
                    } catch (ignored: Exception) {
                    }
                }
            }
        }
        var time = now
        while (Files.exists(holder.resolve(time.toString()))) {
            time++
        }
        val directory = Files.createDirectory(holder.resolve(time.toString()))
        Files.writeString(directory.resolve(main), source)
        return "$built/chelper/$time/$main"
    }

    /** "https://contest.yandex.com/..." gives "yandex". */
    fun site(url: String): String = Web.site(url)

    fun submit(workspace: RustWorkspace) {
        val project = workspace.project
        if (!Submissions.mayStart(project, "Nothing was submitted")) {
            return
        }
        val task = requireTask(workspace) ?: return
        val application = ApplicationManager.getApplication()
        // the description is a file: it is read, and written, off the UI thread, which only asks and shows
        application.executeOnPooledThread {
            val description = RustTasks.load(workspace, task)
            val stored = description?.get("url")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
            val name = description?.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
            application.invokeLater({
                // an address is handed on without the white space a description that was edited may have around it
                Web.address(stored)?.let {
                    submit(workspace, task, name, it)
                    return@invokeLater
                }
                val typed = Messages.showInputDialog(project, "The task has no URL yet. Problem page:", "Submit Solution", null)
                    ?.trim() ?: ""
                if (typed.isEmpty()) {
                    return@invokeLater
                }
                val url = Web.address(typed)
                if (url == null) {
                    Messenger.publishMessage("Not a web address: ${Messenger.escape(typed)}", NotificationType.ERROR)
                    return@invokeLater
                }
                if (description == null) {
                    submit(workspace, task, name, url)
                    return@invokeLater
                }
                application.executeOnPooledThread {
                    // the description as it is now, not as it was before the question
                    try {
                        RustTaskSettings.setUrl(workspace, task, url)
                    } catch (e: Exception) {
                        Messenger.publishMessage("Could not save the address to $task: ${Messenger.escape(e.message)}",
                            NotificationType.WARNING)
                    }
                    application.invokeLater({ submit(workspace, task, name, url) }, project.disposed)
                }
            }, project.disposed)
        }
    }

    /** Builds the task and hands its submission to the submitter. For the UI thread. */
    private fun submit(workspace: RustWorkspace, task: String, name: String, url: String) {
        val project = workspace.project
        if (Web.submitterKnows(url)) {
            // said before anything is built: the address is not one this submitter can be given
            Web.submitterRefusal(Submissions.command(workspace.settings.submitterCommand), url)?.let {
                Messenger.publishMessage("$task was not submitted: ${Messenger.escape(it)}", NotificationType.ERROR)
                return
            }
        }
        build(workspace, task) { source ->
            if (!Web.submitterKnows(url)) {
                ApplicationManager.getApplication().invokeLater {
                    val selection = StringSelection(source)
                    Toolkit.getDefaultToolkit().systemClipboard.setContents(selection, selection)
                    Messenger.publishMessage("The submitter tool does not support this site; the submission of " +
                        "$task was copied to the clipboard", NotificationType.WARNING)
                }
                return@build
            }
            val file = try {
                submissionCopy(workspace, source)
            } catch (e: Exception) {
                Messenger.publishMessage("Could not write the submission file: ${Messenger.escape(e.message)}", NotificationType.ERROR)
                return@build
            }
            Submissions.of(project).submit(name.ifEmpty { task }, url, submitterCommandLine(workspace, url, file))
        }
    }

    /**
     * How the submitter is run for a submission: `<submitter> <address of the problem> <language> <file>`
     * in the root of the project, on the machine of the IDE, and told that what it has to ask it can ask
     * the IDE ([Submissions] answers). The submitter is the command line of the settings, see
     * [Submissions.command].
     *
     * @param file the submission, as [submissionCopy] names it: relative to the root
     */
    fun submitterCommandLine(workspace: RustWorkspace, url: String, file: String): com.intellij.execution.configurations.GeneralCommandLine =
        workspace.localCommandLine(Submissions.command(workspace.settings.submitterCommand) +
            listOf(url, workspace.settings.submitLanguage, file),
            Submissions.environment(Submissions.command(workspace.settings.submitterCommand)))

    /** Edit CHelper Project Settings: where things are in the project; makes a cargo project a Rust project. */
    fun editSettings(project: Project) {
        val before = RustWorkspace.of(project)
        val root = java.nio.file.Path.of(project.basePath ?: return)
        // a project that is not set up yet is of the language it has the manifest of, or that the IDE is for
        val settings = before?.settings ?: RustSettings(language = RustWorkspace.manifestLanguage(project) ?: ideLanguage())
        val dialog = RustSettingsDialog(project, settings, before != null && RustWorkspace.hasTasks(before),
            RustStarter.isNeeded(root, settings),
            if (before == null) { language -> RustStarter.isNeeded(root, RustSettings(language = language)) } else null)
        if (dialog.showAndGet()) {
            val result = dialog.result()
            val createStarter = dialog.createStarter
            // the settings are a file, and so is what a new project gets, made under the lock of the tasks
            ApplicationManager.getApplication().executeOnPooledThread { configure(project, result, createStarter) }
        }
    }

    /** Where it is kept which starter the update of the project files was last offered for, see [updateFiles]. */
    private const val OFFERED = "chelper.starter.offered"

    /**
     * Update Project Files: what the project was given when it was set up, its tester and its templates,
     * is compared with what a project is given today, see [RustStarter.outdated]. The files nobody changed
     * can be replaced; the ones that were changed stay, and can be looked at next to those of today.
     *
     * @param asked whether somebody asked for it. Otherwise it is the look taken when a project is opened:
     * it says nothing if there is nothing to do, and offers the same starter once.
     */
    fun updateFiles(project: Project, asked: Boolean) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val workspace = RustWorkspace.of(project) ?: return@executeOnPooledThread
            val settings = workspace.settings
            val properties = com.intellij.ide.util.PropertiesComponent.getInstance(project)
            val outdated = try {
                val version = RustStarter.version(settings.language)
                if (!asked && properties.getValue(OFFERED) == version) {
                    return@executeOnPooledThread
                }
                RustStarter.outdated(workspace.root, settings)
            } catch (e: Exception) {
                if (asked) {
                    Messenger.publishMessage("Could not compare the project with what CHelper gives a new one: ${Messenger.escape(e.message)}",
                        NotificationType.ERROR)
                }
                return@executeOnPooledThread
            }
            if (outdated.isEmpty) {
                if (asked) {
                    Messenger.publishMessage("The tester and the templates of the project are the ones this version of CHelper gives a new project.",
                        NotificationType.INFORMATION)
                }
                return@executeOnPooledThread
            }
            val remember = { properties.setValue(OFFERED, RustStarter.version(settings.language)) }
            val names = { items: List<RustStarter.Item> ->
                Messenger.escape(items.take(6).joinToString(", ") { it.file } + if (items.size > 6) " and ${items.size - 6} more" else "")
            }
            val text = StringBuilder("This version of CHelper gives a new project another tester or other templates than this project has.")
            val updates = outdated.stale + outdated.added
            if (updates.isNotEmpty()) {
                text.append("<br>${updates.size} ${if (updates.size == 1) "file" else "files"} can be updated, ")
                    .append("not changed since the project was given them, or new: ${names(updates)}.")
            }
            if (outdated.changed.isNotEmpty()) {
                text.append("<br>${outdated.changed.size} ${if (outdated.changed.size == 1) "was" else "were"} changed in the project, or ")
                    .append("${if (outdated.changed.size == 1) "goes" else "go"} with one that was, and ")
                    .append("${if (outdated.changed.size == 1) "stays as it is" else "stay as they are"}: ${names(outdated.changed)}.")
            }
            val notification = com.intellij.notification.NotificationGroupManager.getInstance().getNotificationGroup("chelper")
                .createNotification("CHelper project files", text.toString(), NotificationType.INFORMATION)
            if (updates.isNotEmpty()) {
                notification.addAction(com.intellij.notification.NotificationAction.createSimple("Update ${updates.size} ${if (updates.size == 1) "file" else "files"}") {
                    notification.expire()
                    remember()
                    ApplicationManager.getApplication().executeOnPooledThread { applyUpdate(project) }
                })
            }
            if (outdated.changed.isNotEmpty()) {
                notification.addAction(com.intellij.notification.NotificationAction.createSimple("Show differences") {
                    remember()
                    showDifferences(project, outdated.changed)
                })
            }
            notification.addAction(com.intellij.notification.NotificationAction.createSimple("Not now") {
                notification.expire()
                remember()
            })
            notification.notify(project)
        }
    }

    /** Replaces and adds what [RustStarter.update] does, under the lock of the tasks. Not for the UI thread. */
    private fun applyUpdate(project: Project) {
        val workspace = RustWorkspace.of(project) ?: return
        try {
            val written = synchronized(project.getService(RustWorkspace.Holder::class.java).tasksLock) {
                RustStarter.update(workspace.root, workspace.settings)
            }
            project.getService(RustWorkspace.Holder::class.java).forget()
            Messenger.publishMessage(if (written.isEmpty()) "Nothing was updated: the files are not what they were." else
                "Updated " + Messenger.escape(written.joinToString(", ")) + ". Tasks that are there already stay as they are.",
                NotificationType.INFORMATION)
        } catch (e: Exception) {
            Messenger.publishMessage("Could not update the project files: ${Messenger.escape(e.message)}", NotificationType.ERROR)
        }
        com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByNioFile(workspace.root)
            ?.let { VfsUtil.markDirtyAndRefresh(true, true, true, it) }
    }

    /** Opens the files that were changed in the project next to what a new project is given, one after another. */
    private fun showDifferences(project: Project, changed: List<RustStarter.Item>) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val files = changed.mapNotNull { item ->
                com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByNioFile(item.target)
                    ?.takeIf { !it.isDirectory }?.let { item to it }
            }
            ApplicationManager.getApplication().invokeLater({
                val factory = com.intellij.diff.DiffContentFactory.getInstance()
                val requests = files.map { (item, file) ->
                    com.intellij.diff.requests.SimpleDiffRequest("${item.file}: what CHelper gives a new project, and this project's",
                        factory.create(project, item.text, file.fileType), factory.create(project, file),
                        "CHelper", "This project")
                }
                if (requests.isNotEmpty()) {
                    com.intellij.diff.DiffManager.getInstance().showDiff(project,
                        com.intellij.diff.chains.SimpleDiffRequestChain(requests), com.intellij.diff.DiffDialogHints.DEFAULT)
                }
            }, project.disposed)
        }
    }

    /**
     * The language the IDE is for: C++ in CLion and Python in PyCharm, whatever else they bundle (CLion
     * has the Rust plugin too). In another IDE, C++ if it knows CMake and not cargo, Python if it knows
     * neither and runs Python, Rust otherwise.
     */
    private fun ideLanguage(): Language {
        when (com.intellij.openapi.application.ApplicationInfo.getInstance().build.productCode) {
            "CL" -> return Language.CPP
            "PY", "PC" -> return Language.PYTHON
            "RR" -> return Language.RUST
        }
        val actions = com.intellij.openapi.actionSystem.ActionManager.getInstance()
        val cargo = actions.getAction(RustWorkspace.RELOAD_CARGO) != null
        val cmake = actions.getAction(RustWorkspace.RELOAD_CMAKE) != null
        return when {
            cmake && !cargo -> Language.CPP
            !cmake && !cargo && RustDebugRunner.hasPython() -> Language.PYTHON
            else -> Language.RUST
        }
    }

    /**
     * Saves the settings, which makes the project a Rust project if it was none, and creates what a new
     * project needs to have tasks if asked to. Works with files, under the lock of the tasks: not for the
     * UI thread.
     */
    fun configure(project: Project, settings: RustSettings, createStarter: Boolean) {
        val before = RustWorkspace.of(project)
        val root = java.nio.file.Path.of(project.basePath ?: return)
        try {
            RustWorkspace.configure(project, settings)
            if (createStarter) {
                // the manifest of the workspace is rewritten: not while a task is being added to it or taken off it
                val created = synchronized(project.getService(RustWorkspace.Holder::class.java).tasksLock) {
                    RustStarter.create(root, settings)
                }
                project.getService(RustWorkspace.Holder::class.java).forget()
                if (created.isNotEmpty()) {
                    val problem = RustStarter.layoutProblem(settings)
                    Messenger.publishMessage("Created " + Messenger.escape(created.joinToString(", ")) +
                        ". The project is ready for tasks" +
                        (if (problem == null) "." else ", except that " + Messenger.escape(problem) + ": change the templates to fit."),
                        if (problem == null) NotificationType.INFORMATION else NotificationType.WARNING)
                }
            }
            if (before == null && RustWorkspace.of(project) != null) {
                // the toolbar is the UI thread's
                val application = ApplicationManager.getApplication()
                if (application.isDispatchThread) {
                    RustSupport.activate(project)
                } else {
                    application.invokeLater({ RustSupport.activate(project) }, project.disposed)
                }
            }
        } catch (e: Exception) {
            Messenger.publishMessage("Could not set the project up: ${Messenger.escape(e.message)}", NotificationType.ERROR)
        }
        // what was written is written behind the IDE's back
        com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)
            ?.let { VfsUtil.markDirtyAndRefresh(true, true, true, it) }
    }

    /**
     * Edit Task: the description of the task, and the parts it may get. The files are read and written off
     * the UI thread, which shows the dialog and opens what was made.
     */
    fun editTask(workspace: RustWorkspace) {
        val project = workspace.project
        val task = requireTask(workspace) ?: return
        FileDocumentManager.getInstance().saveAllDocuments()
        val application = ApplicationManager.getApplication()
        application.executeOnPooledThread {
            val stored = RustTaskSettings.read(workspace, task)
            application.invokeLater({
                val dialog = RustEditTaskDialog(project, stored)
                if (dialog.showAndGet()) {
                    val settings = dialog.result()
                    application.executeOnPooledThread { writeSettings(workspace, task, settings) }
                }
            }, project.disposed)
        }
    }

    /**
     * Writes the settings of a task that were edited and shows what came of it: the parts that were made,
     * the one of the way the task is interacted with among them, are opened to be written, and the build
     * is told when a part came or went. Works with files: not for the UI thread.
     */
    internal fun writeSettings(workspace: RustWorkspace, task: String, settings: RustTaskSettings.Settings) {
        val project = workspace.project
        val available = RustTaskSettings.parts(workspace)
        val before = available.filter { RustTaskSettings.hasPart(workspace, task, it) }.toSet()
        val problems = try {
            RustTaskSettings.write(workspace, task, settings)
        } catch (e: Exception) {
            listOf("Could not save the settings of $task: ${e.message}")
        }
        for (problem in problems) {
            Messenger.publishMessage(Messenger.escape(problem), NotificationType.WARNING)
        }
        val after = available.filter { RustTaskSettings.hasPart(workspace, task, it) }.toSet()
        workspace.virtualFile(workspace.taskDirectory(task))?.let { VfsUtil.markDirtyAndRefresh(false, true, true, it) }
        // a part that was just created is there to be written
        val created = (after - before).mapNotNull { workspace.virtualFile(RustTaskSettings.partFile(workspace, task, it)) }
        if (after == before) {
            return
        }
        ApplicationManager.getApplication().invokeLater({
            for (file in created) {
                FileEditorManager.getInstance(project).openFile(file, true)
            }
            // a part is a program of the project, or a condition of the build of the task
            workspace.reloadCargo()
        }, project.disposed)
    }

    /** Edit Tests: the tests of the task in a dialog; they are files and can be edited as such too. */
    fun editTests(workspace: RustWorkspace) {
        val project = workspace.project
        val task = requireTask(workspace) ?: return
        FileDocumentManager.getInstance().saveAllDocuments()
        val application = ApplicationManager.getApplication()
        // the tests are files: read and written off the UI thread, which shows the dialog
        application.executeOnPooledThread {
            val stored = RustTaskSettings.readTests(workspace, task)
            application.invokeLater({
                val dialog = RustEditTestsDialog(project, stored)
                if (dialog.showAndGet()) {
                    val tests = dialog.result()
                    application.executeOnPooledThread {
                        try {
                            // what got to the disk while the dialog was open is not what it was about
                            RustTaskSettings.writeTests(workspace, task, tests, stored.mapNotNull { it.name })
                        } catch (e: Exception) {
                            Messenger.publishMessage("Could not save the tests of $task: ${Messenger.escape(e.message)}", NotificationType.ERROR)
                        }
                        workspace.virtualFile(workspace.taskDirectory(task))?.let { VfsUtil.markDirtyAndRefresh(true, true, true, it) }
                    }
                }
            }, project.disposed)
        }
    }

    /**
     * Stress Test: runs the task in stress mode, in which its tester generates tests from the stress part of
     * the task until one fails and keeps that one as a test. The first press creates the stress part from
     * the workspace's template and opens it to be written.
     */
    fun stressTest(workspace: RustWorkspace) {
        val project = workspace.project
        val task = requireTask(workspace) ?: return
        FileDocumentManager.getInstance().saveAllDocuments()
        // the part is a file, made under the lock of the tasks: not on the UI thread
        ApplicationManager.getApplication().executeOnPooledThread {
            val state = try {
                RustTaskSettings.prepareStress(workspace, task)
            } catch (e: Exception) {
                Messenger.publishMessage("Could not create the stress set of $task: ${Messenger.escape(e.message)}", NotificationType.ERROR)
                return@executeOnPooledThread
            }
            workspace.virtualFile(workspace.taskDirectory(task))?.let { VfsUtil.markDirtyAndRefresh(false, true, true, it) }
            val part = if (state != RustTaskSettings.Stress.NOT_WRITTEN) null
                else workspace.virtualFile(RustTaskSettings.partFile(workspace, task, RustTaskSettings.STRESS))
            ApplicationManager.getApplication().invokeLater({
                when (state) {
                    RustTaskSettings.Stress.NO_TEMPLATE ->
                        Messenger.publishMessage("The workspace has no template for the stress set of a task: " +
                            "${workspace.settings.templatesDirectory}/parts/${RustTaskSettings.STRESS}${workspace.sourceExtension}", NotificationType.WARNING)
                    RustTaskSettings.Stress.NOT_WRITTEN -> {
                        part?.let { FileEditorManager.getInstance(project).openFile(it, true) }
                        Messenger.publishMessage("Write the stress set of the task, then press Stress Test again.",
                            NotificationType.INFORMATION)
                        workspace.reloadCargo()
                    }
                    RustTaskSettings.Stress.READY -> {
                        val settings = RustSupport.configuration(project, task, true)
                        val builder = ExecutionEnvironmentBuilder.createOrNull(DefaultRunExecutor.getRunExecutorInstance(), settings)
                            ?: return@invokeLater
                        val environment = builder.build()
                        environment.putUserData(RustTaskConfiguration.STRESS, true)
                        ProgramRunnerUtil.executeConfiguration(environment, false, true)
                    }
                }
            }, project.disposed)
        }
    }

    private val ARCHIVE_ACTIONS = listOf("Skip", "Delete", "Archive", "Archive with tests")

    /** "Archive with tests" is there only for a workspace that says how a task becomes a test. */
    private fun archiveActions(workspace: RustWorkspace) =
        if (RustTasks.canArchiveWithTests(workspace)) ARCHIVE_ACTIONS else ARCHIVE_ACTIONS.dropLast(1)

    /**
     * Archives a contest: a dialog lists its tasks, and each is skipped, deleted, archived, or archived
     * together with its tests. The contest of the current task is the one shown first.
     */
    fun archive(workspace: RustWorkspace) {
        val project = workspace.project
        val current = currentTask(workspace)
        // the tasks are read from disk: not on the UI thread
        ApplicationManager.getApplication().executeOnPooledThread {
            val contests = RustTasks.contests(workspace)
            ApplicationManager.getApplication().invokeLater({
                if (contests.isEmpty()) {
                    Messenger.publishMessage("There are no tasks to archive", NotificationType.INFORMATION)
                    return@invokeLater
                }
                val initial = contests.entries.firstOrNull { current != null && current in it.value }?.key
                val chosen = ArchiveDialog.ask(project, contests.mapValues { entry -> entry.value.map { it to it } },
                    initial, archiveActions(workspace), 2) ?: return@invokeLater
                remove(workspace, chosen.map { (task, action) ->
                    task to when (action) {
                        1 -> RustTasks.Archive.DELETE
                        3 -> RustTasks.Archive.SOLUTION_AND_TESTS
                        else -> RustTasks.Archive.SOLUTION
                    }
                })
            }, project.disposed)
        }
    }

    /**
     * Restore Task: archived solutions are chosen in the archive, and each becomes a task again, with
     * its modules and, if the archive has them, its description and tests. The archive is left as it is.
     */
    fun restore(workspace: RustWorkspace) {
        val project = workspace.project
        val descriptor = com.intellij.openapi.fileChooser.FileChooserDescriptor(true, false, false, false, false, true)
            .withTitle("Restore Task").withDescription("The archived solutions to make tasks again")
            .withFileFilter { it.extension == workspace.language.extension }
        // where the archive is is looked up on the disk: not on the UI thread, which shows the chooser
        ApplicationManager.getApplication().executeOnPooledThread {
            val archive = workspace.virtualFile(workspace.archive)
            ApplicationManager.getApplication().invokeLater({
                val files = com.intellij.openapi.fileChooser.FileChooser.chooseFiles(descriptor, project, archive)
                restore(workspace, files.map { it.toNioPath() })
            }, project.disposed)
        }
    }

    internal fun restore(workspace: RustWorkspace, files: List<java.nio.file.Path>) {
        if (files.isEmpty()) {
            return
        }
        val project = workspace.project
        ApplicationManager.getApplication().executeOnPooledThread {
            val restored = ArrayList<RustTasks.Restored>()
            for (file in files) {
                try {
                    restored.add(RustTasks.restore(workspace, file))
                } catch (e: Exception) {
                    Messenger.publishMessage("Could not restore ${Messenger.escape(file.fileName.toString())}: " +
                        Messenger.escape(e.message), NotificationType.ERROR)
                }
            }
            if (restored.isEmpty()) {
                return@executeOnPooledThread
            }
            workspace.virtualFile(workspace.root.resolve("Cargo.toml"))?.let { VfsUtil.markDirtyAndRefresh(false, false, false, it) }
            val mains = restored.mapNotNull { task ->
                workspace.virtualFile(workspace.taskDirectory(task.task))?.let { VfsUtil.markDirtyAndRefresh(false, true, true, it) }
                workspace.virtualFile(workspace.mainFile(task.task))?.let { task.task to it }
            }
            ApplicationManager.getApplication().invokeLater({
                for ((task, main) in mains) {
                    RustSupport.configuration(project, task, true)
                    FileEditorManager.getInstance(project).openFile(main, true)
                }
                for (task in restored) {
                    for (notice in task.notices) {
                        Messenger.publishMessage("${task.task}: ${Messenger.escape(notice)}", NotificationType.WARNING)
                    }
                }
                val bare = restored.filter { !it.described }.map { it.task }
                if (bare.isNotEmpty()) {
                    Messenger.publishMessage("Restored without tests and settings, which were not archived: " +
                        bare.joinToString(", "), NotificationType.WARNING)
                }
                workspace.reloadCargo()
            }, project.disposed)
        }
    }

    fun delete(workspace: RustWorkspace) {
        val task = requireTask(workspace) ?: return
        val choice = Messages.showYesNoDialog(workspace.project, "Delete task $task with its tests?", "Delete Task",
            Messages.getWarningIcon())
        if (choice == Messages.YES) {
            remove(workspace, listOf(task to RustTasks.Archive.DELETE))
        }
    }

    internal fun remove(workspace: RustWorkspace, tasks: List<Pair<String, RustTasks.Archive>>) {
        if (tasks.isEmpty()) {
            return
        }
        val project = workspace.project
        FileDocumentManager.getInstance().saveAllDocuments()
        val names = tasks.map { it.first }.toSet()
        val editors = FileEditorManager.getInstance(project)
        for (file in editors.openFiles) {
            if (workspace.taskOf(file) in names) {
                editors.closeFile(file)
            }
        }
        // moving and deleting files is not for the UI thread; the run configurations go only if it worked
        ApplicationManager.getApplication().executeOnPooledThread {
            val done = ArrayList<String>()
            for ((task, mode) in tasks) {
                try {
                    // archived, whatever could not be done after that: that is told
                    for (problem in RustTasks.archive(workspace, task, mode)) {
                        Messenger.publishMessage("$task: ${Messenger.escape(problem)}", NotificationType.WARNING)
                    }
                    done.add(task)
                } catch (e: Exception) {
                    Messenger.publishMessage("Could not archive $task: ${Messenger.escape(e.message)}", NotificationType.ERROR)
                }
            }
            workspace.virtualFile(workspace.root)?.let { VfsUtil.markDirtyAndRefresh(true, true, true, it) }
            ApplicationManager.getApplication().invokeLater({
                done.forEach { RustSupport.removeConfigurations(project, it) }
                if (done.isNotEmpty()) {
                    Messenger.publishMessage(if (done.size == 1) "Task ${done[0]} is done with" else
                        "${done.size} tasks are done with", NotificationType.INFORMATION)
                }
            }, project.disposed)
        }
    }

    private class NewTaskDialog(workspace: RustWorkspace) : DialogWrapper(workspace.project) {
        val name = JBTextField(30)
        val testType = ComboBox(arrayOf("Single test", "Number of tests given", "Read until EOF"))
        val interaction = InteractionChoice(RustTaskSettings.interactions(workspace), RustTaskSettings.Interaction.NONE, "")
        val tests = JSpinner(SpinnerNumberModel(1, 0, 10, 1))

        init {
            title = "New Task"
            init()
        }

        fun testTypeId(): String = when (testType.selectedIndex) {
            1 -> "multiNumber"
            2 -> "multiEof"
            else -> "single"
        }

        override fun getPreferredFocusedComponent(): JComponent = name

        override fun doValidate(): ValidationInfo? =
            if (name.text.isBlank()) ValidationInfo("Enter the name of the task", name) else interaction.validate()

        override fun createCenterPanel(): JComponent = FormBuilder.createFormBuilder()
            .addLabeledComponent("Name:", name)
            .addLabeledComponent("Test type:", testType)
            .addLabeledComponent("Sample tests:", tests)
            .addLabeledComponent("Interactor:", interaction.choice)
            .addLabeledComponent("Its command:", interaction.command)
            .panel
    }
}
