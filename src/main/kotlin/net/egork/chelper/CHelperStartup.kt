package net.egork.chelper

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import net.egork.chelper.util.Utilities

/**
 * Activates CHelper for projects that have a chelper.properties file.
 */
class CHelperStartup : ProjectActivity {
    override suspend fun execute(project: Project) {
        ApplicationManager.getApplication().invokeLater({
            val data = ProjectData.load(project)
            if (data != null) {
                Utilities.activate(project, data)
            }
        }, project.disposed)
    }
}
