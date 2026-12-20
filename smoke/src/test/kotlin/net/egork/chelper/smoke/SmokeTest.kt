package net.egork.chelper.smoke

import com.intellij.driver.client.Driver
import com.intellij.driver.client.service
import com.intellij.driver.client.utility
import com.intellij.driver.model.OnDispatcher
import com.intellij.driver.sdk.Project
import com.intellij.driver.sdk.ModuleManager
import com.intellij.driver.sdk.getNotifications
import com.intellij.driver.sdk.getPlugin
import com.intellij.driver.sdk.invokeAction
import com.intellij.driver.sdk.singleProject
import com.intellij.driver.sdk.toggleLineBreakpoint
import com.intellij.driver.sdk.ui.components.elements.JComboBoxUiComponent
import com.intellij.driver.sdk.ui.components.elements.dialog
import com.intellij.driver.sdk.ui.ui
import com.intellij.driver.sdk.waitForIndicators
import com.intellij.ide.starter.ci.CIServer
import com.intellij.ide.starter.ci.NoCIServer
import com.intellij.platform.testFramework.teamCity.TeamCityReporter
import com.intellij.ide.starter.di.di
import com.intellij.ide.starter.driver.engine.runIdeWithDriver
import com.intellij.ide.starter.models.IdeInfo
import com.intellij.ide.starter.models.TestCase
import com.intellij.ide.starter.path.GlobalPaths
import com.intellij.ide.starter.plugins.PluginConfigurator
import com.intellij.ide.starter.project.LocalProjectInfo
import com.intellij.ide.starter.runner.Starter
import com.intellij.tools.ide.starter.product.clion.CLion
import com.intellij.tools.ide.starter.product.pycharm.PyCharm
import com.intellij.tools.ide.starter.product.rustrover.RustRover
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.kodein.di.DI
import org.kodein.di.bindSingleton
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The walk of `e2e/scenario.json` in the real IDEs, as far as only they can do it: the IDE of the language
 * starts with the plugin, sets an empty project up, takes a task from the "browser", runs it, and debugs
 * it with the debugger of its own language plugin.
 *
 * What it needs comes as system properties from the build script: `chelper.plugin`, the zip of the plugin;
 * `chelper.scenario`; `chelper.smoke.work`, a directory (not on a Windows drive) for the IDEs and projects.
 */
class SmokeTest {
    private val scenario = Scenario.load(Path.of(System.getProperty("chelper.scenario")))
    private val plugin = Path.of(System.getProperty("chelper.plugin"))
    private val work = Path.of(System.getProperty("chelper.smoke.work"))

    /** What the IDE reported as its errors (exceptions in its log, freezes) once it is closed. */
    private val ideErrors = CopyOnWriteArrayList<String>()

    /** The checks that were done, in order, for the report at the end. */
    private val passed = ArrayList<String>()

    /**
     * What went wrong and could be walked around, so that what comes after it is checked too. The test
     * fails with all of it at the end.
     */
    private val findings = ArrayList<String>()

    init {
        check(Files.isRegularFile(plugin)) { "No plugin at $plugin: build it first (./gradlew buildPlugin in the root project)" }
        Files.createDirectories(work)
        val errors = ideErrors
        val checkout = work
        di = DI {
            extend(di)
            // the IDEs are downloaded to and run in a directory of ours, not in the checkout
            bindSingleton<GlobalPaths>(overrides = true) { object : GlobalPaths(checkout) {} }
            bindSingleton<CIServer>(overrides = true) {
                object : CIServer by NoCIServer {
                    override fun reportTestFailure(testName: String, message: String, details: String, linkToLogs: String?,
                                                   kind: TeamCityReporter.SyntheticTestKind, flaky: Boolean,
                                                   metadata: List<TeamCityReporter.TestMetadata>) {
                        errors.add("$message\n$details")
                    }
                }
            }
        }
    }

    @Test
    fun pycharmPython() = walk(IdeInfo.PyCharm, "python")

    @Test
    fun rustroverRust() = walk(IdeInfo.RustRover, "rust")

    @Test
    fun clionCpp() = walk(IdeInfo.CLion, "cpp")

