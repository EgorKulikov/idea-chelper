package net.egork.chelper

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import net.egork.chelper.rust.RustSupport
import net.egork.chelper.rust.RustWorkspace

/**
 * Activates CHelper for rust-competitive-helper workspaces and for projects that have a
 * chelper.properties file.
 */
class CHelperStartup : ProjectActivity {
    override suspend fun execute(project: Project) {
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
