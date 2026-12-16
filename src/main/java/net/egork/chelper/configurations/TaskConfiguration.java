package net.egork.chelper.configurations;

import com.intellij.compiler.options.MakeProjectStepBeforeRun;
import com.intellij.execution.BeforeRunTask;
import com.intellij.execution.DefaultExecutionResult;
import com.intellij.execution.ExecutionResult;
import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ProcessListener;
import net.egork.chelper.tester.NewTester;
import net.egork.chelper.task.TaskFiles;
import java.io.File;
import java.io.IOException;
import com.intellij.execution.runners.ProgramRunner;
import com.intellij.execution.testframework.actions.AbstractRerunFailedTestsAction;
import com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil;
import com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.Executor;
import com.intellij.execution.configurations.*;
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
import com.intellij.notification.NotificationType;
import net.egork.chelper.util.Messenger;
import net.egork.chelper.task.Task;
import net.egork.chelper.task.Test;
import com.intellij.openapi.util.Key;
import net.egork.chelper.ui.TaskConfigurationEditor;
import net.egork.chelper.util.ExecuteUtils;
import net.egork.chelper.util.FileUtilities;
import net.egork.chelper.util.TaskUtilities;
import net.egork.chelper.util.Utilities;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

import java.util.*;

/**
 * @author Egor Kulikov (kulikov@devexperts.com)
 */
public class TaskConfiguration extends ModuleBasedConfiguration<JavaRunConfigurationModule, Element> {
    private volatile Task configuration;
    private int[] onlyTests;
    /** Set on the execution environment of a run that is a stress test, see StressTestAction. */
    public static final Key<Boolean> STRESS = Key.create("chelper.stress");

    /** Whether the run was started by Stress Test. */
    public static boolean isStressRun(ExecutionEnvironment environment) {
        return Boolean.TRUE.equals(environment.getUserData(STRESS));
    }

    /**
     * What the tester is started with: the task file, then either the stress switch or the indices of
     * the tests to run (none for all of them).
     */
    public static List<String> testerArguments(Task task, int[] tests, boolean stress) {
        List<String> arguments = new ArrayList<String>();
        arguments.add(TaskUtilities.getTaskFileLocation(task.location, task.name));
        if (stress) {
            arguments.add(NewTester.STRESS);
        } else if (tests != null) {
            for (int test : tests) {
                arguments.add(Integer.toString(test));
            }
        }
        return arguments;
    }

    /**
     * The configuration only refers to the task: the task file and the test files are what counts, and
     * creating or copying a configuration writes nothing.
     */
    public TaskConfiguration(String name, Project project, Task configuration, ConfigurationFactory factory) {
        super(name, new JavaRunConfigurationModule(project, true), factory);
        this.configuration = configuration;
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
        TaskConfiguration copy = new TaskConfiguration(getName(), getProject(), configuration, getFactory());
        copy.onlyTests = onlyTests;
        return copy;
    }

    @NotNull
    public SettingsEditor<? extends RunConfiguration> getConfigurationEditor() {
        return new TaskConfigurationEditor(this);
    }

    public RunProfileState getState(@NotNull Executor executor, @NotNull ExecutionEnvironment env)
            throws ExecutionException {
        // the task as its files have it now: what was read earlier may be out of date
        final Task task = loadConfiguration();
        if (task == null) {
            throw new ExecutionException("The task file cannot be read");
        }
        if (task.location == null || task.taskClass == null) {
            throw new ExecutionException("Task is not configured");
        }
        if (isStressRun(env)) {
            return createState(executor, env, null, true);
        }
        ExecuteUtils.allowSlowOperations(() -> TaskUtilities.createSourceFile(task, getProject()));
        return createState(executor, env, onlyTests, false);
    }

    /**
     * The tester may have added a test to the task file; pick it up.
     */
    /**
     * The tester may have added a test to the task file; pick it up. Runs off the UI thread; the result
     * is taken only if nothing else changed the task meanwhile.
     */
    private void reloadFromFile() {
        final Task current = configuration;
        File file = taskFile(current);
        if (file == null) {
            return;
        }
        if (file.isFile()) {
            try {
                final Task loaded = TaskFiles.load(file);
                if (loaded != null) {
                    ApplicationManager.getApplication().invokeLater(() -> {
                        if (configuration == current) {
                            configuration = loaded.setTemplate(current.template);
                        }
                    });
                }
            } catch (IOException ignored) {
                // whoever needs the task next reads it again and reports
            }
        }
        FileUtilities.refresh(file.getParentFile());
    }

