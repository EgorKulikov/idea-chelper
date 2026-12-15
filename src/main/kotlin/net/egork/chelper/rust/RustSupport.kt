package net.egork.chelper.rust

import com.google.gson.JsonObject
import com.intellij.execution.RunManager
import com.intellij.execution.RunManagerListener
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.WindowManager
import net.egork.chelper.CHelperProjectService
import net.egork.chelper.TaskListener
import net.egork.chelper.util.Messenger
import java.awt.Frame

/** What CHelper runs for a project that is a rust-competitive-helper workspace. */
object RustSupport {
    fun activate(project: Project) {
        val service = project.getService(CHelperProjectService::class.java)
        if (!service.markActivated()) {
            return
        }
        Switcher(project).install(service)
        // a project set up by an earlier version keeps the tester and the templates of that version
        if (!ApplicationManager.getApplication().isUnitTestMode) {
            RustActions.updateFiles(project, false)
        }
        TaskListener.of(project).install { body ->
            // Competitive Companion puts a line saying "json" before the task
            val start = body.indexOf('{')
            if (start != -1) {
                // creating the crate takes a while; the listener goes back to listening
                ApplicationManager.getApplication().executeOnPooledThread { receive(project, body.substring(start)) }
            }
        }
    }

    private fun receive(project: Project, json: String) {
        val workspace = RustWorkspace.of(project) ?: return
        val task = try {
            RustTasks.parse(json)
        } catch (e: Exception) {
            Messenger.publishMessage("Unable to parse the task sent by the browser", NotificationType.WARNING)
            return
        }
        createAndOpen(workspace, task)
        ApplicationManager.getApplication().invokeLater({
            val frame = WindowManager.getInstance().getFrame(project)
            if (frame != null && frame.state == Frame.ICONIFIED) {
                frame.state = Frame.NORMAL
            }
        }, project.disposed)
    }

    /**
     * Creates the crate, then opens its source and selects its configuration. Works with files: call it
     * off the UI thread.
     */
    fun createAndOpen(workspace: RustWorkspace, task: JsonObject, interaction: RustTaskSettings.Interaction? = null,
                      command: String = "") {
        val project = workspace.project
        val created = try {
            RustTasks.create(workspace, task, interaction, command)
        } catch (e: Exception) {
            Messenger.publishMessage("Could not create the task: ${Messenger.escape(e.message)}", NotificationType.ERROR)
            return
        }
        // the task is there; what could not be done about its interactor is for the user to see to
        for (problem in created.problems) {
            Messenger.publishMessage(Messenger.escape(problem), NotificationType.WARNING)
        }
        // the disk is looked at here, off the UI thread; the UI thread only opens what was found
        workspace.virtualFile(workspace.root.resolve(workspace.language.manifest))?.let { VfsUtil.markDirtyAndRefresh(true, false, false, it) }
        workspace.virtualFile(workspace.taskDirectory(created.task))?.let { VfsUtil.markDirtyAndRefresh(true, true, true, it) }
        val file = workspace.virtualFile(workspace.mainFile(created.task))
        if (file == null) {
            Messenger.publishMessage("Task ${created.task} was created but its source was not found",
                NotificationType.ERROR)
            return
        }
        ApplicationManager.getApplication().invokeLater({
            configuration(project, created.task, true)
            if (created.existed) {
                FileEditorManager.getInstance(project).openFile(file, true)
            } else {
                OpenFileDescriptor(project, file, created.line - 1, created.column - 1).navigate(true)
                // a new task is a new program of the CMake project, and a new crate of the Cargo workspace:
                // until the IDE has read the project again it takes the file for one outside of it, with
                // no completion and no errors shown (a Python project has nothing to read again)
                workspace.reloadCargo()
            }
        }, project.disposed)
    }

    /** The run configuration of a task, created if needed. */
    fun configuration(project: Project, task: String, select: Boolean): RunnerAndConfigurationSettings {
        val manager = RunManager.getInstance(project)
        var settings = find(project, task)
        if (settings == null) {
            settings = manager.createConfiguration(task, RustTaskConfigurationType.instance().factory)
            (settings.configuration as RustTaskConfiguration).taskName = task
            manager.addConfiguration(settings)
        }
        if (select && manager.selectedConfiguration != settings) {
            manager.selectedConfiguration = settings
        }
        return settings
    }

    fun find(project: Project, task: String): RunnerAndConfigurationSettings? =
        RunManager.getInstance(project).allSettings.firstOrNull {
            val configuration = it.configuration
            configuration is RustTaskConfiguration && configuration.taskName == task && configuration.tests == null
        }

    /** Removes every run configuration of a task that is gone. */
    fun removeConfigurations(project: Project, task: String) {
        val manager = RunManager.getInstance(project)
        for (settings in manager.allSettings) {
            val configuration = settings.configuration
            if (configuration is RustTaskConfiguration && configuration.taskName == task) {
                manager.removeConfiguration(settings)
            }
        }
    }

    /** Keeps the selected run configuration and the open task in step with each other. */
    private class Switcher(private val project: Project) {
        private var busy = false

        fun install(parent: Disposable) {
            val connection = project.messageBus.connect(parent)
            connection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, object : FileEditorManagerListener {
                override fun fileOpened(source: FileEditorManager, file: VirtualFile) = selectTask(file)

                override fun selectionChanged(event: FileEditorManagerEvent) = selectTask(event.newFile)
            })
            connection.subscribe(RunManagerListener.TOPIC, object : RunManagerListener {
                override fun runConfigurationSelected(settings: RunnerAndConfigurationSettings?) = openTask(settings)

                // a configuration that was applied: what its editor changed about the task is saved
                override fun runConfigurationChanged(settings: RunnerAndConfigurationSettings) = saveTask(settings)

                override fun runConfigurationAdded(settings: RunnerAndConfigurationSettings) = saveTask(settings)

                private fun saveTask(settings: RunnerAndConfigurationSettings) {
                    (settings.configuration as? RustTaskConfiguration)?.saveEdited()
                }
            })
        }

        private fun selectTask(file: VirtualFile?) {
            val workspace = RustWorkspace.of(project) ?: return
            val task = file?.let { workspace.taskOf(it) } ?: return
            ApplicationManager.getApplication().invokeLater({
                if (!busy && workspace.isKnownTask(task)) {
                    busy = true
                    try {
                        configuration(project, task, true)
                    } finally {
                        busy = false
                    }
                }
            }, project.disposed)
        }

        private fun openTask(settings: RunnerAndConfigurationSettings?) {
            val configuration = settings?.configuration as? RustTaskConfiguration ?: return
            if (busy || configuration.tests != null) {
                return
            }
            val workspace = RustWorkspace.of(project) ?: return
            ApplicationManager.getApplication().invokeLater({
                if (busy) {
                    return@invokeLater
                }
                // any file of the task counts as the task being open
                val current = FileEditorManager.getInstance(project).selectedFiles.firstOrNull()
                if (current != null && workspace.taskOf(current) == configuration.taskName) {
                    return@invokeLater
                }
                val file = workspace.knownFile(workspace.mainFile(configuration.taskName)) ?: return@invokeLater
                busy = true
                try {
                    FileEditorManager.getInstance(project).openFile(file, true)
                } finally {
                    busy = false
                }
            }, project.disposed)
        }
    }
}
