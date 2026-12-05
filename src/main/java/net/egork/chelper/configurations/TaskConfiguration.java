package net.egork.chelper.configurations;

import com.intellij.compiler.options.MakeProjectStepBeforeRun;
import com.intellij.execution.BeforeRunTask;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.Executor;
import com.intellij.execution.configurations.*;
import com.intellij.execution.filters.TextConsoleBuilderImpl;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.options.SettingsEditor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.InvalidDataException;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.util.WriteExternalException;
import com.intellij.openapi.vfs.VirtualFile;
import net.egork.chelper.task.Task;
import net.egork.chelper.ui.TaskConfigurationEditor;
import net.egork.chelper.util.ExecuteUtils;
import net.egork.chelper.util.FileUtilities;
import net.egork.chelper.util.InputReader;
import net.egork.chelper.util.TaskUtilities;
import net.egork.chelper.util.Utilities;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;

/**
 * @author Egor Kulikov (kulikov@devexperts.com)
 */
public class TaskConfiguration extends ModuleBasedConfiguration<JavaRunConfigurationModule, Element> {
    private Task configuration;

    public TaskConfiguration(String name, Project project, Task configuration, ConfigurationFactory factory) {
        super(name, new JavaRunConfigurationModule(project, true), factory);
        this.configuration = configuration;
        saveConfiguration(configuration);
    }

    @NotNull
    @Override
    public List<BeforeRunTask<?>> getBeforeRunTasks() {
        List<BeforeRunTask<?>> result = new ArrayList<>(super.getBeforeRunTasks());
        for (BeforeRunTask<?> task : result) {
            if (task instanceof MakeProjectStepBeforeRun.MakeProjectBeforeRunTask) {
                return result;
            }
        }
        result.add(new MakeProjectStepBeforeRun.MakeProjectBeforeRunTask());
        return result;
    }

    @Override
    public Collection<Module> getValidModules() {
        return Arrays.asList(ModuleManager.getInstance(getProject()).getModules());
    }

    @Override
    protected ModuleBasedConfiguration createInstance() {
        return new TaskConfiguration(getName(), getProject(), configuration, getFactory());
    }

    @NotNull
    public SettingsEditor<? extends RunConfiguration> getConfigurationEditor() {
        return new TaskConfigurationEditor(this);
    }

    public RunProfileState getState(@NotNull Executor executor, @NotNull ExecutionEnvironment env)
            throws ExecutionException {
        final Project project = getProject();
        final Task task = configuration;
        if (task == null || task.location == null || task.taskClass == null) {
            throw new ExecutionException("Task is not configured");
        }
        ExecuteUtils.allowSlowOperations(() -> TaskUtilities.createSourceFile(task, project));
        JavaCommandLineState state = new JavaCommandLineState(env) {
            @Override
            protected JavaParameters createJavaParameters() throws ExecutionException {
                final JavaParameters parameters = new JavaParameters();
                final VirtualFile directory = FileUtilities.getFile(project, task.location);
                if (directory == null) {
                    throw new ExecutionException("Task directory '" + task.location + "' does not exist");
                }
                ReadAction.compute((ThrowableComputable<Void, ExecutionException>) () -> {
                    Module module = ModuleUtilCore.findModuleForFile(directory, project);
                    if (module == null) {
                        throw new ExecutionException("Task directory '" + task.location + "' does not belong to a module");
                    }
                    parameters.configureByModule(module, JavaParameters.JDK_AND_CLASSES);
                    return null;
                });
                String runtimeJar = Utilities.getRuntimeJarPath();
                if (runtimeJar != null) {
                    parameters.getClassPath().add(runtimeJar);
                }
                parameters.setWorkingDirectory(project.getBasePath());
                parameters.setMainClass("net.egork.chelper.tester.NewTester");
                for (String parameter : task.vmArgs.split(" ")) {
                    if (!parameter.isEmpty()) {
                        parameters.getVMParametersList().add(parameter);
                    }
                }
                if (task.failOnOverflow && !TaskUtilities.isKotlinTask(project, task)) {
                    String path = PathManager.getJarPathForClass(com.github.cojac.CojacAgent.class);
                    if (path != null) {
                        parameters.getVMParametersList().add("-javaagent:" + path + "=-Cints -Clongs -Ccasts -Cmath -Xb com.fasterxml.jackson.");
                    }
                }
                String taskFileName = TaskUtilities.getTaskFileLocation(task.location, task.name);
                parameters.getProgramParametersList().add(taskFileName);
                if (Utilities.getData(project) != null && Utilities.getData(project).smartTesting) {
                    File report = new File(project.getBasePath(), "CHelperReport.txt");
                    if (report.isFile()) {
                        try (InputStream stream = new FileInputStream(report)) {
                            InputReader reader = new InputReader(stream);
                            if (reader.readString().equals(taskFileName)) {
                                int failedTestCount = reader.readInt();
                                if (failedTestCount != 0) {
                                    int firstFailed = reader.readInt();
                                    parameters.getProgramParametersList().add(Integer.toString(firstFailed));
                                }
                            }
                        } catch (IOException | InputMismatchException ignored) {
                        }
                    }
                }
                return parameters;
            }
        };
        state.setConsoleBuilder(new TextConsoleBuilderImpl(project));
        return state;
    }

    public Task getConfiguration() {
        return configuration;
    }

    public void setConfiguration(Task configuration) {
        this.configuration = configuration;
        saveConfiguration(configuration);
    }

    private void saveConfiguration(Task configuration) {
        if (configuration != null && configuration.location != null && configuration.name != null && configuration.name.length() != 0) {
            FileUtilities.saveConfiguration(configuration.location, TaskUtilities.getTaskFileName(configuration.name), configuration, getProject());
        }
    }

    @Override
    public void readExternal(@NotNull Element element) throws InvalidDataException {
        super.readExternal(element);
        final String fileName = element.getChildText("taskConf");
        if (fileName != null && fileName.trim().length() != 0) {
            try {
                if (fileName.endsWith(".task")) {
                    configuration = FileUtilities.readLegacyTask(fileName, getProject());
                    ApplicationManager.getApplication().invokeLater(new Runnable() {
                        @Override
                        public void run() {
                            saveConfiguration(configuration);
                            FileUtilities.removeFile(fileName, getProject());
                        }
                    });
                } else {
                    configuration = FileUtilities.readTask(fileName, getProject());
                }
            } catch (NullPointerException ignored) {
            }
        }
    }

    @Override
    public void writeExternal(@NotNull Element element) throws WriteExternalException {
        super.writeExternal(element);
        Element configurationElement = new Element("taskConf");
        element.addContent(configurationElement);
        if (configuration != null && configuration.name != null) {
            String configurationFile = TaskUtilities.getTaskFileLocation(configuration.location, configuration.name);
            if (configurationFile != null) {
                configurationElement.setText(configurationFile);
            }
        }
    }
}
