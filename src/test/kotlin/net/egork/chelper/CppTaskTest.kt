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
        for (file in listOf("CMakeLists.txt", "tools/tester.cpp", "tools/inliner.cpp", "tools/chelper.cmake", "tools/settings.cmake",
            "templates/main.cpp", "templates/snippets.cpp", "library/README.md", ".gitignore")) {
            assertTrue(file, File(root, file).isFile)
        }
        assertEquals(listOf("brute", "checker", "extra_tests", "interactor", "run_twice", "stress"), RustTaskSettings.parts(workspace))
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
        // on the judge only: here it reads what the tester gives it
        assertTrue(guess, guess.contains("#ifndef LOCAL\n    freopen(\"guess.in\", \"r\", stdin);\n#endif\n    run();\n}"))
        // and one whose input is a file with a name like that
        val pattern = RustTasks.create(workspace, RustTasks.parse(task.replace("A. Sum", "C. Cup").replace("problem/A", "problem/C")
            .replace("{\"type\": \"stdin\"}", "{\"type\": \"regex\", \"pattern\": \"cup.*[.]txt\"}")))
        val cup = File(root, "tasks/${pattern.task}/main.cpp").readText()
        assertTrue(cup, cup.contains("regex_match(name, regex(\"cup.*[.]txt\"))") && !cup.contains("$"))
        RustTasks.archive(workspace, pattern.task, RustTasks.Archive.DELETE)
        assertFalse(guess, guess.contains("sync_with_stdio") || guess.contains("$"))

        // a name the build has taken gets another
        val named = RustTasks.create(workspace, RustTasks.parse(task.replace("A. Sum", "Test").replace("problem/A", "problem/T")))
        assertEquals("test_2", named.task)

        // how it is run: the script of the project, told the task and the build
        val configuration = RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration
        // the build before a run is of a Rust task: the run of this one is not that runner's
        assertFalse(net.egork.chelper.rust.RustBuildRunner().canRun("Run", configuration))
        assertFalse(com.intellij.execution.runners.ProgramRunner.getRunner("Run", configuration) is net.egork.chelper.rust.RustBuildRunner)
        assertEquals(listOf("cmake", "-DTASK=a_sum", "-DACTION=run", "-DCONFIG=Debug", "-P", "tools/chelper.cmake"),
            configuration.cargoCommand(workspace, true))
        RustTaskSettings.setRelease(workspace, "a_sum", true)
        workspace.settings.cargoArguments = "-G Ninja"
        assertEquals(listOf("cmake", "-DTASK=a_sum", "-DACTION=run", "-DCONFIG=Release", "-DCONFIGURE=-G Ninja",
            "-P", "tools/chelper.cmake"), configuration.cargoCommand(workspace, true))
        workspace.settings.cargoArguments = ""

        // parts are files next to the solution
        val stress = RustTaskSettings.createPart(workspace, "a_sum", "stress")
        assertEquals(File(root, "tasks/a_sum/stress.cpp"), stress.toFile())
        assertTrue(stress.toFile().readText().startsWith("// The stress set of a_sum: prints a test."))
        assertTrue(RustTaskSettings.isUntouched(workspace, "a_sum", "stress"))
        assertEquals(setOf("stress"), RustTaskSettings.read(workspace, "a_sum").parts)

        cmake(workspace)

        // archived: the solution, its part in the directory of the task, the description with the tests
        File(root, "tasks/a_sum/main.cpp").appendText("// solved\n")
        val solved = File(root, "tasks/a_sum/main.cpp").readText()
        val part = stress.toFile().readText()
        RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION)
        assertFalse(File(root, "tasks/a_sum").exists())
        val archived = File(root, "archive").walkTopDown().filter { it.isFile }.toList().sortedBy { it.name }
        assertEquals(listOf("a_sum.cpp", "a_sum.json", "stress.cpp"), archived.map { it.name })
        assertEquals(solved, archived[0].readText())
        assertEquals("the part is in the directory of the task", "a_sum", archived[2].parentFile.name)
        assertEquals(archived[0].parentFile, archived[2].parentFile.parentFile)
        assertEquals(manifest, File(root, "CMakeLists.txt").readText())

        // and restored
        val restored = RustTasks.restore(workspace, archived[0].toPath())
        assertEquals("a_sum", restored.task)
        assertTrue(restored.described)
        assertEquals(solved, File(root, "tasks/a_sum/main.cpp").readText())
        assertEquals(part, File(root, "tasks/a_sum/stress.cpp").readText())
        assertEquals("3\n1\n", File(root, "tasks/a_sum/tests/1.ans").readText())
        assertEquals(1000L, RustTaskSettings.read(workspace, "a_sum").timeLimit)

        // archived with its tests: the task is kept as it is where the project keeps its tests, and is one of them
        workspace.settings.enableUnitTests = true
        workspace.settings.testDirectory = "library_tests"
        workspace.settings.save(root.toPath())
        assertTrue(RustTasks.canArchiveWithTests(workspace))
        val solution = File(root, "tasks/a_sum/main.cpp")
        solution.writeText(solution.readText().replaceFirst("    \n", "    long long a, b;\n    cin >> a >> b;\n    cout << a + b << \"\\n\";\n"))
        File(root, "tasks/a_sum/tests/1.out").writeText("left by a run\n")
        RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS)
        assertFalse(File(root, "tasks/a_sum").exists())
        assertEquals(listOf("main.cpp", "stress.cpp", "task.json", "tests/1.ans", "tests/1.in"),
            File(root, "library_tests/a_sum").walkTopDown().filter { it.isFile }
                .map { it.relativeTo(File(root, "library_tests/a_sum")).path.replace('\\', '/') }.sorted().toList())
        if (canBuild()) {
            val tests = run(listOf("cmake", "-DACTION=tests", "-DCONFIG=Debug", "-P", "tools/chelper.cmake"))
            // "100% tests passed, 0 tests failed out of 1", and without the failed ones from CMake 4.2
            assertTrue(tests, Regex("100% tests passed.* out of 1").containsMatchIn(tests))
            // a change of the library that breaks the old solution is seen
            File(root, "library_tests/a_sum/tests/1.ans").writeText("3\n2\n")
            val broken = run(listOf("cmake", "-DACTION=tests", "-DCONFIG=Debug", "-P", "tools/chelper.cmake"), false)
            assertTrue(broken, broken.contains("Some of the tests failed") && broken.contains("a_sum"))
        }
        // one of that name is there now
        RustTasks.restore(workspace, archived[0].toPath())
        try {
            RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS)
            fail()
        } catch (e: java.io.IOException) {
            assertTrue(e.message, e.message!!.contains("there is a test called a_sum already"))
        }
        assertTrue(workspace.hasTask("a_sum"))
        File(root, "build").deleteRecursively()

        // nothing of the project is written over when it is set up again
        File(root, "templates/main.cpp").appendText("// mine\n")
        File(root, "tools/tester.cpp").appendText("// mine\n")
        File(root, "templates/snippets.cpp").delete()
        assertEquals(listOf("the templates in templates"), RustStarter.create(root.toPath(), workspace.settings))
        assertTrue(File(root, "templates/main.cpp").readText().endsWith("// mine\n"))
        assertTrue(File(root, "tools/tester.cpp").readText().endsWith("// mine\n"))
        assertEquals(manifest, File(root, "CMakeLists.txt").readText())
    }

    /** Whether tasks can be built here for real; if not, that is said, see [missing]. */
    private fun canBuild(): Boolean = !missing("${javaClass.simpleName}.$name: building a task for real", Tools.noCpp())

    /** Runs a command in the project, as the IDE does; returns what it printed. */
    private fun run(command: List<String>, succeeds: Boolean = true, environment: Map<String, String> = emptyMap()): String {
        val builder = ProcessBuilder(command).directory(root).redirectErrorStream(true)
        builder.environment().putAll(environment)
        val process = builder.start()
        process.outputStream.close()
        // a run that never ends is a failure, not a test that never ends
        val reading = java.util.concurrent.CompletableFuture.supplyAsync { process.inputStream.readBytes() }
        val output = try {
            reading.get(10, TimeUnit.MINUTES).toString(Charsets.UTF_8)
        } catch (late: java.util.concurrent.TimeoutException) {
            process.toHandle().descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            throw AssertionError("it did not end in ten minutes: $command")
        }
        assertTrue(output, process.waitFor(1, TimeUnit.MINUTES))
        assertEquals(output, succeeds, process.exitValue() == 0)
        return output
    }

    /** Builds and runs the task for real: its tests pass, and the submission is the solution with its library. */
    private fun cmake(workspace: RustWorkspace) {
        if (!canBuild()) {
            return
        }
        File(root, "library/add.hpp").writeText("#ifndef ADD_HPP\n#define ADD_HPP\n#include <vector>\n" +
            "// the sum\ninline long long add(long long a, long long b) { return a + b; }\n" +
            "// nobody needs it\ninline long long subtract(long long a, long long b) { return a - b; }\n" +
            "struct Unused {\n    int x;\n};\n#endif\n")
        val main = File(root, "tasks/a_sum/main.cpp")
        val before = main.readText()
        rewrite(main, before.replaceFirst("using namespace std;\n", "using namespace std;\n\n#include \"add.hpp\"\n" +
            "#ifdef LOCAL\n#define LOG(x) cerr << x << endl\n#else\n#define LOG(x)\n#endif\n")
            .replaceFirst("    \n", "    long long a, b;\n    cin >> a >> b;\n    LOG(a);\n    cout << add(a, b) << \"\\n\";\n"))
        fun run(environment: Map<String, String> = emptyMap(), succeeds: Boolean = true): String {
            val configuration = RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration
            return run(configuration.cargoCommand(workspace, true), succeeds, environment)
        }
        val output = run(mapOf("CHELPER_TEAMCITY" to "1"))
        assertTrue(output, output.contains("tests passed") && output.contains("Verdict: \u001B[32mOK"))
        assertTrue(output, output.contains("##teamcity[testStarted name='Test 1' locationHint='chelper-rust://a_sum/1']"))
        assertFalse(output, output.contains("failed"))
        // the file is what the program wrote: on Windows its lines end with a carriage return too
        assertEquals("3\n1\n", File(root, "tasks/a_sum/tests/1.out").readText().replace("\r\n", "\n"))
        val submission = File(root, "output/main.cpp").readText()
        assertTrue(submission, submission.contains("// the sum\ninline long long add(") && submission.contains("#define LOG(x)\n"))
        assertFalse(submission, submission.contains("add.hpp") || submission.contains("LOCAL") || submission.contains("ADD_HPP") ||
            submission.contains("cerr"))
        // what the solution does not use of the library is not in it
        assertFalse(submission, submission.contains("subtract") || submission.contains("Unused") || submission.contains("nobody"))
        // asked for by itself, the submission is also compiled
        File(root, "output/main.cpp").delete()
        run(RustTaskConfiguration.cmakeCommand(workspace, "a_sum", "submission", false))
        assertEquals(submission, File(root, "output/main.cpp").readText())
        // told where to write it, the script writes this submission there too: a file no other task writes
        val own = net.egork.chelper.rust.RustActions.ownSubmission(workspace)
        run(RustTaskConfiguration.cmakeCommand(workspace, "a_sum", "submission", false),
            environment = mapOf(net.egork.chelper.rust.RustActions.SUBMISSION_VARIABLE to own))
        assertEquals(submission, File(root, own).readText())
        File(root, "build/chelper").deleteRecursively()

        // tests that a program makes are run after the ones in files
        File(root, "tasks/a_sum/extra_tests.cpp").writeText("#include <iostream>\nint main(int argc, char** argv) {\n" +
            "    if (argc < 2) {\n        std::cout << 3 << std::endl;\n        return 0;\n    }\n" +
            "    std::cout << 1 << \"\\n\" << argv[1] << \" 100\\n\";\n}\n")
        val extra = run(mapOf("CHELPER_TEAMCITY" to "1"))
        assertTrue(extra, extra.contains("##teamcity[testSuiteStarted name='Extra tests']") &&
            extra.contains("##teamcity[testStarted name='Extra test 2' locationHint='chelper-extra://a_sum/2']") && extra.contains("\n102\n"))
        assertFalse(extra, extra.contains("testFailed"))
        // and not when tests are chosen
        assertFalse(run(mapOf("CHELPER_TEAMCITY" to "1", "CHELPER_TESTS" to "1")).contains("Extra test"))
        // one of them is run by its number, with no stored test, or with the stored tests that are named
        val one = run(mapOf("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "2"))
        assertTrue(one, one.contains("name='Extra test 2'") && !one.contains("name='Extra test 1'") && !one.contains("name='Extra test 3'") &&
            !one.contains("name='Test 1'"))
        // (a number is one however many noughts are before it; none of them chosen, and no stored test named, nothing is run)
        val padded = run(mapOf("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "003"))
        assertTrue(padded, padded.contains("testStarted name='Extra test 3' locationHint='chelper-extra://a_sum/3']") && !padded.contains("name='Extra test 1'"))
        val nothing = run(mapOf("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to ""))
        assertTrue(nothing, !nothing.contains("testStarted"))
        File(root, "tasks/a_sum/tests/2.in").writeText("1\n7 8\n")
        File(root, "tasks/a_sum/tests/2.ans").writeText("15\n")
        try {
            val named = run(mapOf("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "1", "CHELPER_TESTS" to "1"))
            assertTrue(named, named.contains("name='Extra test 1'") && !named.contains("name='Extra test 2'") && named.contains("name='Test 1'") &&
                !named.contains("name='Test 2'"))
            assertTrue(named, named.indexOf("name='Test 1'") < named.indexOf("name='Extra test 1'"))
            // several of them, as they are counted, and with none of them chosen none is run, nor is the program asked
            val both = run(mapOf("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "3, 1,01,3"))
            assertTrue(both, !both.contains("name='Extra test 2'") && !both.contains("name='Test "))
            assertEquals(both, listOf(1, 1), listOf("testStarted name='Extra test 1'", "testStarted name='Extra test 3'").map { both.split(it).size - 1 })
            assertTrue(both, both.indexOf("name='Extra test 1'") < both.indexOf("name='Extra test 3'"))
            val neither = run(mapOf("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "", "CHELPER_TESTS" to "2"))
            assertTrue(neither, neither.contains("name='Test 2'") && !neither.contains("Extra test") && !neither.contains("name='Test 1'"))
        } finally {
            File(root, "tasks/a_sum/tests/2.in").delete()
            File(root, "tasks/a_sum/tests/2.ans").delete()
        }
        // one that is not there is a test that failed: it was there when it was chosen
        // (and is said to be where a test of that number would be, for it to be run again as the one that failed)
        val missing = run(mapOf("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "2,7,7,x,0"), false)
        assertTrue(missing, missing.contains("testStarted name='Extra test 7' locationHint='chelper-extra://a_sum/7']") &&
            missing.contains("testFailed name='Extra test 7' message='there is no generated test 7: extra_tests.cpp has 3'") &&
            missing.contains("testFinished name='Extra test 2'") && !missing.contains("name='Extra test 1'"))
        assertEquals(missing, listOf(1, 1, 1), listOf("testFailed name='Extra test 7'", "testFailed name='Extra test x'", "testFailed name='Extra test 0'")
            .map { missing.split(it).size - 1 })
        assertTrue(missing, missing.contains("testStarted name='Extra test 0' locationHint='chelper-extra://a_sum/0']") &&
            missing.contains("testStarted name='Extra test x']"))
        assertEquals("extra/7", net.egork.chelper.rust.RustTaskConfiguration.failedTests(listOf("chelper-extra://a_sum/7")))
        // and is left for a debugger where it is told: a generated test is no file otherwise
        assertFalse(File(root, "kept_extra").exists())
        try {
            run(mapOf("CHELPER_EXTRA_TESTS" to "2", "CHELPER_RUN_INPUTS" to "kept_extra"))
            assertEquals("1\n2 100\n", File(root, "kept_extra/extra.in").readText().replace("\r\n", "\n"))
            assertFalse(File(root, "kept_extra/extra.ans").exists())
            // with its answer, where the task has a slow solution that is right; what the test before it left is gone
            File(root, "tasks/a_sum/brute.cpp").writeText("#include <iostream>\nint main() {\n    int t, a, b;\n    std::cin >> t >> a >> b;\n    std::cout << a + b << \"\\n\";\n}\n")
            run(mapOf("CHELPER_EXTRA_TESTS" to "1", "CHELPER_RUN_INPUTS" to "kept_extra"))
            assertEquals("1\n1 100\n", File(root, "kept_extra/extra.in").readText().replace("\r\n", "\n"))
            assertEquals("101\n", File(root, "kept_extra/extra.ans").readText().replace("\r\n", "\n"))
            // (the plugin has the answer of that run, and the console of its debugger what is expected)
            val answered = net.egork.chelper.rust.RustDebugRunner.recordRuns(
                net.egork.chelper.rust.RustSupport.configuration(project, "a_sum", false).configuration as net.egork.chelper.rust.RustTaskConfiguration,
                workspace, net.egork.chelper.rust.RustDebugRunner.GENERATED, null, emptyMap(), 1)
            assertEquals(answered.text, "101\n", answered.answer?.toFile()?.readText()?.replace("\r\n", "\n"))
            assertEquals("Extra test 1\nInput:\n1\n1 100\n\nExpected:\n101\n\nOutput:\n",
                net.egork.chelper.rust.RustDebugRunner.runHeader(workspace, "a_sum", net.egork.chelper.rust.RustDebugRunner.GENERATED, answered.whole!!, 0, true, "Extra test 1", answered.answer))
            File(root, "tasks/a_sum/brute.cpp").delete()
            run(mapOf("CHELPER_EXTRA_TESTS" to "2", "CHELPER_RUN_INPUTS" to "kept_extra"))
            assertFalse(File(root, "kept_extra/extra.ans").exists())
            assertEquals(listOf("extra.in"), File(root, "kept_extra").list()!!.filter { it.startsWith("extra.") }.sorted())
            // a test that is not there leaves nothing, nor what the one before it left
            run(mapOf("CHELPER_EXTRA_TESTS" to "7", "CHELPER_RUN_INPUTS" to "kept_extra"), false)
            assertEquals(emptyList<String>(), File(root, "kept_extra").list()!!.filter { it.startsWith("extra.") })
            // the plugin has it of that run, with what the console of its debugger starts with
            val configuration = net.egork.chelper.rust.RustSupport.configuration(project, "a_sum", false).configuration as net.egork.chelper.rust.RustTaskConfiguration
            val recorded = net.egork.chelper.rust.RustDebugRunner.recordRuns(configuration, workspace, net.egork.chelper.rust.RustDebugRunner.GENERATED, null, emptyMap(), 2)
            assertEquals(recorded.text, "1\n2 100\n", recorded.whole?.toFile()?.readText()?.replace("\r\n", "\n"))
            assertEquals(recorded.text, emptyList<java.nio.file.Path>(), recorded.inputs)
            assertNull(recorded.answer)
            assertEquals("Extra test 2\nInput:\n1\n2 100\n\nOutput:\n",
                net.egork.chelper.rust.RustDebugRunner.runHeader(workspace, "a_sum", net.egork.chelper.rust.RustDebugRunner.GENERATED, recorded.whole!!, 0, true, "Extra test 2", recorded.answer))
            com.intellij.openapi.util.io.FileUtil.delete(workspace.root.resolve(net.egork.chelper.rust.RustDebugRunner.recordDirectory(workspace, "a_sum")).toFile())
            net.egork.chelper.rust.RustSupport.removeConfigurations(project, "a_sum")
            // a tester that is older than that is told from one that knows of it
            assertTrue(net.egork.chelper.rust.RustDebugRunner.leavesExtra(workspace))
            val tester = File(root, "tools/tester.cpp")
            val written = tester.readText()
            tester.writeText(written.replace("CHELPER_EXTRA_TESTS", "CHELPER_EXTRA_NOTHING"))
            try {
                assertFalse(net.egork.chelper.rust.RustDebugRunner.leavesExtra(workspace))
                // (and is not asked for a generated test by itself: it would run every test of the task)
                val older = net.egork.chelper.rust.RustSupport.configuration(project, "a_sum", false).configuration as net.egork.chelper.rust.RustTaskConfiguration
                try {
                    older.runCommand(workspace, "1,extra/2", false, null)
                    fail("a tester that does not know of generated tests by their numbers was asked for one")
                } catch (e: com.intellij.execution.ExecutionException) {
                    assertTrue(e.message, e.message!!.contains("CHELPER_EXTRA_TESTS"))
                }
                older.runCommand(workspace, "1", false, null)
                older.runCommand(workspace, "extra/2", true, null)
                net.egork.chelper.rust.RustSupport.removeConfigurations(project, "a_sum")
            } finally {
                tester.writeText(written)
            }
        } finally {
            File(root, "kept_extra").deleteRecursively()
            File(root, "tasks/a_sum/brute.cpp").delete()
        }
        // (a program that does not say how many tests it has, a number and nothing else, makes none: the ones that
        // were asked for failed, each where it would be)
        val counted = File(root, "tasks/a_sum/extra_tests.cpp").readText()
        File(root, "tasks/a_sum/extra_tests.cpp").writeText(counted.replace("std::cout << 3 << std::endl;", "std::cout << \"2oops\" << std::endl;"))
        assertTrue(File(root, "tasks/a_sum/extra_tests.cpp").readText() != counted)
        val uncounted = run(mapOf("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "2,x,1"), false)
        assertTrue(uncounted, uncounted.contains("testStarted name='Extra test 2' locationHint='chelper-extra://a_sum/2']") &&
            uncounted.contains("testStarted name='Extra test 1' locationHint='chelper-extra://a_sum/1']") &&
            uncounted.contains("testStarted name='Extra test x']") && !uncounted.contains("testStarted name='Extra tests']"))
        File(root, "tasks/a_sum/extra_tests.cpp").delete()
        assertEquals(1, Regex("#include <vector>").findAll(submission).count())

        // a wrong answer is one, and a stress set finds a test that fails
        File(root, "tasks/a_sum/tests/1.ans").writeText("3\n2\n")
        // a run with a failed test ends with an error, as it does for the other languages
        val wrong = run(mapOf("CHELPER_TEAMCITY" to "1"), false)
        assertTrue(wrong, wrong.contains("testFailed name='Test 1' message='Wrong Answer (token #2: expected |'2|', found |'1|')'"))
        File(root, "tasks/a_sum/tests/1.ans").writeText("3\n1\n")
        File(root, "tasks/a_sum/stress.cpp").writeText("#include <iostream>\nint main(int, char** argv) {\n" +
            "    std::cout << 1 << \"\\n\" << argv[1] << \" 1\\n\";\n}\n")
        File(root, "tasks/a_sum/brute.cpp").writeText("#include <iostream>\nint main() {\n    int t;\n    long long a, b;\n" +
            "    std::cin >> t >> a >> b;\n    std::cout << (a == 5 ? 0 : a + b) << \"\\n\";\n}\n")
        val stressed = run(mapOf("CHELPER_STRESS" to "1"), false)
        assertTrue(stressed, stressed.contains("Generated test 5 failed and is now test _1"))
        // the files are what the programs wrote: on Windows their lines end with a carriage return too
        assertEquals("1\n5 1\n", File(root, "tasks/a_sum/tests/_1.in").readText().replace("\r\n", "\n"))
        assertEquals("0\n", File(root, "tasks/a_sum/tests/_1.ans").readText().replace("\r\n", "\n"))
        File(root, "tasks/a_sum/tests/_1.in").delete()
        File(root, "tasks/a_sum/tests/_1.ans").delete()
        // the same whether the programs are started once and asked for test after test, which is what
        // was done above where the system can, by one worker, or started for every test
        for (asked in listOf(mapOf("CHELPER_STRESS_WORKERS" to "1"), mapOf("CHELPER_STRESS_SERVE" to "0"))) {
            val again = run(mapOf("CHELPER_STRESS" to "1") + asked, false)
            assertTrue(again, again.contains("Generated test 5 failed and is now test _1: Wrong Answer"))
            assertEquals("1\n5 1\n", File(root, "tasks/a_sum/tests/_1.in").readText().replace("\r\n", "\n"))
            assertEquals("0\n", File(root, "tasks/a_sum/tests/_1.ans").readText().replace("\r\n", "\n"))
            File(root, "tasks/a_sum/tests/_1.in").delete()
            File(root, "tasks/a_sum/tests/_1.ans").delete()
        }
        // a generator that fails is told of as it is when it is started for the test alone; and what a
        // solution has in its globals is not there for the next test, each is run by a program of its own
        rewrite(File(root, "tasks/a_sum/stress.cpp"), "#include <iostream>\n#include <cstdlib>\nint main(int, char** argv) {\n" +
            "    if (std::atoi(argv[1]) == 40) {\n        return 7;\n    }\n" +
            "    std::cout << 1 << \"\\n\" << argv[1] << \" 1\\n\";\n}\n")
        rewrite(File(root, "tasks/a_sum/brute.cpp"), "#include <iostream>\nint runs = 0;\nint main() {\n    int t;\n    long long a, b;\n" +
            "    std::cin >> t >> a >> b;\n    std::cout << (runs++ > 0 ? 0 : a + b) << \"\\n\";\n}\n")
        val unmade = run(mapOf("CHELPER_STRESS" to "1"), false)
        assertTrue(unmade, unmade.contains("The generator failed on test 40: exit code 7"))
        assertFalse(File(root, "tasks/a_sum/tests/_1.in").exists())
        stressRules(workspace)
        File(root, "tasks/a_sum/brute.cpp").delete()
        File(root, "tasks/a_sum/stress.cpp").delete()
        RustTaskSettings.createPart(workspace, "a_sum", "stress")
        rewrite(main, before)
        File(root, "output").deleteRecursively()
        File(root, "tasks/a_sum/tests").listFiles()!!.filter { it.name.endsWith(".out") }.forEach { it.delete() }
    }

    /**
     * What was built of a source goes when the source is written anew. The build goes by the times of
     * the files, and the runs here take no time: where those times are whole seconds (the make of
     * macOS), or the clock is set back now and then (a virtual machine that is kept in step with its
     * host), what was built a moment ago is not older than what is written now, and would not be built
     * again.
     */
    private fun rewrite(file: File, text: String) {
        file.writeText(text)
        val part = file.nameWithoutExtension
        val program = if (part == "main") "a_sum" else "a_sum_$part"
        File(root, "build").walkTopDown().filter {
            it.isFile && ((it.parentFile.name == "bin" && it.nameWithoutExtension == program) ||
                (it.name.startsWith("$part.cpp.o") && it.path.replace('\\', '/').contains("/$program.dir/")))
        }.toList().forEach { it.delete() }
    }

    /**
     * What holds of a stress run whose programs are started once and asked for test after test, and of
     * its workers. Where the programs are started for every test (Windows) the same tasks end the way
     * they do with `CHELPER_STRESS_SERVE=0`.
     */
    private fun stressRules(workspace: RustWorkspace) {
        val windows = System.getProperty("os.name").lowercase().contains("win")
        fun write(file: File, text: String) = rewrite(file, text)
        val main = File(root, "tasks/a_sum/main.cpp")
        val solved = main.readText()
        // a file a program of the task leaves to say what it came to
        val seen = File(root, "seen.txt").path.replace('\\', '/')
        fun kept() {
            assertTrue(File(root, "tasks/a_sum/tests/_1.in").delete())
            File(root, "tasks/a_sum/tests/_1.ans").delete()
        }
        fun stress(environment: Map<String, String> = emptyMap()): String {
            val configuration = RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration
            return run(configuration.cargoCommand(workspace, true), false, mapOf("CHELPER_STRESS" to "1") + environment)
        }
        fun generator(body: String) = write(File(root, "tasks/a_sum/stress.cpp"),
            "#include <chrono>\n#include <cstdlib>\n#include <iostream>\n#include <thread>\n" +
                "int main(int, char** argv) {\n    long long number = std::atoll(argv[1]);\n$body" +
                "    std::cout << 1 << \"\\n\" << number << \" 1\\n\";\n}\n")
        // What a program has in its globals is made for every test, by the program that runs it: a
        // global that is made by reading the input reads the input of its test, and one that counts
        // the runs has counted none. Nothing is found, and the run ends where the generator does
        generator("    if (number == 60) {\n        return 7;\n    }\n")
        write(File(root, "tasks/a_sum/brute.cpp"), "#include <iostream>\n" +
            "long long tests = [] {\n    long long read = 0;\n    std::cin >> read;\n    return read;\n}();\n" +
            "int runs = 0;\nint main() {\n    long long a, b;\n    std::cin >> a >> b;\n" +
            "    std::cout << (tests != 1 || runs++ > 0 ? 0 : a + b) << \"\\n\";\n}\n")
        val made = stress()
        assertTrue(made, made.contains("The generator failed on test 60: exit code 7"))
        assertFalse(File(root, "tasks/a_sum/tests/_1.in").exists())
        // A solution that is wrong only when it is a copy of a program that is asked for tests: the
        // test is run again with the solution started for it, passes, and is told of as one that
        // failed once. Which it is only where the programs are asked: this is what says that they are
        write(File(root, "tasks/a_sum/brute.cpp"), "#include <iostream>\nint main() {\n    int t;\n    long long a, b;\n" +
            "    std::cin >> t >> a >> b;\n    std::cout << a + b << \"\\n\";\n}\n")
        val brute = File(root, "tasks/a_sum/brute.cpp").readText()
        // The end of the generator is far enough for a test that fails early to be found first, by
        // however many workers; where every program is started for every test that would take long
        val end = if (windows) 300 else 3000
        generator("    if (number == $end) {\n        return 7;\n    }\n")
        write(main, "#include <cstdlib>\n#include <iostream>\nint main() {\n    int t;\n    long long a, b;\n" +
            "    std::cin >> t >> a >> b;\n" +
            "    std::cout << (std::getenv(\"CHELPER_SERVED\") != nullptr && a == 25 ? 0 : a + b) << \"\\n\";\n}\n")
        val once = stress()
        if (windows) {
            assertTrue(once, once.contains("The generator failed on test $end: exit code 7"))
        } else {
            assertTrue(once, once.contains("Generated test 25 failed and is now test _1: Wrong Answer (") &&
                once.contains("once, and not when it was run again on the same test"))
            assertEquals("1\n25 1\n", File(root, "tasks/a_sum/tests/_1.in").readText())
            File(root, "tasks/a_sum/tests/_1.in").delete()
            File(root, "tasks/a_sum/tests/_1.ans").delete()
        }
        val never = stress(mapOf("CHELPER_STRESS_SERVE" to "0"))
        assertTrue(never, never.contains("The generator failed on test $end: exit code 7"))
        assertFalse(File(root, "tasks/a_sum/tests/_1.in").exists())
        // A test that was not run at all is no failure if it passes alone: the solution has the
        // program it is a copy of killed, and the run goes on with another
        write(main, "#include <cstdio>\n#include <cstdlib>\n#include <iostream>\n#ifndef _WIN32\n#include <signal.h>\n#include <unistd.h>\n#endif\n" +
            "int main() {\n    int t;\n    long long a, b;\n    std::cin >> t >> a >> b;\n#ifndef _WIN32\n" +
            "    if (std::getenv(\"CHELPER_SERVED\") != nullptr && a == 36) {\n" +
            "        std::fclose(std::fopen(\"$seen\", \"w\"));\n        kill(getppid(), SIGKILL);\n    }\n#endif\n" +
            "    std::cout << a + b << \"\\n\";\n}\n")
        val lost = stress()
        assertTrue(lost, lost.contains("The generator failed on test $end: exit code 7"))
        assertFalse(File(root, "tasks/a_sum/tests/_1.in").exists())
        // it did come to that
        assertEquals(!windows, File(seen).delete())
        // So is a test the solution was too slow for among the others and is in time for alone: it is
        // run again with the other workers waiting. One it is too slow for then as well is kept
        fun slow(condition: String) = write(main, "#include <chrono>\n#include <cstdlib>\n#include <iostream>\n#include <thread>\n" +
            "int main() {\n    int t;\n    long long a, b;\n    std::cin >> t >> a >> b;\n    if ($condition) {\n" +
            "        std::this_thread::sleep_for(std::chrono::milliseconds(1700));\n    }\n    std::cout << a + b << \"\\n\";\n}\n")
        slow("std::getenv(\"CHELPER_SERVED\") != nullptr && a == 25")
        // (by one worker: several would come to the end of the generator before the slow test is over)
        val late = stress(mapOf("CHELPER_STRESS_WORKERS" to "1"))
        assertTrue(late, late.contains("The generator failed on test $end: exit code 7"))
        assertFalse(File(root, "tasks/a_sum/tests/_1.in").exists())
        // from here the generator gives up very late: a test that takes its time to fail comes first,
        // and a run that does not find it says so instead of going on for ever
        val far = "    if (number == 100000) {\n        return 7;\n    }\n"
        generator(far)
        slow("a == 25")
        for (asked in listOf(emptyMap(), mapOf("CHELPER_STRESS_SERVE" to "0"))) {
            val slowly = stress(asked)
            assertTrue(slowly, slowly.contains("Generated test 25 failed and is now test _1: Time Limit"))
            kept()
        }
        // A solution that is stopped by the system, and one that prints without end, are told of as
        // they are when the solution is started for the test: it is the run by itself that is told of
        write(main, "#include <cstdlib>\n#include <iostream>\nint main() {\n    int t;\n    long long a, b;\n" +
            "    std::cin >> t >> a >> b;\n    if (a == 25) {\n        std::abort();\n    }\n    std::cout << a + b << \"\\n\";\n}\n")
        for (asked in listOf(emptyMap(), mapOf("CHELPER_STRESS_SERVE" to "0"))) {
            val aborted = stress(asked)
            assertTrue(aborted, aborted.contains("Generated test 25 failed and is now test _1: Runtime Error"))
            assertFalse(aborted, aborted.contains("once, and not"))
            kept()
        }
        write(main, "#include <iostream>\n#include <string>\nint main() {\n    int t;\n    long long a, b;\n" +
            "    std::cin >> t >> a >> b;\n    if (a == 25) {\n        std::string much(1 << 20, 'x');\n" +
            "        for (int i = 0; i < 70; i++) {\n            std::cout << much;\n        }\n    }\n    std::cout << a + b << \"\\n\";\n}\n")
        for (asked in listOf(emptyMap(), mapOf("CHELPER_STRESS_SERVE" to "0"))) {
            val flooded = stress(asked)
            assertTrue(flooded, flooded.contains("Generated test 25 failed and is now test _1: Runtime Error (the solution printed more than"))
            assertFalse(flooded, flooded.contains("once, and not"))
            kept()
        }
        // The test that is kept is the one that failed, as it was made then: the generator prints
        // another every time it is started, the solution writes down what it read where it is wrong,
        // as a copy and then started for the test, and all of it is the same
        generator("    if (number == $end) {\n        return 7;\n    }\n" +
            "    std::cout << 1 << \"\\n\" << number << \" \" << " +
            "std::chrono::steady_clock::now().time_since_epoch().count() % 1000003 << \"\\n\";\n    return 0;\n")
        write(File(root, "tasks/a_sum/brute.cpp"), brute)
        write(main, "#include <fstream>\n#include <iostream>\nint main() {\n    int t;\n    long long a, b;\n" +
            "    std::cin >> t >> a >> b;\n    if (a == 25) {\n        std::ofstream(\"$seen\", std::ios::app) << a << \" \" << b << \"\\n\";\n" +
            "        b++;\n    }\n    std::cout << a + b << \"\\n\";\n}\n")
        val exact = stress()
        assertTrue(exact, exact.contains("Generated test 25 failed and is now test _1: Wrong Answer"))
        val read = File(seen).readLines()
        assertEquals(exact, if (windows) 1 else 2, read.size)
        assertEquals(1, read.toSet().size)
        assertEquals("1\n${read[0]}\n", File(root, "tasks/a_sum/tests/_1.in").readText().replace("\r\n", "\n"))
        File(seen).delete()
        kept()
        write(main, solved)
        // Two at a time that are to be run alone: each of three workers has a test the solution is too
        // slow for as a copy, its first, and all of them go on from it
        generator("    if (number == $end) {\n        return 7;\n    }\n")
        slow("std::getenv(\"CHELPER_SERVED\") != nullptr && a <= 3")
        val three = stress(mapOf("CHELPER_STRESS_WORKERS" to "3"))
        assertTrue(three, three.contains("The generator failed on test $end: exit code 7"))
        assertFalse(File(root, "tasks/a_sum/tests/_1.in").exists())
        write(main, solved)
        // The answer of a test that is kept is one the brute made started for the test. A brute that
        // prints another as a copy is told of as that if the solution is right by the answer made
        // then; if the solution is wrong by it, the test is kept with that answer
        write(File(root, "tasks/a_sum/brute.cpp"), "#include <cstdlib>\n#include <iostream>\nint main() {\n    int t;\n    long long a, b;\n" +
            "    std::cin >> t >> a >> b;\n" +
            "    std::cout << (std::getenv(\"CHELPER_SERVED\") != nullptr && a == 25 ? 0 : a + b) << \"\\n\";\n}\n")
        val another = stress()
        assertTrue(another, another.contains(
            if (windows) "The generator failed on test $end: exit code 7"
            else "brute.cpp printed another answer on test 25 once, and not when it was run again on the same test"))
        assertFalse(File(root, "tasks/a_sum/tests/_1.in").exists())
        write(main, "#include <iostream>\nint main() {\n    int t;\n    long long a, b;\n" +
            "    std::cin >> t >> a >> b;\n    std::cout << (a == 25 ? 5 : a + b) << \"\\n\";\n}\n")
        val both = stress()
        assertTrue(both, both.contains("Generated test 25 failed and is now test _1: Wrong Answer (token #1: expected '26', found '5')"))
        assertEquals("26\n", File(root, "tasks/a_sum/tests/_1.ans").readText().replace("\r\n", "\n"))
        kept()
        write(main, solved)
        // a brute that fails is told of as it failed, asked or started
        write(File(root, "tasks/a_sum/brute.cpp"), "#include <iostream>\nint main() {\n    int t;\n    long long a, b;\n" +
            "    std::cin >> t >> a >> b;\n    if (a == 25) {\n        return 5;\n    }\n    std::cout << a + b << \"\\n\";\n}\n")
        for (asked in listOf(emptyMap(), mapOf("CHELPER_STRESS_SERVE" to "0"))) {
            val failed = stress(asked)
            assertTrue(failed, failed.contains("brute.cpp failed on test 25: exit code 5"))
            assertFalse(File(root, "tasks/a_sum/tests/_1.in").exists())
        }
        write(File(root, "tasks/a_sum/brute.cpp"), brute)
        // The memory a solution may use, which the settings of the project say: one that takes more
        // on a test has it kept, asked or started; one that takes more as a copy only goes on
        val properties = File(root, "chelper.properties")
        val settings = properties.takeIf { it.exists() }?.readText()
        properties.writeText((settings ?: "") + "\nmemoryLimit=64\n")
        fun hungry(condition: String) = write(main, "#include <chrono>\n#include <cstdlib>\n#include <iostream>\n#include <thread>\n#include <vector>\n" +
            "int main() {\n    int t;\n    long long a, b;\n    std::cin >> t >> a >> b;\n    if ($condition) {\n" +
            "        std::vector<char> much(300 << 20, 'x');\n" +
            // through a pointer the compiler knows nothing of, or it leaves the memory out altogether
            "        char* volatile held = much.data();\n        std::this_thread::sleep_for(std::chrono::milliseconds(700));\n" +
            "        b += held[12345] - 'x';\n    }\n    std::cout << a + b << \"\\n\";\n}\n")
        hungry("std::getenv(\"CHELPER_SERVED\") != nullptr && a == 25")
        val fits = stress(mapOf("CHELPER_STRESS_WORKERS" to "1"))
        assertTrue(fits, fits.contains("The generator failed on test $end: exit code 7"))
        assertFalse(File(root, "tasks/a_sum/tests/_1.in").exists())
        generator(far)
        hungry("a == 25")
        for (asked in listOf(emptyMap(), mapOf("CHELPER_STRESS_SERVE" to "0"))) {
            val over = stress(asked)
            assertTrue(over, over.contains("Generated test 25 failed and is now test _1: Runtime Error (the solution used more than 64 MB of memory"))
            kept()
        }
        if (settings == null) properties.delete() else properties.writeText(settings)
        write(main, solved)
        // a number of workers that is none is told of
        generator("    if (number == 2) {\n        return 7;\n    }\n")
        val many = stress(mapOf("CHELPER_STRESS_WORKERS" to "64"))
        assertTrue(many, many.contains("CHELPER_STRESS_WORKERS is \"64\", which is not a number from 1 to 32"))
        // The generator and the brute are asked as the solution is: each fails as a copy only, and
        // is told of as one that failed once
        generator("    if (number == $end) {\n        return 7;\n    }\n" +
            "    if (std::getenv(\"CHELPER_SERVED\") != nullptr && number == 25) {\n        return 9;\n    }\n")
        val generated = stress()
        assertTrue(generated, generated.contains(
            if (windows) "The generator failed on test $end: exit code 7"
            else "The generator failed on test 25 once, and not when it was run again on the same test"))
        generator("    if (number == $end) {\n        return 7;\n    }\n")
        write(File(root, "tasks/a_sum/brute.cpp"), "#include <cstdlib>\n#include <iostream>\nint main() {\n    int t;\n    long long a, b;\n" +
            "    std::cin >> t >> a >> b;\n    if (std::getenv(\"CHELPER_SERVED\") != nullptr && a == 25) {\n        return 9;\n    }\n" +
            "    std::cout << a + b << \"\\n\";\n}\n")
        val answered = stress()
        assertTrue(answered, answered.contains(
            if (windows) "The generator failed on test $end: exit code 7"
            else "brute.cpp failed on test 25 once, and not when it was run again on the same test"))
        write(File(root, "tasks/a_sum/brute.cpp"), brute)
        assertFalse(File(root, "tasks/a_sum/tests/_1.in").exists())
        // A checker of the task is asked too: one that does not accept a test has it kept, and one
        // that does not as a copy only has it told of as failed once
        fun checker(condition: String) = write(File(root, "tasks/a_sum/checker.cpp"),
            "#include <cstdlib>\n#include <fstream>\n#include <iostream>\nint main(int, char** argv) {\n" +
                "    std::ifstream output(argv[2]);\n    long long sum = 0;\n    output >> sum;\n" +
                "    if ($condition) {\n        std::cout << \"not this one\" << std::endl;\n        return 1;\n    }\n}\n")
        checker("sum == 26")
        for (asked in listOf(emptyMap(), mapOf("CHELPER_STRESS_SERVE" to "0"))) {
            val rejected = stress(asked)
            assertTrue(rejected, rejected.contains("Generated test 25 failed and is now test _1: Wrong Answer"))
            assertFalse(rejected, rejected.contains("once, and not"))
            assertEquals("1\n25 1\n", File(root, "tasks/a_sum/tests/_1.in").readText().replace("\r\n", "\n"))
            File(root, "tasks/a_sum/tests/_1.in").delete()
            File(root, "tasks/a_sum/tests/_1.ans").delete()
        }
        checker("std::getenv(\"CHELPER_SERVED\") != nullptr && sum == 26")
        val checked = stress()
        if (windows) {
            assertTrue(checked, checked.contains("The generator failed on test $end: exit code 7"))
        } else {
            // with what the checker said as a copy
            assertTrue(checked, checked.contains("Generated test 25 failed and is now test _1: Wrong Answer (not this one, once, and not"))
            File(root, "tasks/a_sum/tests/_1.in").delete()
            File(root, "tasks/a_sum/tests/_1.ans").delete()
        }
        File(root, "tasks/a_sum/checker.cpp").delete()
        // A task whose solution is talked to is stress tested too, a test at a time and every program
        // started for it: to the end of the generator, and to a test the interactor does not accept
        File(root, "tasks/a_sum/brute.cpp").delete()
        write(File(root, "tasks/a_sum/interactor.cpp"), "#include <fstream>\n#include <iostream>\nint main(int, char** argv) {\n" +
            "    std::ifstream input(argv[1]);\n    int t;\n    long long a, b, sum = 0;\n    input >> t >> a >> b;\n" +
            "    std::cout << 1 << \"\\n\" << a << \" \" << b << std::endl;\n    std::cin >> sum;\n" +
            "    if (sum != a + b) {\n        std::cerr << \"not the sum\" << std::endl;\n        return 1;\n    }\n}\n")
        generator("    if (number == 30) {\n        return 7;\n    }\n")
        val talked = stress()
        assertTrue(talked, talked.contains("The generator failed on test 30: exit code 7"))
        assertFalse(File(root, "tasks/a_sum/tests/_1.in").exists())
        write(main, "#include <iostream>\nint main() {\n    int t;\n    long long a, b;\n" +
            "    std::cin >> t >> a >> b;\n    std::cout << (a == 25 ? 5 : a + b) << std::endl;\n}\n")
        val refused = stress()
        assertTrue(refused, refused.contains("Generated test 25 failed and is now test _1: Wrong Answer"))
        assertTrue(refused, refused.contains("not the sum"))
        assertEquals("1\n25 1\n", File(root, "tasks/a_sum/tests/_1.in").readText().replace("\r\n", "\n"))
        kept()
        File(root, "tasks/a_sum/interactor.cpp").delete()
        write(File(root, "tasks/a_sum/brute.cpp"), brute)
        write(main, solved)
        if (!windows) {
            // The run that tells whether a solution is in time has no other test beside it, and no
            // other such run. The solution sees to it itself: every run of it leaves a file for as
            // long as it runs. The first run of each of the tests 1 to 3, the first tests of three
            // workers, takes too long; the run that follows looks for a while for the file of
            // another run, and fails if there is one. The other tests take long enough to be seen
            val watched = File(root, "watched")
            val running = File(watched, "running")
            val place = watched.path.replace('\\', '/')
            write(main, "#include <chrono>\n#include <filesystem>\n#include <fstream>\n#include <iostream>\n#include <string>\n" +
                "#include <thread>\n#include <unistd.h>\nnamespace fs = std::filesystem;\nint main() {\n    int t;\n    long long a, b;\n" +
                "    std::cin >> t >> a >> b;\n    fs::path here = \"$place\";\n" +
                "    fs::path mine = here / \"running\" / std::to_string(getpid());\n    std::ofstream(mine).close();\n" +
                "    fs::path first = here / (\"first\" + std::to_string(a));\n    if (a > 3) {\n" +
                "        std::this_thread::sleep_for(std::chrono::milliseconds(30));\n    } else if (!fs::exists(first)) {\n" +
                "        std::ofstream(first).close();\n        std::this_thread::sleep_for(std::chrono::milliseconds(1700));\n    } else {\n" +
                "        auto until = std::chrono::steady_clock::now() + std::chrono::milliseconds(300);\n" +
                "        while (std::chrono::steady_clock::now() < until) {\n" +
                "            for (const auto& other : fs::directory_iterator(here / \"running\")) {\n" +
                "                if (other.path() != mine) {\n                    return 9;\n                }\n            }\n" +
                "            std::this_thread::sleep_for(std::chrono::milliseconds(10));\n        }\n" +
                "        std::ofstream(here / (\"alone\" + std::to_string(a))).close();\n    }\n" +
                "    fs::remove(mine);\n    std::cout << a + b << \"\\n\";\n}\n")
            generator("    if (number == 60) {\n        return 7;\n    }\n")
            val threeWorkers = mapOf("CHELPER_STRESS_WORKERS" to "3")
            for (asked in listOf(threeWorkers, threeWorkers + mapOf("CHELPER_STRESS_SERVE" to "0"))) {
                watched.deleteRecursively()
                assertTrue(running.mkdirs())
                val waited = stress(asked)
                assertTrue(waited, waited.contains("The generator failed on test 60: exit code 7"))
                assertFalse(waited, waited.contains("exit code 9"))
                assertFalse(File(root, "tasks/a_sum/tests/_1.in").exists())
                assertEquals(waited, listOf("alone1", "alone2", "alone3"), watched.list().orEmpty().filter { it.startsWith("alone") }.sorted())
            }
            watched.deleteRecursively()
            write(main, solved)
        }
        // As many workers as were asked for: with several the thirteenth test fails while the second,
        // which fails too, is still being made; one worker comes to the second first
        generator("    if (number == 2) {\n        std::this_thread::sleep_for(std::chrono::seconds(10));\n        return 7;\n    }\n" +
            "    if (number == 13) {\n        return 8;\n    }\n")
        val several = stress(mapOf("CHELPER_STRESS_WORKERS" to "4"))
        assertTrue(several, several.contains("The generator failed on test 13: exit code 8"))
        // by itself as many as the machine has cores, ten at most
        val usual = stress()
        assertTrue(usual, usual.contains("The generator failed on test 13: exit code 8") ||
            (Runtime.getRuntime().availableProcessors() < 2 && usual.contains("The generator failed on test 2: exit code 7")))
        val single = stress(mapOf("CHELPER_STRESS_WORKERS" to "1"))
        assertTrue(single, single.contains("The generator failed on test 2: exit code 7"))
        // Several tests are run at a time, and the first failure ends the run at once: the second
        // test fails while the first is still being made, which is stopped for it. One worker would
        // wait for the first
        generator("    if (number == 1) {\n        std::this_thread::sleep_for(std::chrono::seconds(120));\n    }\n" +
            "    if (number == 2) {\n        return 7;\n    }\n")
        // (built by a run that is not timed)
        val four = mapOf("CHELPER_STRESS_WORKERS" to "4")
        assertTrue(stress(four).contains("The generator failed on test 2: exit code 7"))
        for (asked in listOf(four, four + mapOf("CHELPER_STRESS_SERVE" to "0"), mapOf("CHELPER_STRESS_WORKERS" to "2"))) {
            val started = System.nanoTime()
            val together = stress(asked)
            val took = (System.nanoTime() - started) / 1_000_000_000
            assertTrue(together, together.contains("The generator failed on test 2: exit code 7"))
            // a generator that is not stopped is given a minute
            assertTrue("$asked: it took $took s\n$together", took < 30)
        }
        if (!windows) {
            // A run that is stopped takes along the programs it has started and the directory of its
            // files. It is the tester that is stopped, as the IDE stops it: the script that started
            // it does not pass a signal on.
            // Stopped at any moment, and stopped while a program is in the middle of a test, with
            // something it has started itself: the generator of the fortieth test starts a program
            // that goes on, says so in a file and goes on as well. (It starts one as a copy only: a
            // program that is started for a test is stopped by itself, without what it has started.)
            val unserved = mapOf("CHELPER_STRESS_SERVE" to "0")
            for ((asked, amid) in listOf(emptyMap<String, String>() to false, unserved to false, emptyMap<String, String>() to true, unserved to true)) {
            File(seen).delete()
            if (amid) {
                write(File(root, "tasks/a_sum/stress.cpp"),
                    "#include <chrono>\n#include <cstdlib>\n#include <fstream>\n#include <iostream>\n#include <thread>\n#include <unistd.h>\n" +
                        "int main(int, char** argv) {\n    long long number = std::atoll(argv[1]);\n    if (number == 40) {\n" +
                        "        if (std::getenv(\"CHELPER_SERVED\") != nullptr && fork() == 0) {\n            execlp(\"sleep\", \"sleep\", \"100\", (char*) nullptr);\n            _exit(1);\n        }\n" +
                        "        std::ofstream(\"$seen\") << \"there\" << std::endl;\n" +
                        "        std::this_thread::sleep_for(std::chrono::seconds(100));\n    }\n" +
                        "    std::cout << 1 << \"\\n\" << number << \" 1\\n\";\n}\n")
            } else {
                generator("")
            }
            val configuration = RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration
            val builder = ProcessBuilder(configuration.cargoCommand(workspace, true)).directory(root).redirectErrorStream(true)
            builder.environment()["CHELPER_STRESS"] = "1"
            builder.environment().putAll(asked)
            val process = builder.start()
            process.outputStream.close()
            val lines = process.inputStream.bufferedReader()
            val said = StringBuffer()
            // read by another thread: a tester that says nothing is not waited for for ever
            val reading = java.util.concurrent.CompletableFuture.runAsync {
                if (amid) {
                    // until the generator is where it stays, with what it started
                    while (process.isAlive && !(File(seen).exists() && (asked.isNotEmpty() ||
                            process.toHandle().descendants().anyMatch { it.info().command().orElse("").endsWith("sleep") }))) {
                        Thread.sleep(50)
                    }
                } else {
                    while (!said.contains("tests passed in")) {
                        said.append(lines.readLine() ?: break).append('\n')
                    }
                }
            }
            try {
                reading.get(5, TimeUnit.MINUTES)
            } catch (late: java.util.concurrent.TimeoutException) {
                process.toHandle().descendants().forEach { it.destroyForcibly() }
                process.destroyForcibly()
            }
            val started = process.toHandle().descendants().toList()
            if (amid) {
                assertTrue("$started", File(seen).exists())
                assertTrue("what the generator started: $started",
                    asked.isNotEmpty() || started.any { it.info().command().orElse("").endsWith("sleep") })
            } else {
                assertTrue(said.toString(), said.contains("tests passed in"))
            }
            // (programs that are started for every test are there for a moment each)
            assertTrue("the tester and the programs of the task: $started", started.size >= (if (asked.isEmpty()) 3 else 1))
            // (a program it is starting is a copy of the tester for a moment, until it is the program)
            val testers = started.filter { it.info().command().orElse("").contains("chelper_tester") }
            val tester = testers.filter { one -> testers.none { it.pid() == one.parent().map { parent -> parent.pid() }.orElse(-1) } }
            assertEquals("$started", 1, tester.size)
            // the directory of its files is there, to be gone
            val temporary = File(System.getenv("TMPDIR") ?: "/tmp")
            assertTrue(temporary.list().orEmpty().any { it.startsWith("chelper_a_sum_${tester[0].pid()}_") })
            tester[0].destroy()
            assertTrue(process.waitFor(1, TimeUnit.MINUTES))
            val gone = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (started.any { it.isAlive } && System.nanoTime() < gone) {
                Thread.sleep(50)
            }
            assertEquals(emptyList<Long>(), started.filter { it.isAlive }.map { it.pid() })
            assertEquals(emptyList<String>(), started.flatMap { program ->
                temporary.list().orEmpty().filter { it.startsWith("chelper_a_sum_${program.pid()}_") }
            })
            // and nothing is made of the programs that were stopped with it: no test failed, none is kept
            val rest = lines.readText()
            assertFalse(said.toString() + rest, (said.toString() + rest).contains("Generated test"))
            assertFalse(File(root, "tasks/a_sum/tests/_1.in").exists())
            }
            File(seen).delete()
        }
    }

    fun testSettings() {
        // the tasks and the submission are where the settings say
        val properties = java.util.Properties()
        properties.setProperty("defaultDirectory", "problems")
        properties.setProperty("outputFile", "out/submission.cpp")
        val settings = RustSettings(properties, Language.CPP)
        assertNull(RustStarter.layoutProblem(settings))
        RustActions.configure(project, settings, true)
        val workspace = RustWorkspace.of(project)!!
        assertEquals("a_sum", RustTasks.create(workspace, RustTasks.parse(task)).task)
        assertTrue(File(root, "problems/a_sum/main.cpp").isFile)
        // the build of the project reads them from chelper.properties
        if (canBuild()) {
            val main = File(root, "problems/a_sum/main.cpp")
            main.writeText(main.readText().replaceFirst("    \n", "    long long a, b;\n    cin >> a >> b;\n    cout << a + b << \"\\n\";\n"))
            val configuration = RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration
            val output = run(configuration.cargoCommand(workspace, true))
            assertTrue(output, output.contains("tests passed"))
            assertTrue(File(root, "out/submission.cpp").readText().contains("cout << a + b"))
            File(root, "build").deleteRecursively()
        }

        // what debugging a task takes: the name of the CMake project, and the first test a run would take
        assertEquals("tasks", net.egork.chelper.rust.RustDebugRunner.cmakeProject(workspace))
        val debugged = RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration
        assertEquals("1", net.egork.chelper.rust.RustDebugRunner.debuggedTest(debugged, workspace))
        File(root, "problems/a_sum/tests/_1.in").writeText("1\n1 1\n")
        debugged.tests = "_1"
        assertEquals("_1", net.egork.chelper.rust.RustDebugRunner.debuggedTest(debugged, workspace))
        // the console of the debugged solution is told the test first: its input, and its answer if it has one
        assertEquals("Test _1\nInput:\n1\n1 1\n\nOutput:\n",
            net.egork.chelper.rust.RustDebugRunner.testHeader(workspace, "a_sum", "_1"))
        File(root, "problems/a_sum/tests/_1.ans").writeText("2\r\n")
        assertEquals("Test _1\nInput:\n1\n1 1\n\nExpected:\n2\n\nOutput:\n",
            net.egork.chelper.rust.RustDebugRunner.testHeader(workspace, "a_sum", "_1"))
        File(root, "problems/a_sum/tests/_1.ans").delete()
        debugged.tests = null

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
            assertEquals("library_tests", chosen.testDirectory)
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
