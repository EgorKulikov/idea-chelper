package net.egork.chelper

import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import net.egork.chelper.rust.Language
import net.egork.chelper.rust.RustActions
import net.egork.chelper.rust.RustSettings
import net.egork.chelper.rust.RustSettingsDialog
import net.egork.chelper.rust.RustStarter
import net.egork.chelper.rust.RustSupport
import net.egork.chelper.rust.RustTaskConfiguration
import net.egork.chelper.rust.RustTaskSettings
import net.egork.chelper.rust.RustTasks
import net.egork.chelper.rust.RustWorkspace
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * A project with nothing in it becomes a C++ project of tasks by saving the project settings: tasks are
 * made, get parts, are archived and restored. Where cmake and a compiler are there, a task is also built
 * and run on its tests for real, by the script the IDE runs.
 */
class CppTaskTest : JavaCodeInsightFixtureTestCase() {
    private lateinit var root: File

    override fun setUp() {
        super.setUp()
        root = File(project.basePath!!)
        root.mkdirs()
        project.getService(RustWorkspace.Holder::class.java).forget()
    }

    private val task = """{"name": "A. Sum", "group": "Codeforces - Probe Round", "url": "https://codeforces.com/contest/1/problem/A",
        "interactive": false, "timeLimit": 1000, "tests": [{"input": "2\n1 2\n-3 4\n", "output": "3\n1\n"}],
        "testType": "multiNumber", "input": {"type": "stdin"}, "output": {"type": "stdout"}}"""

    private fun cpp() = RustSettings(language = Language.CPP)

    fun testTheListOfFilesIsWhatThereIs() {
        val directory = File("src/main/resources/starter/cpp")
        val files = directory.walkTopDown().filter { it.isFile && it.name != "files.txt" }
            .map { it.relativeTo(directory).path.replace('\\', '/') }.sorted().toList()
        assertEquals(files, RustStarter.files(Language.CPP).sorted())
    }

