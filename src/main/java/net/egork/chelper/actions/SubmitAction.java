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
import net.egork.chelper.submit.Submissions;
import net.egork.chelper.task.Task;
import net.egork.chelper.util.FileUtilities;
import net.egork.chelper.util.Messenger;
import net.egork.chelper.util.TaskUtilities;
import net.egork.chelper.util.Utilities;
import org.jetbrains.annotations.NotNull;

import java.nio.charset.StandardCharsets;

/**
 * Builds the single-file solution of the selected task and hands it to the "submitter" command line tool
 * (https://github.com/EgorKulikov/submitter); the submission shows up in the Submissions tool window.
 */
public class SubmitAction extends CHelperAction {
    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        final Project project = e.getProject();
        if (project == null || !Utilities.isEligible(project)) {
            return;
        }
        if (!Submissions.mayStart(project, "Nothing was submitted")) {
            return;
        }
        RunnerAndConfigurationSettings selected = RunManager.getInstance(project).getSelectedConfiguration();
        if (selected == null || !(selected.getConfiguration() instanceof TaskConfiguration)) {
            Messenger.publishMessage("Select a task to submit", NotificationType.WARNING);
            return;
        }
        TaskConfiguration configuration = (TaskConfiguration) selected.getConfiguration();
        Task task = configuration.loadConfiguration();
        if (task == null) {
            return;
        }
        // an address is stored and handed on without the white space around it
        String address = net.egork.chelper.submit.Web.address(task.url);
        if (address == null) {
            String url = Messages.showInputDialog(project, "The task has no URL yet. Problem page:", "Submit Solution",
                    null);
            if (url == null || url.trim().isEmpty()) {
                return;
            }
            address = net.egork.chelper.submit.Web.address(url);
            if (address == null) {
                Messenger.publishMessage("Not a web address: " + Messenger.escape(url.trim()), NotificationType.ERROR);
                return;
            }
            task = task.setUrl(address);
            configuration.setConfiguration(task);
        } else if (!address.equals(task.url)) {
            task = task.setUrl(address);
        }
        if (!TaskUtilities.createSourceFile(task, project)) {
            Messenger.publishMessage("The submission file was not built, nothing was submitted", NotificationType.ERROR);
            return;
        }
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
        if (!net.egork.chelper.submit.Web.submitterKnows(task.url)) {
            // as for the other languages: what the submitter does not submit to is left to the user
            String text = FileUtilities.readTextFile(source);
            java.awt.datatransfer.StringSelection selection = new java.awt.datatransfer.StringSelection(text == null ? "" : text);
            java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().setContents(selection, selection);
            // the name of a task comes from the browser, and the message is HTML
            Messenger.publishMessage("The submitter tool does not support this site; the submission of " +
                    Messenger.escape(task.name) + " was copied to the clipboard", NotificationType.WARNING);
            return;
        }
        String language = "kt".equals(source.getExtension()) ? data.kotlinSubmitLanguage : data.javaSubmitLanguage;
        // the address came from the browser and becomes an argument of a command: as for the other
        // languages, it is refused where a shell on the way (wsl) would read part of it as its own
        String refusal = net.egork.chelper.submit.Web.submitterRefusal(
                com.intellij.util.execution.ParametersListUtil.parse(data.submitterCommand), task.url);
        if (refusal != null) {
            Messenger.publishMessage(Messenger.escape(refusal), NotificationType.ERROR);
            return;
        }
        final GeneralCommandLine commandLine = submitterCommandLine(project.getBasePath(), data.submitterCommand, task.url,
                language, VfsUtilCore.virtualToIoFile(source).getPath());
        final Task submitted = task;
        // the submitter is a program that is started: not on the UI thread
        com.intellij.openapi.application.ApplicationManager.getApplication().executeOnPooledThread(
                () -> Submissions.Companion.of(project).submit(submitted.name, submitted.url, commandLine));
    }

    /**
     * How the submitter is run for a submission: {@code <submitter> <address of the problem> <language> <file>}
     * in the directory of the project, told that what it has to ask it can ask the IDE. The submitter is a
     * command line, see {@link Submissions#command}: the three follow what it is split into.
     */
    public static GeneralCommandLine submitterCommandLine(String directory, String submitter, String url, String language,
                                                          String file) {
        java.util.List<String> command = new java.util.ArrayList<>(Submissions.command(submitter));
        command.add(url);
        command.add(language);
        command.add(file);
        return new GeneralCommandLine(Submissions.Companion.onThisMachine(command))
                .withWorkDirectory(directory)
                .withCharset(StandardCharsets.UTF_8)
                .withEnvironment(Submissions.environment(Submissions.command(submitter)));
    }
}
