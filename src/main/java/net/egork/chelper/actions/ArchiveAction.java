package net.egork.chelper.actions;

import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.RunManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiElement;
import com.intellij.psi.search.GlobalSearchScope;
import net.egork.chelper.codegeneration.CodeGenerationUtilities;
import net.egork.chelper.configurations.TaskConfiguration;
import net.egork.chelper.task.Task;
import net.egork.chelper.util.FileUtilities;
import net.egork.chelper.util.Messenger;
import net.egork.chelper.util.TaskUtilities;
import net.egork.chelper.util.Utilities;

import java.io.IOException;
import java.util.List;

/**
 * @author Egor Kulikov (kulikov@devexperts.com)
 */
public class ArchiveAction extends CHelperAction {
    public void actionPerformed(AnActionEvent e) {
        if (!Utilities.isEligible(e.getDataContext())) {
            return;
        }
        final Project project = Utilities.getProject(e.getDataContext());
        final RunManager manager = RunManager.getInstance(project);
        RunnerAndConfigurationSettings selectedConfiguration =
                manager.getSelectedConfiguration();
        if (selectedConfiguration == null || !Utilities.isSupported(selectedConfiguration.getConfiguration())) {
            Messenger.publishMessage("Configuration not selected or selected configuration not supported",
                    NotificationType.ERROR);
            return;
        }
        final RunConfiguration configuration = selectedConfiguration.getConfiguration();
        if (configuration instanceof TaskConfiguration) {
            final Task task = ((TaskConfiguration) configuration).getConfiguration();
            String archiveDir = Utilities.getData(project).archiveDirectory;
            String dateAndContest = getDateAndContest(task);
            final VirtualFile directory = FileUtilities.createDirectoryIfMissing(project, archiveDir + "/" + dateAndContest);
            if (directory == null) {
                Messenger.publishMessage("Cannot create directory '" + archiveDir + "/" + dateAndContest + "' in archive",
                        NotificationType.ERROR);
                return;
            }
            if (!TaskUtilities.isKotlinTask(project, task) && !TaskUtilities.hasOwnDirectory(task)) {
                CodeGenerationUtilities.createUnitTest(task, project);
            }
            ApplicationManager.getApplication().runWriteAction(new Runnable() {
                public void run() {
                    try {
                        if (TaskUtilities.hasOwnDirectory(task)) {
                            VirtualFile taskDirectory = FileUtilities.getFile(project, task.location);
                            if (taskDirectory != null) {
                                VirtualFile existing = directory.findChild(taskDirectory.getName());
                                if (existing != null) {
                                    existing.delete(this);
                                }
                                VfsUtil.copy(this, taskDirectory, directory);
                                taskDirectory.delete(this);
                            }
                            manager.removeConfiguration(manager.getSelectedConfiguration());
                            setOtherConfiguration(manager, task);
                            Messenger.publishMessage("Configuration '" + configuration.getName() + "' successfully archived",
                                    NotificationType.INFORMATION);
                            return;
                        }
                        VirtualFile mainFile = FileUtilities.getFileByFQN(task.taskClass, project);
                        if (mainFile != null) {
                            VfsUtil.copyFile(this, mainFile, directory);
                            mainFile.delete(this);
                        }
                        PsiElement checker = JavaPsiFacade.getInstance(project).findClass(task.checkerClass, GlobalSearchScope.allScope(project));
                        VirtualFile checkerFile = checker == null ? null : checker.getContainingFile() == null ? null : checker.getContainingFile().getVirtualFile();
                        if (checkerFile != null && mainFile != null && checkerFile.getParent().equals(mainFile.getParent())) {
                            VfsUtil.copyFile(this, checkerFile, directory);
                            checkerFile.delete(this);
                        }
                        PsiElement interactor = task.interactor == null ? null : JavaPsiFacade.getInstance(project).findClass(task.interactor, GlobalSearchScope.allScope(project));
                        VirtualFile interactorFile = interactor == null ? null : interactor.getContainingFile() == null ? null : interactor.getContainingFile().getVirtualFile();
                        if (interactorFile != null && mainFile != null && interactorFile.getParent().equals(mainFile.getParent())) {
                            VfsUtil.copyFile(this, interactorFile, directory);
                            interactorFile.delete(this);
                        }
                        for (String testClass : TaskUtilities.testAndGeneratorClasses(task)) {
                            VirtualFile testFile = FileUtilities.getFileByFQN(testClass, project);
                            if (testFile != null) {
                                VfsUtil.copyFile(this, testFile, directory);
                                testFile.delete(this);
                            }
                        }
                        VirtualFile taskFile = FileUtilities.getFile(project, TaskUtilities.getTaskFileLocation(task.location, task.name));
                        if (taskFile != null) {
                            VfsUtil.copyFile(this, taskFile, directory);
                            taskFile.delete(this);
                        }
                        manager.removeConfiguration(manager.getSelectedConfiguration());
                        setOtherConfiguration(manager, task);
                        Messenger.publishMessage("Configuration '" + configuration.getName() + "' successfully archived",
                                NotificationType.INFORMATION);
                    } catch (IOException e) {
                        Messenger.publishMessage("Error archiving configuration '" + configuration.getName() +
                                "' caused by " + e.getMessage(), NotificationType.ERROR);
                        Messenger.publishMessage("Configuration not deleted", NotificationType.WARNING);
                    }
                }
            });
        }
    }


    private String getDateAndContest(Task task) {
        String yearAndMonth = task.date.trim();
        int position = yearAndMonth.indexOf('.');
        if (position != -1) {
            position = yearAndMonth.indexOf('.', position + 1);
        }
        if (position != -1) {
            yearAndMonth = yearAndMonth.substring(0, position);
        }
        if (yearAndMonth.length() == 0) {
            return TaskUtilities.canonize(task.contestName.length() == 0 ? "unsorted" : task.contestName);
        }
        return TaskUtilities.canonize(yearAndMonth) + "/" + TaskUtilities.canonize(task.date + " - " + (task.contestName.length() == 0 ? "unsorted" : task.contestName));
    }

    public static void setOtherConfiguration(RunManager manager, Task task) {
        List<RunnerAndConfigurationSettings> allSettings = manager.getAllSettings();
        for (RunnerAndConfigurationSettings settings : allSettings) {
            if (settings.getConfiguration() instanceof TaskConfiguration) {
                Task other = ((TaskConfiguration) settings.getConfiguration()).getConfiguration();
                if (other == null || !task.contestName.equals(other.contestName)) {
                    continue;
                }
                manager.setSelectedConfiguration(settings);
                return;
            }
        }
        for (RunnerAndConfigurationSettings settings : allSettings) {
            if (settings.getConfiguration() instanceof TaskConfiguration) {
                manager.setSelectedConfiguration(settings);
                return;
            }
        }
    }

}
