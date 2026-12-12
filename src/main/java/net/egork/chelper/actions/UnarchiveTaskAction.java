package net.egork.chelper.actions;

import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserDialog;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.IconLoader;
import com.intellij.openapi.vfs.VirtualFile;
import net.egork.chelper.codegeneration.CodeGenerationUtilities;
import net.egork.chelper.task.Task;
import net.egork.chelper.task.TaskFiles;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import net.egork.chelper.util.*;

import javax.swing.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * @author Egor Kulikov (egorku@yandex-team.ru)
 */
public class UnarchiveTaskAction extends CHelperAction {
    public void actionPerformed(AnActionEvent e) {
        if (!Utilities.isEligible(e.getDataContext())) {
            return;
        }
        final Project project = Utilities.getProject(e.getDataContext());
        FileChooserDialog dialog = FileChooserFactory.getInstance().createFileChooser(new FileChooserDescriptor(true, false, false, false, false, true) {
            @Override
            public boolean isFileSelectable(VirtualFile file) {
                return super.isFileSelectable(file) && ("task".equals(file.getExtension()) || "json".equals(file.getExtension()));
            }

            @Override
            public boolean isFileVisible(VirtualFile file, boolean showHiddenFiles) {
                return super.isFileVisible(file, showHiddenFiles) &&
                        (file.isDirectory() || "task".equals(file.getExtension()) || "json".equals(file.getExtension()));
            }
        }, project, null);
        final VirtualFile[] files = dialog.choose(project, FileUtilities.getFile(project, Utilities.getData(project).archiveDirectory));
        ApplicationManager.getApplication().runWriteAction(new Runnable() {
            public void run() {
                try {
                    for (VirtualFile taskFile : files) {
                        if ("task".equals(taskFile.getExtension())) {
                            Task task = Task.loadTask(new InputReader(taskFile.getInputStream()));
                            if (unarchiveTask(taskFile, task, project)) {
                                return;
                            }
                        } else if (TaskFiles.TASK_FILE.equals(taskFile.getName())) {
                            if (restoreDirectory(taskFile, project)) {
                                return;
                            }
                        } else if ("json".equals(taskFile.getExtension())) {
                            Task task = TaskUtilities.mapper.readValue(FileUtilities.getInputStream(taskFile), Task.class);
                            if (task.testType != null) {
                                if (unarchiveTask(taskFile, task, project)) {
                                    return;
                                }
                            }
                        }
                    }
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            }
        });
    }


    /**
     * Puts the directory of an archived task back where it was.
     *
     * @return true if restoring should stop
     */
    private boolean restoreDirectory(VirtualFile taskFile, Project project) throws IOException {
        Task task = TaskFiles.load(VfsUtilCore.virtualToIoFile(taskFile));
        if (!isInProject(task.location)) {
            Messenger.publishMessage("The archived task does not say where in the project it was, task is not restored",
                    NotificationType.ERROR);
            return true;
        }
        if (FileUtilities.getFile(project, task.location) != null) {
            Messenger.publishMessage("Directory " + Messenger.escape(task.location) + " already exists, task is not restored",
                    NotificationType.ERROR);
            return true;
        }
        int slash = task.location.lastIndexOf('/');
        VirtualFile parent = slash == -1 ? null : FileUtilities.createDirectoryIfMissing(project, task.location.substring(0, slash));
        if (parent == null) {
            Messenger.publishMessage("Cannot create " + Messenger.escape(task.location), NotificationType.ERROR);
            return true;
        }
        VfsUtil.copy(this, taskFile.getParent(), parent);
        Utilities.createConfiguration(task, true, project);
        warnOfInteractor(task);
        return false;
    }

    /**
     * What the user is told of a restored task that runs a program of its own: the command comes from the
     * archive and is run on this machine when the task is. The same words as for a task of the other
     * languages; null for a task that has no such command.
     */
    static String interactorNotice(Task task) {
        String command = task.externalInteractor == null ? "" : task.externalInteractor.trim();
        return command.isEmpty() ? null : "the task runs a program of its own as its interactor: " + command;
    }

    private static void warnOfInteractor(Task task) {
        String notice = interactorNotice(task);
        if (notice != null) {
            Messenger.publishMessage(Messenger.escape(task.name) + ": " + Messenger.escape(notice), NotificationType.WARNING);
        }
    }

    /**
     * Whether what an archived task says of where it was is a place inside the project: a path from its
     * root, with nothing in it that leads out. The description is a file that anybody may have written.
     */
    static boolean isInProject(String location) {
        if (location == null || location.isEmpty() || location.startsWith("/") || location.contains("\\")
                || location.matches("[A-Za-z]:.*")) {
            return false;
        }
        for (String part : location.split("/", -1)) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Restores a task that was archived as a json file with its classes next to it. Where it goes is
     * found out and checked before anything is written: a place inside the project, and one where no task
     * of that name has its configuration, which would be written over.
     *
     * @return true if restoring should stop
     */
    public static boolean unarchiveTask(VirtualFile taskFile, Task task, Project project) throws IOException {
        if (!isInProject(task.location)) {
            Messenger.publishMessage("The archived task does not say where in the project it was, task is not restored",
                    NotificationType.ERROR);
            return true;
        }
        VirtualFile baseDirectory = FileUtilities.getFile(project, task.location);
        VirtualFile projectDirectory = com.intellij.openapi.project.ProjectUtil.guessProjectDir(project);
        if (baseDirectory == null || !baseDirectory.isDirectory() || projectDirectory == null
                || !VfsUtilCore.isAncestor(projectDirectory, baseDirectory, false)) {
            Messenger.publishMessage("Directory where task was located is no longer exists",
                    NotificationType.ERROR);
            return true;
        }
        String aPackage = FileUtilities.getPackage(FileUtilities.getPsiDirectory(project, task.location));
        if (aPackage == null || aPackage.isEmpty()) {
            int result = JOptionPane.showOptionDialog(null, "Task location is not under source or in default" +
                            "package, do you want to put it in default directory instead?", "Restore task",
                    JOptionPane.YES_NO_OPTION, JOptionPane.INFORMATION_MESSAGE,
                    IconLoader.getIcon("/icons/unarchive.png", UnarchiveTaskAction.class), null, null);
            if (result == JOptionPane.YES_OPTION) {
                String defaultDirectory = Utilities.getData(project).defaultDirectory;
                VirtualFile directory = FileUtilities.getFile(project, defaultDirectory);
                if (directory == null || !directory.isDirectory()) {
                    Messenger.publishMessage("The default directory of the project is not there, task is not restored",
                            NotificationType.ERROR);
                    return true;
                }
                baseDirectory = directory;
                aPackage = FileUtilities.getPackage(FileUtilities.getPsiDirectory(project, defaultDirectory));
                task = task.setLocation(defaultDirectory);
            }
        }
        // the configuration of a task that is there is not written over
        String configuration = TaskUtilities.getTaskFileName(task.name);
        if (configuration == null || baseDirectory.findChild(configuration) != null) {
            Messenger.publishMessage("Task " + Messenger.escape(task.name) + " is in " + Messenger.escape(task.location) +
                    " already, it is not restored", NotificationType.ERROR);
            return true;
        }
        List<String> toCopy = new ArrayList<String>();
        if (task.taskClass != null) {
            toCopy.add(task.taskClass);
        }
        if (task.checkerClass != null) {
            toCopy.add(task.checkerClass);
        }
        for (String testClass : TaskUtilities.testAndGeneratorClasses(task)) {
            if (testClass != null) {
                toCopy.add(testClass);
            }
        }
        for (String className : toCopy) {
            String fullClassName = className;
            int position = className.lastIndexOf('.');
            if (position != -1) {
                className = className.substring(position + 1);
            }
            VirtualFile file = null;
            for (String extension : TaskUtilities.SOURCE_EXTENSIONS) {
                if (file == null) {
                    file = taskFile.getParent().findChild(className + extension);
                }
            }
            if (file != null) {
                String fileContent = FileUtilities.readTextFile(file);
                if (aPackage != null && !aPackage.isEmpty()) {
                    fileContent = CodeGenerationUtilities.changePackage(fileContent, aPackage);
                    String fqn = aPackage + "." + className;
                    if (fullClassName.equals(task.taskClass)) {
                        task = task.setTaskClass(fqn);
                    } else if (fullClassName.equals(task.checkerClass)) {
                        task = task.setCheckerClass(fqn);
                    } else {
                        for (int i = 0; i < task.testClasses.length; i++) {
                            if (task.testClasses[i].equals(fqn)) {
                                task.testClasses[i] = fqn;
                                break;
                            }
                        }
                    }
                }
                FileUtilities.writeTextFile(baseDirectory, file.getName(), fileContent);
            }
        }
        // the description goes last, as it is now: with the place and the classes the task has here
        FileUtilities.saveConfiguration(configuration, task, baseDirectory);
        Utilities.createConfiguration(task, true, project);
        warnOfInteractor(task);
        return false;
    }
}
