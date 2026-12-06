package net.egork.chelper.rust

import com.intellij.execution.RunManager
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.execution.process.ColoredProcessHandler
import com.intellij.execution.ui.RunContentDescriptor
import com.intellij.execution.ui.RunContentManager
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
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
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
        if (selected is RustTaskConfiguration && workspace.hasTask(selected.taskName)) {
            return selected.taskName
        }
        val file = FileEditorManager.getInstance(project).selectedFiles.firstOrNull() ?: return null
        return workspace.taskOf(file)?.takeIf { workspace.hasTask(it) }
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
     * Builds the task, which makes its build script write the submission to main/src/main.rs, and then
     * continues on the UI thread.
     */
    private fun build(workspace: RustWorkspace, task: String, then: () -> Unit) {
        val project = workspace.project
        FileDocumentManager.getInstance().saveAllDocuments()
        ProgressManager.getInstance().run(object : Task.Backgroundable(project, "Building $task", true) {
            override fun run(indicator: ProgressIndicator) {
                val output = try {
                    CapturingProcessHandler(workspace.commandLine(listOf("cargo", "build", "--package", task)))
                        .runProcessWithProgressIndicator(indicator)
                } catch (e: Exception) {
                    Messenger.publishMessage("Could not run cargo: ${e.message}", NotificationType.ERROR)
                    return
                }
                if (output.isCancelled) {
                    return
                }
                if (output.exitCode != 0) {
                    val tail = output.stderr.trim().lines().takeLast(15).joinToString("<br>")
                    Messenger.publishMessage("Building $task failed:<br>$tail", NotificationType.ERROR)
                    return
                }
                workspace.virtualFile(workspace.root.resolve("main"))?.let { VfsUtil.markDirtyAndRefresh(false, true, true, it) }
                ApplicationManager.getApplication().invokeLater(then, project.disposed)
            }
        })
    }

    private fun copyToClipboard(workspace: RustWorkspace): Boolean {
        val content = RustWorkspace.readOrNull(workspace.submissionFile) ?: return false
        val selection = StringSelection(content)
        Toolkit.getDefaultToolkit().systemClipboard.setContents(selection, selection)
        return true
    }

    fun copySource(workspace: RustWorkspace) {
        val task = requireTask(workspace) ?: return
        build(workspace, task) {
            if (copyToClipboard(workspace)) {
                Messenger.publishMessage("Submission of $task copied to the clipboard", NotificationType.INFORMATION)
            } else {
                Messenger.publishMessage("main/src/main.rs was not generated", NotificationType.ERROR)
            }
        }
    }

    /** "https://contest.yandex.com/..." gives "yandex". */
    fun site(url: String): String {
        val host = Regex("https?://(?:www\\.)?([^/]+)").find(url)?.groupValues?.get(1) ?: return ""
        return host.split('.').lastOrNull { it !in TOP_LEVEL } ?: ""
    }

    fun submit(workspace: RustWorkspace) {
        val project = workspace.project
        val task = requireTask(workspace) ?: return
        val description = RustTasks.load(workspace, task)
        var url = description?.get("url")?.takeIf { !it.isJsonNull }?.asString ?: ""
        if (url.isEmpty()) {
            url = Messages.showInputDialog(project, "The task has no URL yet. Problem page:", "Submit Solution", null)
                ?.trim() ?: ""
            if (url.isEmpty()) {
                return
            }
            if (description != null) {
                description.addProperty("url", url)
                RustTasks.save(workspace, task, description)
            }
        }
        build(workspace, task) {
            if (site(url) !in SUBMITTER_SITES) {
                copyToClipboard(workspace)
                Messenger.publishMessage("The submitter tool does not support this site; the submission of $task " +
                    "was copied to the clipboard", NotificationType.WARNING)
                return@build
            }
            try {
                val handler = ColoredProcessHandler(
                    workspace.commandLine(listOf("submitter", url, "rust", "main/src/main.rs")))
                val console = TextConsoleBuilderFactory.getInstance().createBuilder(project).console
                console.attachToProcess(handler)
                val descriptor = RunContentDescriptor(console, handler, console.component, "Submit $task")
                RunContentManager.getInstance(project)
                    .showRunContent(DefaultRunExecutor.getRunExecutorInstance(), descriptor)
                handler.startNotify()
            } catch (e: Exception) {
                Messenger.publishMessage("Could not start submitter: ${e.message}. Install it from " +
                    "https://github.com/EgorKulikov/submitter", NotificationType.ERROR)
            }
        }
    }

    fun archive(workspace: RustWorkspace) {
        val task = requireTask(workspace) ?: return
        val choice = Messages.showDialog(workspace.project, "Archive task $task?", "Archive Task",
            arrayOf("Archive", "Archive with Tests", "Cancel"), 0, Messages.getQuestionIcon())
        when (choice) {
            0 -> remove(workspace, task, RustTasks.Archive.SOLUTION)
            1 -> remove(workspace, task, RustTasks.Archive.SOLUTION_AND_TESTS)
        }
    }

    fun delete(workspace: RustWorkspace) {
        val task = requireTask(workspace) ?: return
        val choice = Messages.showYesNoDialog(workspace.project, "Delete task $task with its tests?", "Delete Task",
            Messages.getWarningIcon())
        if (choice == Messages.YES) {
            remove(workspace, task, RustTasks.Archive.DELETE)
        }
    }

    private fun remove(workspace: RustWorkspace, task: String, mode: RustTasks.Archive) {
        val project = workspace.project
        FileDocumentManager.getInstance().saveAllDocuments()
        val editors = FileEditorManager.getInstance(project)
        for (file in editors.openFiles) {
            if (workspace.taskOf(file) == task) {
                editors.closeFile(file)
            }
        }
        try {
            RustTasks.archive(workspace, task, mode)
        } catch (e: Exception) {
            Messenger.publishMessage("Could not archive $task: ${e.message}", NotificationType.ERROR)
        }
        RustSupport.removeConfigurations(project, task)
        workspace.virtualFile(workspace.root)?.let { VfsUtil.markDirtyAndRefresh(true, true, true, it) }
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
