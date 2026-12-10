package net.egork.chelper.rust

import com.intellij.execution.CommonProgramRunConfigurationParameters
import com.intellij.execution.ExecutionException
import com.intellij.execution.ExecutionTargetManager
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.InputRedirectAware
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.configurations.ConfigurationType
import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.execution.configurations.RunProfile
import com.intellij.execution.configurations.RunnerSettings
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.runners.ProgramRunner

/**
 * Debug for a task. Debugging is the business of the plugin of the language, so the task is handed to it
 * as a run configuration of its own kind, which it knows how to build and start under the debugger.
 *
 * A Rust task becomes a cargo configuration of the Rust plugin: the tests are the ones a run would take,
 * and their results go to the console, as plain text.
 *
 * A C++ task becomes a CMake application of CLion: the program of the task, which is the solution itself,
 * reading the first of the tests a run would take as its input. CLion builds it its own way, in its own
 * build directory, from the same CMakeLists.txt.
 */
class RustDebugRunner : ProgramRunner<RunnerSettings> {
    override fun getRunnerId(): String = "CHelperRustDebug"

    override fun canRun(executorId: String, profile: RunProfile): Boolean =
        executorId == DefaultDebugExecutor.EXECUTOR_ID && profile is RustTaskConfiguration &&
            when (RustWorkspace.of(profile.project)?.language) {
                Language.RUST -> cargoType() != null
                Language.CPP -> cmakeType() != null
                else -> false
            }

    override fun execute(environment: ExecutionEnvironment) {
        ProgramRunnerUtil.executeConfiguration(handOver(environment), false, true)
    }

    /** The debug run of the cargo configuration that stands for the task. */
    @Throws(ExecutionException::class)
    fun handOver(environment: ExecutionEnvironment): ExecutionEnvironment {
        val configuration = environment.runProfile as? RustTaskConfiguration
            ?: throw ExecutionException("Not a task of a Rust or C++ project")
        val project = configuration.project
        val workspace = RustWorkspace.of(project) ?: throw ExecutionException("The project is not a Rust or C++ project")
        if (!workspace.hasTask(configuration.taskName)) {
            throw ExecutionException("No task ${configuration.taskName}")
        }
        val settings = if (workspace.language == Language.CPP) {
            cmakeApplication(configuration, workspace)
        } else {
            val type = cargoType() ?: throw ExecutionException("Debugging needs the Rust plugin")
            val settings = RunManager.getInstance(project)
                .createConfiguration("${configuration.name} (debug)", type.configurationFactories[0])
            val cargo = settings.configuration as? CommonProgramRunConfigurationParameters
                ?: throw ExecutionException("The Rust plugin's cargo configuration is not what it used to be")
            cargo.programParameters = com.intellij.util.execution.ParametersListUtil.join(configuration.cargoCommand(workspace, false).drop(1))
            cargo.workingDirectory = workspace.rootPath
            // stress testing is started by its button, which runs and does not debug
            cargo.envs = debugEnvironment(configuration, workspace, false)
            settings
        }
        settings.isTemporary = true
        // The cargo configuration runs on targets of its own (its build profiles), not on the one that is
        // selected for the task, so it is given the first of its targets it accepts.
        val executor = DefaultDebugExecutor.getDebugExecutorInstance()
        val builder = ExecutionEnvironmentBuilder.createOrNull(executor, settings)
            ?: throw ExecutionException("There is no debugger for ${settings.type.displayName} here")
        val target = ExecutionTargetManager.getInstance(project).getTargetsFor(settings.configuration)
            .firstOrNull { ExecutionTargetManager.canRun(settings.configuration, it) }
        if (target != null) {
            builder.target(target)
        }
        return builder.build()
    }

    /**
     * The CMake application of CLion that is the program of the task, with a test for its input. What it
     * is made of is what CLion keeps of such a configuration in the workspace file.
     */
    @Throws(ExecutionException::class)
    private fun cmakeApplication(configuration: RustTaskConfiguration, workspace: RustWorkspace): RunnerAndConfigurationSettings {
        val type = cmakeType() ?: throw ExecutionException("Debugging a C++ task needs CLion")
        val task = configuration.taskName
        val settings = RunManager.getInstance(configuration.project)
            .createConfiguration("${configuration.name} (debug)", type.configurationFactories[0])
        val application = settings.configuration
        val element = org.jdom.Element("configuration")
        val cmakeProject = cmakeProject(workspace)
        element.setAttribute("PROJECT_NAME", cmakeProject)
        element.setAttribute("TARGET_NAME", task)
        element.setAttribute("RUN_TARGET_PROJECT_NAME", cmakeProject)
        element.setAttribute("RUN_TARGET_NAME", task)
        try {
            application.readExternal(element)
        } catch (e: Exception) {
            throw ExecutionException("CLion's CMake application is not what it used to be: ${e.message}", e)
        }
        (application as? CommonProgramRunConfigurationParameters)?.workingDirectory = workspace.taskDirectory(task).toString()
        // the solution reads its test from the standard input, as it does under the tester
        val test = debuggedTest(configuration, workspace)
        if (test != null) {
            val input = (application as? InputRedirectAware)?.inputRedirectOptions
                ?: throw ExecutionException("CLion's CMake application takes no input file any more")
            input.isRedirectInput = true
            input.redirectInputPath = workspace.taskDirectory(task).resolve("tests").resolve(test + workspace.inputExtension).toString()
        }
        return settings
    }

    companion object {
        /** The id of CLion's run configuration type for a program of a CMake project. */
        const val CMAKE = "CMakeRunConfiguration"

        private fun cmakeType(): ConfigurationType? = ConfigurationTypeUtil.findConfigurationType(CMAKE)

        private val CMAKE_PROJECT = Regex("(?im)^\\s*project\\s*\\(\\s*\"?([A-Za-z0-9_.+-]+)")

        /** What the CMakeLists.txt of the project calls it. */
        fun cmakeProject(workspace: RustWorkspace): String {
            val text = RustWorkspace.readOrNull(workspace.root.resolve(Language.CPP.manifest)) ?: return "tasks"
            return CMAKE_PROJECT.find(text)?.groupValues?.get(1) ?: "tasks"
        }

        /** The test a debugged C++ task reads: the first of those a run would take, if there is any. */
        fun debuggedTest(configuration: RustTaskConfiguration, workspace: RustWorkspace): String? {
            val task = configuration.taskName
            val all = RustTaskSettings.testNames(workspace, task)
            val chosen = configuration.tests?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
            if (chosen != null) {
                return all.firstOrNull { it in chosen }
            }
            val skipped = RustTaskSettings.disabledTests(workspace, task)
            return all.firstOrNull { it !in skipped }
        }

        /** The id of the Rust plugin's cargo run configuration type. */
        const val CARGO = "CargoCommandRunConfiguration"

        private fun cargoType(): ConfigurationType? = ConfigurationTypeUtil.findConfigurationType(CARGO)

        /** What a run tells the tester, less the request to report to the test runner window. */
        fun debugEnvironment(configuration: RustTaskConfiguration, workspace: RustWorkspace, stress: Boolean): Map<String, String> =
            configuration.testerEnvironment(workspace, configuration.tests, stress)
                .filterKeys { it != "CHELPER_TEAMCITY" && it != "CARGO_TERM_COLOR" }
    }
}