    private File taskFile(Task task) {
        if (task == null || task.location == null || task.name == null || task.name.isEmpty()) {
            return null;
        }
        return FileUtilities.ioFile(getProject(), TaskUtilities.getTaskFileLocation(task.location, task.name));
    }

    /**
     * The task as its files have it now. Tests can be edited as files and are added by stress testing,
     * so whatever is going to change the task starts from this and not from {@link #getConfiguration()}.
     *
     * @return the task; null, after telling the user, if its file is there but cannot be read: nothing
     * may then be saved from what was read earlier
     */
    public Task loadConfiguration() {
        Task current = configuration;
        File file = taskFile(current);
        if (file == null || !file.isFile()) {
            return current;
        }
        try {
            Task loaded = TaskFiles.load(file);
            if (loaded == null) {
                throw new IOException("empty file");
            }
            configuration = loaded.setTemplate(current.template);
            return configuration;
        } catch (IOException e) {
            Messenger.publishMessage("Could not read " + Messenger.escape(file.getPath()) + " ("
                    + Messenger.escape(String.valueOf(e.getMessage())) + "). Nothing was changed; fix or delete "
                    + "the file first.", NotificationType.ERROR);
            return null;
        }
    }

    private void refreshFiles() {
        Task current = configuration;
        File directory = current == null || current.location == null ? null : FileUtilities.ioFile(getProject(), current.location);
        if (directory != null) {
            FileUtilities.refresh(directory);
        }
    }

    RunProfileState createState(@NotNull Executor executor, @NotNull ExecutionEnvironment env, int[] tests) {
        return createState(executor, env, tests, false);
    }