    fun testEmptyProject() {
        assertNull(RustWorkspace.of(project))
        assertTrue(RustStarter.isNeeded(root.toPath(), cpp()))

        RustActions.configure(project, cpp(), true)

        val workspace = RustWorkspace.of(project)
        assertNotNull("the project is a C++ project now", workspace)
        workspace!!
        assertEquals(Language.CPP, workspace.language)
        assertFalse(RustStarter.isNeeded(root.toPath(), workspace.settings))
        val properties = File(root, "chelper.properties").readText()
        assertTrue(properties, properties.contains("language=cpp") && properties.contains("outputFile=output/main.cpp") &&
            properties.contains("cppSubmitLanguage=c++") && properties.contains("cmakeArguments="))
        assertFalse(properties, properties.contains("cargoArguments") || properties.contains("rustSubmitLanguage"))
        for (file in listOf("CMakeLists.txt", "tools/tester.cpp", "tools/inliner.cpp", "tools/chelper.cmake",
            "templates/main.cpp", "templates/snippets.cpp", "library/README.md", ".gitignore")) {
            assertTrue(file, File(root, file).isFile)
        }
        assertEquals(listOf("brute", "checker", "interactor", "stress"), RustTaskSettings.parts(workspace))
        assertFalse(RustTasks.canArchiveWithTests(workspace))

        // a task: a directory with a plain main.cpp, and nothing to add to the project
        val manifest = File(root, "CMakeLists.txt").readText()
        val created = RustTasks.create(workspace, RustTasks.parse(task))
        assertEquals("a_sum", created.task)
        assertFalse(created.existed)
        assertEquals(manifest, File(root, "CMakeLists.txt").readText())
        assertTrue(workspace.hasTask("a_sum"))
        val main = File(root, "tasks/a_sum/main.cpp").readText()
        assertFalse(main, main.contains("$"))
        assertTrue(main, main.contains("void solve() {\n    \n}\n\nvoid run() {\n    int tests;\n    cin >> tests;\n" +
            "    while (tests-- > 0) {\n        solve();\n    }\n}\n"))
        // the pieces that are empty leave no line behind
        assertTrue(main, main.endsWith("int main() {\n    ios::sync_with_stdio(false);\n    cin.tie(nullptr);\n    run();\n}\n"))
        assertEquals("    ", main.lines()[created.line - 1])
        assertEquals(5, created.column)
        assertEquals("2\n1 2\n-3 4\n", File(root, "tasks/a_sum/tests/1.in").readText())
        assertEquals("3\n1\n", File(root, "tasks/a_sum/tests/1.ans").readText())
        assertFalse(File(root, "tasks/a_sum/src").exists() || File(root, "tasks/a_sum/Cargo.toml").exists())
        // the same task again is the task that is there
        assertTrue(RustTasks.create(workspace, RustTasks.parse(task)).existed)

        // an interactive one that reads a file
        val interactive = RustTasks.create(workspace, RustTasks.parse(task.replace("A. Sum", "B. Guess").replace("problem/A", "problem/B")
            .replace("\"interactive\": false", "\"interactive\": true").replace("multiNumber", "single")
            .replace("{\"type\": \"stdin\"}", "{\"type\": \"file\", \"fileName\": \"guess.in\"}")))
        val guess = File(root, "tasks/${interactive.task}/main.cpp").readText()
        assertTrue(guess, guess.contains("void run() {\n    solve();\n}"))
        assertTrue(guess, guess.contains("    freopen(\"guess.in\", \"r\", stdin);\n    run();\n}"))
        assertFalse(guess, guess.contains("sync_with_stdio") || guess.contains("$"))

        // a name the build has taken gets another
        val named = RustTasks.create(workspace, RustTasks.parse(task.replace("A. Sum", "Test").replace("problem/A", "problem/T")))
        assertEquals("test_2", named.task)

        // how it is run: the script of the project, told the task and the build
        val configuration = RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration
        assertEquals(listOf("cmake", "-DTASK=a_sum", "-DACTION=run", "-DCONFIG=Debug", "-DTASKS=tasks", "-P", "tools/chelper.cmake"),
            configuration.cargoCommand(workspace, true))
        RustTaskSettings.setRelease(workspace, "a_sum", true)
        workspace.settings.cargoArguments = "-G Ninja"
        assertEquals(listOf("cmake", "-DTASK=a_sum", "-DACTION=run", "-DCONFIG=Release", "-DTASKS=tasks", "-DCONFIGURE=-G Ninja",
            "-P", "tools/chelper.cmake"), configuration.cargoCommand(workspace, true))
        workspace.settings.cargoArguments = ""

        // parts are files next to the solution
        val stress = RustTaskSettings.createPart(workspace, "a_sum", "stress")
        assertEquals(File(root, "tasks/a_sum/stress.cpp"), stress.toFile())
        assertTrue(stress.toFile().readText().startsWith("// The stress set of a_sum: prints a test."))
        assertTrue(RustTaskSettings.isUntouched(workspace, "a_sum", "stress"))
        assertEquals(setOf("stress"), RustTaskSettings.read(workspace, "a_sum").parts)

        cmake(workspace)

        // archived: the solution, its part under its name, the description with the tests
        File(root, "tasks/a_sum/main.cpp").appendText("// solved\n")
        val solved = File(root, "tasks/a_sum/main.cpp").readText()
        val part = stress.toFile().readText()
        RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION)
        assertFalse(File(root, "tasks/a_sum").exists())
        val archived = File(root, "archive").walkTopDown().filter { it.isFile }.toList().sortedBy { it.name }
        assertEquals(listOf("a_sum.cpp", "a_sum.json", "a_sum_stress.cpp"), archived.map { it.name })
        assertEquals(solved, archived[0].readText())
        assertEquals(manifest, File(root, "CMakeLists.txt").readText())

