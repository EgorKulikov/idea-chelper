package net.egork.chelper.rust

import com.intellij.execution.CommonProgramRunConfigurationParameters
import com.intellij.execution.ExecutionException
import com.intellij.execution.ExecutionTargetManager
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunnerSettings
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.runners.ProgramRunner

/**
 * Debug for a Rust task. Debugging Rust is the Rust plugin's business, so the task is handed to it as a
 * cargo run configuration of its own kind, which it knows how to build and start under the debugger. The
 * tests are the ones a run would take; their results go to the console, as plain text.
 */
class RustDebugRunner : ProgramRunner<RunnerSettings> {
    override fun getRunnerId(): String = "CHelperRustDebug"

    override fun canRun(executorId: String, profile: RunProfile): Boolean =
        executorId == DefaultDebugExecutor.EXECUTOR_ID && profile is RustTaskConfiguration && cargoType() != null &&
            RustWorkspace.of(profile.project)?.language == Language.RUST

    override fun execute(environment: ExecutionEnvironment) {
        ProgramRunnerUtil.executeConfiguration(handOver(environment), false, true)
    }

    /** The debug run of the cargo configuration that stands for the task. */
    @Throws(ExecutionException::class)
    fun handOver(environment: ExecutionEnvironment): ExecutionEnvironment {
        val configuration = environment.runProfile as? RustTaskConfiguration
            ?: throw ExecutionException("Not a Rust task")
        val project = configuration.project
        val workspace = RustWorkspace.of(project) ?: throw ExecutionException("The project is not a Rust project")
        if (!workspace.hasTask(configuration.taskName)) {
            throw ExecutionException("No task ${configuration.taskName}")
        }
        val type = cargoType() ?: throw ExecutionException("Debugging needs the Rust plugin")
        val settings = RunManager.getInstance(project)
            .createConfiguration("${configuration.name} (debug)", type.configurationFactories[0])
        val cargo = settings.configuration as? CommonProgramRunConfigurationParameters
            ?: throw ExecutionException("The Rust plugin's cargo configuration is not what it used to be")
        cargo.programParameters = com.intellij.util.execution.ParametersListUtil.join(configuration.cargoCommand(workspace, false).drop(1))
        cargo.workingDirectory = workspace.rootPath
        // stress testing is started by its button, which runs and does not debug
        cargo.envs = debugEnvironment(configuration, workspace, false)
        settings.isTemporary = true
        // The cargo configuration runs on targets of its own (its build profiles), not on the one that is
        // selected for the task, so it is given the first of its targets it accepts.
        val executor = DefaultDebugExecutor.getDebugExecutorInstance()
        val builder = ExecutionEnvironmentBuilder.createOrNull(executor, settings)
            ?: throw ExecutionException("The Rust plugin has no debugger for a cargo configuration here")
        val target = ExecutionTargetManager.getInstance(project).getTargetsFor(settings.configuration)
            .firstOrNull { ExecutionTargetManager.canRun(settings.configuration, it) }
        if (target != null) {
            builder.target(target)
        }
        return builder.build()
    }

    companion object {
        /** The id of the Rust plugin's cargo run configuration type. */
        const val CARGO = "CargoCommandRunConfiguration"

        private fun cargoType(): ConfigurationType? = ConfigurationTypeUtil.findConfigurationType(CARGO)

        /** What a run tells the tester, less the request to report to the test runner window. */
        fun debugEnvironment(configuration: RustTaskConfiguration, workspace: RustWorkspace, stress: Boolean): Map<String, String> =
            configuration.testerEnvironment(workspace, configuration.tests, stress)
                .filterKeys { it != "CHELPER_TEAMCITY" && it != "CARGO_TERM_COLOR" }
    }
}
