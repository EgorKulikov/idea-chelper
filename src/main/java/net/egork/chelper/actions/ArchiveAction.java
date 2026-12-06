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
import net.egork.chelper.ArchiveDialog;
import net.egork.chelper.codegeneration.CodeGenerationUtilities;
import net.egork.chelper.configurations.TaskConfiguration;
import net.egork.chelper.task.Task;
import net.egork.chelper.util.FileUtilities;
import net.egork.chelper.util.Messenger;
import net.egork.chelper.util.TaskUtilities;
import net.egork.chelper.util.Utilities;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * @author Egor Kulikov (kulikov@devexperts.com)
 */
public class ArchiveAction extends CHelperAction {
    private static final List<String> ACTIONS = java.util.Arrays.asList("Skip", "Delete", "Archive", "Archive with tests");

    /**
     * Archives a contest: a dialog lists its tasks, and each is skipped, deleted, archived, or archived
     * and also turned, with its tests, into a test in the test directory of the project. The contest of
     * the selected task is the one shown first.
     */
    public void actionPerformed(AnActionEvent e) {
        if (!Utilities.isEligible(e.getDataContext())) {
            return;
        }
        final Project project = Utilities.getProject(e.getDataContext());
        final RunManager manager = RunManager.getInstance(project);
        Map<String, List<kotlin.Pair<String, RunnerAndConfigurationSettings>>> contests =
                new java.util.TreeMap<String, List<kotlin.Pair<String, RunnerAndConfigurationSettings>>>();
        String initial = null;
        RunnerAndConfigurationSettings selected = manager.getSelectedConfiguration();
        for (RunnerAndConfigurationSettings settings : manager.getAllSettings()) {
            if (!(settings.getConfiguration() instanceof TaskConfiguration)) {
                continue;
            }
            TaskConfiguration configuration = (TaskConfiguration) settings.getConfiguration();
            Task task = configuration.getConfiguration();
            // a configuration that runs one test of a task is not a task
            if (task == null || task.name == null || configuration.getOnlyTests() != null) {
                continue;
            }
            String contest = task.contestName == null || task.contestName.trim().isEmpty()
                    ? ArchiveDialog.NO_CONTEST : task.contestName.trim();
            List<kotlin.Pair<String, RunnerAndConfigurationSettings>> tasks = contests.get(contest);
            if (tasks == null) {
                contests.put(contest, tasks = new java.util.ArrayList<kotlin.Pair<String, RunnerAndConfigurationSettings>>());
            }
            tasks.add(new kotlin.Pair<String, RunnerAndConfigurationSettings>(task.name, settings));
            if (settings.equals(selected)) {
                initial = contest;
            }
        }
        if (contests.isEmpty()) {
            Messenger.publishMessage("There are no tasks to archive", NotificationType.INFORMATION);
            return;
        }
        for (List<kotlin.Pair<String, RunnerAndConfigurationSettings>> tasks : contests.values()) {
            tasks.sort(java.util.Comparator.comparing(kotlin.Pair::getFirst));
        }
        List<kotlin.Pair<RunnerAndConfigurationSettings, Integer>> chosen =
                ArchiveDialog.ask(project, contests, initial, ACTIONS, 2);
        if (chosen == null || chosen.isEmpty()) {
            return;
        }
        apply(project, chosen);
    }

    /**
     * Carries out what the dialog was told: for each task the index of its action, 1 delete, 2 archive,
     * 3 archive and keep as a test.
     *
     * @return how many tasks it worked for
     */
    public static int apply(Project project, List<kotlin.Pair<RunnerAndConfigurationSettings, Integer>> chosen) {
        final RunManager manager = RunManager.getInstance(project);
        int done = 0;
        Task last = null;
        for (kotlin.Pair<RunnerAndConfigurationSettings, Integer> choice : chosen) {
            RunnerAndConfigurationSettings settings = choice.getFirst();
            Task task = ((TaskConfiguration) settings.getConfiguration()).getConfiguration();
            boolean ok = choice.getSecond() == 1 ? DeleteTaskAction.delete(project, settings)
                    : archive(project, settings, choice.getSecond() == 3);
            if (ok) {
                done++;
                last = task;
            }
        }
        // single-test configurations of the tasks that are gone
        for (RunnerAndConfigurationSettings settings : manager.getAllSettings()) {
            if (settings.getConfiguration() instanceof TaskConfiguration
                    && ((TaskConfiguration) settings.getConfiguration()).getOnlyTests() != null) {
                Task task = ((TaskConfiguration) settings.getConfiguration()).getConfiguration();
                if (task == null || TaskUtilities.findTaskFile(project, task) == null) {
                    manager.removeConfiguration(settings);
                }
            }
        }
        if (last != null) {
            setOtherConfiguration(manager, last);
            Messenger.publishMessage(done == 1 ? "Task " + Messenger.escape(last.name) + " is done with" : done + " tasks are done with",
                    NotificationType.INFORMATION);
        }
        return done;
    }

