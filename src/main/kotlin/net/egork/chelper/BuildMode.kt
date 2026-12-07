package net.egork.chelper

import com.intellij.icons.AllIcons
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader
import net.egork.chelper.rust.RustWorkspace
import java.io.File
import javax.swing.Icon

/**
 * How tasks are run: in the debug build, with the checks that help find a bug, or in the release build, as
 * the judge runs them.
 *
 * Rust: `cargo run` or `cargo run --release`. Java and Kotlin: with assertions on and, for a Java task that
 * asks for it, integer overflow detection; or with neither.
 *
 * It is a choice of the moment, kept with the project in the IDE and not in chelper.properties.
 */
object BuildMode {
    private const val KEY = "chelper.release"

    @JvmStatic
    fun isRelease(project: Project): Boolean = PropertiesComponent.getInstance(project).getBoolean(KEY, false)

    @JvmStatic
    fun setRelease(project: Project, release: Boolean) = PropertiesComponent.getInstance(project).setValue(KEY, release)
}

/** The toolbar switch for [BuildMode], which shows the build that is on. */
class BuildModeAction : ToggleAction(), DumbAware {
    override fun isSelected(e: AnActionEvent): Boolean = e.project?.let { BuildMode.isRelease(it) } ?: false

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        BuildMode.setRelease(e.project ?: return, state)
    }

    override fun update(e: AnActionEvent) {
        super.update(e)
        val project = e.project?.takeIf { !it.isDisposed }
        val presentation = e.presentation
        // the name of the build is on the button itself: an icon alone does not say which one is on
        presentation.putClientProperty(ActionUtil.SHOW_TEXT_IN_TOOLBAR, true)
        presentation.isEnabledAndVisible = project != null && (RustWorkspace.of(project) != null ||
            Jvm.available && project.basePath?.let { File(it, "chelper.properties").isFile } == true)
        if (project != null && BuildMode.isRelease(project)) {
            presentation.icon = ON
            presentation.text = "Release"
            presentation.description = "Tasks are run as the judge runs them: optimized, without extra checks. Click for the debug build."
        } else {
            presentation.icon = OFF
            presentation.text = "Debug"
            presentation.description = "Tasks are run with the checks that help find a bug. Click for the release build."
        }
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    companion object {
        private val ON: Icon = AllIcons.Actions.Lightning
        private val OFF: Icon = IconLoader.getDisabledIcon(AllIcons.Actions.Lightning)
    }
}
