package net.egork.chelper;

import com.intellij.openapi.project.Project;
import net.egork.chelper.util.Utilities;

/**
 * Activates the Java/Kotlin side of CHelper for projects that have a chelper.properties file. Called by
 * name, see Jvm in Dispatch.kt.
 */
public final class JvmStartup {
    private JvmStartup() {
    }

    public static void activate(Project project) {
        ProjectData data = ProjectData.load(project);
        if (data != null) {
            Utilities.activate(project, data);
        }
    }
}