    private fun walk(ide: IdeInfo, languageId: String) {
        val language = scenario.language(languageId)
        val root = Files.createDirectories(work.resolve("projects")).let { Files.createTempDirectory(it, "$languageId-") }
        if (languageId == "python") {
            // what a Python project has before it is opened in PyCharm; see Walk.interpreter
            val made = ProcessBuilder("python3", "-m", "venv", "--without-pip", root.resolve(".venv").toString())
                .inheritIO().start().waitFor()
            check(made == 0) { "python3 -m venv failed" }
        }
        // not the port of an IDE the developer may have open
        val port = ServerSocket(0).use { it.localPort }
        val started = System.currentTimeMillis()
        var testCase = TestCase(ide, LocalProjectInfo(root))
        System.getProperty("chelper.smoke.ide.version")?.takeIf { it.isNotBlank() }?.let { testCase = testCase.withVersion(it) }
        System.getProperty("chelper.smoke.ide.build")?.takeIf { it.isNotBlank() }?.let { testCase = testCase.withBuildNumber(it) }
        val context = Starter.newContext("chelper-$languageId", testCase).apply {
            PluginConfigurator(this).installPluginFromPath(plugin)
            // a licence key, base64, for an IDE that is not to live on the trial it starts by itself
            System.getenv("CHELPER_SMOKE_LICENSE")?.takeIf { it.isNotBlank() }?.let { setLicense(it) }
            applyVMOptionsPatch {
                addSystemProperty("chelper.port", port)
                addSystemProperty("idea.trust.all.projects", true)
                addSystemProperty("ide.show.tips.on.startup.default.value", false)
            }
        }
        val result = context.runIdeWithDriver(runTimeout = 40.minutes).useDriverAndCloseIde {
            Walk(this, language, root, port).run()
        }
        // 1, the other half: nothing of the plugin went wrong while it was all done
        val log = result.runContext.logsDir.resolve("idea.log")
        val ours = (ideErrors + errorsOf(log)).filter { error -> PLUGIN_MARKS.any { error.contains(it, true) } }
        println("[smoke] $languageId: IDE log at $log")
        if (ours.isNotEmpty()) {
            finding("The IDE reported errors of the plugin:\n" + ours.joinToString("\n----\n"))
        } else {
            ok("no error of the plugin in the IDE log")
        }
        if (ideErrors.isNotEmpty()) {
            println("[smoke] $languageId: errors of the IDE that are not the plugin's (${ideErrors.size}):")
            ideErrors.forEach { println("[smoke]   " + it.lineSequence().take(3).joinToString(" | ")) }
        }
        val seconds = (System.currentTimeMillis() - started) / 1000
        println("[smoke] $languageId: ${passed.size} passed, ${findings.size} failed in $seconds s")
        passed.forEach { println("[smoke]   passed: $it") }
        findings.forEach { println("[smoke]   FAILED: " + it.lineSequence().first()) }
        if (findings.isNotEmpty()) {
            fail("${ide.fullName} / $languageId:\n" + findings.joinToString("\n\n"))
        }
    }

    private fun finding(what: String) {
        findings.add(what)
        println("[smoke] FAILED: $what")
    }

    private fun ok(what: String) {
        passed.add(what)
        println("[smoke] PASSED: $what")
    }

    /** The errors of an idea.log, each with the lines that follow it (its stack trace). */
    private fun errorsOf(log: Path): List<String> {
        if (!log.exists()) {
            return emptyList()
        }
        val errors = ArrayList<StringBuilder>()
        var current: StringBuilder? = null
        for (line in Files.readAllLines(log)) {
            val head = LOG_LINE.find(line)
            if (head != null) {
                current = if (head.groupValues[1] == "ERROR" || head.groupValues[1] == "SEVERE") StringBuilder().also { errors.add(it) } else null
            }
            current?.appendLine(line)
        }
        return errors.map { it.toString() }
    }

