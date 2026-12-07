package net.egork.chelper.actions;

import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.openapi.project.Project;
import net.egork.chelper.configurations.TaskConfiguration;
import net.egork.chelper.task.Task;

/**
 * The debug or release build of the selected Java or Kotlin task, for the toolbar switch (see BuildMode).
 */
public class BuildModeSupport {
    private static TaskConfiguration selected(Project project) {
        RunnerAndConfigurationSettings settings = RunManager.getInstance(project).getSelectedConfiguration();
        return settings != null && settings.getConfiguration() instanceof TaskConfiguration
                ? (TaskConfiguration) settings.getConfiguration() : null;
    }

    /**
     * @return whether the selected task is run in the release build; null if no task is selected
     */
    public static Boolean isRelease(Project project) {
        TaskConfiguration configuration = selected(project);
        Task task = configuration == null ? null : configuration.getConfiguration();
        return task == null ? null : task.release;
    }

    public static void setRelease(Project project, boolean release) {
        TaskConfiguration configuration = selected(project);
        if (configuration == null) {
            return;
        }
        // the task as its files have it now, with the one setting changed
        Task task = configuration.loadConfiguration();
        if (task != null) {
            configuration.setConfiguration(task.setRelease(release));
        }
    }
}
