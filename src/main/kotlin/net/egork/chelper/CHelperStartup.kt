package net.egork.chelper

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.Key
import net.egork.chelper.rust.RustSupport
import net.egork.chelper.rust.RustWorkspace

/**
 * Activates CHelper for Rust projects and for projects that have a chelper.properties file.
 */
class CHelperStartup : ProjectActivity {
    override suspend fun execute(project: Project) {
        project.putUserData(ASKED, System.nanoTime())
        activate(project)
    }

    companion object {
        private val ASKED = Key.create<Long>("chelper.activation.asked")

        /** How long after one look at a project that is not activated the next one is taken. */
        private const val AGAIN = 5_000_000_000L

        /**
         * Looks at a project that is not activated once more, if the last look was a while ago. The look
         * when the project opens can be too early: the files of a project inside WSL are not always there
         * yet, and a plugin installed into a running IDE is given no project that is open already. It is
         * the toolbar that asks, whenever it is shown. Called on any thread; the work is done elsewhere.
         */
        fun ensure(project: Project) {
            val now = System.nanoTime()
            val asked = project.getUserData(ASKED)
            if (project.isDisposed || (asked != null && now - asked < AGAIN)) {
                return
            }
            project.putUserData(ASKED, now)
            ApplicationManager.getApplication().executeOnPooledThread { activate(project) }
        }

        private fun activate(project: Project) {
            if (project.isDisposed) {
                return
            }
            // looks at the files of the project, so not on the UI thread
            val rust = RustWorkspace.of(project) != null
            ApplicationManager.getApplication().invokeLater({
                if (rust) {
                    RustSupport.activate(project)
                } else {
                    Jvm.activate(project)
                }
            }, project.disposed)
        }
    }
}