    private inner class Walk(val driver: Driver, val language: Scenario.Language, val root: Path, val port: Int) {
        val task = scenario.directory
        lateinit var project: Project

        fun run() {
            start()
            setUp()
            createTask()
            solve()
            runTask()
            copySource()
            // last: it is the one that depends most on the IDE, and what is before it is checked even if it fails
            try {
                debug()
            } catch (e: AssertionError) {
                finding("Debug: ${e.message}")
                closeDialogs()
            }
            try {
                debugGenerated()
            } catch (e: AssertionError) {
                finding("Debug of a generated test: ${e.message}")
                closeDialogs()
            }
            try {
                debugTwice()
            } catch (e: AssertionError) {
                finding("Debug of a run twice task: ${e.message}")
                closeDialogs()
            }
        }

        /** 1: the IDE is up with the project, and the plugin is in it. */
        fun start() {
            driver.waitForIndicators(10.minutes)
            project = driver.singleProject()
            val descriptor = driver.getPlugin(PLUGIN_ID) ?: fail("The plugin $PLUGIN_ID is not in the IDE")
            assertTrue(descriptor.isEnabled(), "the plugin is enabled")
            val version = driver.getProductVersion()
            println("[smoke] IDE ${version.productCode}-${version.asString}, project $root")
            ok("${version.productCode}-${version.asString} started with the plugin loaded")
            if (language.id == "python") {
                interpreter()
            }
        }

        /**
         * PyCharm debugs with the interpreter of the project. It takes the virtual environment it finds in
         * a project for it, by itself, a moment after the project is opened.
         */
        fun interpreter() {
            val modules = driver.service<ModuleManager>(project)
            val roots = driver.utility<ModuleRootsRef>()
            var sdk: String? = null
            await("PyCharm to take .venv of the project for its interpreter", 3.minutes) {
                sdk = modules.getModules().firstNotNullOfOrNull { roots.getInstance(it).getSdk()?.getHomePath() }
                sdk != null
            }
            driver.waitForIndicators(project, 10.minutes)
            println("[smoke] the interpreter of the project is $sdk")
        }

        /** The dialogs that are open, as the texts in them; a run that cannot start asks in one. */
        fun dialogs(): List<String> = driver.ui.xx("//div[@class='MyDialog']").list()
            .map { dialog -> dialog.getAllTexts().joinToString(" | ") { it.text } }

        /** 2: Edit CHelper Project Settings on a project that is none yet, with what the dialog offers. */
        fun setUp() {
            assertTrue(!root.resolve("chelper.properties").exists(), "the project is not set up yet")
            // the dialog is modal: the action returns when it is closed
            driver.invokeAction("editProjectProperties", false)
            driver.ui.dialog({ byTitle("CHelper Project Settings") }) {
                val languages = x(JComboBoxUiComponent::class.java) { byClass("ComboBox") }
                val offered = languages.getSelectedItem()
                val wanted = TITLES.getValue(language.id)
                if (offered != wanted) {
                    finding("CHelper Project Settings offers '$offered' for a new project in ${driver.getProductVersion().productCode}, not '$wanted'")
                    languages.selectItem(wanted)
                }
                okButton.click()
            }
            await("the files of a ${language.id} project", 1.minutes) { language.setup.all { root.resolve(it).exists() } }
            val properties = root.resolve("chelper.properties").readText()
            assertTrue(properties.lines().any { it.trim() == "language=${language.id}" },
                "the IDE of ${language.id} sets a ${language.id} project up; chelper.properties:\n$properties")
            ok("CHelper Project Settings made the project a ${language.id} one: ${language.setup.joinToString(", ")}")
            if (language.id == "cpp") {
                toolchains()
            }
        }

        /**
         * The first CMake project CLion loads makes it ask for the toolchain and the CMake profile to use,
         * in its Open Project Wizard; the project became a CMake one when CMakeLists.txt was created.
         * What it detected is taken.
         */
        fun toolchains() {
            try {
                await("the Open Project Wizard of CLion", 30.seconds) { driver.ui.xx { byTitle(CLION_WIZARD) }.list().isNotEmpty() }
            } catch (e: AssertionError) {
                println("[smoke] CLion did not ask for a toolchain")
                return
            }
            driver.ui.dialog({ byTitle(CLION_WIZARD) }) {
                println("[smoke] $CLION_WIZARD: " + getAllTexts().joinToString(" | ") { it.text })
                okButton.click()
            }
            driver.waitForIndicators(project, 10.minutes)
        }

        /** 3, the first half: the task comes the way Competitive Companion sends it. */
        fun createTask() {
            val request = HttpRequest.newBuilder(URI("http://localhost:$port/"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(scenario.taskJson)).build()
            await("the listener on port $port", 1.minutes) {
                try {
                    HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding()).statusCode() == 200
                } catch (e: java.io.IOException) {
                    false
                }
            }
            val main = root.resolve(language.main)
            await("the source of the task, ${language.main}", 2.minutes) { main.exists() }
            assertTrue('$' !in main.readText(), "the template is filled in")
            await("the run configuration of the task", 1.minutes) { selectedConfiguration()?.getName() == task }
            assertEquals(CONFIGURATION_TYPE, selectedConfiguration()!!.getType().getId())
            ok("the task sent to port $port became ${language.main} and the run configuration $task")
        }

        /** 3, the second half: the solution, with a piece of the library in it. */
        fun solve() {
            for (file in language.library) {
                val target = root.resolve(file.file)
                Files.createDirectories(target.parent)
                target.writeText(file.text)
            }
            for (file in language.append) {
                val target = root.resolve(file.file)
                target.writeText(target.readText() + file.text)
            }
            val main = root.resolve(language.main)
            var text = main.readText()
            for (edit in language.edits) {
                assertEquals(1, text.split(edit.find).size - 1, "'${edit.find}' is in ${language.main} once")
                text = text.replace(edit.find, edit.replace)
            }
            main.writeText(text)
            refresh()
            ok("the solution is written")
        }

        /** The IDE sees what was written behind its back, and is done with what that makes it do. */
        fun refresh() {
            // File | Reload All from Disk
            driver.invokeAction("Synchronize")
            val main = root.resolve(language.main)
            val file = driver.utility<LocalFileSystemRef>().getInstance().refreshAndFindFileByPath(main.toString())!!
            await("the IDE to see the solution that was written", 1.minutes) {
                driver.withReadAction { service<DocumentManagerRef>().getDocument(file)?.getText() } == main.readText()
            }
            driver.waitForIndicators(project, 10.minutes)
        }

        fun selectedConfiguration(): RunSettingsRef? = driver.service<RunManagerRef>(project).getSelectedConfiguration()

        fun descriptors(name: String): List<RunDescriptorRef> =
            driver.service<RunContentManagerRef>(project).getAllDescriptors().filter { it.getDisplayName() == name }

        /** The tabs of the Build window, or null if it could not be asked. */
        fun builds(): List<String>? = try {
            driver.withContext(OnDispatcher.EDT) {
                driver.utility<ToolWindowManagerRef>().getInstance(project).getToolWindow("Build")
                    ?.getContentManager()?.getContents()?.map { "${it.getTabName()}/${it.getDisplayName()}" } ?: emptyList()
            }
        } catch (e: Exception) {
            println("[smoke] the Build window could not be asked: ${e.message}")
            null
        }

        /** 4: Run on the configuration of the task, and what the test runner window has then. */
        fun runTask() {
            val out = root.resolve(language.tests).resolve("1.out")
            Files.deleteIfExists(out)
            val rust = language.main.endsWith(".rs")
            val before = if (rust) builds() else null
            // the Run button: the selected configuration, which is the task's
            act("Run")
            await("the run of $task to end", 10.minutes) {
                descriptors(task).any { it.getProcessHandler()?.isProcessTerminated() == true }
            }
            val descriptor = descriptors(task).first { it.getProcessHandler()?.isProcessTerminated() == true }
            val tests = driver.cast(descriptor.getExecutionConsole()!!, ConsoleRef::class).getResultsViewer().getTestsRootNode()
            // the tree is filled from the output of the process, a moment after it ends
            await("the test runner to be done", 1.minutes) { !tests.isInProgress() }
            val leaves = tests.getAllTests().filter { it.isLeaf() }
            val report = leaves.joinToString { it.getName() + (if (it.isPassed()) " passed" else " FAILED") }
            assertEquals(0, descriptor.getProcessHandler()!!.getExitCode(), "the exit code of the run; tests: $report")
            assertTrue(leaves.isNotEmpty() && leaves.all { it.isPassed() }, "every test passed: $report")
            assertEquals(scenario.output, out.readText(), "${language.tests}/1.out")
            ok("Run passed in the test runner ($report) and 1.out is the expected output")
            if (rust) {
                // the task was built before its tests were started, and that build is in the Build window:
                // a tab that was not there before the run (what cargo told the IDE of the project is another)
                val builds = builds()
                println("[smoke] the Build window had $before, and has $builds")
                if (builds == null || before == null) {
                    finding("Run: the Build window could not be asked")
                } else if ((builds - before.toSet()).none { !it.startsWith("Sync") }) {
                    finding("Run: the Build window shows no build of the task; it had $before, and has $builds")
                } else {
                    ok("Run built the task in the Build window (${builds - before.toSet()})")
                }
                // and the tester built nothing: what cargo says of a build is not in the console of the run
                val said = try {
                    driver.withContext(OnDispatcher.EDT) {
                        driver.cast(descriptor.getExecutionConsole()!!, ConsoleRef::class).getConsole().let { it.flushDeferredText(); it.getText() }
                    }
                } catch (e: Exception) {
                    finding("Run: the console of the run could not be read: ${e.message}")
                    null
                }
                if (said != null) {
                    if ("Verdict" !in said) {
                        finding("Run: the console of the run does not show the tests; it shows:\n$said")
                    } else if ("Compiling" in said || "Finished `" in said || "built once more" in said) {
                        finding("Run: the tester built the task once more, in the console of the run:\n$said")
                    } else {
                        ok("Run shows the tests in its console, and no build")
                    }
                }
            }
        }

        /** 5: Debug on the configuration of the task stops at a breakpoint in the solution. */
        fun debug() {
            val main = root.resolve(language.main)
            val line = main.readText().lines().indexOf(language.breakpointText)
            assertTrue(line >= 0, "the line '${language.breakpointText}' is in the solution")
            // the file is named by its path in the project
            driver.toggleLineBreakpoint(language.main, line)
            if (language.id == "cpp") {
                println("[smoke] " + cmakeState())
            }
            act("Debug")
            try {
                awaitStop(main, line)
            } catch (e: AssertionError) {
                if (dialogs().any { NO_INTERPRETER in it }) {
                    val works = try {
                        pickInterpreter()
                        awaitStop(main, line, 1.minutes)
                        "with an interpreter picked in that dialog by hand it does stop at the breakpoint"
                    } catch (again: Throwable) {
                        "picking an interpreter in that dialog by hand did not help: ${again.message}"
                    }
                    throw AssertionError("${e.message}\n($works)", e)
                }
                throw e
            }
            ok("Debug stopped at ${language.main}:${line + 1}")
        }

        /**
         * Debug of a test that a program of the task makes, the second of three, chosen as the field "Only
         * tests" of the configuration chooses it: the tester leaves the test, and the solution reads it under
         * the debugger. The first and the third test have no case, and the second has one; the test in the
         * file has two. So the breakpoint, which is come to once for every case, is come to once, and then the
         * program ends: a debugger that read another test, or none, is seen.
         */
        fun debugGenerated() {
            val extension = language.main.substringAfterLast('.')
            val file = root.resolve(if (language.id == "rust") "tasks/$task/src/bin/${task}_extra_tests.rs" else "tasks/$task/extra_tests.$extension")
            assertTrue(!file.exists(), "the task has no program that makes tests yet")
            file.parent.createDirectories()
            file.writeText(when (language.id) {
                "rust" -> "fn main() {\n    match std::env::args().nth(1).as_deref() {\n        None => println!(\"3\"),\n" +
                    "        Some(\"2\") => println!(\"1\\n2 100\"),\n        _ => println!(\"0\"),\n    }\n}\n"
                "cpp" -> "#include <cstring>\n#include <iostream>\nint main(int argc, char** argv) {\n" +
                    "    if (argc < 2) { std::cout << 3 << std::endl; return 0; }\n" +
                    "    if (std::strcmp(argv[1], \"2\") == 0) { std::cout << \"1\\n2 100\\n\"; } else { std::cout << \"0\\n\"; }\n}\n"
                else -> "import sys\nif len(sys.argv) < 2:\n    print(3)\nelif sys.argv[1] == '2':\n    print(1)\n    print(2, 100)\nelse:\n    print(0)\n"
            })
            val main = root.resolve(language.main)
            val line = main.readText().lines().indexOf(language.breakpointText)
            assertTrue(line >= 0, "the line the breakpoint is on is in ${language.main}")
            val debugger = driver.service<DebuggerManagerRef>(project)
            val configuration = driver.cast(selectedConfiguration()!!.getConfiguration(), TaskConfigurationRef::class)
            val before = configuration.getTests()
            fun session() = debugger.getDebugSessions().firstOrNull { it.getSessionName() == "$task (debug)" }
            fun state(): String {
                val sessions = debugger.getDebugSessions().joinToString { it.getSessionName() + (if (it.isStopped()) " (stopped)" else "") }
                val runs = driver.service<RunContentManagerRef>(project).getAllDescriptors().joinToString {
                    "${it.getDisplayName()}: " + (it.getProcessHandler()?.let { p -> if (p.isProcessTerminated()) "exit ${p.getExitCode()}" else "running" } ?: "no process")
                }
                val told = driver.getNotifications(project).joinToString(" | ") { "${it.getTitle()}: ${it.getContent()}" }
                return "debug sessions: [$sessions]\nruns: [$runs]\nnotifications: [$told]"
            }
            try {
                driver.withContext(OnDispatcher.EDT) { configuration.setTests("extra/2") }
                act("Debug")
                try {
                    // (before the session the test is run by the tester, which builds the task and the program that makes the tests)
                    await("the debugger to stop at ${language.main}:${line + 1} on the generated test", 10.minutes) {
                        val asked = dialogs()
                        if (asked.isNotEmpty()) {
                            throw AssertionError("Debug opened a dialog instead of starting:\n" + asked.joinToString("\n"))
                        }
                        val refused = driver.getNotifications(project).filter {
                            it.getGroupId() == "Execution" || "generated test" in it.getContent() || "left no test" in it.getContent() ||
                                "Could not debug" in it.getContent()
                        }
                        if (refused.isNotEmpty()) {
                            throw AssertionError("Debug said: " + refused.joinToString { "${it.getTitle()} ${it.getContent()}" })
                        }
                        session()?.getCurrentPosition() != null
                    }
                } catch (e: AssertionError) {
                    throw AssertionError("${e.message}\n${state()}", e)
                }
                val stopped = session()!!
                assertEquals(line, stopped.getCurrentPosition()!!.getLine(), "the line the debugger stopped at (from 0)")
                // it is let go on, and ends: a test of two cases, the one in the file, would stop it once more
                driver.withContext(OnDispatcher.EDT) { stopped.resume() }
                try {
                    await("the program to end after the one case of the generated test", 2.minutes) { session() == null }
                } catch (e: AssertionError) {
                    val again = session()?.getCurrentPosition()?.getLine()
                    throw AssertionError("${e.message}" + (if (again != null) ": it stopped once more, at line $again (from 0), as on a test of more cases" else "") +
                        "\n${state()}", e)
                }
                val run = driver.service<RunContentManagerRef>(project).getAllDescriptors().firstOrNull { it.getDisplayName() == "$task (debug)" }
                assertEquals(0, run?.getProcessHandler()?.getExitCode(), "how the program ended\n${state()}")
                ok("Debug of a generated test debugged the solution on that test")
            } finally {
                try {
                    driver.withContext(OnDispatcher.EDT) { configuration.setTests(before) }
                } catch (e: Throwable) {
                    println("[smoke] the tests of the configuration were not set back: ${e.message}")
                }
                debugger.getDebugSessions().forEach { left ->
                    try {
                        driver.withContext(OnDispatcher.EDT) { left.stop() }
                    } catch (e: Throwable) {
                        // it is over already
                    }
                }
                file.deleteIfExists()
            }
        }

        /**
         * 6: Debug of a task whose solution is run twice: the runs are debugged one after the other, a
         * session each, the second one once the first has ended.
         */
        fun debugTwice() {
            val extension = language.main.substringAfterLast('.')
            // The task is given the part that runs it twice, as Edit Task gives it: from its template. It
            // is changed for a solution that knows nothing of two runs: the first run is sent the test as
            // it is, and stops at the breakpoint, which is on a line that is come to for every case of a
            // test; the second is sent a test of no cases, and ends without stopping there. So a run that
            // read what the other one was sent, or the test in the place of what it was sent, is seen.
            var part = root.resolve("templates/parts/run_twice.$extension").readText().replace("\$TASK", task)
            val changes = when (language.id) {
                "rust" -> listOf("    send(b\"first\");\n" to "", "    send(b\"second\");\n" to "    send(b\"0\");\n",
                    "for line in &printed {" to "for line in printed.iter().take(0) {")
                "cpp" -> listOf("cout << \"first\\n\" << test" to "cout << test", "    cout << \"second\\n\";\n" to "    cout << \"0\\n\";\n",
                    "cout << printed << flush;" to "cout << flush;")
                else -> listOf("    send(b\"first\")\n" to "", "    send(b\"second\")\n" to "    send(b\"0\")\n",
                    "for line in printed:" to "for line in printed[:0]:")
            }
            for ((find, replace) in changes) {
                assertEquals(1, part.replace("\r\n", "\n").split(find).size - 1, "the template of the part has '$find' once")
                part = part.replace("\r\n", "\n").replace(find, replace)
            }
            val file = root.resolve(if (language.id == "rust") "tasks/$task/src/bin/${task}_run_twice.rs" else "tasks/$task/run_twice.$extension")
            Files.createDirectories(file.parent)
            Files.writeString(file, part)
            val main = root.resolve(language.main)
            val line = main.readText().lines().indexOf(language.breakpointText)
            val debugger = driver.service<DebuggerManagerRef>(project)
            assertTrue(line >= 0, "the line the breakpoint is on is in ${language.main}")
            fun session(run: Int) = debugger.getDebugSessions().firstOrNull { it.getSessionName() == "$task (debug, run $run)" }
            /** The session of the run stops at the line. */
            fun awaitRun(run: Int) {
                try {
                    // (before the first run the task is run by its tester, which builds it)
                    await("run $run to stop at ${language.main}:${line + 1}", 10.minutes) {
                        val asked = dialogs()
                        if (asked.isNotEmpty()) {
                            throw AssertionError("Debug opened a dialog instead of starting:\n" + asked.joinToString("\n"))
                        }
                        // what the plugin says when the runs cannot be debugged one by one, and when a session cannot be started
                        val refused = driver.getNotifications(project).filter {
                            it.getGroupId() == "Execution" || "as it is" in it.getContent() || "Could not debug" in it.getContent()
                        }
                        if (refused.isNotEmpty()) {
                            throw AssertionError("Debug said: " + refused.joinToString { "${it.getTitle()} ${it.getContent()}" })
                        }
                        session(run)?.getCurrentPosition() != null
                    }
                } catch (e: AssertionError) {
                    val sessions = debugger.getDebugSessions().joinToString { it.getSessionName() + (if (it.isStopped()) " (stopped)" else "") }
                    val runs = driver.service<RunContentManagerRef>(project).getAllDescriptors().joinToString {
                        "${it.getDisplayName()}: " + (it.getProcessHandler()?.let { p -> if (p.isProcessTerminated()) "exit ${p.getExitCode()}" else "running" } ?: "no process")
                    }
                    val told = driver.getNotifications(project).joinToString(" | ") { "${it.getTitle()}: ${it.getContent()}" }
                    throw AssertionError("${e.message}\ndebug sessions: [$sessions]\nruns: [$runs]\nnotifications: [$told]", e)
                }
                assertEquals(line, session(run)!!.getCurrentPosition()!!.getLine(), "the line run $run stopped at (from 0)")
            }
            fun stop(run: Int) {
                val current = session(run)!!
                driver.withContext(OnDispatcher.EDT) { current.stop() }
                await("the debug session to end", 2.minutes) { debugger.getDebugSessions().isEmpty() }
            }
            /** The run of the second session, once there is one: its tab, which stays when the session is over. */
            fun second() = driver.service<RunContentManagerRef>(project).getAllDescriptors().firstOrNull { it.getDisplayName() == "$task (debug, run 2)" }
            // a first run that is stopped is the last: the second is not debugged
            act("Debug")
            awaitRun(1)
            assertTrue(second() == null, "the second run is not debugged while the first is")
            stop(1)
            // the plugin says that it is over with this Debug, and nothing comes after that
            await("the plugin to say that run 2 is not debugged", 2.minutes) {
                driver.getNotifications(project).any { "run 2 is not debugged" in it.getContent() }
            }
            Thread.sleep(5_000)
            assertTrue(debugger.getDebugSessions().isEmpty() && second() == null, "no run is debugged after one that was stopped: " +
                debugger.getDebugSessions().joinToString { it.getSessionName() })
            // And one that ends well is followed by the second. A Debug that is asked for while it is still
            // starting is not started: by the IDE, which starts a configuration once at a time, or by the
            // plugin, which says so. Either way there is one first run and one second.
            act("Debug")
            // (asked for right away, and not once what the first one runs in the background is over)
            driver.invokeAction("Debug", false)
            awaitRun(1)
            println("[smoke] a second Debug while the first was starting: " +
                (if (driver.getNotifications(project).any { "is still starting" in it.getContent() }) "the plugin said that one is starting" else "the IDE did not start it"))
            assertEquals(1, debugger.getDebugSessions().count { it.getSessionName() == "$task (debug, run 1)" }, "the sessions of the first run")
            assertTrue(debugger.getDebugSessions().none { "anew" in it.getSessionName() }, "no session of a Debug that was not asked for anyway: " +
                debugger.getDebugSessions().joinToString { it.getSessionName() })
            await("run 1 to end", 2.minutes) {
                // (asked in this order: a second run that comes once the first is gone is as it should be)
                val next = second()
                val current = session(1)
                if (current != null) {
                    assertTrue(next == null, "the second run is not debugged while the first is")
                    if (current.isSuspended()) {
                        driver.withContext(OnDispatcher.EDT) { current.resume() }
                    }
                }
                current == null
            }
            // the second run reads a test with no case in it: it ends, and well, without coming to the line
            await("run 2 to end without stopping at the breakpoint", 5.minutes) {
                val current = session(2)
                if (current != null && current.isSuspended()) {
                    throw AssertionError("run 2 stopped at line ${current.getCurrentPosition()?.getLine()}: it does not read what the second run was sent")
                }
                second()?.getProcessHandler()?.isProcessTerminated() == true
            }
            assertEquals(0, second()!!.getProcessHandler()!!.getExitCode(), "how the second run ended")
            await("the debug sessions to end", 2.minutes) { debugger.getDebugSessions().isEmpty() }
            ok("Debug of a run twice task debugged its two runs, one after the other")
        }

        /** The debugger stops at the line, in a session of the configuration the task was handed to; the session is ended. */
        fun awaitStop(main: Path, line: Int, timeout: Duration = 5.minutes) {
            val debugger = driver.service<DebuggerManagerRef>(project)
            try {
                await("the debugger to stop at ${language.main}:${line + 1}", timeout) {
                    val asked = dialogs()
                    if (asked.isNotEmpty()) {
                        throw AssertionError("Debug opened a dialog instead of starting:\n" + asked.joinToString("\n"))
                    }
                    val refused = driver.getNotifications(project).filter { it.getGroupId() == "Execution" }
                    if (refused.isNotEmpty()) {
                        throw AssertionError("Debug did not start: " + refused.joinToString { "${it.getTitle()} ${it.getContent()}" })
                    }
                    debugger.getCurrentSession()?.getCurrentPosition() != null
                }
            } catch (e: AssertionError) {
                val sessions = debugger.getDebugSessions().joinToString { it.getSessionName() + (if (it.isStopped()) " (stopped)" else "") }
                val runs = driver.service<RunContentManagerRef>(project).getAllDescriptors().joinToString {
                    "${it.getDisplayName()}: " + (it.getProcessHandler()?.let { p -> if (p.isProcessTerminated()) "exit ${p.getExitCode()}" else "running" } ?: "no process")
                }
                throw AssertionError("${e.message}\ndebug sessions: [$sessions]\nruns: [$runs]", e)
            }
            val session = debugger.getCurrentSession()!!
            val position = session.getCurrentPosition()!!
            assertEquals(main.toString(), position.getFile().getPath(), "the file the debugger stopped in")
            assertEquals(line, position.getLine(), "the line the debugger stopped at (from 0)")
            assertTrue(session.isSuspended(), "the session is suspended")
            assertEquals("$task (debug)", session.getSessionName(), "the session is of the configuration the task was handed to")
            // the console of the session: the test the solution reads is named there before anything it prints
            val console = try {
                driver.withContext(OnDispatcher.EDT) {
                    session.getConsoleView()?.let { it.flushDeferredText(); it.getText() }
                }
            } catch (e: Throwable) {
                // the console of RustRover and of PyCharm is not the console of the platform: not checked there
                println("[smoke] the debug console is not read in this IDE: ${e.message}")
                null
            }
            if (console != null) {
                println("[smoke] debug console at the breakpoint:\n$console")
                if ("Input:" in console && "Output:" in console) {
                    ok("Debug console names the test and shows its input")
                } else {
                    finding("Debug: the console does not show the test the solution reads; it shows:\n$console")
                }
            }
            driver.withContext(OnDispatcher.EDT) { session.stop() }
            await("the debug session to end", 2.minutes) { debugger.getDebugSessions().isEmpty() }
        }

        /**
         * In the dialog PyCharm shows for a configuration that has no interpreter: the first interpreter it
         * offers, and Debug. Tells what else of the hand-over works when this one thing is put right.
         */
        fun pickInterpreter() {
            val dialog = driver.ui.x("//div[@class='MyDialog']")
            val combos = dialog.xx(JComboBoxUiComponent::class.java) { byType("javax.swing.JComboBox") }.list()
            val interpreters = combos.firstOrNull { combo -> combo.listValues().any { ".venv" in it || "Python 3" in it } }
                ?: throw AssertionError("no list of interpreters in the dialog; lists: " + combos.map { it.listValues() })
            val values = interpreters.listValues()
            println("[smoke] interpreters offered: $values")
            interpreters.selectItem(values.first { ".venv" in it || "Python 3" in it })
            dialog.x { and(byType("javax.swing.JButton"), byAccessibleName("Debug")) }.click()
        }

        /**
         * Copy Source builds the task, which writes the submission, and puts it on the clipboard. The file
         * is left as the run made it: cargo has no reason to write it again if it is removed.
         */
        fun copySource() {
            val submission = root.resolve(language.submission)
            act("copySource")
            try {
                await("Copy Source to say it is done", 10.minutes) { notifications().contains("copied to the clipboard") }
            } catch (e: AssertionError) {
                throw AssertionError("${e.message}\nnotifications:\n${notifications()}", e)
            }
            val source = submission.readText()
            for (text in language.submissionHas) {
                assertTrue(text in source, "the submission has '$text'")
            }
            for (text in language.submissionLacks) {
                assertTrue(text !in source, "the submission has no '$text'")
            }
            val clipboard = driver.utility<ClipboardUtilRef>().getTextInClipboard()
            assertEquals(source, clipboard, "the clipboard")
            ok("Copy Source wrote ${language.submission} and put it on the clipboard")
        }

        /**
         * A button of the toolbar is pressed, once the IDE is done with what it is doing: while it indexes,
         * the actions of CHelper are not there ("will be available once project analysis is finished").
         */
        fun act(action: String) {
            driver.waitForIndicators(project, 10.minutes)
            driver.invokeAction(action, false)
        }

        /** What CLion knows of the CMake project, which is where it takes the program to debug from. */
        fun cmakeState(): String = try {
            val workspace = driver.utility<CMakeWorkspaceRef>().getInstance(project)
            "CLion's CMake workspace: initialized=${workspace.isInitialized()}, targets=${workspace.getModelTargets().map { it.getName() }}"
        } catch (e: Throwable) {
            "CLion's CMake workspace could not be asked: ${e.message?.lineSequence()?.firstOrNull { it.isNotBlank() }}"
        }

        /** Cancel in every dialog that is open, so that the IDE can be closed. */
        fun closeDialogs() {
            try {
                for (dialog in driver.ui.xx("//div[@class='MyDialog']").list()) {
                    dialog.x { byAccessibleName("Cancel") }.click()
                }
            } catch (e: Throwable) {
                println("[smoke] could not close a dialog: ${e.message}")
            }
        }

        fun notifications(): String = (driver.getNotifications(project) + driver.getNotifications(null)).joinToString("\n") { "  [${it.getGroupId()}] ${it.getTitle()} ${it.getContent()}" }
    }

    companion object {
        const val PLUGIN_ID = "CHelper"
        const val CONFIGURATION_TYPE = "CHelperRustTask"
        const val CLION_WIZARD = "Open Project Wizard"

        /** What PyCharm says in the dialog of a configuration it cannot run for want of an interpreter. */
        const val NO_INTERPRETER = "<No interpreter>"

        /** What the settings dialog calls the languages. */
        val TITLES = mapOf("rust" to "Rust", "cpp" to "C++", "python" to "Python")

        /** What tells an error of the plugin from the other errors an IDE has in its log. */
        val PLUGIN_MARKS = listOf("net.egork.", "Plugin: $PLUGIN_ID]", "plugin $PLUGIN_ID")
        private val LOG_LINE = Regex("^\\d{4}-\\d{2}-\\d{2} [\\d:,]+ \\[ *\\d+] +(\\w+) ")

        fun await(what: String, timeout: Duration, condition: () -> Boolean) {
            val deadline = System.nanoTime() + timeout.inWholeNanoseconds
            while (true) {
                if (condition()) {
                    return
                }
                if (System.nanoTime() > deadline) {
                    throw AssertionError("Waited $timeout for $what")
                }
                Thread.sleep(500)
            }
        }
    }
}
