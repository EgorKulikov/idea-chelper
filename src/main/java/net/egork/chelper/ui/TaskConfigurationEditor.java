package net.egork.chelper.ui;

import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.options.SettingsEditor;
import net.egork.chelper.configurations.TaskConfiguration;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.awt.*;

/**
 * @author Egor Kulikov (kulikov@devexperts.com)
 */
public class TaskConfigurationEditor extends SettingsEditor<TaskConfiguration> {
    private TaskConfiguration taskConfiguration;
    private JPanel wrapper;
    private TaskConfigurationPanel taskConfigurationPanel;

    public TaskConfigurationEditor(TaskConfiguration taskConfiguration) {
        this.taskConfiguration = taskConfiguration;
        applyTask();
    }

    /** The task as its files have it, or as last read if they cannot be read. */
    private net.egork.chelper.task.Task currentTask() {
        net.egork.chelper.task.Task loaded = taskConfiguration.loadConfiguration();
        return loaded != null ? loaded : taskConfiguration.getConfiguration();
    }

    private void applyTask() {
        taskConfigurationPanel = new TaskConfigurationPanel(currentTask(), false, taskConfiguration.getProject(), null, null);
        if (wrapper == null) {
            wrapper = new JPanel(new BorderLayout());
        }
        wrapper.add(taskConfigurationPanel, BorderLayout.CENTER);
    }

    @Override
    protected void resetEditorFrom(TaskConfiguration s) {
        taskConfiguration = s;
        applyTask();
    }

    @Override
    protected void applyEditorTo(TaskConfiguration s) throws ConfigurationException {
        String problem = taskConfigurationPanel.problem();
        if (problem != null) {
            throw new ConfigurationException(problem + " is not given");
        }
        s.setConfiguration(taskConfigurationPanel.getTask());
    }

    @NotNull
    @Override
    protected JComponent createEditor() {
        applyTask();
        return wrapper;
    }

    @Override
    protected void disposeEditor() {
    }
}
