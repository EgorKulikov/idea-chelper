package net.egork.chelper.submit

import com.intellij.execution.RunManager
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.notification.NotificationType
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
import net.egork.chelper.util.Messenger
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
            (RustWorkspace.of(project) != null || jvmSubmitter(project) != null)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        if (!Submissions.mayStart(project, "Nothing was started")) {
            return
        }
        val application = ApplicationManager.getApplication()
        // The files of the project are read off the UI thread; which task is open is asked on it
        application.executeOnPooledThread {
            if (project.isDisposed) {
                return@executeOnPooledThread
            }
            val workspace = RustWorkspace.of(project)
            val submitter = workspace?.settings?.submitterCommand ?: jvmSubmitter(project) ?: submitterOf(settingsFile(project))
            application.invokeLater({
                val task = workspace?.let { RustActions.currentTask(it) }
                val selected = if (workspace == null) selectedTaskUrl(project) else null
                application.executeOnPooledThread {
                    val url = if (workspace != null && task != null) {
                        RustTasks.load(workspace, task)?.get("url")?.takeIf { it.isJsonPrimitive }?.asString
                    } else {
                        selected
                    }
                    val judges = ordered(Judge.of(url))
                    application.invokeLater({ choose(project, submitter, judges) }, project.disposed)
                }
            }, project.disposed)
        }
    }

    private fun choose(project: Project, submitter: String, judges: List<Judge>) {
        JBPopupFactory.getInstance().createPopupChooserBuilder(judges)
            .setTitle("Log In to a Judge")
            // what is started, said before it is: it is given the answers
            .setAdText("Runs: " + Submissions.command(submitter).joinToString(" ") + " login <judge>")
            .setNamerForFiltering { it.title }
            .setItemChosenCallback { judge ->
                // the submitter is a program that is started: not on the UI thread
                ApplicationManager.getApplication().executeOnPooledThread { login(project, submitter, judge) }
            }
            .createPopup().showCenteredInCurrentWindow(project)
    }

    companion object {
        private fun settingsFile(project: Project): File? = project.basePath?.let { File(it, RustSettings.FILE) }

        /**
         * The submitter of a Java and Kotlin project, as a submission has it: of the settings the plugin
         * holds for the project, which need the Java plugin and so are asked for by their names. Null
         * where the project is none.
         */
        internal fun jvmSubmitter(project: Project): String? = try {
            if (!net.egork.chelper.Jvm.available) {
                null
            } else {
                val data = Class.forName("net.egork.chelper.util.Utilities").getMethod("getData", Project::class.java).invoke(null, project)
                data?.javaClass?.getField("submitterCommand")?.get(data) as? String
            }
        } catch (e: Exception) {
            null
        }

        /** The judges to choose from, the one of the task that is open first. */
        internal fun ordered(first: Judge?): List<Judge> =
            if (first == null) Judge.ALL else listOf(first) + Judge.ALL.filter { it !== first }

        /**
         * The address of the Java or Kotlin task whose run configuration is selected, if one is. Those
         * classes need the Java plugin, which is not in every IDE, so they are not named here: the
         * configuration is asked for its task, and the task for its address, by their names.
         */
        internal fun selectedTaskUrl(project: Project): String? = try {
            val configuration = RunManager.getInstance(project).selectedConfiguration?.configuration
            if (configuration?.javaClass?.name == "net.egork.chelper.configurations.TaskConfiguration") {
                val task = configuration.javaClass.getMethod("getConfiguration").invoke(configuration)
                task?.javaClass?.getField("url")?.get(task) as? String
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }

        /**
         * The submitterCommand of a settings file, the tool by its name where there is none. Read as the
         * settings of a project are everywhere else, see ProjectData and RustSettings.
         */
        internal fun submitterOf(settings: File?): String {
            val properties = Properties()
            try {
                settings?.takeIf { it.isFile }?.inputStream()?.use { properties.load(it) }
            } catch (ignored: Exception) {
                // settings that cannot be read name no submitter
            }
            return properties.getProperty("submitterCommand", "").trim().ifEmpty { "submitter" }
        }

        /**
         * How the submitter is run for a login: `<submitter> login <judge>` in the directory of the
         * project, where the submitter keeps its sessions, on the machine of the IDE, and told that what
         * it has to ask it can ask the IDE.
         */
        internal fun commandLine(directory: String?, submitter: String, judge: Judge): GeneralCommandLine {
            val command = Submissions.loginCommand(submitter, judge)
            return GeneralCommandLine(Submissions.onThisMachine(command))
                .withCharset(Charsets.UTF_8)
                .withEnvironment(Submissions.environment(command))
                .withWorkDirectory(directory)
        }

        /** Starts the login, unless the project has gone meanwhile. */
        internal fun login(project: Project, submitter: String, judge: Judge) {
            if (project.isDisposed) {
                return
            }
            // the root of a workspace is that of its project, also where the project is inside WSL
            val directory = RustWorkspace.of(project)?.rootPath ?: project.basePath
            if (Submissions.sessionsAreTracked(directory)) {
                Messenger.publishMessage("The submitter keeps its sessions in ${Submissions.SESSIONS}, in the directory of " +
                    "the project, and git does not ignore that file there: whoever has it is logged in as you. Add it to " +
                    ".gitignore", NotificationType.WARNING)
            }
            Submissions.of(project).login(judge, commandLine(directory, submitter, judge))
        }
    }
}
