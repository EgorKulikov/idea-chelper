package net.egork.chelper

import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import net.egork.chelper.rust.Language
import net.egork.chelper.rust.RustActions
import net.egork.chelper.rust.RustDebugRunner
import net.egork.chelper.rust.RustSettings
import net.egork.chelper.rust.RustSettingsDialog
import net.egork.chelper.rust.RustStarter
import net.egork.chelper.rust.RustSupport
import net.egork.chelper.rust.RustTaskConfiguration
import net.egork.chelper.rust.RustTaskForm
import net.egork.chelper.rust.RustTaskSettings
import net.egork.chelper.rust.RustTasks
import net.egork.chelper.rust.RustWorkspace
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * A project with nothing in it becomes a Python project of tasks by saving the project settings: tasks
 * are made, get parts, are archived and restored. Where Python is there, a task is also run on its tests
 * for real, by the tool of the project the IDE runs, and its submission is written and tried.
 */
class PythonTaskTest : JavaCodeInsightFixtureTestCase() {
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

    private fun python() = RustSettings(language = Language.PYTHON)

    fun testTheListOfFilesIsWhatThereIs() {
        val directory = File("src/main/resources/starter/python")
        val files = directory.walkTopDown().filter { it.isFile && it.name != "files.txt" && !it.path.contains("__pycache__") }
            .map { it.relativeTo(directory).path.replace('\\', '/') }.sorted().toList()
        assertEquals(files, RustStarter.files(Language.PYTHON).sorted())
    }

    fun testEmptyProject() {
        assertNull(RustWorkspace.of(project))
        assertTrue(RustStarter.isNeeded(root.toPath(), python()))

        RustActions.configure(project, python(), true)

        val workspace = RustWorkspace.of(project)
        assertNotNull("the project is a Python project now", workspace)
        workspace!!
        assertEquals(Language.PYTHON, workspace.language)
        assertFalse(RustStarter.isNeeded(root.toPath(), workspace.settings))
        val properties = File(root, "chelper.properties").readText()
        assertTrue(properties, properties.contains("language=python") && properties.contains("outputFile=output/main.py") &&
            properties.contains("pythonSubmitLanguage=pypy3") && properties.contains("pythonCommand="))
        assertFalse(properties, properties.contains("cargoArguments") || properties.contains("cmakeArguments"))
        for (file in listOf("tools/chelper.py", "templates/main.py", "templates/snippets.py", "library/README.md", ".gitignore")) {
            assertTrue(file, File(root, file).isFile)
        }
        assertFalse(File(root, "CMakeLists.txt").exists() || File(root, "Cargo.toml").exists())
        assertEquals(listOf("brute", "checker", "extra_tests", "interactor", "run_twice", "stress"), RustTaskSettings.parts(workspace))
        assertFalse(RustTasks.canArchiveWithTests(workspace))

        // a task: a directory with a main.py
        val created = RustTasks.create(workspace, RustTasks.parse(task))
        assertEquals("a_sum", created.task)
        assertTrue(workspace.hasTask("a_sum"))
        val main = File(root, "tasks/a_sum/main.py").readText()
        assertFalse(main, main.contains("$"))
        assertTrue(main, main.startsWith("import sys\n\ndef input():\n"))
        assertTrue(main, main.contains("def solve():\n    \n\n\ndef run():\n    for _ in range(int(input())):\n        solve()\n"))
        // the pieces that are empty leave no line behind
        assertTrue(main, main.endsWith("def main():\n    run()\n\n\nif __name__ == \"__main__\":\n    main()\n"))
        assertEquals("    ", main.lines()[created.line - 1])
        assertEquals(5, created.column)
        assertEquals("2\n1 2\n-3 4\n", File(root, "tasks/a_sum/tests/1.in").readText())
        assertTrue(RustTasks.create(workspace, RustTasks.parse(task)).existed)
        // a name that only the build of a C++ project has taken is free here
        assertEquals("test", RustTasks.create(workspace, RustTasks.parse(task.replace("A. Sum", "Test").replace("problem/A", "problem/T"))).task)
        RustTasks.archive(workspace, "test", RustTasks.Archive.DELETE)

        // an interactive one that reads a file with an odd name
        val interactive = RustTasks.create(workspace, RustTasks.parse(task.replace("A. Sum", "B. Guess").replace("problem/A", "problem/B")
            .replace("\"interactive\": false", "\"interactive\": true").replace("multiNumber", "multiEof")
            .replace("{\"type\": \"stdin\"}", "{\"type\": \"file\", \"fileName\": \"gu\\\"ess\\u0001.in\"}")))
        val guess = File(root, "tasks/${interactive.task}/main.py").readText()
        assertTrue(guess, guess.contains("def run():\n    while True:\n        try:\n            solve()\n        except EOFError:\n            break\n"))
        // on the judge only: here it reads what the tester gives it
        assertTrue(guess, guess.contains("    if \"CHELPER_LOCAL\" not in os.environ:\n        sys.stdin = open(\"gu\\\"ess\\001.in\", \"r\")\n    run()\n"))
        assertFalse(guess, guess.contains("def input") || guess.contains("$"))
        if (canRun()) {
            // it is Python once the solution is written
            File(root, "tasks/${interactive.task}/main.py").writeText(guess.replaceFirst("def solve():\n    \n", "def solve():\n    pass\n"))
            run(workspace.pythonCommand() + listOf("-m", "py_compile", "tasks/${interactive.task}/main.py"))
        }
        RustTasks.archive(workspace, interactive.task, RustTasks.Archive.DELETE)

        // how it is run: the tool of the project, told the task
        val configuration = RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration
        assertFalse(net.egork.chelper.rust.RustBuildRunner().canRun("Run", configuration))
        assertFalse(com.intellij.execution.runners.ProgramRunner.getRunner("Run", configuration) is net.egork.chelper.rust.RustBuildRunner)
        val python = workspace.pythonCommand()
        assertEquals(1, python.size)
        assertEquals(python + listOf("tools/chelper.py", "run", "a_sum"), configuration.cargoCommand(workspace, true))
        workspace.settings.cargoArguments = "py -3"
        assertEquals(listOf("py", "-3", "tools/chelper.py", "submission", "a_sum"),
            RustTaskConfiguration.pythonCommand(workspace, "a_sum", "submission"))
        workspace.settings.cargoArguments = ""
        // a Python task has one way of being run
        val form = RustTaskForm(RustTaskSettings.read(workspace, "a_sum"))
        assertFalse(texts(form.panel).any { it.contains("Release") || it.contains("cargo") })
        assertTrue(texts(form.panel).any { it == "Stress (stress.py)" })

        // parts are files next to the solution
        val stress = RustTaskSettings.createPart(workspace, "a_sum", "stress")
        assertEquals(File(root, "tasks/a_sum/stress.py"), stress.toFile())
        assertTrue(stress.toFile().readText().startsWith("# The stress set of a_sum: prints a test."))
        assertTrue(RustTaskSettings.isUntouched(workspace, "a_sum", "stress"))

        // what debugging it takes: the tool of the project, which runs the solution in its own process on the first test
        val options = RustDebugRunner.pythonOptions(workspace, "a_sum", RustDebugRunner.debuggedTest(configuration, workspace))
        assertEquals(File(root, "tools/chelper.py"), File(options["SCRIPT_NAME"]!!))
        assertEquals("debug a_sum 1", options["PARAMETERS"])
        assertNull(options["REDIRECT_INPUT"])
        assertEquals("debug a_sum", RustDebugRunner.pythonOptions(workspace, "a_sum", null)["PARAMETERS"])
        // a run of a run twice task reads what the tester left of it, in the place of the test
        val sent = File(root, "build/chelper_debug/a_sum/1.2.in").toPath()
        assertEquals(listOf("debug", "a_sum", "1", "build/chelper_debug/a_sum/1.2.in"),
            com.intellij.util.execution.ParametersListUtil.parse(RustDebugRunner.pythonOptions(workspace, "a_sum", "1", sent)["PARAMETERS"]!!))
        assertEquals("build/chelper_debug/a_sum", RustDebugRunner.recordDirectory(workspace, "a_sum"))
        assertFalse(RustDebugRunner.runsApart(configuration, workspace))
        // The run after one that ended with 0 is debugged, and none after one that failed. Where a run says
        // by a file that it came to its end, one that has left none was stopped, 0 as its debugger says.
        val after = { code: Int, marks: Boolean, ended: Boolean -> RustDebugRunner.after(code, marks, ended) }
        assertEquals(RustDebugRunner.Companion.After.NEXT, after(0, false, false))
        assertEquals(RustDebugRunner.Companion.After.NEXT, after(0, true, true))
        assertEquals(RustDebugRunner.Companion.After.STOPPED, after(0, true, false))
        for (code in listOf(1, -1, 137)) {
            for (marks in listOf(false, true)) {
                for (ended in listOf(false, true)) {
                    assertEquals(RustDebugRunner.Companion.After.FAILED, after(code, marks, ended))
                }
            }
        }
        // what the runs read is kept in a directory that is called as the task is: a name, and no way elsewhere
        assertEquals(listOf(true, true, false, false, false, false, false, false),
            listOf("a_sum", "a.b c", "", ".", "..", "../a_sum", "a\\b", "c:").map { RustDebugRunner.isPlainName(it) })
        // what the run before the sessions left says how the task is debugged
        val left = RustDebugRunner.Companion.Left.values()
        assertEquals(listOf(left[0], left[0], left[1], left[2], left[3], left[3]),
            listOf(true to 0, true to 2, false to 0, false to 1, false to 2, false to 3).map { RustDebugRunner.left(it.first, it.second) })
        assertEquals(listOf("OLDER", "NOTHING", "ONE_RUN", "RUNS"), left.map { it.name })
        // the answer of the test is said to the second of two runs: not to a first that was the only one
        assertEquals(listOf(false, true, false), listOf(0 to 2, 1 to 2, 0 to 1).map { RustDebugRunner.isChecked(it.first, it.second) })
        assertEquals("b\nc", RustDebugRunner.tail("a\r\n".repeat(20) + "\u001B[31mb\u001B[0m\r\nc\r\n\r\n").lines().takeLast(2).joinToString("\n"))
        assertTrue(RustDebugRunner.leavesRuns(workspace))
        // a project whose tool is older is debugged as a script, the IDE giving it the test
        val tool = File(root, "tools/chelper.py")
        val current = tool.readText()
        tool.writeText(current.replace("action == \"debug\"", "action == \"no such\""))
        val older = RustDebugRunner.pythonOptions(workspace, "a_sum", "1")
        assertEquals(File(root, "tasks/a_sum/main.py"), File(older["SCRIPT_NAME"]!!))
        assertEquals("true", older["REDIRECT_INPUT"])
        assertEquals(File(root, "tasks/a_sum/tests/1.in"), File(older["INPUT_FILE"]!!))
        assertEquals(sent.toFile(), File(RustDebugRunner.pythonOptions(workspace, "a_sum", "1", sent)["INPUT_FILE"]!!))
        // a debugged run that came to its end has left a file by the one it read; one that was stopped has not
        val read = java.nio.file.Files.createTempFile("run", ".in")
        assertTrue(RustDebugRunner.marksEnd(workspace))
        assertFalse(RustDebugRunner.hasEnded(read))
        java.nio.file.Files.writeString(read.resolveSibling(read.fileName.toString() + ".ended"), "")
        assertTrue(RustDebugRunner.hasEnded(read))
        java.nio.file.Files.delete(read.resolveSibling(read.fileName.toString() + ".ended"))
        java.nio.file.Files.delete(read)
        // (a tool that leaves no such file is not asked for it)
        tool.writeText(current.replace("ENDED = \".ended\"", "ENDED = \".over\""))
        assertFalse(RustDebugRunner.marksEnd(workspace))
        // and one whose tool does not leave what the runs were sent is not asked to
        tool.writeText(current.replace("CHELPER_RUN_INPUTS", "CHELPER_NOTHING"))
        assertFalse(RustDebugRunner.leavesRuns(workspace))
        tool.writeText(current)

        real(workspace)

        // archived: the solution, its part in the directory of the task, the description with the tests
        File(root, "tasks/a_sum/main.py").appendText("# solved\n")
        val solved = File(root, "tasks/a_sum/main.py").readText()
        RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION)
        assertFalse(File(root, "tasks/a_sum").exists())
        val archived = File(root, "archive").walkTopDown().filter { it.isFile }.toList().sortedBy { it.name }
        assertEquals(listOf("a_sum.json", "a_sum.py", "stress.py"), archived.map { it.name })
        assertEquals("the part is in the directory of the task", "a_sum", archived[2].parentFile.name)
        // and restored
        val restored = RustTasks.restore(workspace, archived[1].toPath())
        assertTrue(restored.described)
        assertEquals(solved, File(root, "tasks/a_sum/main.py").readText())
        assertTrue(File(root, "tasks/a_sum/stress.py").isFile)
        assertEquals("3\n1\n", File(root, "tasks/a_sum/tests/1.ans").readText())

