package net.egork.chelper

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.project.Project
import net.egork.chelper.rust.RustActions
import net.egork.chelper.rust.RustWorkspace

/**
 * The Java and Kotlin side of the plugin needs the Java plugin, which is not there in every IDE
 * (RustRover). Nothing outside this object touches those classes directly.
 */
object Jvm {
    val available: Boolean by lazy {
        try {
            Class.forName("com.intellij.psi.PsiJavaFile", false, Jvm::class.java.classLoader)
            true
        } catch (e: Throwable) {
            false
        }
    }

    fun activate(project: Project) {
        if (available) {
            Class.forName("net.egork.chelper.JvmStartup").getMethod("activate", Project::class.java)
                .invoke(null, project)
        }
    }

    fun action(className: String): AnAction? =
        if (available) Class.forName(className).getDeclaredConstructor().newInstance() as AnAction else null
}

/**
 * An action that exists for both kinds of project: in a Rust workspace it does the Rust thing, otherwise
 * it hands over to the Java/Kotlin action.
 */
abstract class DispatchAction(private val jvmClass: String) : AnAction() {
    private val jvm: AnAction? by lazy { Jvm.action(jvmClass) }

    protected abstract fun rust(workspace: RustWorkspace)

    override fun update(e: AnActionEvent) {
        val project = e.project
        when {
            project == null -> e.presentation.isEnabledAndVisible = false
            RustWorkspace.of(project) != null -> e.presentation.isEnabledAndVisible = true
            jvm != null -> ActionUtil.updateAction(jvm!!, e)
            else -> e.presentation.isEnabledAndVisible = false
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val workspace = RustWorkspace.of(e.project)
        if (workspace != null) {
            rust(workspace)
        } else {
            jvm?.let { ActionUtil.performAction(it, e) }
        }
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
}

/**
 * Edit CHelper Project Settings. For a project that is not set up yet this is how it becomes a CHelper
 * project, of Rust or of Java and Kotlin.
 */
class EditProjectDispatch : DispatchAction("net.egork.chelper.actions.EditProjectProperties") {
    override fun rust(workspace: RustWorkspace) = RustActions.editSettings(workspace.project)

    /**
     * A project that is not set up yet gets the settings of a Rust or C++ project where there is nothing
     * else to set up, an empty project included; next to Java, if it is a cargo or CMake project with no
     * chelper.properties to say otherwise.
     */
    private fun toBecomeRust(project: Project?): Boolean =
        project != null && RustWorkspace.of(project) == null &&
            (!Jvm.available || (RustWorkspace.hasManifest(project) && !RustWorkspace.hasSettingsFile(project)))

    override fun update(e: AnActionEvent) {
        if (toBecomeRust(e.project)) {
            e.presentation.isEnabledAndVisible = true
        } else {
            super.update(e)
        }
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project
        if (project != null && toBecomeRust(project)) {
            RustActions.editSettings(project)
        } else {
            super.actionPerformed(e)
        }
    }
}

class NewTaskDispatch : DispatchAction("net.egork.chelper.actions.NewTaskDefaultAction") {
    override fun rust(workspace: RustWorkspace) = RustActions.newTask(workspace)
}

class CopySourceDispatch : DispatchAction("net.egork.chelper.actions.CopyAction") {
    override fun rust(workspace: RustWorkspace) = RustActions.copySource(workspace)
}

class SubmitDispatch : DispatchAction("net.egork.chelper.actions.SubmitAction") {
    override fun rust(workspace: RustWorkspace) = RustActions.submit(workspace)
}

class ArchiveDispatch : DispatchAction("net.egork.chelper.actions.ArchiveAction") {
    override fun rust(workspace: RustWorkspace) = RustActions.archive(workspace)
}

class DeleteTaskDispatch : DispatchAction("net.egork.chelper.actions.DeleteTaskAction") {
    override fun rust(workspace: RustWorkspace) = RustActions.delete(workspace)
}

class RestoreDispatch : DispatchAction("net.egork.chelper.actions.UnarchiveTaskAction") {
    override fun rust(workspace: RustWorkspace) = RustActions.restore(workspace)
}

class EditTestsDispatch : DispatchAction("net.egork.chelper.actions.EditTestsAction") {
    override fun rust(workspace: RustWorkspace) = RustActions.editTests(workspace)
}

class EditTaskDispatch : DispatchAction("net.egork.chelper.actions.EditTask") {
    override fun rust(workspace: RustWorkspace) = RustActions.editTask(workspace)
}

class StressTestDispatch : DispatchAction("net.egork.chelper.actions.StressTestAction") {
    override fun rust(workspace: RustWorkspace) = RustActions.stressTest(workspace)
}

/**
 * Update Project Files: for a project of Rust, C++ or Python, whose tester and templates are files of the
 * project that a newer plugin does not replace by itself.
 */
class UpdateProjectFilesAction : AnAction() {
    override fun update(e: AnActionEvent) {
        val project = e.project
        e.presentation.isEnabledAndVisible = project != null && RustWorkspace.of(project) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        RustActions.updateFiles(e.project ?: return, true)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
}
