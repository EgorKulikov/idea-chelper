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
        // a project whose tool is older is debugged as a script, the IDE giving it the test
        val tool = File(root, "tools/chelper.py")
        val current = tool.readText()
        tool.writeText(current.replace("action == \"debug\"", "action == \"no such\""))
        val older = RustDebugRunner.pythonOptions(workspace, "a_sum", "1")
        assertEquals(File(root, "tasks/a_sum/main.py"), File(older["SCRIPT_NAME"]!!))
        assertEquals("true", older["REDIRECT_INPUT"])
        assertEquals(File(root, "tasks/a_sum/tests/1.in"), File(older["INPUT_FILE"]!!))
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

    /** Runs a command in the project, as the IDE does; returns what it printed. */
    private fun run(command: List<String>, succeeds: Boolean = true, environment: Map<String, String> = emptyMap()): String {
        val builder = ProcessBuilder(command).directory(root).redirectErrorStream(true)
        builder.environment().putAll(environment)
        val process = builder.start()
        process.outputStream.close()
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        assertTrue(output, process.waitFor(5, TimeUnit.MINUTES))
        assertEquals(output, succeeds, process.exitValue() == 0)
        return output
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

        // tests that a program makes are run after the ones in files
        File(root, "tasks/a_sum/extra_tests.py").writeText("import sys\nif len(sys.argv) < 2:\n    print(2)\nelse:\n" +
            "    print(1)\n    print(sys.argv[1], 100)\n")
        val extra = run(mapOf("CHELPER_TEAMCITY" to "1"))
        assertTrue(extra, extra.contains("##teamcity[testSuiteStarted name='Extra tests']") &&
            extra.contains("##teamcity[testStarted name='Extra test 2']") && extra.contains("\n102\n"))
        assertFalse(extra, extra.contains("testFailed"))
        assertFalse(run(mapOf("CHELPER_TEAMCITY" to "1", "CHELPER_TESTS" to "1")).contains("Extra test"))
        File(root, "tasks/a_sum/extra_tests.py").delete()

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
