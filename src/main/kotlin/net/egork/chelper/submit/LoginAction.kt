package net.egork.chelper.submit

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import net.egork.chelper.rust.RustActions
import net.egork.chelper.rust.RustSettings
import net.egork.chelper.rust.RustTasks
import net.egork.chelper.rust.RustWorkspace
import java.io.File
import java.util.Properties

/**
 * Log In to a Judge: has the submitter log in to a judge now, ahead of a contest, and not at the first
 * submission, where there is least time for it. Some judges keep a session for a short time only. The
 * login is the submitter's (`submitter login <judge>`) and is shown among the submissions, where it
 * asks what it has to. For every kind of project: the submitter is the one of chelper.properties.
 */
class LoginAction : AnAction() {
    override fun update(e: AnActionEvent) {
        val project = e.project
        e.presentation.isEnabledAndVisible = project != null && !project.isDisposed &&
            (RustWorkspace.of(project) != null || settingsFile(project)?.isFile == true)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val application = ApplicationManager.getApplication()
        // the task that is open is asked for here; its description and the settings are files, read elsewhere
        val workspace = RustWorkspace.of(project)
        val task = workspace?.let { RustActions.currentTask(it) }
        application.executeOnPooledThread {
            val url = if (workspace != null && task != null) {
                RustTasks.load(workspace, task)?.get("url")?.takeIf { it.isJsonPrimitive }?.asString
            } else {
                null
            }
            val judges = ordered(Judge.of(url))
            val submitter = workspace?.settings?.submitterCommand ?: submitterOf(settingsFile(project))
            application.invokeLater({
                JBPopupFactory.getInstance().createPopupChooserBuilder(judges)
                    .setTitle("Log In to a Judge")
                    .setNamerForFiltering { it.title }
                    .setItemChosenCallback { judge ->
                        // the submitter is a program that is started: not on the UI thread
                        application.executeOnPooledThread { login(project, submitter, judge) }
                    }
                    .createPopup().showCenteredInCurrentWindow(project)
            }, project.disposed)
        }
    }

    companion object {
        private fun settingsFile(project: Project): File? = project.basePath?.let { File(it, RustSettings.FILE) }

        /** The judges to choose from, the one of the task that is open first. */
        internal fun ordered(first: Judge?): List<Judge> =
            if (first == null) Judge.ALL else listOf(first) + Judge.ALL.filter { it !== first }

        /** The submitterCommand of a settings file, the tool by its name where there is none. */
        internal fun submitterOf(settings: File?): String {
            val properties = Properties()
            try {
                settings?.takeIf { it.isFile }?.reader(Charsets.UTF_8)?.use { properties.load(it) }
            } catch (ignored: Exception) {
                // settings that cannot be read name no submitter
            }
            return properties.getProperty("submitterCommand", "").trim().ifEmpty { "submitter" }
        }

        /**
         * Starts the login: `<submitter> login <judge>` in the directory of the project, where the submitter
         * keeps its sessions, on the machine of the IDE, and told that what it has to ask it can ask the IDE.
         */
        internal fun login(project: Project, submitter: String, judge: Judge) {
            val command = Submissions.loginCommand(submitter, judge)
            val asks = mapOf(Submissions.EVENTS_VARIABLE to Submissions.EVENTS)
            val workspace = RustWorkspace.of(project)
            val line = if (workspace != null) workspace.localCommandLine(command, asks) else
                com.intellij.execution.configurations.GeneralCommandLine(Submissions.onThisMachine(command))
                    .withCharset(Charsets.UTF_8).withEnvironment(asks).withWorkDirectory(project.basePath)
            Submissions.of(project).login(judge, line)
        }
    }
}