    /**
     * Moves the task of a run configuration, with everything that belongs to it, to the archive directory
     * and removes the configuration.
     *
     * @return whether it worked
     */
    public static boolean archive(final Project project, final RunnerAndConfigurationSettings settings) {
        return archive(project, settings, false);
    }

    /**
     * @param withTests also keep the task as a test of the library, see
     *                  CodeGenerationUtilities.createUnitTestFromDirectory
     */
    public static boolean archive(final Project project, final RunnerAndConfigurationSettings settings,
                                  boolean withTests) {
        final RunManager manager = RunManager.getInstance(project);
        final RunConfiguration configuration = settings.getConfiguration();
        if (!(configuration instanceof TaskConfiguration)) {
            return false;
        }
        final boolean[] done = new boolean[1];
        // what is archived, and what becomes a test, is the task as its files have it now
        final Task task = ((TaskConfiguration) configuration).loadConfiguration();
        if (task == null) {
            return false;
        }
        final boolean ownDirectory = TaskUtilities.ownsItsDirectory(project, task);
        String archiveDir = Utilities.getData(project).archiveDirectory;
        String dateAndContest = getDateAndContest(task);
        final VirtualFile directory = FileUtilities.createDirectoryIfMissing(project, archiveDir + "/" + dateAndContest);
        if (directory == null) {
            Messenger.publishMessage("Cannot create directory '" + archiveDir + "/" + dateAndContest + "' in archive",
                    NotificationType.ERROR);
            return false;
        }
        // the test made of the task, if any: taken back if the task then cannot be archived
        java.io.File test = null;
        if (withTests) {
            com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().saveAllDocuments();
            if (ownDirectory) {
                test = CodeGenerationUtilities.createUnitTestFromDirectory(task, project);
                if (test == null) {
                    return false;
                }
            } else if (!TaskUtilities.isKotlinTask(project, task)) {
                CodeGenerationUtilities.createUnitTest(task, project);
            } else {
                Messenger.publishMessage("Task " + Messenger.escape(task.name) + " is from before tasks had "
                        + "directories of their own; it is archived without becoming a test",
                        NotificationType.WARNING);
            }
        }
        // the tester and the task files are written behind the IDE's back: look at the directory again,
        // or what is copied is only what the IDE happened to know about
        VirtualFile toRefresh = task.location == null ? null : FileUtilities.getFile(project, task.location);
        if (toRefresh != null) {
            VfsUtil.markDirtyAndRefresh(false, true, true, toRefresh);
        }
        ApplicationManager.getApplication().runWriteAction(new Runnable() {
            public void run() {
                try {
                    if (ownDirectory) {
                        VirtualFile taskDirectory = FileUtilities.getFile(project, task.location);
                        if (taskDirectory != null) {
                            VirtualFile existing = directory.findChild(taskDirectory.getName());
                            if (existing != null) {
                                existing.delete(this);
                            }
                            VfsUtil.copy(this, taskDirectory, directory);
                            taskDirectory.delete(this);
                        }
                        manager.removeConfiguration(settings);
                        done[0] = true;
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
                    manager.removeConfiguration(settings);
                    done[0] = true;
                } catch (IOException e) {
                    Messenger.publishMessage("Error archiving configuration '" + configuration.getName() +
                            "' caused by " + e.getMessage(), NotificationType.ERROR);
                    Messenger.publishMessage("Configuration not deleted", NotificationType.WARNING);
                }
            }
        });
        if (!done[0] && test != null) {
            com.intellij.openapi.util.io.FileUtil.delete(test);
            FileUtilities.refresh(test.getParentFile());
        }
        return done[0];
    }

    private static String getDateAndContest(Task task) {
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
