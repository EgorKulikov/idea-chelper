package net.egork.chelper.actions;

import com.intellij.execution.ProgramRunnerUtil;
import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.VirtualFile;
import net.egork.chelper.codegeneration.CodeGenerationUtilities;
import net.egork.chelper.configurations.TaskConfiguration;
import net.egork.chelper.task.Task;
import net.egork.chelper.util.FileUtilities;
import net.egork.chelper.util.Messenger;
import net.egork.chelper.util.TaskUtilities;
import net.egork.chelper.util.Utilities;
import org.jetbrains.annotations.NotNull;

/**
 * Stress testing: the task's generator makes tests one at a time and the solution runs on each until the
 * verdict is not OK; the failing test is added to the task. The first use creates the generator.
 */
public class StressTestAction extends CHelperAction {
    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        final Project project = e.getProject();
        if (project == null || !Utilities.isEligible(project)) {
            return;
        }
        RunnerAndConfigurationSettings selected = RunManager.getInstance(project).getSelectedConfiguration();
        if (selected == null || !(selected.getConfiguration() instanceof TaskConfiguration)) {
            Messenger.publishMessage("Select a task to stress test", NotificationType.WARNING);
            return;
        }
        TaskConfiguration configuration = (TaskConfiguration) selected.getConfiguration();
        Task task = configuration.loadConfiguration();
        if (task == null || task.location == null) {
            return;
        }
        VirtualFile generator = task.generator == null ? null : FileUtilities.getFileByFQN(task.generator, project);
        if (generator == null) {
            createGenerator(project, configuration, task);
            return;
        }
        ExecutionEnvironmentBuilder builder =
                ExecutionEnvironmentBuilder.createOrNull(DefaultRunExecutor.getRunExecutorInstance(), selected);
        if (builder == null) {
            return;
        }
        ExecutionEnvironment environment = builder.build();
        environment.putUserData(TaskConfiguration.STRESS, Boolean.TRUE);
        ProgramRunnerUtil.executeConfiguration(environment, false, true);
    }

    private void createGenerator(Project project, TaskConfiguration configuration, Task task) {
        String name = Messages.showInputDialog(project, "The task has no test generator yet. Class name:",
                "Stress Test", null, Utilities.getSimpleName(task.taskClass) + "Generator", null);
        if (name == null) {
            return;
        }
        name = name.trim();
        if (!FileUtilities.isValidClassName(name)) {
            Messenger.publishMessage("'" + name + "' is not a valid class name", NotificationType.ERROR);
            return;
        }
        VirtualFile directory = FileUtilities.getFile(project, task.location);
        if (directory == null) {
            return;
        }
        String fileName = name + Utilities.getData(project).sourceExtension();
        VirtualFile file = directory.findChild(fileName);
        if (file == null) {
            String source = CodeGenerationUtilities.createGeneratorStub(task.location, name, project);
            file = FileUtilities.writeTextFile(directory, fileName, source);
        }
        String aPackage = FileUtilities.getPackage(FileUtilities.getPsiDirectory(project, task.location));
        configuration.setConfiguration(task.setGenerator(aPackage == null || aPackage.isEmpty() ? name : aPackage + "." + name));
        if (file != null) {
            FileEditorManager.getInstance(project).openFile(file, true);
        }
        Messenger.publishMessage("Fill in " + fileName + " and press Stress Test again", NotificationType.INFORMATION);
    }
}