        // archived with its tests: the task is kept as it is where the project keeps its tests, and is one of them
        workspace.settings.enableUnitTests = true
        workspace.settings.testDirectory = "library_tests"
        workspace.settings.save(root.toPath())
        assertTrue(RustTasks.canArchiveWithTests(workspace))
        val solution = File(root, "tasks/a_sum/main.py")
        solution.writeText(solution.readText().replaceFirst("def solve():\n    \n", "def solve():\n    print(sum(map(int, input().split())))\n"))
        File(root, "tasks/a_sum/tests/1.out").writeText("left by a run\n")
        RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS)
        assertEquals(listOf("main.py", "stress.py", "task.json", "tests/1.ans", "tests/1.in"),
            File(root, "library_tests/a_sum").walkTopDown().filter { it.isFile }
                .map { it.relativeTo(File(root, "library_tests/a_sum")).path.replace('\\', '/') }.sorted().toList())
        if (canRun()) {
            val tests = run(python + listOf("tools/chelper.py", "tests"))
            assertTrue(tests, tests.contains("passed") && tests.contains("a_sum") && tests.contains("tasks passed"))
            // a change of the library that breaks the old solution is seen
            File(root, "library_tests/a_sum/tests/1.ans").writeText("3\n2\n")
            val broken = run(python + listOf("tools/chelper.py", "tests"), false)
            assertTrue(broken, broken.contains("FAILED") && broken.contains("tasks failed: a_sum") && broken.contains("Wrong Answer"))
        }

        // nothing of the project is written over when it is set up again
        File(root, "tools/chelper.py").appendText("# mine\n")
        File(root, "templates/snippets.py").delete()
        assertEquals(listOf("the templates in templates"), RustStarter.create(root.toPath(), workspace.settings))
        assertTrue(File(root, "tools/chelper.py").readText().endsWith("# mine\n"))
    }

    private fun texts(component: java.awt.Component): List<String> {
        val own = when (component) {
            is javax.swing.AbstractButton -> listOf(component.text ?: "")
            is javax.swing.JLabel -> listOf(component.text ?: "")
            else -> emptyList()
        }
        return own + ((component as? java.awt.Container)?.components?.flatMap { texts(it) } ?: emptyList())
    }

    /**
     * Whether tasks can be run here for real: Python is there, under the command the plugin runs for the
     * project. If it is not, that is said, see [missing].
     */
    private fun canRun(): Boolean =
        !missing("${javaClass.simpleName}.$name: running a task for real", Tools.noPython(RustWorkspace.of(project)))

    /**
     * Runs a command in the project, as the IDE does; returns what it printed. What it prints is read beside
     * the wait for it, so that the wait is what ends: a command that has not ended in that many minutes is
     * stopped with everything it has started, and the test has failed, with what was printed until then.
     */
    private fun run(command: List<String>, succeeds: Boolean = true, environment: Map<String, String> = emptyMap(),
                    minutes: Long = 5): String {
        val builder = ProcessBuilder(command).directory(root).redirectErrorStream(true)
        builder.environment().putAll(environment)
        val process = builder.start()
        process.outputStream.close()
        val printed = Printed(process)
        if (!process.waitFor(minutes, TimeUnit.MINUTES)) {
            stop(process)
            fail("not ended in $minutes minutes: $command\n${printed.text()}")
        }
        val output = printed.whole()
        assertEquals(output, succeeds, process.exitValue() == 0)
        return output
    }

    /** What a program prints, read by a thread of its own as it comes. */
    private class Printed(process: Process) {
        private val bytes = java.io.ByteArrayOutputStream()
        private val reader = Thread {
            try {
                process.inputStream.copyTo(bytes)
            } catch (ignored: java.io.IOException) {
                // the program was stopped
            }
        }

        init {
            reader.isDaemon = true
            reader.start()
        }

        /** What was printed until now. */
        fun text(): String = bytes.toString(Charsets.UTF_8.name())

        /** All of it, of a program that has ended: something it left behind is not waited for long. */
        fun whole(): String {
            reader.join(TimeUnit.MINUTES.toMillis(1))
            return text()
        }
    }

    /** Stops a program with everything it has started: those are found first, while it is still their parent. */
    private fun stop(process: Process) {
        val started = process.descendants().collect(java.util.stream.Collectors.toList())
        process.destroyForcibly()
        started.forEach { it.destroyForcibly() }
        process.waitFor(1, TimeUnit.MINUTES)
    }

    /**
     * Whether a program is no more. One that has ended and that nobody has asked about still has its number,
     * where the first program of the system does not ask: it is gone all the same.
     */
    private fun gone(program: ProcessHandle): Boolean {
        if (!program.isAlive) {
            return true
        }
        val stat = File("/proc/${program.pid()}/stat")
        return try {
            stat.isFile && stat.readText().substringAfterLast(')').trim().startsWith("Z")
        } catch (ignored: java.io.IOException) {
            true
        }
    }

    /** Runs the task for real: its tests pass, and the submission is the solution with what it imports. */
    private fun real(workspace: RustWorkspace) {
        if (!canRun()) {
            return
        }
        File(root, "library/add.py").writeText("import heapq\nfrom library.base import BASE as ZERO\n\n\n" +
            "# the sum\ndef add(a, b):\n    return ZERO + a + b\n\n\n" +
            "# nobody needs it\ndef subtract(a, b):\n    return heapq.nsmallest(1, [a - b])[0]\n\n\n" +
            "class Unused:\n    pass\n\n\nif __name__ == \"__main__\":\n    print(add(1, 2))\n")
        File(root, "library/base.py").writeText("BASE = 0\nOTHER = 1\n")
        // one that is imported as a module, with a name of its own for something the solution has too
        File(root, "library/counter.py").writeText("count = 0\n\n\ndef solve():\n    global count\n    count += 1\n    return count\n")
        val main = File(root, "tasks/a_sum/main.py")
        val before = main.readText()
        main.writeText(before.replaceFirst("import sys\n", "import sys\nfrom library.add import add\nimport library.counter as counter\n")
            .replaceFirst("def solve():\n    \n", "def solve():\n    a, b = map(int, input().split())\n" +
                "    print(add(a, b), file=sys.stderr if counter.solve() == 0 else sys.stdout)\n"))
        fun run(environment: Map<String, String> = emptyMap(), succeeds: Boolean = true): String {
            val configuration = RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration
            return run(configuration.cargoCommand(workspace, true), succeeds, environment)
        }
        val output = run(mapOf("CHELPER_TEAMCITY" to "1"))
        assertTrue(output, output.contains("tests passed") && output.contains("Verdict: \u001B[32mOK"))
        assertTrue(output, output.contains("##teamcity[testStarted name='Test 1' locationHint='chelper-rust://a_sum/1']"))
        assertFalse(output, output.contains("failed"))
        assertEquals("3\n1\n", File(root, "tasks/a_sum/tests/1.out").readText().replace("\r\n", "\n"))
        val submission = File(root, "output/main.py").readText()
        // written out in the place of its import, with what it imports itself
        assertTrue(submission, submission.contains("BASE = 0\n\nZERO = BASE\n\n\n# the sum\ndef add(a, b):\n    return ZERO + a + b\n"))
        assertFalse(submission, submission.contains("library.add") || submission.contains("library.base") || submission.contains("never"))
        // what the solution does not use of it is not there
        assertFalse(submission, submission.contains("subtract") || submission.contains("Unused") || submission.contains("heapq") ||
            submission.contains("OTHER") || submission.contains("__main__\":\n    print"))
        // the one imported as a module is its source, imported from the submission itself
        assertTrue(submission, submission.contains("'library.counter': (False, r'''\ncount = 0\n") &&
            submission.contains("\nimport library.counter as counter\n"))
        // asked for by itself, the submission is also run on the tests, away from the project
        File(root, "output/main.py").delete()
        val made = run(RustTaskConfiguration.pythonCommand(workspace, "a_sum", "submission"))
        assertTrue(made, made.contains("The submission of a_sum is in"))
        assertEquals(submission, File(root, "output/main.py").readText())
        // told where to write it, the tool writes this submission there as well: the file every task writes may
        // be another task's by the time it is read
        val own = net.egork.chelper.rust.RustActions.ownSubmission(workspace)
        assertTrue(own, own.matches(Regex("build/chelper/built-[0-9a-f-]+/main\\.py")))
        File(root, "output/main.py").writeText("# of another task\n")
        val told = run(RustTaskConfiguration.pythonCommand(workspace, "a_sum", "submission"),
            environment = mapOf(net.egork.chelper.rust.RustActions.SUBMISSION_VARIABLE to own))
        assertTrue(told, told.contains("The submission of a_sum is in") && told.contains("built-"))
        assertEquals(submission, File(root, own).readText())
        assertEquals(submission, File(root, "output/main.py").readText())
        File(root, "build/chelper").deleteRecursively()
        File(root, "output/main.py").writeText(submission)
        // one that lacks what the solution needs is not handed on
        File(root, "library/add.py").writeText(File(root, "library/add.py").readText().replace("return ZERO + a + b",
            "return globals()[\"hid\" + \"den\"]() + a + b") + "\n\ndef hidden():\n    return 0\n")
        assertTrue(run().contains("tests passed"))
        val lacking = run(RustTaskConfiguration.pythonCommand(workspace, "a_sum", "submission"), false)
        assertTrue(lacking, lacking.contains("it fails where the solution itself does not: KeyError: 'hidden'") &&
            lacking.contains("# chelper: keep"))
        File(root, "library/add.py").appendText("# chelper: keep\n")
        run(RustTaskConfiguration.pythonCommand(workspace, "a_sum", "submission"))
        assertTrue(File(root, "output/main.py").readText().contains("def hidden():"))

        // what a debugger is started on: the solution in the process of the tool, reading the test
        assertEquals("3\n1\n", run(workspace.pythonCommand() + listOf("tools/chelper.py", "debug", "a_sum", "1")).replace("\r\n", "\n"))
        // given a file in the place of the test, it reads that, and says by a file beside it that the solution came to its end
        val given = File(root, "given.in")
        given.writeText("1\n5 6\n")
        File(root, "given.in.ended").writeText("left")
        assertEquals("11\n", run(workspace.pythonCommand() + listOf("tools/chelper.py", "debug", "a_sum", "1", "given.in")).replace("\r\n", "\n"))
        assertEquals("", File(root, "given.in.ended").readText())
        assertTrue(RustDebugRunner.hasEnded(given.toPath()))
        // one that did not, a solution that fails on what it reads here, leaves none, and none that was there
        given.writeText("1\nfive six\n")
        val failed = ProcessBuilder(workspace.pythonCommand() + listOf("tools/chelper.py", "debug", "a_sum", "1", "given.in"))
            .directory(root).redirectErrorStream(true).start()
        failed.inputStream.readAllBytes()
        assertTrue(failed.waitFor() != 0)
        assertFalse(File(root, "given.in.ended").exists())
        assertFalse(RustDebugRunner.hasEnded(given.toPath()))
        // and one that ends itself with 0 has come to its end as well, while one that ends itself with an error has not
        val solution = File(root, "tasks/a_sum/main.py")
        val written = solution.readText()
        for ((code, ends) in listOf("0" to true, "" to true, "2" to false)) {
            solution.writeText("import sys\nprint(input())\nsys.exit($code)\n")
            assertEquals("1\n", run(workspace.pythonCommand() + listOf("tools/chelper.py", "debug", "a_sum", "1", "given.in"), ends).replace("\r\n", "\n"))
            assertEquals("sys.exit($code)", ends, RustDebugRunner.hasEnded(given.toPath()))
        }
        // a solution that keeps threads waiting for work, which end as the interpreter does, comes to its end
        solution.writeText("from concurrent.futures import ThreadPoolExecutor\npool = ThreadPoolExecutor(2)\nprint(pool.submit(input).result())\n")
        assertEquals("1\n", run(workspace.pythonCommand() + listOf("tools/chelper.py", "debug", "a_sum", "1", "given.in")).replace("\r\n", "\n"))
        assertTrue(RustDebugRunner.hasEnded(given.toPath()))
        // and what it left to be done at its end is done before it is said to have come to it
        solution.writeText("import atexit, os\natexit.register(lambda: print(os.path.exists('given.in.ended')))\nprint(input())\n")
        assertEquals("1\nFalse\n", run(workspace.pythonCommand() + listOf("tools/chelper.py", "debug", "a_sum", "1", "given.in")).replace("\r\n", "\n"))
        assertTrue(RustDebugRunner.hasEnded(given.toPath()))
        solution.writeText(written)
        File(root, "given.in.ended").delete()
        given.delete()

        // tests that a program makes are run after the ones in files
        File(root, "tasks/a_sum/extra_tests.py").writeText("import sys\nif len(sys.argv) < 2:\n    print(3)\nelse:\n" +
            "    print(1)\n    print(sys.argv[1], 100)\n")
        val extra = run(mapOf("CHELPER_TEAMCITY" to "1"))
        assertTrue(extra, extra.contains("##teamcity[testSuiteStarted name='Extra tests']") &&
            extra.contains("##teamcity[testStarted name='Extra test 2' locationHint='chelper-extra://a_sum/2']") && extra.contains("\n102\n"))
        assertFalse(extra, extra.contains("testFailed"))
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
            missing.contains("testFailed name='Extra test 7' message='there is no generated test 7: extra_tests.py has 3'") &&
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
            File(root, "tasks/a_sum/brute.py").writeText("input()\na, b = map(int, input().split())\nprint(a + b)\n")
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
            File(root, "tasks/a_sum/brute.py").delete()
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
            val tester = File(root, "tools/chelper.py")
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
            File(root, "tasks/a_sum/brute.py").delete()
        }
        // a test that could not be made is not left for a debugger, nor is what the one before it left
        val generator = File(root, "tasks/a_sum/extra_tests.py")
        val makes = generator.readText()
        try {
            run(mapOf("CHELPER_EXTRA_TESTS" to "1", "CHELPER_RUN_INPUTS" to "kept_extra"))
            assertTrue(File(root, "kept_extra/extra.in").isFile)
            // (one whose answer could not be made is left all the same: it is the answer that is not there)
            File(root, "tasks/a_sum/brute.py").writeText("import sys\nsys.exit(3)\n")
            val unanswered = run(mapOf("CHELPER_EXTRA_TESTS" to "1", "CHELPER_RUN_INPUTS" to "kept_extra"), false)
            File(root, "tasks/a_sum/brute.py").delete()
            assertTrue(unanswered, unanswered.contains("brute.py failed"))
            assertEquals(unanswered, listOf("extra.in"), File(root, "kept_extra").list()!!.filter { it.startsWith("extra.") })
            generator.writeText(makes.replace("    print(1)\n", "    print(1)\n    sys.exit(1)\n"))
            val unmade = run(mapOf("CHELPER_EXTRA_TESTS" to "1", "CHELPER_RUN_INPUTS" to "kept_extra"), false)
            assertTrue(unmade, unmade.contains("extra_tests.py failed"))
            assertEquals(unmade, emptyList<String>(), File(root, "kept_extra").list()!!.filter { it.startsWith("extra.") })
        } finally {
            generator.writeText(makes)
            File(root, "kept_extra").deleteRecursively()
        }
        // (one that does not say how many tests it has makes none: the ones that were asked for failed, each where it would be)
        generator.writeText("print('2oops')\n")
        val uncounted = run(mapOf("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "2,x,1"), false)
        generator.writeText(makes)
        assertTrue(uncounted, uncounted.contains("it did not print a number") &&
            uncounted.contains("testStarted name='Extra test 2' locationHint='chelper-extra://a_sum/2']") &&
            uncounted.contains("testStarted name='Extra test 1' locationHint='chelper-extra://a_sum/1']") &&
            uncounted.contains("testStarted name='Extra test x']") && !uncounted.contains("testStarted name='Extra tests']"))
        File(root, "tasks/a_sum/extra_tests.py").delete()
        // asked for a generated test, a task that has no program that makes them has a test that failed
        val partless = run(mapOf("CHELPER_TEAMCITY" to "1", "CHELPER_EXTRA_TESTS" to "1"), false)
        assertTrue(partless, partless.contains("The task has no extra_tests.py") &&
            partless.contains("testStarted name='Extra test 1' locationHint='chelper-extra://a_sum/1']") &&
            partless.contains("testFailed name='Extra test 1' message='The task has no extra_tests.py'"))

        // a wrong answer is one, and a stress set finds a test that fails
        File(root, "tasks/a_sum/tests/1.ans").writeText("3\n2\n")
        val wrong = run(mapOf("CHELPER_TEAMCITY" to "1"), false)
        assertTrue(wrong, wrong.contains("testFailed name='Test 1' message='Wrong Answer (token #2: expected |'2|', found |'1|')'"))
        File(root, "tasks/a_sum/tests/1.ans").writeText("3\n1\n")
        File(root, "tasks/a_sum/stress.py").writeText("import sys\nprint(1)\nprint(sys.argv[1], 1)\n")
        File(root, "tasks/a_sum/brute.py").writeText("input()\na, b = map(int, input().split())\nprint(0 if a == 5 else a + b)\n")
        val stressed = run(mapOf("CHELPER_STRESS" to "1"), false)
        assertTrue(stressed, stressed.contains("Generated test 5 failed and is now test _1"))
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
        // a generator that fails is told of as it is when it is started for the test alone
        File(root, "tasks/a_sum/stress.py").writeText("import sys\nassert sys.argv[1] != '3'\nprint(1)\nprint(sys.argv[1], 1)\n")
        File(root, "tasks/a_sum/brute.py").writeText("input()\na, b = map(int, input().split())\nprint(a + b)\n")
        val unmade = run(mapOf("CHELPER_STRESS" to "1"), false)
        assertTrue(unmade, unmade.contains("The generator failed on test 3: exit code 1"))
        assertFalse(File(root, "tasks/a_sum/tests/_1.in").exists())
        File(root, "tasks/a_sum/brute.py").delete()
        File(root, "tasks/a_sum/stress.py").delete()
        RustTaskSettings.createPart(workspace, "a_sum", "stress")
        main.writeText(before)
        File(root, "output").deleteRecursively()
        File(root, "library").listFiles()!!.filter { it.name.endsWith(".py") || it.name == "__pycache__" }.forEach { it.deleteRecursively() }
        File(root, "tasks/a_sum/tests").listFiles()!!.filter { it.name.endsWith(".out") }.forEach { it.delete() }
    }

    /**
     * A stress run where the programs of the task are started once and asked for test after test (where the
     * system can fork: not on Windows, where every program is started for every test, as it is everywhere
     * with CHELPER_STRESS_SERVE=0): that it is done so and not silently otherwise, that a test is run by a
     * copy that ends as a program does and keeps nothing for the next one, and that the tests are run
     * several at a time either way.
     */
    fun testStressRuns() {
        RustActions.configure(project, python(), true)
        val workspace = RustWorkspace.of(project)!!
        assertEquals("a_sum", RustTasks.create(workspace, RustTasks.parse(task)).task)
        if (!canRun()) {
            return
        }
        val asked = !com.intellij.openapi.util.SystemInfo.isWindows
        val directory = File(root, "tasks/a_sum")
        val command = (RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration)
            .cargoCommand(workspace, true)
        fun lines(vararg line: String) = line.joinToString("\n", postfix = "\n")
        fun kept() = File(directory, "tests").listFiles()!!.filter { it.name.startsWith("_") }
        val asEver = emptyMap<String, String>()
        fun stress(environment: Map<String, String> = asEver): String {
            kept().forEach { it.delete() }
            // none of these runs takes a minute: one that does not end has failed, and is stopped
            return run(command, false, mapOf("CHELPER_STRESS" to "1") + environment, 3)
        }
        val oneWorker = mapOf("CHELPER_STRESS_WORKERS" to "1")
        val started = mapOf("CHELPER_STRESS_SERVE" to "0")
        // the generator gives up at test 20: a run that comes that far has found nothing wrong before. With
        // ten workers it is whichever of the tests 20 to 29 is come to first
        val generator = lines("import sys", "if int(sys.argv[1]) >= 20:", "    sys.exit(7)", "print(sys.argv[1], 1)")
        val gaveUp = Regex("The generator failed on test 2\\d: exit code 7")
        val sum = lines("a, b = map(int, input().split())", "print(a + b)")
        File(directory, "stress.py").writeText(generator)
        File(directory, "brute.py").writeText(sum)

        // a solution that is wrong only as a copy of the program that is asked, see COPY. Started for the
        // test alone it is right, which is what is said of it; and where nothing is asked the run comes to
        // the test the generator gives up at
        File(directory, "main.py").writeText(lines("import sys", "a, b = map(int, input().split())",
            "print(a + b + ($COPY))"))
        val copied = stress()
        if (asked) {
            assertTrue(copied, Regex("Generated test \\d+ failed and is now test _1: Wrong Answer \\(the output was not accepted " +
                "\\(token #1: expected '\\d+', found '\\d+'\\) in the stress run only: ").containsMatchIn(copied))
            assertFalse(copied, copied.contains("The generator failed"))
            assertEquals(listOf("_1.ans", "_1.in"), kept().map { it.name }.sorted())
            // by one worker it is the first test, and what the copy printed is told
            val first = stress(oneWorker)
            assertTrue(first, first.contains("Generated test 1 failed and is now test _1: Wrong Answer (the output was not accepted " +
                "(token #1: expected '2', found '3') in the stress run only: with every program started anew for this test alone it passed."))
            assertEquals("1 1\n", File(directory, "tests/_1.in").readText())
        } else {
            assertTrue(copied, gaveUp.containsMatchIn(copied))
        }
        val alone = stress(started)
        assertTrue(alone, gaveUp.containsMatchIn(alone))
        assertFalse(alone, alone.contains("Generated test") || alone.contains("in the stress run only"))
        assertEquals(emptyList<File>(), kept())

        // a module of the project is not imported by the program that is asked, ahead of its copies: every
        // copy imports it itself, as a solution that is started does, and what the module finds out as it
        // is imported is true of the copy
        File(root, "library/born.py").writeText(lines("import os", "PID = os.getpid()"))
        File(directory, "main.py").writeText(lines("import os", "from library.born import PID",
            "a, b = map(int, input().split())", "print(a + b + (PID != os.getpid()))"))
        val born = stress()
        assertTrue(born, gaveUp.containsMatchIn(born))
        assertFalse(born, born.contains("Generated test") || born.contains("in the stress run only"))

        // nothing is kept from one test to the next: a module that counts how often it was used says "once"
        // to every program, on every test, by one worker (which asks each program twenty times) as by ten
        File(root, "library/uses.py").writeText(lines("count = 0", "", "", "def use():", "    global count",
            "    count += 1", "    return count"))
        File(directory, "stress.py").writeText(lines("import sys", "from library.uses import use",
            "if int(sys.argv[1]) >= 20:", "    sys.exit(7)", "print(sys.argv[1], use())"))
        File(directory, "brute.py").writeText(lines("from library.uses import use", "a, b = map(int, input().split())",
            "print(a + b if use() == 1 and b == 1 else -1)"))
        File(directory, "main.py").writeText(lines("from library.uses import use", "a, b = map(int, input().split())",
            "print(a + b if use() == 1 else -2)"))
        for (workers in if (asked) listOf(asEver, oneWorker) else listOf(asEver)) {
            val counted = stress(workers)
            assertTrue(counted, gaveUp.containsMatchIn(counted))
            assertFalse(counted, counted.contains("Generated test") || counted.contains("in the stress run only"))
        }

        // a copy ends as a program does: what was printed to a file the solution opened itself is written,
        // though nothing says so, and a brute that closes the standard output itself has not failed by it
        File(directory, "stress.py").writeText(generator)
        File(directory, "brute.py").writeText(lines("import sys", "a, b = map(int, input().split())", "print(a + b)",
            "sys.stdout.close()"))
        File(directory, "main.py").writeText(lines("out = open(1, \"w\", closefd=False)",
            "a, b = map(int, input().split())", "out.write(str(a + b) + \"\\n\")"))
        val written = stress()
        assertTrue(written, gaveUp.containsMatchIn(written))
        assertFalse(written, written.contains("Generated test") || written.contains("in the stress run only") ||
            written.contains("brute.py failed"))

        // several tests at a time, whether the programs are asked or started: the generator never comes to
        // an end on test 1 and fails on test 2, which another worker comes to at once; and the one that
        // waits for test 1 is not waited for. Two workers, said: a machine with one processor has one
        File(directory, "brute.py").delete()
        File(directory, "main.py").writeText(sum)
        File(directory, "stress.py").writeText(lines("import sys", "import time", "if sys.argv[1] == \"1\":",
            "    time.sleep(30)", "if sys.argv[1] == \"2\":", "    sys.exit(7)", "print(sys.argv[1], 1)"))
        for (way in if (asked) listOf(asEver, started) else listOf(asEver)) {
            val began = System.nanoTime()
            val together = stress(way + mapOf("CHELPER_STRESS_WORKERS" to "2"))
            val took = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - began)
            assertTrue(together, together.contains("The generator failed on test 2: exit code 7"))
            assertTrue("$took s: $together", took < 20)
        }
    }

    /**
     * True, in a Python program of a task, where the program is run by a copy of the program that is asked
     * (see [testStressRuns]) and not by a Python that was started for it: the one that is asked is the tool,
     * which has imported this module for itself, and a Python that runs a small program has not. The program
     * has to `import sys`.
     */
    private val COPY = "\"subprocess\" in sys.modules"

    /** A task that adds two numbers, with a generator of tests, to be run as a stress run. */
    private inner class Stressed(workspace: RustWorkspace) {
        /** whether the programs are started once and asked, where nothing says otherwise */
        val asked = !com.intellij.openapi.util.SystemInfo.isWindows
        val directory = File(root, "tasks/a_sum")
        val command = (RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration)
            .cargoCommand(workspace, true)
        val oneWorker = mapOf("CHELPER_STRESS_WORKERS" to "1")
        val started = mapOf("CHELPER_STRESS_SERVE" to "0")
        /** the generator gives up at test 20: a run that comes that far has found nothing wrong before */
        val generator = lines("import sys", "if int(sys.argv[1]) >= 20:", "    sys.exit(7)", "print(sys.argv[1], 1)")
        val gaveUp = Regex("The generator failed on test 2\\d: exit code 7")
        val sum = lines("a, b = map(int, input().split())", "print(a + b)")

        init {
            write("stress", generator)
            write("main", sum)
        }

        fun lines(vararg line: String) = line.joinToString("\n", postfix = "\n")

        fun write(program: String, text: String) = File(directory, "$program.py").writeText(text)

        fun kept() = File(directory, "tests").listFiles()!!.filter { it.name.startsWith("_") }

        fun stress(environment: Map<String, String> = emptyMap()): String {
            kept().forEach { it.delete() }
            return run(command, false, mapOf("CHELPER_STRESS" to "1") + environment, 3)
        }

        /** Nothing was found wrong: the run came to the test the generator gives up at. */
        fun assertGaveUp(output: String) {
            assertTrue(output, gaveUp.containsMatchIn(output))
            assertFalse(output, output.contains("Generated test") || output.contains("in the stress run only"))
            assertEquals(emptyList<File>(), kept())
        }
    }

    /** The project with that task, or with the one that is described, where tasks can be run here; null where not. */
    private fun stressed(description: String = task): Stressed? {
        RustActions.configure(project, python(), true)
        val workspace = RustWorkspace.of(project)!!
        assertEquals("a_sum", RustTasks.create(workspace, RustTasks.parse(description)).task)
        return if (canRun()) Stressed(workspace) else null
    }

    /** The checker of a task in a stress run: what it rejects is the test that is kept, however it is run. */
    fun testStressWithChecker() {
        val tested = stressed() ?: return
        // far away: the workers that do not have test 5 do not come there before that one is told of
        tested.write("stress", tested.generator.replace("20", "300"))
        tested.write("checker", tested.lines("import sys", "a, b = map(int, open(sys.argv[1]).read().split())",
            "if a == 5:", "    print(\"no good\")", "    sys.exit(1)"))
        for (way in listOf<Map<String, String>>(emptyMap(), tested.started)) {
            val rejected = tested.stress(way)
            assertTrue(rejected, rejected.contains("Generated test 5 failed and is now test _1: Wrong Answer (no good)"))
            assertEquals("5 1\n", File(tested.directory, "tests/_1.in").readText().replace("\r\n", "\n"))
        }
        // one that rejects only as a copy of the program that is asked: so it is asked, and what it did there
        // and not when it was started for the test is told as that
        tested.write("stress", tested.generator)
        tested.write("checker", tested.lines("import sys", "sys.exit(1 if $COPY else 0)"))
        val copied = tested.stress()
        if (tested.asked) {
            assertTrue(copied, Regex("Generated test \\d+ failed and is now test _1: Wrong Answer \\(checker\\.py did not accept " +
                "the output \\(exit code 1\\) in the stress run only: ").containsMatchIn(copied))
            assertFalse(copied, copied.contains("The generator failed"))
        } else {
            tested.assertGaveUp(copied)
        }
        tested.assertGaveUp(tested.stress(tested.started))
    }

    /**
     * The generator and the slow solution are asked too, and not started for every test with nothing said:
     * each fails only as a copy of the program that is asked, see COPY, and that is what is told of it.
     */
    fun testGeneratorAndBruteAreAsked() {
        val tested = stressed() ?: return
        tested.write("brute", tested.sum)
        val asCopy = tested.lines("import sys", "if $COPY:", "    sys.exit(9)")
        for ((program, named) in listOf("stress" to "The generator", "brute" to "brute\\.py")) {
            val right = File(tested.directory, "$program.py").readText()
            tested.write(program, asCopy + right.removePrefix("import sys\n"))
            val copied = tested.stress()
            if (tested.asked) {
                assertTrue(copied, Regex("$named failed on test \\d+ \\(exit code 9\\) in the stress run only: with every " +
                    "program started anew for this test alone it passed\\.").containsMatchIn(copied))
                assertFalse(copied, tested.gaveUp.containsMatchIn(copied))
                assertEquals(emptyList<File>(), tested.kept())
            } else {
                tested.assertGaveUp(copied)
            }
            tested.assertGaveUp(tested.stress(tested.started))
            tested.write(program, right)
        }
    }

    /**
     * A stress run that is cancelled leaves nothing: no program it started, no directory of its own, and no
     * test, a solution that was stopped with the tool being none that failed.
     */
    fun testStressRunIsStopped() {
        val tested = stressed() ?: return
        if (!tested.asked) {
            // there is no asking a program on Windows to end: it is ended, and the jobs see to the rest
            return
        }
        // it never fails
        tested.write("stress", tested.lines("import sys", "print(sys.argv[1], 1)"))
        // whether the programs are asked, each with a copy of its own to stop, or started for every test
        for (way in listOf<Map<String, String>>(emptyMap(), tested.started)) {
            // what the tool keeps while it runs is in a directory nobody else uses
            val temporary = java.nio.file.Files.createTempDirectory("chelper-stop").toFile()
            val builder = ProcessBuilder(tested.command).directory(root).redirectErrorStream(true)
            builder.environment().putAll(mapOf("CHELPER_STRESS" to "1", "TMPDIR" to temporary.path) + way)
            val process = builder.start()
            try {
                process.outputStream.close()
                val printed = Printed(process)
                val began = System.nanoTime()
                while (!printed.text().contains("tests passed in") && process.isAlive &&
                    TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - began) < 120) {
                    Thread.sleep(50)
                }
                assertTrue(printed.text(), printed.text().contains("tests passed in") && process.isAlive)
                fun scratch() = temporary.listFiles()!!.filter { it.name.startsWith("chelper_") }
                assertEquals(printed.text(), 1, scratch().size)
                // the programs that are asked, one of each for every worker, and whatever copies of them run
                // now; or the programs that were started for the tests that are being run now
                val started = process.descendants().collect(java.util.stream.Collectors.toList())
                if (way.isEmpty()) {
                    assertTrue("${started.size} programs", started.size >= 2)
                }
                // SIGTERM, to the tool itself: what the IDE sends a run that is cancelled
                process.destroy()
                val told = System.nanoTime()
                while ((process.isAlive || !started.all { gone(it) }) && TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - told) < 20) {
                    Thread.sleep(50)
                }
                assertFalse("the tool is still there", process.isAlive)
                assertEquals("still there", emptyList<Long>(), started.filter { !gone(it) }.map { it.pid() })
                assertTrue("ended with ${process.exitValue()}", process.exitValue() != 0)
                assertEquals(emptyList<File>(), scratch())
                // and no test: one that was cut short has not failed, and nothing says it has
                val whole = printed.whole()
                assertEquals(whole, emptyList<File>(), tested.kept())
                assertFalse(whole, whole.contains("Generated test"))
            } finally {
                stop(process)
                temporary.deleteRecursively()
            }
        }
    }

    /**
     * So does one that is cancelled while a program is in the middle of a test: the generator, or the solution,
     * never ends on test 2, and leaves a file to say that it is there. Where the programs are asked it has
     * started a program of its own by then, which is stopped with it: the copy that runs a test is stopped
     * with everything it has started. A program that is started for the test is stopped alone, so that one
     * starts nothing here. The task has a minute for a test: nothing is stopped for the time it takes.
     */
    fun testStressRunIsStoppedInTheMiddleOfATest() {
        val tested = stressed(task.replace("\"timeLimit\": 1000", "\"timeLimit\": 60000")) ?: return
        if (!tested.asked) {
            return
        }
        val marker = File(tested.directory, "stuck")
        for (program in listOf("stress", "main")) {
            for (way in listOf<Map<String, String>>(emptyMap(), tested.started)) {
                // what the file says is the program that is to be gone: the one that was started, or the one
                // that is at the test itself
                val there = if (way.isEmpty()) "subprocess.Popen([\"sleep\", \"100\"]).pid" else "os.getpid()"
                fun stuck(condition: String) = tested.lines("if $condition:", "    import os", "    import subprocess",
                    "    import time", "    here = os.path.dirname(os.path.abspath(__file__))",
                    "    with open(os.path.join(here, \"stuck.new\"), \"w\") as file:", "        file.write(str($there))",
                    "    os.replace(os.path.join(here, \"stuck.new\"), os.path.join(here, \"stuck\"))", "    time.sleep(100)")
                // the generator never fails
                tested.write("stress", "import sys\n" + (if (program == "stress") stuck("sys.argv[1] == \"2\"") else "") +
                    "print(sys.argv[1], 1)\n")
                tested.write("main", "a, b = map(int, input().split())\n" + (if (program == "main") stuck("a == 2") else "") +
                    "print(a + b)\n")
                marker.delete()
                val temporary = java.nio.file.Files.createTempDirectory("chelper-stop").toFile()
                val builder = ProcessBuilder(tested.command).directory(root).redirectErrorStream(true)
                builder.environment().putAll(mapOf("CHELPER_STRESS" to "1", "TMPDIR" to temporary.path) + way)
                val process = builder.start()
                var started = emptyList<ProcessHandle>()
                try {
                    process.outputStream.close()
                    val printed = Printed(process)
                    val began = System.nanoTime()
                    while (!marker.isFile && process.isAlive && TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - began) < 120) {
                        Thread.sleep(50)
                    }
                    assertTrue("$program $way: ${printed.text()}", marker.isFile && process.isAlive)
                    fun scratch() = temporary.listFiles()!!.filter { it.name.startsWith("chelper_") }
                    assertEquals(printed.text(), 1, scratch().size)
                    val waited = marker.readText().trim().toLong()
                    started = process.descendants().collect(java.util.stream.Collectors.toList())
                    assertTrue("$program $way: $waited is not among ${started.map { it.pid() }}", started.any { it.pid() == waited })
                    // SIGTERM, to the tool itself: what the IDE sends a run that is cancelled
                    process.destroy()
                    val told = System.nanoTime()
                    while ((process.isAlive || !started.all { gone(it) }) && TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - told) < 20) {
                        Thread.sleep(50)
                    }
                    assertFalse("$program $way: the tool is still there", process.isAlive)
                    assertEquals("$program $way: still there", emptyList<Long>(), started.filter { !gone(it) }.map { it.pid() })
                    assertTrue("ended with ${process.exitValue()}", process.exitValue() != 0)
                    assertEquals(emptyList<File>(), scratch())
                    val whole = printed.whole()
                    assertEquals(whole, emptyList<File>(), tested.kept())
                    assertFalse(whole, whole.contains("Generated test"))
                } finally {
                    stop(process)
                    // what the tool has left, if it has: it would be there for a hundred seconds
                    started.forEach { it.destroyForcibly() }
                    temporary.deleteRecursively()
                    marker.delete()
                }
            }
        }
    }

    /**
     * CHELPER_STRESS_WORKERS is taken notice of: the generator takes ten seconds to fail on test 2, and
     * fails at once on test 13, which is the test of another worker however many there are (11 is divided by
     * no number of them from 2 to 10). Several workers come to test 13 while one of them is at test 2; one
     * worker comes to test 2 first. Without the variable there are as many as the machine has processors, ten
     * at most: one worker on a machine with one.
     */
    fun testStressWorkers() {
        val tested = stressed() ?: return
        tested.write("stress", tested.lines("import sys", "import time", "if sys.argv[1] == \"2\":", "    time.sleep(10)",
            "    sys.exit(7)", "if sys.argv[1] == \"13\":", "    sys.exit(8)", "print(sys.argv[1], 1)"))
        val second = "The generator failed on test 2: exit code 7"
        val thirteenth = "The generator failed on test 13: exit code 8"
        val alone = tested.stress(tested.oneWorker)
        assertTrue(alone, alone.contains(second))
        val several = tested.stress(mapOf("CHELPER_STRESS_WORKERS" to "3"))
        assertTrue(several, several.contains(thirteenth))
        val usual = tested.stress()
        if (Runtime.getRuntime().availableProcessors() >= 2) {
            assertTrue(usual, usual.contains(thirteenth))
        } else {
            // what Java is let use may be less than what the machine has, which is what the tool counts
            assertTrue(usual, usual.contains(second) || usual.contains(thirteenth))
        }
        assertEquals(emptyList<File>(), tested.kept())
    }

    /**
     * A program that is asked and is lost on the way has done nothing wrong if the test passes when every
     * program is started for it: the solution, as a copy, ends the program it is a copy of on one test (and
     * leaves a file to say so), and the run goes on to the test the generator gives up at.
     */
    fun testLostProgramIsNoFailure() {
        val tested = stressed() ?: return
        if (!tested.asked) {
            return
        }
        val killed = File(tested.directory, "killed")
        tested.write("main", tested.lines("import os", "import signal", "import sys", "a, b = map(int, input().split())",
            "if a == 3 and $COPY:",
            "    open(os.path.join(os.path.dirname(os.path.abspath(__file__)), \"killed\"), \"w\").close()",
            "    os.kill(os.getppid(), signal.SIGKILL)", "print(a + b)"))
        // The generator gives up far away. The run ends with the first worker that comes there, and the others
        // are stopped at whatever they are at: giving up at test 20, the worker that has test 3 as its first
        // test may not have come to the solution when the one that has 10 and 20 is done, on a busy machine
        tested.write("stress", tested.generator.replace("20", "200"))
        for (workers in listOf<Map<String, String>>(emptyMap(), tested.oneWorker)) {
            killed.delete()
            val lost = tested.stress(workers)
            assertTrue(lost, Regex("The generator failed on test 2\\d\\d: exit code 7").containsMatchIn(lost))
            assertFalse(lost, lost.contains("Generated test") || lost.contains("in the stress run only"))
            assertEquals(emptyList<File>(), tested.kept())
            assertTrue("the solution was asked, and ended the program that is asked", killed.isFile)
        }
    }

    /**
     * A file of the project that has the name of a module of Python is the module the program gets, in a
     * stress run as everywhere: the tool has imported bisect for itself, and a copy of it would be given that
     * one. With the real bisect_left the solution is wrong on every test.
     */
    fun testStressWithAModuleOfTheProjectNamedAsOneOfPython() {
        val tested = stressed() ?: return
        tested.write("brute", tested.sum)
        tested.write("bisect", tested.lines("def bisect_left(a, x):", "    return 1"))
        tested.write("main", tested.lines("from bisect import bisect_left", "a, b = map(int, input().split())",
            "print(a + bisect_left([], b))"))
        for (way in listOf<Map<String, String>>(emptyMap(), tested.oneWorker, tested.started)) {
            tested.assertGaveUp(tested.stress(way))
        }
    }

    /**
     * A solution that took too long among the others is run once more with no other test beside it, and it is
     * that run that tells. The first test of every one of the three workers is a slow one, so that no worker
     * comes to anything else before the slow ones are settled, however fast the machine is: all three want to
     * be alone at the same time, and a run in which they waited for each other for ever is stopped as one that
     * did not end.
     */
    fun testStressTimeLimit() {
        val tested = stressed(task.replace("\"timeLimit\": 1000", "\"timeLimit\": 500")) ?: return
        assertTrue(File(tested.directory, "task.json").readText().contains("500"))
        val three = mapOf("CHELPER_STRESS_WORKERS" to "3")
        if (tested.asked) {
            // too slow only as a copy of the program that is asked, see COPY: started for the test alone it is
            // in time (and leaves a file to say that it was), the test has passed and the run goes on
            val alone = File(tested.directory, "alone")
            tested.write("main", tested.lines("import os", "import sys", "import time", "a, b = map(int, input().split())",
                "if a <= 3:", "    if $COPY:", "        time.sleep(1)", "    else:",
                "        open(os.path.join(os.path.dirname(os.path.abspath(__file__)), \"alone\"), \"w\").close()",
                "print(a + b)"))
            tested.assertGaveUp(tested.stress(three))
            assertTrue("the solution was run once more, started for the test", alone.isFile)
            alone.delete()
        }
        // too slow however it is run: that is the test that is kept, and nothing says "in the stress run only"
        tested.write("main", tested.lines("import time", "a, b = map(int, input().split())", "if a <= 3:",
            "    time.sleep(1)", "print(a + b)"))
        for (way in listOf(three, three + tested.started)) {
            val slow = tested.stress(way)
            val found = Regex("Generated test ([1-3]) failed and is now test _1: Time Limit").find(slow)
            assertNotNull(slow, found)
            assertFalse(slow, slow.contains("in the stress run only") || slow.contains("The generator failed"))
            assertEquals(listOf("_1.in"), tested.kept().map { it.name })
            assertEquals("${found!!.groupValues[1]} 1\n", File(tested.directory, "tests/_1.in").readText().replace("\r\n", "\n"))
        }
    }

    /**
     * What a solution did that is no wrong answer is told the same whether the solution was a copy of the
     * program that is asked or was started for the test: one that is ended by a signal, and one that prints
     * more than a solution may. By one worker, which comes to test 3 before it comes to anything after it.
     */
    fun testStressVerdicts() {
        val tested = stressed() ?: return
        val crashed = tested.lines("import os", "import signal", "a, b = map(int, input().split())", "if a == 3:",
            "    os.kill(os.getpid(), signal.SIGSEGV)", "print(a + b)")
        val printed = tested.lines("import sys", "a, b = map(int, input().split())", "if a == 3:",
            "    sys.stdout.write(\"x\" * (65 << 20))", "print(a + b)")
        // there is no signal on Windows: the program is ended, and what it ended with is its number
        val signal = if (tested.asked) "Runtime Error (signal 11 (segmentation fault))" else "Runtime Error (exit code "
        for ((solution, verdict) in listOf(crashed to signal, printed to "Runtime Error (the solution printed more than 64 MiB)")) {
            tested.write("main", solution)
            for (way in listOf(tested.oneWorker, tested.oneWorker + tested.started)) {
                val failed = tested.stress(way)
                assertTrue(failed, failed.contains("Generated test 3 failed and is now test _1: $verdict"))
                assertFalse(failed, failed.contains("in the stress run only") || failed.contains("The generator failed"))
                assertEquals(listOf("_1.in"), tested.kept().map { it.name })
                assertEquals("3 1\n", File(tested.directory, "tests/_1.in").readText().replace("\r\n", "\n"))
            }
        }
    }

    /**
     * The test that is kept is the one that failed, as it was made, and not one the generator was asked for
     * again: the generator prints something else every time it is run, the number of its process. The solution
     * fails on every test, and as a copy of the program that is asked (see COPY) leaves what it has read in a
     * file named by the test, which is what the test that is kept has to be.
     */
    fun testStressKeepsTheTestThatFailed() {
        val tested = stressed() ?: return
        tested.write("stress", tested.lines("import os", "import sys", "print(sys.argv[1], os.getpid())"))
        tested.write("main", tested.lines("import os", "import sys", "text = sys.stdin.read()", "a, b = map(int, text.split())",
            "if b > 0:", "    if $COPY:",
            "        with open(os.path.join(os.path.dirname(os.path.abspath(__file__)), \"seen%d\" % a), \"w\") as seen:",
            "            seen.write(text)", "    sys.exit(1)", "print(a + b)"))
        for (way in listOf<Map<String, String>>(emptyMap(), tested.oneWorker, tested.started)) {
            tested.directory.listFiles()!!.filter { it.name.startsWith("seen") }.forEach { it.delete() }
            val failed = tested.stress(way)
            val found = Regex("Generated test (\\d+) failed and is now test _1: Runtime Error \\(exit code 1\\)").find(failed)
            assertNotNull(failed, found)
            assertFalse(failed, failed.contains("in the stress run only"))
            val number = found!!.groupValues[1]
            val kept = File(tested.directory, "tests/_1.in").readText()
            val numbers = kept.trim().split(" ")
            assertEquals(kept, listOf(number), numbers.take(1))
            assertTrue(kept, numbers.size == 2 && numbers[1].toLong() > 0)
            if (tested.asked && way !== tested.started) {
                assertEquals(File(tested.directory, "seen$number").readText(), kept)
            }
        }
    }

    /**
     * Programs that are not what a copy is made of without care are run right all the same: one whose module
     * of the project reads the test as it is imported, one whose module starts a thread as it is imported
     * (each copy imports the module itself), and one that leaves a thread running that prints the answer when
     * the program has come to its end, which a copy waits for before it writes what was printed. One that
     * goes back in the test it has read, which is a file for a copy as it is for a program that is started.
     * And programs that do something as a Python lets go of what they have left, at its end, which a copy does
     * not do: they are started for every test, and print their answer then (with `__del__`, which is seen in
     * the program, and by a generator that is left inside a `try`, which is seen when a copy comes to its end).
     */
    fun testStressWithImportsAndThreads() {
        val tested = stressed() ?: return
        tested.write("brute", tested.sum)
        File(root, "library/first.py").writeText(tested.lines("import sys", "LINE = sys.stdin.readline()"))
        File(root, "library/ticker.py").writeText(tested.lines("import queue", "import threading", "said = queue.Queue()",
            "threading.Thread(target=lambda: said.put(1), daemon=True).start()"))
        val reads = tested.lines("from library.first import LINE", "a, b = map(int, LINE.split())", "print(a + b)")
        val ticks = tested.lines("from library.ticker import said", "a, b = map(int, input().split())",
            "print(a + b + said.get() - 1)")
        val late = tested.lines("import threading", "import time", "a, b = map(int, input().split())", "", "",
            "def late():", "    time.sleep(0.02)", "    print(a + b)", "", "", "threading.Thread(target=late).start()")
        val back = tested.lines("import sys", "first = sys.stdin.read()", "sys.stdin.seek(0)",
            "a, b = map(int, sys.stdin.read().split())", "print(a + b if len(first) > 2 else -1)")
        val last = tested.lines("a, b = map(int, input().split())", "", "", "class Last:", "    def __del__(self):",
            "        print(a + b)", "", "", "last = Last()")
        val left = tested.lines("a, b = map(int, input().split())", "", "", "def answer():", "    try:", "        yield",
            "    finally:", "        print(a + b)", "", "", "left = answer()", "next(left)")
        for (solution in listOf(reads, ticks, late, back, last, left)) {
            tested.write("main", solution)
            tested.assertGaveUp(tested.stress())
        }
    }

    /**
     * A solution that holds more memory than the project lets one is stopped for it, and that is what is told of
     * the test, whether the solution was a copy of the program that is asked or was started for the test. One
     * that holds that much as a copy only (see COPY) is stopped as a copy, has passed when it is started for the
     * test, and the run goes on. By one worker, which comes to test 3 before it comes to anything after it.
     */
    fun testStressMemoryLimit() {
        val tested = stressed() ?: return
        val system = com.intellij.openapi.util.SystemInfo.isLinux || com.intellij.openapi.util.SystemInfo.isMac ||
            com.intellij.openapi.util.SystemInfo.isWindows
        if (!system) {
            // the tool knows no way to ask such a system how much a program holds
            return
        }
        File(root, "chelper.properties").appendText("\nmemoryLimit=64\n")
        val asked = File(tested.directory, "asked")
        val survived = File(tested.directory, "survived")
        // It holds what it has taken for two seconds, which is seen where the system is asked four times a
        // second only, and says so if it was let: a solution that is not stopped is in time for nothing here
        fun holds(condition: String) = tested.lines("import os", "import sys", "import time",
            "a, b = map(int, input().split())", "here = os.path.dirname(os.path.abspath(__file__))", "if $condition:",
            "    open(os.path.join(here, \"asked\"), \"w\").close()", "    held = b\"x\" * (256 << 20)", "    time.sleep(2)",
            "    open(os.path.join(here, \"survived\"), \"w\").close()", "print(a + b)")
        tested.write("main", holds("a == 3"))
        for (way in listOf(tested.oneWorker, tested.oneWorker + tested.started)) {
            val stopped = tested.stress(way)
            assertTrue(stopped, stopped.contains("Generated test 3 failed and is now test _1: Runtime Error (the solution used " +
                "more than 64 MB of memory and was stopped)"))
            assertFalse(stopped, stopped.contains("in the stress run only") || stopped.contains("The generator failed"))
            assertEquals(listOf("_1.in"), tested.kept().map { it.name })
            assertEquals("3 1\n", File(tested.directory, "tests/_1.in").readText().replace("\r\n", "\n"))
            assertFalse("the solution was let run to its end", survived.exists())
        }
        asked.delete()
        tested.write("main", holds("a == 3 and $COPY"))
        tested.assertGaveUp(tested.stress(tested.oneWorker))
        assertEquals("the solution was asked, and held too much as a copy", tested.asked, asked.isFile)
        assertFalse("the copy was let run to its end", survived.exists())
    }

    /**
     * The answer of a test that failed is one the slow solution gave when it was started for the test: a brute
     * that is wrong as a copy of the program that is asked only (see COPY) has a solution that is right fail
     * there, and is what is told of, with no test kept; with a solution that is wrong the test is kept, with
     * the right answer. A brute that fails however it is run is told as that. Test 5 is the one, and the
     * generator gives up far away: the workers that do not have test 5 do not come there before it is told of.
     */
    fun testStressWithABruteThatGoesWrong() {
        val tested = stressed() ?: return
        tested.write("stress", tested.generator.replace("20", "300"))
        val farAway = Regex("The generator failed on test 3\\d\\d: exit code 7")
        tested.write("brute", tested.lines("import sys", "a, b = map(int, input().split())",
            "print(0 if a == 5 and $COPY else a + b)"))
        val right = tested.stress()
        if (tested.asked) {
            assertTrue(right, right.contains("brute.py failed on test 5 (its answer there was not the one it gives when it is " +
                "started for the test) in the stress run only: with every program started anew for this test alone it passed."))
            assertFalse(right, right.contains("Generated test") || farAway.containsMatchIn(right))
        } else {
            assertTrue(right, farAway.containsMatchIn(right))
        }
        assertEquals(emptyList<File>(), tested.kept())
        tested.write("main", tested.lines("a, b = map(int, input().split())", "print(a + b + (a == 5))"))
        for (way in listOf<Map<String, String>>(emptyMap(), tested.started)) {
            val wrong = tested.stress(way)
            assertTrue(wrong, wrong.contains("Generated test 5 failed and is now test _1: Wrong Answer (token #1: expected '6', found '7')"))
            assertFalse(wrong, wrong.contains("in the stress run only") || wrong.contains("brute.py failed"))
            assertEquals("5 1\n", File(tested.directory, "tests/_1.in").readText().replace("\r\n", "\n"))
            assertEquals("6\n", File(tested.directory, "tests/_1.ans").readText().replace("\r\n", "\n"))
        }
        // One that ends with an error on that test, as a copy and when it is started. And a number of workers
        // that is none is said to be none, and is not taken for the usual one with nothing said
        tested.write("main", tested.sum)
        tested.write("brute", tested.lines("import sys", "a, b = map(int, input().split())", "if a == 5:", "    sys.exit(4)",
            "print(a + b)"))
        val many = mapOf("CHELPER_STRESS_WORKERS" to "many")
        for (way in listOf(many, tested.started)) {
            val failed = tested.stress(way)
            assertTrue(failed, failed.contains("brute.py failed on test 5: exit code 4"))
            assertFalse(failed, failed.contains("in the stress run only") || failed.contains("Generated test") ||
                farAway.containsMatchIn(failed))
            assertEquals(emptyList<File>(), tested.kept())
            assertEquals(failed, way === many, failed.contains("CHELPER_STRESS_WORKERS is many, which is no number from 1 to 32: "))
        }
    }

    /**
     * A program finds its modules in a stress run where it finds them when it is started. A file of the project
     * with the name of a module that the program that is asked needs for itself (ctypes, on Linux) is the
     * module of the program, and is run by the program and by nothing else: what it finds out as it is imported
     * is true of the program. And a module of Python that the program imports after one of the project is the
     * one that is found then: the first has changed where modules are looked for, and with the real Fraction
     * the solution is wrong on every test.
     */
    fun testStressFindsModulesAsTheProgramDoes() {
        val tested = stressed() ?: return
        tested.write("brute", tested.sum)
        val ways = listOf<Map<String, String>>(emptyMap(), tested.started)
        tested.write("ctypes", tested.lines("import os", "PID = os.getpid()"))
        tested.write("main", tested.lines("import os", "from ctypes import PID", "a, b = map(int, input().split())",
            "print(a + b + (PID != os.getpid()))"))
        for (way in ways) {
            tested.assertGaveUp(tested.stress(way))
        }
        File(tested.directory, "ctypes.py").delete()
        File(root, "library/there.py").writeText(tested.lines("import os", "import sys",
            "sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), \"side\"))"))
        File(root, "library/side").mkdirs()
        File(root, "library/side/fractions.py").writeText(tested.lines("def Fraction(a, b):", "    return a + b"))
        tested.write("main", tested.lines("import library.there", "from fractions import Fraction",
            "a, b = map(int, input().split())", "print(Fraction(a, b))"))
        for (way in ways) {
            tested.assertGaveUp(tested.stress(way))
        }
    }

    /**
     * The run that tells whether a solution takes too long has no other test beside it, and no other such
     * run. That is seen by the solution itself: every run of it leaves a file in a directory for as long as it
     * runs. The first run of each of the tests 1 to 3, the first tests of the three workers, takes too long,
     * as a copy of the program that is asked or started among the others, so each of them is run once more;
     * and that run looks, for as long as it takes, for the file of another run, and fails if it sees one. (It
     * takes a third of a second by the clock, however long a sleep is where it is run: a count of short sleeps
     * took more than the second the task has.) The other tests take long enough to be seen. With the three waiting for each other and for nobody else, the
     * second and the third would be run at the same time; and with the rest not waiting for them, the worker
     * that is done first would run its next tests beside them.
     */
    fun testStressTimeIsTakenAlone() {
        val tested = stressed() ?: return
        val running = File(tested.directory, "running")
        tested.write("main", tested.lines("import os", "import sys", "import time", "a, b = map(int, input().split())",
            "here = os.path.dirname(os.path.abspath(__file__))", "mine = os.path.join(here, \"running\", str(os.getpid()))",
            "open(mine, \"w\").close()", "if a > 3:", "    time.sleep(0.03)", "elif not os.path.exists(os.path.join(here, \"first%d\" % a)):",
            "    open(os.path.join(here, \"first%d\" % a), \"w\").close()", "    time.sleep(1.2)", "else:", "    began = time.monotonic()",
            "    while time.monotonic() - began < 0.3:",
            "        if os.listdir(os.path.dirname(mine)) != [os.path.basename(mine)]:", "            sys.exit(9)",
            "        time.sleep(0.01)", "    open(os.path.join(here, \"alone%d\" % a), \"w\").close()", "os.remove(mine)",
            "print(a + b)"))
        for (way in listOf(mapOf("CHELPER_STRESS_WORKERS" to "3"), mapOf("CHELPER_STRESS_WORKERS" to "3") + tested.started)) {
            running.deleteRecursively()
            running.mkdirs()
            tested.directory.listFiles()!!.filter { it.name.startsWith("first") || it.name.startsWith("alone") }.forEach { it.delete() }
            val alone = tested.stress(way)
            tested.assertGaveUp(alone)
            assertFalse(alone, alone.contains("exit code 9"))
            assertTrue("a solution was run once more, with nothing beside it",
                tested.directory.listFiles()!!.any { it.name.startsWith("alone") })
        }
    }

    /**
     * A stress run of a task with an interactor: the tests are run one after another, whatever is said of
     * workers, and the programs are started for every test, none of them asked (see COPY). The interactor
     * sends the two numbers of the test one by one and wants the next number after the first and the sum
     * after the second. A solution that is right comes to the test the generator gives up at; one that is
     * wrong on test 7 has that test kept, with what the interactor said of it, and no answer: there is no
     * brute. Without an interactor there is nobody to talk to the solution, and that is said.
     */
    fun testStressOfAnInteractiveTask() {
        // (with time to spare: two programs are started for every test, which a machine that is busy takes its time for)
        val tested = stressed(task.replace("\"interactive\": false", "\"interactive\": true")
            .replace("\"timeLimit\": 1000", "\"timeLimit\": 20000")) ?: return
        val three = mapOf("CHELPER_STRESS_WORKERS" to "3")
        val none = tested.stress()
        assertTrue(none, none.contains("An interactive task needs an interactor to be stress tested"))
        tested.write("interactor", tested.lines("import sys", "a, b = map(int, open(sys.argv[1]).read().split())",
            "print(a, flush=True)", "if int(input()) != a + 1:", "    sys.exit(\"not the next number\")",
            "print(b, flush=True)", "if int(input()) != a + b:", "    sys.exit(\"not the sum\")"))
        val right = tested.lines("import sys", "if $COPY:", "    sys.exit(9)", "a = int(input())", "print(a + 1, flush=True)",
            "b = int(input())", "print(a + b, flush=True)")
        tested.write("main", right)
        for (way in listOf<Map<String, String>>(emptyMap(), three)) {
            val passed = tested.stress(way)
            tested.assertGaveUp(passed)
            // one worker: it comes to every test in its turn
            assertTrue(passed, passed.contains("The generator failed on test 20: exit code 7"))
        }
        tested.write("main", right.replace("print(a + b, flush=True)", "print(a + b + (a == 7), flush=True)"))
        for (way in listOf<Map<String, String>>(emptyMap(), three)) {
            val wrong = tested.stress(way)
            assertTrue(wrong, wrong.contains("Generated test 7 failed and is now test _1: Wrong Answer (not the sum)"))
            assertFalse(wrong, wrong.contains("in the stress run only") || wrong.contains("The generator failed"))
            assertEquals(listOf("_1.in"), tested.kept().map { it.name })
            assertEquals("7 1\n", File(tested.directory, "tests/_1.in").readText().replace("\r\n", "\n"))
        }
    }

    /** How a task is interacted with: the choice of New Task and Edit Task, and what the tool makes of it. */
    fun testInteractions() {
        RustActions.configure(project, python(), true)
        val workspace = RustWorkspace.of(project)!!
        assertEquals(RustTaskSettings.Interaction.values().toList(), RustTaskSettings.interactions(workspace))

        // New Task says "run twice": the task comes with the part that runs it twice
        val source = RustTasks.parse(task.replace("multiNumber", "single").replace("2\\n1 2\\n-3 4\\n", "first\\n5\\n").replace("3\\n1\\n", "11\\n"))
        // what a description says of it counts for nothing: a description comes from the browser too
        source.addProperty("interaction", "EXTERNAL")
        source.addProperty("externalInteractor", "rm -rf /")
        val created = RustTasks.create(workspace, source, RustTaskSettings.Interaction.RUN_TWICE)
        assertFalse(File(root, "tasks/a_sum/task.json").readText().contains("externalInteractor"))
        assertEquals("a_sum", created.task)
        assertTrue(File(root, "tasks/a_sum/run_twice.py").isFile)
        var settings = RustTaskSettings.read(workspace, "a_sum")
        assertEquals(RustTaskSettings.Interaction.RUN_TWICE, settings.interaction)
        // the form has the interactors as a choice, not among the parts to tick
        val form = RustTaskForm(settings)
        assertFalse(texts(form.panel).any { it.startsWith("Interactor (") || it.startsWith("Run twice (") })
        assertTrue(texts(form.panel).any { it.startsWith("Checker (checker.py)") })

        if (canRun()) {
            // the first run doubles what it reads, the second adds one to what the first printed
            val main = File(root, "tasks/a_sum/main.py")
            main.writeText(main.readText().replaceFirst("def solve():\n    \n", "def solve():\n    mode = input()\n    n = int(input())\n" +
                "    print(n * 2 if mode == \"first\" else n + 1)\n"))
            val configuration = RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration
            val output = run(configuration.cargoCommand(workspace, true), true, mapOf("CHELPER_TEAMCITY" to "1"))
            assertTrue(output, output.contains("--- run 2 ---") && output.contains("##teamcity[testFinished name='Test 1'"))
            assertFalse(output, output.contains("testFailed"))
            assertEquals("11\n", File(root, "tasks/a_sum/tests/1.out").readText().replace("\r\n", "\n"))
        }

        // a program of the setters instead: its command is in the description, and the part, not written yet, goes
        form.interact(RustTaskSettings.Interaction.EXTERNAL, "python3 judge.py {input}")
        assertNull(form.validate())
        assertEquals(emptyList<String>(), RustTaskSettings.write(workspace, "a_sum", form.result()))
        assertFalse(File(root, "tasks/a_sum/run_twice.py").exists())
        settings = RustTaskSettings.read(workspace, "a_sum")
        assertEquals(RustTaskSettings.Interaction.EXTERNAL, settings.interaction)
        assertEquals("python3 judge.py {input}", settings.externalInteractor)
        assertTrue(File(root, "tasks/a_sum/task.json").readText().contains("\"externalInteractor\": \"python3 judge.py {input}\""))
        // without a command it is no choice
        val empty = RustTaskForm(settings)
        empty.interact(RustTaskSettings.Interaction.EXTERNAL, " ")
        assertNotNull(empty.validate())

        // an interactor of one's own, written: choosing another way leaves it, and says so
        val custom = RustTaskForm(settings)
        custom.interact(RustTaskSettings.Interaction.CUSTOM)
        assertEquals(emptyList<String>(), RustTaskSettings.write(workspace, "a_sum", custom.result()))
        assertFalse(File(root, "tasks/a_sum/task.json").readText().contains("externalInteractor"))
        File(root, "tasks/a_sum/interactor.py").appendText("# mine\n")
        settings = RustTaskSettings.read(workspace, "a_sum")
        assertEquals(RustTaskSettings.Interaction.CUSTOM, settings.interaction)
        val none = RustTaskForm(settings)
        none.interact(RustTaskSettings.Interaction.NONE)
        val problems = RustTaskSettings.write(workspace, "a_sum", none.result())
        assertEquals(1, problems.size)
        assertTrue(problems[0], problems[0].startsWith("interactor.py of a_sum was written and is still there"))
        assertTrue(File(root, "tasks/a_sum/interactor.py").isFile)
        assertTrue(File(root, "tasks/a_sum/task.json").readText().contains("\"interactive\": false"))
    }

    fun testSettings() {
        // the tasks and the submission are where the settings say, and the tool reads that itself
        val properties = java.util.Properties()
        properties.setProperty("defaultDirectory", "problems")
        properties.setProperty("outputFile", "out/submission.py")
        val settings = RustSettings(properties, Language.PYTHON)
        assertNull(RustStarter.layoutProblem(settings))
        RustActions.configure(project, settings, true)
        val workspace = RustWorkspace.of(project)!!
        assertEquals("a_sum", RustTasks.create(workspace, RustTasks.parse(task)).task)
        assertTrue(File(root, "problems/a_sum/main.py").isFile)
        if (canRun()) {
            val main = File(root, "problems/a_sum/main.py")
            main.writeText(main.readText().replaceFirst("def solve():\n    \n", "def solve():\n    print(sum(map(int, input().split())))\n"))
            val configuration = RustSupport.configuration(project, "a_sum", false).configuration as RustTaskConfiguration
            val output = run(configuration.cargoCommand(workspace, true))
            assertTrue(output, output.contains("tests passed"))
            assertTrue(File(root, "out/submission.py").readText().contains("print(sum(map(int, input().split())))"))
        }

        // a project that is not set up yet: the language is chosen, and what depends on it follows
        val dialog = RustSettingsDialog(project, RustSettings(), false, true) { true }
        try {
            dialog.choose(Language.PYTHON)
            val chosen = dialog.result()
            assertEquals(Language.PYTHON, chosen.language)
            assertEquals("output/main.py", chosen.outputFile)
            assertEquals("pypy3", chosen.submitLanguage)
            assertEquals("library_tests", chosen.testDirectory)
            assertTrue(dialog.createStarter)
        } finally {
            dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE)
        }

        // chelper.properties names the language; without the tool of it the project is none
        File(root, "tools/chelper.py").delete()
        project.getService(RustWorkspace.Holder::class.java).forget()
        assertNull(RustWorkspace.of(project))
    }
}
