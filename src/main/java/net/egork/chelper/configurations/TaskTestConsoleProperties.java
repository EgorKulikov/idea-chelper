package net.egork.chelper.configurations;

import com.intellij.execution.Executor;
import com.intellij.execution.Location;
import com.intellij.execution.PsiLocation;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.testframework.AbstractTestProxy;
import com.intellij.execution.testframework.actions.AbstractRerunFailedTestsAction;
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties;
import com.intellij.execution.testframework.sm.runner.SMTestLocator;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.search.GlobalSearchScope;
import net.egork.chelper.util.TaskUtilities;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Shows a task run in the test runner window: one node per test, with "rerun failed tests" and the
 * possibility to run a single test from the tree.
 */
public class TaskTestConsoleProperties extends SMTRunnerConsoleProperties {
    public static final String PROTOCOL = "chelper";

    private final TaskConfiguration configuration;

    public TaskTestConsoleProperties(@NotNull TaskConfiguration configuration, @NotNull Executor executor) {
        super(configuration, "CHelper", executor);
        this.configuration = configuration;
    }

    /** The console takes input: an interactive task with no interactor reads what is typed there. */
    @Override
    public boolean isEditable() {
        return true;
    }

    @Override
    public SMTestLocator getTestLocator() {
        return new SMTestLocator() {
            @NotNull
            @Override
            public List<Location> getLocation(@NotNull String protocol, @NotNull String path, @NotNull Project project,
                                              @NotNull GlobalSearchScope scope) {
                if (!PROTOCOL.equals(protocol)) {
                    return Collections.emptyList();
                }
                int index;
                try {
                    index = Integer.parseInt(path);
                } catch (NumberFormatException e) {
                    return Collections.emptyList();
                }
                VirtualFile file = TaskUtilities.findTaskFile(project, configuration.getConfiguration());
                PsiFile psiFile = file == null ? null : PsiManager.getInstance(project).findFile(file);
                if (psiFile == null) {
                    return Collections.emptyList();
                }
                return Collections.<Location>singletonList(new TestLocation(project, psiFile, configuration, index));
            }
        };
    }

    @Nullable
    @Override
    public AbstractRerunFailedTestsAction createRerunFailedTestsAction(ConsoleView consoleView) {
        AbstractRerunFailedTestsAction action = new AbstractRerunFailedTestsAction(consoleView) {
            @Override
            protected MyRunProfile getRunProfile(@NotNull ExecutionEnvironment environment) {
                final int[] failed = indices(getFailedTests(configuration.getProject()));
                return new MyRunProfile(configuration) {
                    @Override
                    public Module @NotNull [] getModules() {
                        return configuration.getModules();
                    }

                    @Override
                    public RunProfileState getState(@NotNull Executor executor, @NotNull ExecutionEnvironment env) {
                        return configuration.createState(executor, env, failed);
                    }
                };
            }
        };
        action.init(this);
        return action;
    }

    /**
     * @return indices of the tests among the given nodes. A test is told by where its node points, the
     * "chelper://index" the tester reports for it; its name is the name of its files and can be anything.
     */
    public static int[] indices(List<? extends AbstractTestProxy> tests) {
        List<Integer> result = new ArrayList<Integer>();
        String prefix = PROTOCOL + "://";
        for (AbstractTestProxy test : tests) {
            String location = test.getLocationUrl();
            if (!test.isLeaf() || location == null || !location.startsWith(prefix)) {
                continue;
            }
            try {
                result.add(Integer.parseInt(location.substring(prefix.length()).trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        int[] array = new int[result.size()];
        for (int i = 0; i < array.length; i++) {
            array[i] = result.get(i);
        }
        return array;
    }

    /**
     * Where a test node points: the source of the task, plus which test of which task it is.
     */
    public static class TestLocation extends PsiLocation<PsiFile> {
        public final TaskConfiguration configuration;
        public final int index;

        public TestLocation(@NotNull Project project, @NotNull PsiFile file, TaskConfiguration configuration, int index) {
            super(project, file);
            this.configuration = configuration;
            this.index = index;
        }
    }
}
