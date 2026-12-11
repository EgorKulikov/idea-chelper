package net.egork.chelper.ui;

import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.IconLoader;
import com.intellij.psi.PsiDirectory;
import net.egork.chelper.ProjectData;
import com.intellij.notification.NotificationType;
import net.egork.chelper.util.Messenger;
import net.egork.chelper.task.Task;
import net.egork.chelper.task.TaskFiles;
import net.egork.chelper.util.FileUtilities;
import net.egork.chelper.util.TaskUtilities;
import net.egork.chelper.util.Utilities;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;

/**
 * @author Egor Kulikov (kulikov@devexperts.com)
 */
public class CreateTaskDialog extends JDialog {
    private Task task;
    private boolean isOk = false;
    private JButton basicAdvanced;
    private TaskConfigurationPanel panel;

    public CreateTaskDialog(Task task, boolean isNewTask, Project project) {
        super(null, "Task", ModalityType.APPLICATION_MODAL);
        setIconImage(Utilities.iconToImage(IconLoader.getIcon("/icons/newTask.png", CreateTaskDialog.class)));
        setAlwaysOnTop(true);
        setResizable(false);
        this.task = task;
        JPanel buttonPanel = new JPanel(new GridLayout(1, 3));
        basicAdvanced = new JButton("Advanced");
        OkCancelPanel main = new OkCancelPanel(new BorderLayout()) {
            @Override
            public void onOk() {
                String problem = panel.problem();
                if (problem != null) {
                    JOptionPane.showMessageDialog(CreateTaskDialog.this, problem + " is not given", "Task",
                            JOptionPane.ERROR_MESSAGE);
                    return;
                }
                isOk = true;
                CreateTaskDialog.this.task = panel.getTask();
                CreateTaskDialog.this.setVisible(false);
            }

            @Override
            public void onCancel() {
                CreateTaskDialog.this.task = null;
                CreateTaskDialog.this.setVisible(false);
            }
        };
        buttonPanel.add(basicAdvanced);
        buttonPanel.add(main.getOkButton());
        buttonPanel.add(main.getCancelButton());
        basicAdvanced.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                panel.setAdvancedVisibility(!panel.isAdvancedVisible());
                basicAdvanced.setText(panel.isAdvancedVisible() ? "Basic" : "Advanced");
                pack();
            }
        });
        panel = new TaskConfigurationPanel(task, isNewTask, project, new TaskConfigurationPanel.SizeChangeListener() {
            public void onSizeChanged() {
                pack();
            }
        }, buttonPanel);
        panel.setAdvancedVisibility(false);
        main.add(panel, BorderLayout.CENTER);
        setContentPane(main);
        pack();
        Point center = Utilities.getLocation(project, main.getSize());
        setLocation(center);
    }

    public static Task showDialog(PsiDirectory directory, String defaultName, Task template, boolean isNewTask) {
        return showDialog(directory, defaultName, template, isNewTask, false);
    }

    /**
     * @param silent do not ask anything, create the task as it is described by the template
     */
    public static Task showDialog(PsiDirectory directory, String defaultName, Task template, boolean isNewTask,
                                  boolean silent) {
        Task defaultTask = template == null ? Utilities.getDefaultTask() : template;
        String name = defaultName == null ? "Task" : defaultName;
        Project project = directory.getProject();
        String location = FileUtilities.getRelativePath(ProjectUtil.guessProjectDir(project), directory.getVirtualFile());
        ProjectData data = Utilities.getData(project);
        if (defaultTask.inputClass == null) {
            defaultTask = defaultTask.setInputOutputClasses(data.inputClass, data.outputClass).
                    setFailOnIntegerOverflow(data.failOnIntegerOverflowForNewTasks);
        }
        if (defaultTask.date == null) {
            defaultTask = defaultTask.setDate(Task.getDateString());
        }
        Task task = new Task(name, defaultTask.testType, defaultTask.input, defaultTask.output, defaultTask.tests, location,
                defaultTask.vmArgs, defaultTask.mainClass, defaultTask.taskClass == null ? TaskUtilities.createClassName(name) : defaultTask.taskClass,
                defaultTask.checkerClass, defaultTask.checkerParameters, defaultTask.testClasses,
                defaultTask.date, defaultTask.contestName, defaultTask.truncate, defaultTask.inputClass,
                defaultTask.outputClass, defaultTask.includeLocale, defaultTask.failOnOverflow, defaultTask.template,
                defaultTask.interactive, defaultTask.interactor, defaultTask.url, defaultTask.generator);
        if (!isNewTask) {
            // What the dialog does not ask about stays as the task has it. Only a task that is there has a
            // command of an external interactor: a new one may be described by the browser, and nothing
            // that comes from outside is to be run.
            task = task.setRelease(defaultTask.release).setExternalInteractor(defaultTask.externalInteractor)
                    .setRunTwice(defaultTask.runTwice);
        }
        Task result;
        if (silent) {
            result = task;
        } else {
            CreateTaskDialog dialog = new CreateTaskDialog(task, isNewTask, project);
            dialog.setVisible(true);
            Utilities.updateDefaultTask(dialog.task);
            result = dialog.task;
        }
        if (result != null) {
            if (isNewTask) {
                // every task gets a directory, and so a package, of its own
                // A task that is there already (sent from the browser again, or the same name typed
                // again) is opened as it is: its source, settings and tests are not touched. A directory
                // taken by another task (names that differ only in characters a directory name drops, the
                // same letter in another contest) is not that: the new task gets a directory of its own.
                String base = result.location + "/" + TaskFiles.directoryName(result.name);
                String ownDirectory = base;
                for (int suffix = 2; ; suffix++) {
                    Task existing = FileUtilities.readTask(ownDirectory + "/" + TaskFiles.TASK_FILE, project);
                    if (existing == null) {
                        if (FileUtilities.getFile(project, ownDirectory + "/" + TaskFiles.TASK_FILE) == null) {
                            break;
                        }
                    } else if (isSameTask(existing, result)) {
                        if (existing.taskClass != null) {
                            Messenger.publishMessage("Task " + Messenger.escape(existing.name) + " exists already, "
                                    + "opened it", NotificationType.INFORMATION);
                            return existing;
                        }
                        break;
                    }
                    ownDirectory = base + "_" + suffix;
                }
                FileUtilities.createDirectoryIfMissing(project, ownDirectory);
                result = result.setLocation(ownDirectory);
            }
            // a class name that is not yet a class becomes a file name and part of the generated source
            String taskClass = result.taskClass;
            if (taskClass.indexOf('.') == -1 && !FileUtilities.isValidClassName(taskClass)) {
                taskClass = TaskUtilities.createClassName(taskClass);
            }
            result = result.setTaskClass(FileUtilities.createIfNeeded(result, taskClass, project, result.location));
            if (!silent) {
                result = FileUtilities.createInteractorIfNeeded(result, project);
            }
        }
        return result;
    }

    private static boolean isSameTask(Task existing, Task created) {
        if (existing.url != null && created.url != null) {
            return existing.url.equals(created.url);
        }
        return existing.name != null && existing.name.equals(created.name)
                && (existing.contestName == null || created.contestName == null
                || existing.contestName.equals(created.contestName));
    }

    @Override
    public void setVisible(boolean b) {
        if (b) {
            JTextField taskName = panel.getNameField();
            taskName.requestFocusInWindow();
            taskName.setSelectionStart(0);
            taskName.setSelectionEnd(taskName.getText().length());
        } else if (!isOk) {
            task = null;
        }
        super.setVisible(b);
    }
}