        // and restored
        try {
            RustTasks.restore(workspace, archived[2].toPath())
            fail()
        } catch (e: java.io.IOException) {
            assertEquals("it is the stress of the task a_sum: restore a_sum.cpp", e.message)
        }
        val restored = RustTasks.restore(workspace, archived[0].toPath())
        assertEquals("a_sum", restored.task)
        assertTrue(restored.described)
        assertEquals(solved, File(root, "tasks/a_sum/main.cpp").readText())
        assertEquals(part, File(root, "tasks/a_sum/stress.cpp").readText())
        assertEquals("3\n1\n", File(root, "tasks/a_sum/tests/1.ans").readText())
        assertEquals(1000L, RustTaskSettings.read(workspace, "a_sum").timeLimit)

        // nothing of the project is written over when it is set up again
        File(root, "templates/main.cpp").appendText("// mine\n")
        File(root, "tools/tester.cpp").appendText("// mine\n")
        File(root, "templates/snippets.cpp").delete()
        assertEquals(listOf("the templates in templates"), RustStarter.create(root.toPath(), workspace.settings))
        assertTrue(File(root, "templates/main.cpp").readText().endsWith("// mine\n"))
        assertTrue(File(root, "tools/tester.cpp").readText().endsWith("// mine\n"))
        assertEquals(manifest, File(root, "CMakeLists.txt").readText())
    }

    /** Builds and runs the task for real: its tests pass, and the submission is the solution with its library. */
    private fun cmake(workspace: RustWorkspace) {
        fun available(vararg command: String) = try {
            ProcessBuilder(*command).redirectErrorStream(true).start().also { it.inputStream.readBytes() }.waitFor() == 0
        } catch (e: Exception) {
            false
        }
        if (!available("cmake", "--version") || !(available("c++", "--version") || available("cl"))) {
            return
        }
        File(root, "library/add.hpp").writeText("#pragma once\n#include <vector>\ninline long long add(long long a, long long b) { return a + b; }\n")
        val main = File(root, "tasks/a_sum/main.cpp")
        val before = main.readText()
        main.writeText(before.replaceFirst("using namespace std;\n", "using namespace std;\n\n#include \"add.hpp\"\n" +
            "#ifdef LOCAL\n#define LOG(x) cerr << x << endl\n#else\n#define LOG(x)\n#endif\n")
            .replaceFirst("    \n", "    long long a, b;\n    cin >> a >> b;\n    LOG(a);\n    cout << add(a, b) << \"\\n\";\n"))
        fun run(environment: Map<String, String> = emptyMap()): String {
            val configuration = RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration
            val builder = ProcessBuilder(configuration.cargoCommand(workspace, true)).directory(root).redirectErrorStream(true)
            builder.environment().putAll(environment)
            val process = builder.start()
            process.outputStream.close()
            val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
            assertTrue(output, process.waitFor(10, TimeUnit.MINUTES))
            assertEquals(output, 0, process.exitValue())
            return output
        }
        val output = run(mapOf("CHELPER_TEAMCITY" to "1"))
        assertTrue(output, output.contains("tests passed") && output.contains("Verdict: \u001B[32mOK"))
        assertTrue(output, output.contains("##teamcity[testStarted name='Test 1' locationHint='chelper-rust://a_sum/1']"))
        assertFalse(output, output.contains("failed"))
        assertEquals("3\n1\n", File(root, "tasks/a_sum/tests/1.out").readText())
        val submission = File(root, "output/main.cpp").readText()
        assertTrue(submission, submission.contains("inline long long add(") && submission.contains("#define LOG(x)\n"))
        assertFalse(submission, submission.contains("add.hpp") || submission.contains("LOCAL") || submission.contains("pragma") ||
            submission.contains("cerr"))
        assertEquals(1, Regex("#include <vector>").findAll(submission).count())

        // a wrong answer is one, and a stress set finds a test that fails
        File(root, "tasks/a_sum/tests/1.ans").writeText("3\n2\n")
        val wrong = run(mapOf("CHELPER_TEAMCITY" to "1"))
        assertTrue(wrong, wrong.contains("testFailed name='Test 1' message='Wrong Answer (token #2: expected |'2|', found |'1|')'"))
        File(root, "tasks/a_sum/tests/1.ans").writeText("3\n1\n")
        File(root, "tasks/a_sum/stress.cpp").writeText("#include <iostream>\nint main(int, char** argv) {\n" +
            "    std::cout << 1 << \"\\n\" << argv[1] << \" 1\\n\";\n}\n")
        File(root, "tasks/a_sum/brute.cpp").writeText("#include <iostream>\nint main() {\n    int t;\n    long long a, b;\n" +
            "    std::cin >> t >> a >> b;\n    std::cout << (a == 5 ? 0 : a + b) << \"\\n\";\n}\n")
        val stressed = run(mapOf("CHELPER_STRESS" to "1"))
        assertTrue(stressed, stressed.contains("Generated test 5 failed and is now test _1"))
        assertEquals("1\n5 1\n", File(root, "tasks/a_sum/tests/_1.in").readText())
        assertEquals("0\n", File(root, "tasks/a_sum/tests/_1.ans").readText())
        File(root, "tasks/a_sum/tests/_1.in").delete()
        File(root, "tasks/a_sum/tests/_1.ans").delete()
        File(root, "tasks/a_sum/brute.cpp").delete()
        File(root, "tasks/a_sum/stress.cpp").delete()
        RustTaskSettings.createPart(workspace, "a_sum", "stress")
        main.writeText(before)
        File(root, "build").deleteRecursively()
        File(root, "output").deleteRecursively()
        File(root, "tasks/a_sum/tests").listFiles()!!.filter { it.name.endsWith(".out") }.forEach { it.delete() }
    }

    fun testSettings() {
        // the tasks and the submission are where the settings say
        val properties = java.util.Properties()
        properties.setProperty("defaultDirectory", "problems")
        properties.setProperty("outputFile", "out/submission.cpp")
        val settings = RustSettings(properties, Language.CPP)
        assertNull(RustStarter.layoutProblem(settings))
        RustActions.configure(project, settings, true)
        val manifest = File(root, "CMakeLists.txt").readText()
        assertTrue(manifest, manifest.contains("\${CMAKE_SOURCE_DIR}/problems/*/*.cpp") &&
            manifest.contains("\${CMAKE_SOURCE_DIR}/out/submission.cpp"))
        val workspace = RustWorkspace.of(project)!!
        assertEquals("a_sum", RustTasks.create(workspace, RustTasks.parse(task)).task)
        assertTrue(File(root, "problems/a_sum/main.cpp").isFile)
        val configuration = RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration
        assertTrue(configuration.cargoCommand(workspace, true).contains("-DTASKS=problems"))

        // a project that is not set up yet: the language is chosen, and what depends on it follows
        val dialog = RustSettingsDialog(project, RustSettings(), false, true) { true }
        try {
            assertEquals(Language.RUST, dialog.result().language)
            assertEquals("main/src/main.rs", dialog.result().outputFile)
            dialog.choose(Language.CPP)
            val chosen = dialog.result()
            assertEquals(Language.CPP, chosen.language)
            assertEquals("output/main.cpp", chosen.outputFile)
            assertEquals("c++", chosen.submitLanguage)
            assertFalse(chosen.enableUnitTests)
            assertTrue(dialog.createStarter)
        } finally {
            dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE)
        }
    }

    fun testRustProjectIsStillOne() {
        // chelper.properties names the language; without the manifest of it the project is none
        File(root, "chelper.properties").writeText("language=cpp\n")
        project.getService(RustWorkspace.Holder::class.java).forget()
        assertNull(RustWorkspace.of(project))
        File(root, "CMakeLists.txt").writeText("project(x)\n")
        project.getService(RustWorkspace.Holder::class.java).forget()
        assertEquals(Language.CPP, RustWorkspace.of(project)!!.language)
        File(root, "chelper.properties").writeText("language=rust\n")
        project.getService(RustWorkspace.Holder::class.java).forget()
        assertNull(RustWorkspace.of(project))
    }
}
