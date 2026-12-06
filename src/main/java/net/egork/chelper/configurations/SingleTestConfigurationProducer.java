package net.egork.chelper.configurations;

import com.intellij.execution.Location;
import com.intellij.execution.actions.ConfigurationContext;
import com.intellij.execution.actions.LazyRunConfigurationProducer;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.openapi.util.Ref;
import com.intellij.psi.PsiElement;
import net.egork.chelper.task.Task;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;

/**
 * Lets "Run" on a test in the test runner tree run just that test of the task.
 */
public class SingleTestConfigurationProducer extends LazyRunConfigurationProducer<TaskConfiguration> {
    @NotNull
    @Override
    public ConfigurationFactory getConfigurationFactory() {
        return ConfigurationTypeUtil.findConfigurationType(TaskConfigurationType.class).getConfigurationFactories()[0];
    }

    @Override
    protected boolean setupConfigurationFromContext(@NotNull TaskConfiguration configuration,
                                                    @NotNull ConfigurationContext context,
                                                    @NotNull Ref<PsiElement> sourceElement) {
        Location location = context.getLocation();
        if (!(location instanceof TaskTestConsoleProperties.TestLocation)) {
            return false;
        }
        TaskTestConsoleProperties.TestLocation test = (TaskTestConsoleProperties.TestLocation) location;
        Task task = test.configuration.getConfiguration();
        if (task == null) {
            return false;
        }
        configuration.assign(task);
        configuration.setOnlyTests(new int[]{test.index});
        String testName = test.index >= 0 && test.index < task.tests.length
                ? task.tests[test.index].displayName() : Integer.toString(test.index + 1);
        configuration.setName(task.name + " #" + testName);
        return true;
    }

    @Override
    public boolean isConfigurationFromContext(@NotNull TaskConfiguration configuration,
                                              @NotNull ConfigurationContext context) {
        Location location = context.getLocation();
        if (!(location instanceof TaskTestConsoleProperties.TestLocation)) {
            return false;
        }
        TaskTestConsoleProperties.TestLocation test = (TaskTestConsoleProperties.TestLocation) location;
        Task task = test.configuration.getConfiguration();
        Task other = configuration.getConfiguration();
        return task != null && other != null && task.name.equals(other.name)
                && Arrays.equals(configuration.getOnlyTests(), new int[]{test.index});
    }
}
