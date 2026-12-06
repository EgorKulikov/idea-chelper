package net.egork.chelper;

import com.intellij.execution.RunManager;
import com.intellij.execution.RunManagerListener;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorManagerEvent;
import com.intellij.openapi.fileEditor.FileEditorManagerListener;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.messages.MessageBusConnection;
import net.egork.chelper.configurations.TaskConfiguration;
import net.egork.chelper.task.Task;
import net.egork.chelper.util.TaskUtilities;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Keeps the selected run configuration and the open task file in sync.
 *
 * @author Egor Kulikov (egor@egork.net)
 */
public class AutoSwitcher {
    private final Project project;
    private boolean busy;

    private AutoSwitcher(Project project) {
        this.project = project;
    }

    public static void install(Project project, Disposable parent) {
        final AutoSwitcher switcher = new AutoSwitcher(project);
        MessageBusConnection connection = project.getMessageBus().connect(parent);
        connection.subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, new FileEditorManagerListener() {
            @Override
            public void fileOpened(@NotNull FileEditorManager source, @NotNull VirtualFile file) {
                switcher.selectTask(file);
            }

            @Override
            public void selectionChanged(@NotNull FileEditorManagerEvent event) {
                switcher.selectTask(event.getNewFile());
            }
        });
        connection.subscribe(RunManagerListener.TOPIC, new RunManagerListener() {
            @Override
            public void runConfigurationSelected(@Nullable RunnerAndConfigurationSettings settings) {
                switcher.openTask(settings);
            }
        });
    }

    private void selectTask(final VirtualFile file) {
        if (file == null) {
            return;
        }
        ApplicationManager.getApplication().invokeLater(() -> {
            if (busy) {
                return;
            }
            RunManager runManager = RunManager.getInstance(project);
            for (RunnerAndConfigurationSettings settings : runManager.getAllSettings()) {
                RunConfiguration configuration = settings.getConfiguration();
                if (!(configuration instanceof TaskConfiguration) || ((TaskConfiguration) configuration).getOnlyTests() != null) {
                    continue;
                }
                Task task = ((TaskConfiguration) configuration).getConfiguration();
                if (task != null && file.equals(TaskUtilities.findTaskFile(project, task))) {
                    if (settings.equals(runManager.getSelectedConfiguration())) {
                        return;
                    }
                    busy = true;
                    try {
                        runManager.setSelectedConfiguration(settings);
                    } finally {
                        busy = false;
                    }
                    return;
                }
            }
        }, project.getDisposed());
    }

    private void openTask(RunnerAndConfigurationSettings settings) {
        if (busy || settings == null || !(settings.getConfiguration() instanceof TaskConfiguration)) {
            return;
        }
        final Task task = ((TaskConfiguration) settings.getConfiguration()).getConfiguration();
        if (task == null) {
            return;
        }
        ApplicationManager.getApplication().invokeLater(() -> {
            if (busy) {
                return;
            }
            VirtualFile toOpen = TaskUtilities.findTaskFile(project, task);
            if (toOpen == null) {
                return;
            }
            busy = true;
            try {
                FileEditorManager.getInstance(project).openFile(toOpen, true);
            } finally {
                busy = false;
            }
        }, project.getDisposed());
    }
}
