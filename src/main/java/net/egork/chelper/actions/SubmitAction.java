package net.egork.chelper.actions;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.filters.TextConsoleBuilderFactory;
import com.intellij.execution.process.ColoredProcessHandler;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.execution.ui.RunContentDescriptor;
import com.intellij.execution.ui.RunContentManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import net.egork.chelper.ProjectData;
import net.egork.chelper.configurations.TaskConfiguration;
import net.egork.chelper.task.Task;
import net.egork.chelper.util.FileUtilities;
import net.egork.chelper.util.Messenger;
import net.egork.chelper.util.TaskUtilities;
import net.egork.chelper.util.Utilities;
import org.jetbrains.annotations.NotNull;

import java.nio.charset.StandardCharsets;

/**
 * Builds the single-file solution of the selected task and hands it to the "submitter" command line tool
 * (https://github.com/EgorKulikov/submitter), showing its output, including the verdict, in the Run window.
 */
public class SubmitAction extends CHelperAction {
    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        final Project project = e.getProject();
        if (project == null || !Utilities.isEligible(project)) {
            return;
        }
        RunnerAndConfigurationSettings selected = RunManager.getInstance(project).getSelectedConfiguration();
        if (selected == null || !(selected.getConfiguration() instanceof TaskConfiguration)) {
            Messenger.publishMessage("Select a task to submit", NotificationType.WARNING);
            return;
        }
        TaskConfiguration configuration = (TaskConfiguration) selected.getConfiguration();
        Task task = configuration.getConfiguration();
        if (task == null) {
            return;
        }
        if (task.url == null || task.url.isEmpty()) {
            String url = Messages.showInputDialog(project, "The task has no URL yet. Problem page:", "Submit Solution",
                    null);
            if (url == null || url.trim().isEmpty()) {
                return;
            }
            task = task.setUrl(url.trim());
            configuration.setConfiguration(task);
        }
        TaskUtilities.createSourceFile(task, project);
        ProjectData data = Utilities.getData(project);
        VirtualFile source = null;
        for (String extension : TaskUtilities.SOURCE_EXTENSIONS) {
            if (source == null) {
                source = FileUtilities.getFile(project, data.outputDirectory + "/" + task.mainClass + extension);
            }
        }
        if (source == null) {
            Messenger.publishMessage("The submission file was not generated", NotificationType.ERROR);
            return;
        }
        String language = "kt".equals(source.getExtension()) ? data.kotlinSubmitLanguage : data.javaSubmitLanguage;
        GeneralCommandLine commandLine = new GeneralCommandLine(data.submitterCommand, task.url, language,
                VfsUtilCore.virtualToIoFile(source).getPath())
                .withWorkDirectory(project.getBasePath())
                .withCharset(StandardCharsets.UTF_8);
        try {
            ProcessHandler handler = new ColoredProcessHandler(commandLine);
            ConsoleView console = TextConsoleBuilderFactory.getInstance().createBuilder(project).getConsole();
            console.attachToProcess(handler);
            RunContentDescriptor descriptor = new RunContentDescriptor(console, handler, console.getComponent(),
                    "Submit " + task.name);
            RunContentManager.getInstance(project).showRunContent(DefaultRunExecutor.getRunExecutorInstance(), descriptor);
            handler.startNotify();
        } catch (ExecutionException ex) {
            Messenger.publishMessage("Could not start '" + data.submitterCommand + "': " + ex.getMessage() +
                    ". Install it from https://github.com/EgorKulikov/submitter or set submitterCommand in " +
                    "chelper.properties", NotificationType.ERROR);
        }
    }
}
