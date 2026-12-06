package net.egork.chelper.actions;

import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.RunManager;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.WindowManager;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiElement;
import com.intellij.psi.search.GlobalSearchScope;
import net.egork.chelper.configurations.TaskConfiguration;
import com.intellij.notification.NotificationType;
import net.egork.chelper.util.Messenger;
import net.egork.chelper.task.Task;
import net.egork.chelper.util.FileUtilities;
import net.egork.chelper.util.TaskUtilities;
import net.egork.chelper.util.Utilities;

import javax.swing.*;
import java.io.IOException;

/**
 * @author Egor Kulikov (kulikov@devexperts.com)
 */
public class DeleteTaskAction extends CHelperAction {
    public void actionPerformed(AnActionEvent e) {
        if (!Utilities.isEligible(e.getDataContext())) {
            return;
        }
        final Project project = Utilities.getProject(e.getDataContext());
        final RunManager manager = RunManager.getInstance(project);
        RunnerAndConfigurationSettings selectedConfiguration =
                manager.getSelectedConfiguration();
        if (selectedConfiguration == null) {
            return;
        }
        RunConfiguration configuration = selectedConfiguration.getConfiguration();
        int result = JOptionPane.showConfirmDialog(WindowManager.getInstance().getFrame(project), "Are you sure you want to delete current configuration?",
                "Delete Task", JOptionPane.OK_CANCEL_OPTION);
        if (result != JOptionPane.OK_OPTION) {
            return;
        }
        if (configuration instanceof TaskConfiguration) {
            Task task = ((TaskConfiguration) configuration).getConfiguration();
            if (delete(project, selectedConfiguration)) {
                ArchiveAction.setOtherConfiguration(manager, task);
            }
        }
    }

    /**
     * Deletes the task of a run configuration with everything that belongs to it, and the configuration.
     *
     * @return whether it worked
     */
    public static boolean delete(final Project project, final RunnerAndConfigurationSettings settings) {
        if (!(settings.getConfiguration() instanceof TaskConfiguration)) {
            return false;
        }
        final RunManager manager = RunManager.getInstance(project);
        final Task task = ((TaskConfiguration) settings.getConfiguration()).getConfiguration();
        final boolean[] done = new boolean[1];
        ApplicationManager.getApplication().runWriteAction(new Runnable() {
            public void run() {
                try {
                    if (TaskUtilities.ownsItsDirectory(project, task)) {
                        VirtualFile taskDirectory = FileUtilities.getFile(project, task.location);
                        if (taskDirectory != null) {
                            taskDirectory.delete(this);
                        }
                        manager.removeConfiguration(settings);
                        done[0] = true;
                        return;
                    }
                    PsiElement main = JavaPsiFacade.getInstance(project).findClass(task.taskClass, GlobalSearchScope.allScope(project));
                    VirtualFile mainFile = main == null ? null : main.getContainingFile() == null ? null : main.getContainingFile().getVirtualFile();
                    if (mainFile != null) {
                        mainFile.delete(this);
                    }
                    PsiElement checker = JavaPsiFacade.getInstance(project).findClass(task.checkerClass, GlobalSearchScope.allScope(project));
                    VirtualFile checkerFile = checker == null ? null : checker.getContainingFile() == null ? null : checker.getContainingFile().getVirtualFile();
                    if (checkerFile != null && mainFile != null && checkerFile.getParent().equals(mainFile.getParent())) {
                        checkerFile.delete(this);
                    }
                    PsiElement interactor = task.interactor == null ? null : JavaPsiFacade.getInstance(project).findClass(task.interactor, GlobalSearchScope.allScope(project));
                    VirtualFile interactorFile = interactor == null ? null : interactor.getContainingFile() == null ? null : interactor.getContainingFile().getVirtualFile();
                    if (interactorFile != null && mainFile != null && interactorFile.getParent().equals(mainFile.getParent())) {
                        interactorFile.delete(this);
                    }
                    for (String testClass : TaskUtilities.testAndGeneratorClasses(task)) {
                        PsiElement test = JavaPsiFacade.getInstance(project).findClass(testClass, GlobalSearchScope.allScope(project));
                        VirtualFile testFile = test == null ? null : test.getContainingFile() == null ? null : test.getContainingFile().getVirtualFile();
                        if (testFile != null) {
                            testFile.delete(this);
                        }
                    }
                    VirtualFile taskFile = FileUtilities.getFile(project, TaskUtilities.getTaskFileLocation(task.location, task.name));
                    if (taskFile != null) {
                        taskFile.delete(this);
                    }
                    manager.removeConfiguration(settings);
                    done[0] = true;
                } catch (IOException e) {
                    Messenger.publishMessage("Could not delete task " + Messenger.escape(task.name) + ": " + Messenger.escape(e.getMessage()),
                            NotificationType.ERROR);
                }
            }
        });
        return done[0];
    }
}
