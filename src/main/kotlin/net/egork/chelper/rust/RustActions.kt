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
    /** Sites the submitter tool knows; for the rest the submission is copied to the clipboard. */
    private val SUBMITTER_SITES = setOf("codeforces", "codechef", "ucup", "eolymp", "toph", "yandex", "uoj", "kattis",
        "atcoder", "luogu", "kep", "repovive", "yosupo", "doj", "samcoding")
    private val TOP_LEVEL = setOf("com", "org", "net", "co", "ac", "me", "ca", "cn", "ru", "jp", "uz", "kr")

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
        val dialog = NewTaskDialog(workspace.project)
        if (!dialog.showAndGet()) {
            return
        }
        val task = RustTasks.manualTask(dialog.name.text.trim(), dialog.testTypeId(), dialog.interactive.isSelected,
            dialog.tests.value as Int)
        ApplicationManager.getApplication().executeOnPooledThread { RustSupport.createAndOpen(workspace, task) }
    }

    /**
     * Builds the task, which makes its build script write the submission to main/src/main.rs, and hands
     * that submission on. Every task writes to the same file, so building and reading it happen under one
     * lock, and what is handed on is the text itself: a later build cannot change what gets submitted.
     * The continuation runs on a background thread.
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
                val source = try {
                    indicator.text = "Building $task"
                    val output = try {
                        CapturingProcessHandler(workspace.commandLine(listOf("cargo", "build", "--package", task)))
                            .runProcessWithProgressIndicator(indicator)
                    } catch (e: Exception) {
                        Messenger.publishMessage("Could not run cargo: ${Messenger.escape(e.message)}", NotificationType.ERROR)
                        return
                    }
                    if (output.isCancelled) {
                        return
                    }
                    if (output.exitCode != 0) {
                        val tail = StringUtil.escapeXmlEntities(output.stderr.trim().lines().takeLast(15).joinToString("\n"))
                        Messenger.publishMessage("Building $task failed:<br>" + tail.replace("\n", "<br>"),
                            NotificationType.ERROR)
                        return
                    }
                    RustWorkspace.readOrNull(workspace.submissionFile)
                } finally {
                    workspace.buildLock.unlock()
                }
                workspace.virtualFile(workspace.submissionFile)?.let { VfsUtil.markDirtyAndRefresh(true, true, true, it) }
                if (source == null) {
                    Messenger.publishMessage("main/src/main.rs was not generated", NotificationType.ERROR)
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
        val holder = workspace.root.resolve("target").resolve("chelper")
        Files.createDirectories(holder)
        val now = System.currentTimeMillis()
        Files.newDirectoryStream(holder).use { old ->
            for (directory in old) {
                val time = directory.fileName.toString().toLongOrNull() ?: continue
                if (now - time > 24 * 60 * 60 * 1000L) {
                    try {
                        Files.deleteIfExists(directory.resolve("main.rs"))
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
        Files.writeString(directory.resolve("main.rs"), source)
        return "target/chelper/$time/main.rs"
    }

    /** "https://contest.yandex.com/..." gives "yandex". */
    fun site(url: String): String {
        val host = Web.host(url) ?: return ""
        return host.removePrefix("www.").split('.').lastOrNull { it !in TOP_LEVEL } ?: ""
    }

    fun submit(workspace: RustWorkspace) {
        val project = workspace.project
        val task = requireTask(workspace) ?: return
        val description = RustTasks.load(workspace, task)
        var url = description?.get("url")?.takeIf { !it.isJsonNull }?.asString ?: ""
        val name = description?.get("name")?.takeIf { !it.isJsonNull }?.asString ?: ""
        if (!Web.isWebAddress(url)) {
            url = Messages.showInputDialog(project, "The task has no URL yet. Problem page:", "Submit Solution", null)
                ?.trim() ?: ""
            if (url.isEmpty()) {
                return
            }
            if (!Web.isWebAddress(url)) {
                Messenger.publishMessage("Not a web address: $url", NotificationType.ERROR)
                return
            }
            if (description != null) {
                description.addProperty("url", url)
                RustTasks.save(workspace, task, description)
            }
        }
        build(workspace, task) { source ->
            if (site(url) !in SUBMITTER_SITES) {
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
                Messenger.publishMessage("Could not write the submission file: ${e.message}", NotificationType.ERROR)
                return@build
            }
            Submissions.of(project).submit(name.ifEmpty { task }, url, workspace.commandLine(
                listOf(workspace.settings.submitterCommand, url, workspace.settings.rustSubmitLanguage, file), mapOf("SUBMITTER_EVENTS" to "1")))
        }
    }

    /** Edit CHelper Project Settings: where things are in the project; makes a cargo project a Rust project. */
    fun editSettings(project: Project) {
        val before = RustWorkspace.of(project)
        val dialog = RustSettingsDialog(project, before?.settings ?: RustSettings())
        if (dialog.showAndGet()) {
            try {
                RustWorkspace.configure(project, dialog.result())
                if (before == null && RustWorkspace.of(project) != null) {
                    RustSupport.activate(project)
                }
                project.basePath?.let { com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByPath("$it/${RustSettings.FILE}") }
            } catch (e: Exception) {
                Messenger.publishMessage("Could not save the project settings: ${e.message}", NotificationType.ERROR)
            }
        }
    }

    /** Edit Task: the description of the task, and the parts it may get. */
    fun editTask(workspace: RustWorkspace) {
        val project = workspace.project
        val task = requireTask(workspace) ?: return
        FileDocumentManager.getInstance().saveAllDocuments()
        val dialog = RustEditTaskDialog(project, RustTaskSettings.read(workspace, task))
        if (!dialog.showAndGet()) {
            return
        }
        val settings = dialog.result()
        val problems = try {
            RustTaskSettings.write(workspace, task, settings)
        } catch (e: Exception) {
            listOf("Could not save the task: ${e.message}")
        }
        for (problem in problems) {
            Messenger.publishMessage(Messenger.escape(problem), NotificationType.WARNING)
        }
        workspace.virtualFile(workspace.taskDirectory(task))?.let { VfsUtil.markDirtyAndRefresh(false, true, true, it) }
        // a part that was just created is there to be written
        for (part in settings.create) {
            workspace.virtualFile(RustTaskSettings.partFile(workspace, task, part))?.let {
                FileEditorManager.getInstance(project).openFile(it, true)
            }
        }
    }

    /** Edit Tests: the tests of the task in a dialog; they are files and can be edited as such too. */
    fun editTests(workspace: RustWorkspace) {
        val project = workspace.project
        val task = requireTask(workspace) ?: return
        FileDocumentManager.getInstance().saveAllDocuments()
        val dialog = RustEditTestsDialog(project, RustTaskSettings.readTests(workspace, task))
        if (!dialog.showAndGet()) {
            return
        }
        try {
            RustTaskSettings.writeTests(workspace, task, dialog.result())
        } catch (e: Exception) {
            Messenger.publishMessage("Could not save the tests: ${Messenger.escape(e.message)}", NotificationType.ERROR)
        }
        workspace.virtualFile(workspace.taskDirectory(task))?.let { VfsUtil.markDirtyAndRefresh(true, true, true, it) }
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
        val state = try {
            RustTaskSettings.prepareStress(workspace, task)
        } catch (e: Exception) {
            Messenger.publishMessage("Could not prepare tester.rs: ${Messenger.escape(e.message)}", NotificationType.ERROR)
            return
        }
        workspace.virtualFile(workspace.taskDirectory(task))?.let { VfsUtil.markDirtyAndRefresh(false, true, true, it) }
        when (state) {
            RustTaskSettings.Stress.NO_TEMPLATE ->
                Messenger.publishMessage("The workspace has no template for the stress set of a task: " +
                    "${workspace.settings.templatesDirectory}/parts/${RustTaskSettings.STRESS}.rs", NotificationType.WARNING)
            RustTaskSettings.Stress.NOT_WRITTEN -> {
                workspace.virtualFile(RustTaskSettings.partFile(workspace, task, RustTaskSettings.STRESS))?.let {
                    FileEditorManager.getInstance(project).openFile(it, true)
                }
                Messenger.publishMessage("Write the stress set of the task, then press Stress Test again.",
                    NotificationType.INFORMATION)
            }
            RustTaskSettings.Stress.READY -> {
                val settings = RustSupport.configuration(project, task, true)
                val builder = ExecutionEnvironmentBuilder.createOrNull(DefaultRunExecutor.getRunExecutorInstance(), settings)
                    ?: return
                val environment = builder.build()
                environment.putUserData(RustTaskConfiguration.STRESS, true)
                ProgramRunnerUtil.executeConfiguration(environment, false, true)
            }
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
                    RustTasks.archive(workspace, task, mode)
                    done.add(task)
                } catch (e: Exception) {
                    Messenger.publishMessage("Could not archive $task: ${e.message}", NotificationType.ERROR)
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

    private class NewTaskDialog(project: Project) : DialogWrapper(project) {
        val name = JBTextField(30)
        val testType = ComboBox(arrayOf("Single test", "Number of tests given", "Read until EOF"))
        val interactive = JBCheckBox("Interactive")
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
            if (name.text.isBlank()) ValidationInfo("Enter the name of the task", name) else null

        override fun createCenterPanel(): JComponent = FormBuilder.createFormBuilder()
            .addLabeledComponent("Name:", name)
            .addLabeledComponent("Test type:", testType)
            .addLabeledComponent("Sample tests:", tests)
            .addComponent(interactive)
            .panel
    }
}

/**
 * Toolbar switch between running Rust tasks optimized (`cargo run --release`) and not. It is a choice of the
 * moment, kept with the project in the IDE, not in chelper.properties. Debugging always takes the
 * unoptimized build.
 */
class RustReleaseAction : com.intellij.openapi.actionSystem.ToggleAction(), com.intellij.openapi.project.DumbAware {
    override fun isSelected(e: com.intellij.openapi.actionSystem.AnActionEvent): Boolean = e.project?.let { isRelease(it) } ?: false

    override fun setSelected(e: com.intellij.openapi.actionSystem.AnActionEvent, state: Boolean) {
        com.intellij.ide.util.PropertiesComponent.getInstance(e.project ?: return).setValue(KEY, state)
    }

    override fun update(e: com.intellij.openapi.actionSystem.AnActionEvent) {
        super.update(e)
        val project = e.project?.takeIf { !it.isDisposed }
        val presentation = e.presentation
        presentation.isEnabledAndVisible = project != null && RustWorkspace.of(project) != null
        if (project != null && isRelease(project)) {
            presentation.icon = ON
            presentation.text = "Rust Build: Release"
            presentation.description = "Tasks are run optimized (cargo run --release). Click for the debug build."
        } else {
            presentation.icon = OFF
            presentation.text = "Rust Build: Debug"
            presentation.description = "Tasks are run unoptimized, with overflow checks. Click for the release build."
        }
    }

    override fun getActionUpdateThread() = com.intellij.openapi.actionSystem.ActionUpdateThread.BGT

    companion object {
        private const val KEY = "chelper.rust.release"
        private val ON: javax.swing.Icon = com.intellij.icons.AllIcons.Actions.Lightning
        private val OFF: javax.swing.Icon = com.intellij.openapi.util.IconLoader.getDisabledIcon(com.intellij.icons.AllIcons.Actions.Lightning)

        fun isRelease(project: Project): Boolean = com.intellij.ide.util.PropertiesComponent.getInstance(project).getBoolean(KEY, false)

        fun setRelease(project: Project, release: Boolean) = com.intellij.ide.util.PropertiesComponent.getInstance(project).setValue(KEY, release)
    }
}
