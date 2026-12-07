package net.egork.chelper

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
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
        return Class.forName(JVM).getMethod("isRelease", Project::class.java).invoke(null, project) as Boolean?
    }

    fun setRelease(project: Project, release: Boolean) {
        val workspace = RustWorkspace.of(project)
        if (workspace != null) {
            val task = RustActions.currentTask(workspace) ?: return
            RustTaskSettings.setRelease(workspace, task, release)
        } else if (Jvm.available) {
            Class.forName(JVM).getMethod("setRelease", Project::class.java, Boolean::class.javaPrimitiveType)
                .invoke(null, project, release)
        }
    }

    private const val JVM = "net.egork.chelper.actions.BuildModeSupport"
}

/** The toolbar switch for the [BuildMode] of the current task, which shows the build that is on. */
class BuildModeAction : ToggleAction(), DumbAware {
    override fun isSelected(e: AnActionEvent): Boolean = e.project?.let { BuildMode.isRelease(it) } ?: false

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        BuildMode.setRelease(e.project ?: return, state)
    }

    override fun update(e: AnActionEvent) {
        super.update(e)
        val project = e.project?.takeIf { !it.isDisposed }
        val release = project?.let { BuildMode.isRelease(it) }
        val presentation = e.presentation
        // there for a project that has tasks, usable when one of them is the current one
        presentation.isVisible = project != null && (release != null || RustWorkspace.of(project) != null)
        presentation.isEnabled = release != null
        // the name of the build is on the button itself: an icon alone does not say which one is on
        presentation.putClientProperty(ActionUtil.SHOW_TEXT_IN_TOOLBAR, true)
        if (release == true) {
            presentation.icon = RELEASE
            presentation.text = "Release"
            presentation.description = "The task is run as the judge runs it: optimized, without extra checks. Click for the debug build."
        } else {
            presentation.icon = DEBUG
            presentation.text = "Debug"
            presentation.description = "The task is run with the checks that help find a bug. Click for the release build."
        }
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    companion object {
        private val RELEASE: Icon = AllIcons.Actions.Compile
        private val DEBUG: Icon = AllIcons.Actions.StartDebugger
    }
}
