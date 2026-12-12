package net.egork.chelper

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.actionSystem.Toggleable
import com.intellij.notification.NotificationType
import net.egork.chelper.util.Messenger
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import net.egork.chelper.rust.RustActions
import net.egork.chelper.rust.RustTaskSettings
import net.egork.chelper.rust.RustWorkspace
import javax.swing.Icon

/**
 * How a task is run: in the debug build, with the checks that help find a bug, or in the release build, as
 * the judge runs it. It is a setting of the task, kept in its task.json and also found in its settings.
 *
 * Rust: `cargo run` or `cargo run --release`. Java and Kotlin: with assertions on and, for a Java task that
 * asks for it, integer overflow detection; or with neither.
 */
object BuildMode {
    /** Whether the current task is run in the release build; null if there is no current task. */
    fun isRelease(project: Project): Boolean? {
        val workspace = RustWorkspace.of(project)
        if (workspace != null) {
            val task = RustActions.currentTask(workspace) ?: return null
            return RustTaskSettings.isRelease(workspace, task)
        }
        if (!Jvm.available) {
            return null
        }
        return try {
            Class.forName(JVM).getMethod("isRelease", Project::class.java).invoke(null, project) as Boolean?
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Switches the build of the current task. For a task of a project with its tools in it that is a
     * change of its task.json, under the lock of the tasks: not for the UI thread, see [BuildModeAction].
     *
     * @return what went wrong, if the build could not be switched
     */
    fun setRelease(project: Project, release: Boolean): String? {
        return try {
            val workspace = RustWorkspace.of(project)
            if (workspace != null) {
                val task = RustActions.currentTask(workspace) ?: return null
                RustTaskSettings.setRelease(workspace, task, release)
            } else if (Jvm.available) {
                Class.forName(JVM).getMethod("setRelease", Project::class.java, Boolean::class.javaPrimitiveType)
                    .invoke(null, project, release)
            }
            null
        } catch (e: java.lang.reflect.InvocationTargetException) {
            e.targetException.message ?: e.targetException.toString()
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
    }

    private const val JVM = "net.egork.chelper.actions.BuildModeSupport"
}

/** The toolbar switch for the [BuildMode] of the current task, which shows the build that is on. */
class BuildModeAction : ToggleAction(), DumbAware {
    override fun isSelected(e: AnActionEvent): Boolean = e.project?.let { BuildMode.isRelease(it) } ?: false

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        val project = e.project ?: return
        val workspace = RustWorkspace.of(project)
        if (workspace == null) {
            // a Java or Kotlin task: its settings are the IDE's
            val problem = BuildMode.setRelease(project, state) ?: return
            Messenger.publishMessage("Could not switch the build: ${Messenger.escape(problem)}", NotificationType.ERROR)
            return
        }
        // the task that is the current one now; its description is a file, written off the UI thread
        val task = RustActions.currentTask(workspace) ?: return
        com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread {
            try {
                RustTaskSettings.setRelease(workspace, task, state)
            } catch (e: Exception) {
                Messenger.publishMessage("Could not switch the build: ${Messenger.escape(e.message ?: e.toString())}",
                    NotificationType.ERROR)
            }
            // the button shows the build that is on
            com.intellij.ide.ActivityTracker.getInstance().inc()
        }
    }

    override fun update(e: AnActionEvent) {
        // the build is asked for once: for a Rust task it is read from its task.json
        val project = e.project?.takeIf { !it.isDisposed }
        val release = project?.let { BuildMode.isRelease(it) }
        val presentation = e.presentation
        Toggleable.setSelected(presentation, release == true)
        // there for a project that has tasks, usable when one of them is the current one
        presentation.isVisible = project != null && (release != null || RustWorkspace.of(project) != null)
        presentation.isEnabled = release != null
        // the name of the build is on the button itself: an icon alone does not say which one is on
        presentation.putClientProperty(ActionUtil.SHOW_TEXT_IN_TOOLBAR, true)
        if (release == true) {
            presentation.icon = RELEASE
            presentation.text = "Release Build"
            presentation.description = "The task is run as the judge runs it: optimized, without extra checks. Click for the debug build."
        } else {
            presentation.icon = DEBUG
            presentation.text = "Debug Build"
            presentation.description = "The task is run with the checks that help find a bug. Click for the release build."
        }
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    companion object {
        // neither is the icon of starting the debugger: the switch is about how the task is built
        private val RELEASE: Icon = AllIcons.Actions.Lightning
        private val DEBUG: Icon = AllIcons.Actions.Compile
    }
}
