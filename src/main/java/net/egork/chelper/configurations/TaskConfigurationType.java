package net.egork.chelper.configurations;

import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.IconLoader;
import net.egork.chelper.util.Utilities;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;

/**
 * @author Egor Kulikov (kulikov@devexperts.com)
 */
public class TaskConfigurationType implements ConfigurationType {
    private static final Icon ICON = IconLoader.getIcon("/icons/taskIcon.png", TaskConfigurationType.class);
    private final ConfigurationFactory factory;

    public TaskConfigurationType() {
        factory = new ConfigurationFactory(this) {
            @NotNull
            @Override
            public String getId() {
                // the id is stored in workspace files of existing projects
                return "Task";
            }

            @NotNull
            @Override
            public RunConfiguration createTemplateConfiguration(@NotNull Project project) {
                return new TaskConfiguration("Task", project, Utilities.getDefaultTask(), this);
            }
        };
    }

    @NotNull
    public String getDisplayName() {
        return "Task";
    }

    public String getConfigurationTypeDescription() {
        return "CHelper Task";
    }

    public Icon getIcon() {
        return ICON;
    }

    @NotNull
    public String getId() {
        return "Task";
    }

    public ConfigurationFactory[] getConfigurationFactories() {
        return new ConfigurationFactory[]{factory};
    }
}