    /**
     * @param tests indices of the tests to run, null for all of them
     */
    RunProfileState createState(@NotNull final Executor executor, @NotNull ExecutionEnvironment env, final int[] tests,
                                final boolean stress) {
        final Project project = getProject();
        final Task task = configuration;
        final TaskConfiguration self = this;
        JavaCommandLineState state = new JavaCommandLineState(env) {
            @Override
            protected boolean ansiColoringEnabled() {
                return true;
            }

            @NotNull
            @Override
            public ExecutionResult execute(@NotNull Executor executor, @NotNull ProgramRunner<?> runner)
                    throws ExecutionException {
                ProcessHandler handler = startProcess();
                handler.addProcessListener(new ProcessListener() {
                    @Override
                    public void processTerminated(@NotNull ProcessEvent event) {
                        // the tester saves outputs and, when stress testing, may add a test
                        // reading the task and refreshing its files is file work: not for the UI thread
                        ApplicationManager.getApplication().executeOnPooledThread(
                                stress ? self::reloadFromFile : self::refreshFiles);
                    }
                });
                TaskTestConsoleProperties properties = new TaskTestConsoleProperties(self, executor);
                ConsoleView console = SMTestRunnerConnectionUtil.createAndAttachConsole("CHelper", handler, properties);
                DefaultExecutionResult result = new DefaultExecutionResult(console, handler,
                        createActions(console, handler, executor));
                AbstractRerunFailedTestsAction rerunFailed = properties.createRerunFailedTestsAction(console);
                if (rerunFailed != null && console instanceof SMTRunnerConsoleView) {
                    final SMTRunnerConsoleView view = (SMTRunnerConsoleView) console;
                    rerunFailed.setModelProvider(view::getResultsViewer);
                    result.setRestartActions(rerunFailed);
                }
                return result;
            }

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
                net.egork.chelper.ProjectData data = Utilities.getData(project);
                boolean kotlin = TaskUtilities.isKotlinTask(project, task);
                // the check needs Java 11: an older one would not start with it at all
                com.intellij.openapi.projectRoots.Sdk jdk = parameters.getJdk();
                com.intellij.openapi.projectRoots.JavaSdkVersion version = jdk == null ? null
                        : com.intellij.openapi.projectRoots.JavaSdk.getInstance().getVersion(jdk);
                boolean old = version != null && !version.isAtLeast(com.intellij.openapi.projectRoots.JavaSdkVersion.JDK_11);
                if (old && !kotlin && task.failOnOverflow && !task.release) {
                    Messenger.publishMessage("Integer overflow is not checked in this run: the check needs Java 11 or newer",
                            com.intellij.notification.NotificationType.WARNING);
                }
                launch(parameters, task, kotlin || old, data == null ? "" : data.overflowUnchecked, tests, stress);
                return parameters;
            }
        };
        return state;
    }

    public int[] getOnlyTests() {
        return onlyTests;
    }

    /**
     * @param onlyTests indices of the tests this configuration runs, null for all of them
     */
    public void setOnlyTests(int[] onlyTests) {
        this.onlyTests = onlyTests;
    }

    /**
     * The task as last read: fine for telling which task this is and where it lives, possibly out of
     * date about its tests.
     */
    public Task getConfiguration() {
        return configuration;
    }

    /**
     * What a test run starts, whatever it runs on: the tester, the options of the JVM and what the tester
     * is told. The check for integer overflow is for Java: what Kotlin compiles to has arithmetic of its
     * own making in it.
     *
     * @param kotlin    whether the task is a Kotlin one, or is run by a Java the check does not run on
     * @param unchecked what the check for integer overflow leaves alone, see ProjectData
     */
    public static void launch(JavaParameters parameters, Task task, boolean kotlin, String unchecked, int[] tests,
                              boolean stress) {
        parameters.setMainClass("net.egork.chelper.tester.NewTester");
        String agent = kotlin ? null : PathManager.getJarPathForClass(net.egork.chelper.overflow.Checked.class);
        parameters.getVMParametersList().addAll(vmArguments(task, agent, unchecked));
        parameters.getProgramParametersList().addAll(testerArguments(task, tests, stress));
    }

    /**
     * The options of the JVM a task is run with. The debug build checks more than the judge does:
     * assertions are on and, for a task that asks for it, integer overflow is detected. The release build
     * runs as the judge does. The arguments of the task come last, so that they can undo the rest (-da).
     *
     * @param overflowAgent the jar that detects integer overflow (the overflow project, see its Agent), null
     *                      where there is none to use
     * @param unchecked     the classes it leaves alone, as the settings of the project name them: prefixes
     *                      separated by commas; what is no part of a class name is dropped from them
     */
    public static java.util.List<String> vmArguments(Task task, String overflowAgent, String unchecked) {
        java.util.List<String> arguments = new java.util.ArrayList<>();
        arguments.add("-Dchelper.colors=true");
        // an exception thrown often enough still comes with its stack trace
        arguments.add("-XX:-OmitStackTraceInFastThrow");
        if (!task.release) {
            arguments.add("-ea");
            if (task.failOnOverflow && overflowAgent != null) {
                StringBuilder left = new StringBuilder();
                for (int point : (unchecked == null ? "" : unchecked).codePoints().toArray()) {
                    // the letters of whatever alphabet a class is named in
                    if (Character.isJavaIdentifierPart(point) || point == '.' || point == ',') {
                        left.appendCodePoint(point);
                    }
                }
                arguments.add("-javaagent:" + overflowAgent + (left.length() == 0 ? "" : "=" + left));
            }
        }
        for (String parameter : task.vmArgs.split(" ")) {
            if (!parameter.isEmpty()) {
                arguments.add(parameter);
            }
        }
        return arguments;
    }

    /**
     * Points the configuration at a task without writing anything.
     */
    public void assign(Task task) {
        this.configuration = task;
    }

    /**
     * Changes the settings of the task and saves them. The tests are not settings: the ones in the test
     * files stay, whatever the given task carries.
     */
    public void setConfiguration(Task task) {
        File file = taskFile(configuration);
        if (task != null && file != null && file.isFile()) {
            Task stored = loadConfiguration();
            if (stored == null) {
                return;
            }
            task = task.setTests(stored.tests);
        }
        this.configuration = task;
        saveConfiguration(task);
    }

    /**
     * Replaces the tests of the task, keeping its settings as they are in the task file.
     */
    public void setTests(Test[] tests) {
        Task task = loadConfiguration();
        if (task != null && tests != null) {
            this.configuration = task.setTests(tests);
            saveConfiguration(this.configuration);
        }
    }

    private void saveConfiguration(Task configuration) {
        if (configuration != null && configuration.location != null && configuration.name != null && configuration.name.length() != 0) {
            FileUtilities.saveTask(getProject(), configuration);
        }
    }

    @Override
    public void readExternal(@NotNull Element element) throws InvalidDataException {
        super.readExternal(element);
        String only = element.getChildText("onlyTests");
        onlyTests = null;
        if (only != null && !only.trim().isEmpty()) {
            try {
                String[] tokens = only.trim().split(",");
                int[] parsed = new int[tokens.length];
                for (int i = 0; i < tokens.length; i++) {
                    parsed[i] = Integer.parseInt(tokens[i].trim());
                }
                onlyTests = parsed;
            } catch (NumberFormatException ignored) {
            }
        }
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
        if (onlyTests != null) {
            StringBuilder only = new StringBuilder();
            for (int test : onlyTests) {
                if (only.length() > 0) {
                    only.append(',');
                }
                only.append(test);
            }
            element.addContent(new Element("onlyTests").setText(only.toString()));
        }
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
