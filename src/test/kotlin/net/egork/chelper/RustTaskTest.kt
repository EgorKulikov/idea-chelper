package net.egork.chelper

import com.intellij.execution.RunManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import net.egork.chelper.rust.RustActions
import net.egork.chelper.rust.RustSupport
import net.egork.chelper.rust.RustTaskConfiguration
import net.egork.chelper.rust.RustEditTaskDialog
import net.egork.chelper.rust.RustEditTestsDialog
import net.egork.chelper.rust.RustTaskSettings
import net.egork.chelper.rust.RustTasks
import net.egork.chelper.rust.RustWorkspace
import java.io.File

/**
 * Tasks in a rust-competitive-helper workspace: created from what the browser sends the way the command
 * line tool creates them, opened, and archived.
 *
 * The workspace is src/test/testData/rust, or a real one given by the chelper.test.rustWorkspace system
 * property; with chelper.test.rustOutput the created crate is copied there to compare with the tool's.
 */
class RustTaskTest : JavaCodeInsightFixtureTestCase() {
    private val CARET_MARK = ""
    private lateinit var root: File

    override fun setUp() {
        super.setUp()
        root = File(project.basePath!!)
        root.mkdirs()
        val source = File(System.getProperty("chelper.test.rustWorkspace") ?: "src/test/testData/rust")
        for (name in listOf("Cargo.toml", "config.toml", "templates")) {
            File(source, name).copyRecursively(File(root, name), true)
        }
        project.getService(RustWorkspace.Holder::class.java).forget()
    }

    private fun json(name: String) = """{"name": "$name", "group": "Codeforces - Probe Round",
        "url": "https://codeforces.com/contest/1/problem/B", "interactive": false, "memoryLimit": 256,
        "timeLimit": 3000, "tests": [{"input": "2\n1 2\n3 4\n", "output": "3\n7\n"}, {"input": "1\n5 5\n", "output": "10\n"}],
        "testType": "multiNumber", "input": {"type": "stdin"}, "output": {"type": "stdout"},
        "languages": {"java": {"mainClass": "Main", "taskClass": "BSecond"}}, "batch": {"id": "x", "size": 1}}"""

    fun testNames() {
        assertEquals("a_problem_name", RustTasks.taskName("A - Problem Name"))
        assertEquals("task_123", RustTasks.taskName("123"))
        assertEquals("a_b", RustTasks.taskName("A+B"))
        assertEquals("abc_", RustTasks.taskName("abc---"))
        assertEquals("Probe Round (Codeforces)", RustTasks.contestName("Codeforces - Probe Round (Codeforces)"))
        assertEquals("yandex", RustActions.site("https://contest.yandex.com/foo"))
        assertEquals("luogu", RustActions.site("https://www.luogu.com.cn/foo"))
        assertEquals("", RustActions.site("not a url"))
    }

    fun testTaskFromBrowser() {
        val workspace = RustWorkspace.of(project)
        assertNotNull("the project should be recognised as a workspace", workspace)
        workspace!!

        RustSupport.createAndOpen(workspace, RustTasks.parse(json("B. Second")))
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        val task = File(root, "tasks/b_second")
        assertEquals("2\n1 2\n3 4\n", File(task, "tests/1.in").readText())
        assertEquals("3\n7\n", File(task, "tests/1.ans").readText())
        assertEquals("10\n", File(task, "tests/2.ans").readText())
        assertTrue(File(task, "build.rs").isFile)
        assertTrue(File(task, "Cargo.toml").readText().contains("name = \"b_second\""))
        val main = File(task, "src/main.rs").readText()
        assertFalse("placeholders left in main.rs:\n$main", main.contains('$'))
        // no tester file: main.rs sets up the tester, and the parts of the task are files that may be added
        assertFalse(File(task, "src/tester.rs").exists())
        assertTrue(main, main.contains("let mut tester = tester::Task::new(\"b_second\", run, &TEST_TYPE, &TASK_TYPE);"))
        assertEquals(listOf("main.rs"), File(task, "src").list()!!.toList())
        val description = RustTasks.load(workspace, "b_second")!!
        assertEquals("https://codeforces.com/contest/1/problem/B", description.get("url").asString)
        assertEquals("multiNumber", description.get("testType").asString)
        assertFalse("only the fields of the Rust tooling are kept", description.has("languages"))
        assertTrue(description.has("date"))
        val manifest = File(root, "Cargo.toml").readText()
        assertTrue(manifest, manifest.contains("members = [\n    \"tasks/b_second\",\n"))

        val selected = RunManager.getInstance(project).selectedConfiguration
        assertNotNull(selected)
        assertEquals("b_second", (selected!!.configuration as RustTaskConfiguration).taskName)
        val open = FileEditorManager.getInstance(project).selectedFiles.single()
        assertEquals("main.rs", open.name)
        assertEquals("b_second", workspace.taskOf(open))
        assertEquals("b_second", RustActions.currentTask(workspace))
        val input = workspace.virtualFile(task.toPath().resolve("tests/2.in"))!!
        assertEquals("b_second" to "2", workspace.testOf(input))

        // the same task again changes nothing
        File(task, "src/main.rs").writeText("// edited\n")
        RustSupport.createAndOpen(workspace, RustTasks.parse(json("B. Second")))
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertEquals("// edited\n", File(task, "src/main.rs").readText())
        assertEquals(manifest, File(root, "Cargo.toml").readText())

        System.getProperty("chelper.test.rustOutput")?.let {
            File(task, "src/main.rs").writeText(main)
            task.copyRecursively(File(it, "b_second"), true)
            File(root, "Cargo.toml").copyTo(File(it, "Cargo.toml"), true)
        }

        File(task, "src/main.rs").writeText(main)
        RustTasks.archive(workspace, "b_second", RustTasks.Archive.SOLUTION)
        RustSupport.removeConfigurations(project, "b_second")
        assertFalse(task.exists())
        assertFalse(File(root, "Cargo.toml").readText().contains("b_second"))
        val archived = File(root, "archive").walkTopDown().filter { it.isFile }.toList()
        assertEquals(1, archived.size)
        assertEquals("b_second.rs", archived[0].name)
        assertTrue(archived[0].parentFile.name, archived[0].parentFile.name.endsWith(" - Probe Round"))
        assertEquals(main, archived[0].readText().trimEnd('\n') + if (main.endsWith("\n")) "\n" else "")
        assertTrue(RunManager.getInstance(project).allSettings.none { it.configuration is RustTaskConfiguration })
    }

    fun testArchiveWithTests() {
        val workspace = RustWorkspace.of(project)!!
        val created = RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        assertEquals("b_second", created.task)
        assertFalse(created.existed)
        val main = File(root, "tasks/b_second/src/main.rs").readText()
        assertEquals("the caret goes where the template says", "$CARET_MARK",
            main.lines()[created.line - 1].substring(0, created.column - 1).trim() + "$CARET_MARK")

        RustTaskSettings.createPart(workspace, "b_second", RustTaskSettings.Part.CHECKER)
        RustTasks.archive(workspace, "b_second", RustTasks.Archive.SOLUTION_AND_TESTS)
        assertFalse(File(root, "tasks/b_second").exists())
        assertEquals("2\n1 2\n3 4\n", File(root, "algo_lib/tests/b_second/1.in").readText())
        val test = File(root, "algo_lib/tests/b_second.rs").readText()
        // main.rs, the parts the task has as modules, and a test that sets the tester up as main does
        assertTrue(test, test.startsWith("#![allow(unexpected_cfgs)]\n" + main))
        assertTrue(test, test.contains("\nmod checker {\npub(crate) fn check("))
        assertFalse(test, test.contains("mod interactor {") || test.contains("mod tester {"))
        assertTrue(test, test.endsWith("#[test]\nfn b_second() {\n    #[allow(unused_mut)]\n" +
            "    let mut tester = tester::Task::new(\"b_second\", run, &TEST_TYPE, &TASK_TYPE);\n" +
            "    tester.time_limit(3000);\n    tester.checker(checker::check);\n    assert!(tester.run());\n}\n"))
        System.getProperty("chelper.test.rustOutput")?.let {
            File(root, "algo_lib/tests/b_second.rs").copyTo(File(it, "archived_test.rs"), true)
        }
    }

    fun testNamesFromTheBrowserStayInsideStringLiterals() {
        val workspace = RustWorkspace.of(project)!!
        assertEquals("a\\\\b\\\"c", RustTasks.rustLiteral("a\\b\"c"))
        val hostile = """{"name": "C. Files", "group": "Codeforces - Probe Round", "url": "javascript:alert(1)",
            "interactive": true, "timeLimit": 1000, "tests": [],
            "testType": "multiEof", "input": {"type": "file", "fileName": "in\"); std::process::exit(1); (\".txt"},
            "output": {"type": "file", "fileName": ["not", "a", "name"]}}"""
        val created = RustTasks.create(workspace, RustTasks.parse(hostile))
        assertEquals("c_files", created.task)
        val main = File(root, "tasks/c_files/src/main.rs").readText()
        // the quote of the name is escaped, so the name cannot end the literal it is put in
        assertTrue(main, main.contains("file(\"in\\\"); std::process::exit(1); (\\\".txt\")"))
        assertTrue(main, main.contains("MultiEof") && main.contains("Interactive"))
        val description = RustTasks.load(workspace, "c_files")!!
        assertEquals("an address that is not a web address is not kept", "", description.get("url").asString)
        assertTrue(description.getAsJsonObject("output").get("fileName").isJsonNull)
    }

    fun testExistingDirectoryIsATaskEvenWhenTheManifestDoesNotNameIt() {
        val workspace = RustWorkspace.of(project)!!
        // a workspace that lists its members as "tasks/*"
        File(root, "tasks/b_second/src").mkdirs()
        File(root, "tasks/b_second/src/main.rs").writeText("// mine\n")
        val manifest = File(root, "Cargo.toml").readText()
        val created = RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        assertTrue(created.existed)
        assertEquals("// mine\n", File(root, "tasks/b_second/src/main.rs").readText())
        assertEquals(manifest, File(root, "Cargo.toml").readText())
    }

    fun testContestsForTheArchiveDialog() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        RustTasks.create(workspace, RustTasks.parse(json("A. First")))
        RustTasks.create(workspace, RustTasks.parse(json("Z. Elsewhere").replace("Codeforces - Probe Round", "AtCoder - Other Contest")))
        RustTasks.create(workspace, RustTasks.manualTask("Scratch", "single", false, 0).also { it.addProperty("group", "") })
        val contests = RustTasks.contests(workspace)
        assertEquals(listOf(ArchiveDialog.NO_CONTEST, "AtCoder - Other Contest", "Codeforces - Probe Round"), contests.keys.toList())
        assertEquals(listOf("a_first", "b_second"), contests["Codeforces - Probe Round"])
        assertEquals(listOf("scratch"), contests[ArchiveDialog.NO_CONTEST])

        // the dialog starts on the given contest with the default action for every task of it
        val dialog = ArchiveDialog(project, contests.mapValues { entry -> entry.value.map { it to it } },
            "Codeforces - Probe Round", listOf("Skip", "Delete", "Archive", "Archive with tests"), 2)
        try {
            assertEquals(listOf("a_first" to 2, "b_second" to 2), dialog.chosen())
            // one task changed, then all of them at once
            dialog.setAction("b_second", 0)
            assertEquals(listOf("a_first" to 2, "b_second" to 0), dialog.chosen())
            dialog.setAll(3)
            assertEquals(listOf("a_first" to 3, "b_second" to 3), dialog.chosen())
            // another contest: its tasks, with the default again
            dialog.selectContest("AtCoder - Other Contest")
            assertEquals(listOf("z_elsewhere" to 2), dialog.chosen())
            dialog.setAll(1)
            assertEquals(listOf("z_elsewhere" to 1), dialog.chosen())
        } finally {
            dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE)
        }
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 30000
        while (!condition() && System.currentTimeMillis() < deadline) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            Thread.sleep(20)
        }
        assertTrue(what, condition())
    }

    fun testRemovingTasksTheWayTheActionsDo() {
        val workspace = RustWorkspace.of(project)!!
        for (name in listOf("A. First", "B. Second", "C. Third")) {
            RustSupport.createAndOpen(workspace, RustTasks.parse(json(name).replace("/problem/B", "/problem/$name")))
        }
        waitFor("three run configurations") { RunManager.getInstance(project).allSettings.count { it.configuration is RustTaskConfiguration } == 3 }
        // a task that cannot be archived keeps its crate and its run configuration
        File(root, "tasks/c_third/src/main.rs").delete()
        RustActions.remove(workspace, listOf(
            "a_first" to RustTasks.Archive.DELETE, "b_second" to RustTasks.Archive.SOLUTION, "c_third" to RustTasks.Archive.SOLUTION))
        waitFor("the two tasks are gone") {
            RunManager.getInstance(project).allSettings.mapNotNull { (it.configuration as? RustTaskConfiguration)?.taskName } == listOf("c_third")
        }
        assertFalse(File(root, "tasks/a_first").exists())
        assertFalse(File(root, "tasks/b_second").exists())
        assertTrue(File(root, "tasks/c_third").exists())
        assertEquals(listOf("b_second.rs"), File(root, "archive").walkTopDown().filter { it.isFile }.map { it.name }.toList())
        val manifest = File(root, "Cargo.toml").readText()
        assertFalse(manifest, manifest.contains("a_first") || manifest.contains("b_second"))
        assertTrue(manifest, manifest.contains("\"tasks/c_third\""))
    }

    fun testEverySubmissionGetsAFileOfItsOwn() {
        val workspace = RustWorkspace.of(project)!!
        val stale = File(root, "target/chelper/1000")
        stale.mkdirs()
        File(stale, "main.rs").writeText("// long ago")
        val first = RustActions.submissionCopy(workspace, "fn main() { /* first */ }")
        val second = RustActions.submissionCopy(workspace, "fn main() { /* second */ }")
        assertTrue(first, first.matches(Regex("target/chelper/\\d+/main\\.rs")))
        assertFalse(first == second)
        // a later build cannot change what an earlier submission sends
        assertEquals("fn main() { /* first */ }", File(root, first).readText())
        assertEquals("fn main() { /* second */ }", File(root, second).readText())
        assertFalse("copies of earlier days are cleaned up", stale.exists())
    }

    fun testANamesakeGetsACrateOfItsOwn() {
        val workspace = RustWorkspace.of(project)!!
        assertEquals("b_second", RustTasks.create(workspace, RustTasks.parse(json("B. Second"))).task)
        // the same name from another contest is another task
        val other = RustTasks.create(workspace, RustTasks.parse(
            json("B. Second").replace("contest/1/problem/B", "contest/2/problem/B").replace("Probe Round", "Other Round")))
        assertEquals("b_second_2", other.task)
        assertFalse(other.existed)
        assertTrue(File(root, "tasks/b_second_2/src/main.rs").isFile)
        val again = RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        assertTrue(again.existed)
        assertEquals("b_second", again.task)
        // a file name that looks like a placeholder of the templates is still just a file name
        val tricky = RustTasks.create(workspace, RustTasks.parse("""{"name": "D. Tricky", "group": "X - Y", "tests": [],
            "input": {"type": "file", "fileName": "${'$'}OUT_FILE"}, "output": {"type": "file", "fileName": "out\").x(\".txt"}}"""))
        val main = File(root, "tasks/${tricky.task}/src/main.rs").readText()
        assertTrue(main, main.contains("file(\"${'$'}OUT_FILE\")"))
        assertTrue(main, main.contains("file(\"out\\\").x(\\\".txt\")"))
    }

    /** Gives a task the tester.rs that tasks used to have, as created from the template of then. */
    private fun oldTester(task: String, timeLimit: Int) {
        File(root, "tasks/$task/src/tester.rs").writeText(File("src/test/testData/rust/old/tester.rs").readText()
            .replace("\$TASK", task).replace("\$TIME_LIMIT", timeLimit.toString()).replace("\$INTERACTIVE", "Classic"))
    }

    fun testTaskWithPartsAsFiles() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        val source = File(root, "tasks/b_second/src")
        val settings = RustTaskSettings.read(workspace, "b_second")
        assertTrue(settings.usesParts)
        assertEquals(emptySet<RustTaskSettings.Part>(), settings.parts)
        assertEquals(3000L, settings.timeLimit)

        // Edit Task: a checker of its own is asked for, the time limit changed
        val dialog = RustEditTaskDialog(project, settings)
        val edited = try {
            dialog.tick(RustTaskSettings.Part.CHECKER)
            dialog.tick(RustTaskSettings.Part.EXTRA_TESTS)
            // the interactor is not offered for a task that is not interactive
            dialog.tick(RustTaskSettings.Part.INTERACTOR)
            dialog.result()
        } finally {
            dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE)
        }
        assertEquals(setOf(RustTaskSettings.Part.CHECKER, RustTaskSettings.Part.EXTRA_TESTS), edited.create)
        edited.timeLimit = 7000
        assertEquals(emptyList<String>(), RustTaskSettings.write(workspace, "b_second", edited))
        assertEquals(listOf("checker.rs", "extra_tests.rs", "main.rs"), source.list()!!.sorted())
        assertTrue(File(source, "checker.rs").readText().startsWith("pub(crate) fn check("))
        assertEquals(7000L, RustTasks.load(workspace, "b_second")!!.get("timeLimit").asLong)
        val again = RustTaskSettings.read(workspace, "b_second")
        assertEquals(setOf(RustTaskSettings.Part.CHECKER, RustTaskSettings.Part.EXTRA_TESTS), again.parts)
        assertEquals(7000L, again.timeLimit)
        // a part that is there is not created again: what was written in it stays
        File(source, "checker.rs").writeText("// mine\n")
        again.create = setOf(RustTaskSettings.Part.CHECKER)
        RustTaskSettings.write(workspace, "b_second", again)
        assertEquals("// mine\n", File(source, "checker.rs").readText())

        // an interactive task is offered an interactor instead; the template is filled in for the task
        again.interactive = true
        RustTaskSettings.write(workspace, "b_second", again)
        val interactive = RustEditTaskDialog(project, RustTaskSettings.read(workspace, "b_second"))
        try {
            interactive.tick(RustTaskSettings.Part.INTERACTOR)
            assertEquals(setOf(RustTaskSettings.Part.INTERACTOR), interactive.result().create)
        } finally {
            interactive.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE)
        }
        RustTaskSettings.createPart(workspace, "b_second", RustTaskSettings.Part.INTERACTOR)
        assertTrue(File(source, "interactor.rs").readText().contains("// for b_second"))

        // Stress Test: the first press creates the stress set, to be written; then the task is ready
        assertFalse(File(source, "stress.rs").exists())
        assertEquals(RustTaskSettings.Stress.GENERATOR_NOT_WRITTEN, RustTaskSettings.prepareStress(workspace, "b_second"))
        assertTrue(File(source, "stress.rs").isFile)
        assertEquals(File(source, "stress.rs").toPath(), RustTaskSettings.stressSet(workspace, "b_second").first)
        assertEquals(2, RustTaskSettings.stressSet(workspace, "b_second").second)
        assertEquals(RustTaskSettings.Stress.GENERATOR_NOT_WRITTEN, RustTaskSettings.prepareStress(workspace, "b_second"))
        File(source, "stress.rs").writeText(File(source, "stress.rs").readText()
            .replace("let mut r = Random::new();", "let mut r = Random::new();\n        out.print_line(r.gen_range(1..10));"))
        assertEquals(RustTaskSettings.Stress.READY, RustTaskSettings.prepareStress(workspace, "b_second"))
        assertFalse("main.rs is not touched by any of this", File(source, "main.rs").readText().contains("stress_requested"))
    }

    fun testOldTaskArchivedWithTests() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        oldTester("b_second", 3000)
        RustTasks.archive(workspace, "b_second", RustTasks.Archive.SOLUTION_AND_TESTS)
        val test = File(root, "algo_lib/tests/b_second.rs").readText()
        assertTrue(test, test.startsWith("#![allow(unexpected_cfgs)]\n") && test.contains("mod tester {")
            && test.endsWith("#[test]\nfn b_second() {\n    assert!(tester::run_tests());\n}\n"))
    }

    fun testEditingATask() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        oldTester("b_second", 3000)
        val settings = RustTaskSettings.read(workspace, "b_second")
        assertFalse(settings.usesParts)
        assertEquals("B. Second", settings.name)
        assertEquals(3000L, settings.timeLimit)
        assertEquals("MultiNumber", settings.testType)
        assertFalse(settings.interactive)
        assertEquals(listOf("default_checker", "check"), settings.checkers)
        assertEquals("default_checker", settings.checker)
        assertEquals(listOf("std_interactor", "interact", "run_twice"), settings.interactors)
        assertEquals("std_interactor", settings.interactor)

        // the dialog hands the settings back as edited; here they are changed directly
        val dialog = RustEditTaskDialog(project, settings)
        try {
            assertEquals("B. Second", dialog.result().name)
        } finally {
            dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE)
        }
        settings.name = "B. Second (hard)"
        settings.url = "https://codeforces.com/contest/1/problem/B2"
        settings.timeLimit = 5000
        settings.testType = "RunTwiceSingle"
        settings.interactive = true
        settings.checker = "check"
        settings.interactor = "run_twice"
        assertEquals(emptyList<String>(), RustTaskSettings.write(workspace, "b_second", settings))

        val main = File(root, "tasks/b_second/src/main.rs").readText()
        assertTrue(main, main.contains("pub static TEST_TYPE: TestType = TestType::RunTwiceSingle;"))
        assertTrue(main, main.contains("pub static TASK_TYPE: TaskType = TaskType::Interactive;"))
        val tester = File(root, "tasks/b_second/src/tester.rs").readText()
        assertTrue(tester, tester.contains("let tl = 5000;"))
        assertTrue(tester, tester.contains("\n            Tester::new_interactive(tl, PRINT_LIMIT, path.to_string(), run, run_twice)\n"))
        assertTrue(tester, tester.contains("// Tester::new_interactive(tl, PRINT_LIMIT, path.to_string(), run, std_interactor)"))
        assertTrue(tester, tester.contains("// Tester::new_interactive(tl, PRINT_LIMIT, path.to_string(), run, interact)"))
        assertTrue(tester, tester.contains("\n            Tester::new_classic(tl, PRINT_LIMIT, path.to_string(), run, check)\n"))
        assertTrue(tester, tester.contains("// Tester::new_classic(tl, PRINT_LIMIT, path.to_string(), run, default_checker)"))
        val description = RustTasks.load(workspace, "b_second")!!
        assertEquals("B. Second (hard)", description.get("name").asString)
        assertEquals("the description keeps to what the command line tool understands", "single", description.get("testType").asString)
        assertTrue(description.get("interactive").asBoolean)
        // and reading gives back what was written
        val again = RustTaskSettings.read(workspace, "b_second")
        assertEquals("RunTwiceSingle", again.testType)
        assertEquals("run_twice", again.interactor)
        assertEquals("check", again.checker)
        assertTrue(again.interactive)
        assertEquals(5000L, again.timeLimit)
    }

    fun testEditingTests() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        val tests = File(root, "tasks/b_second/tests")
        // a test kept by stress testing, one named by hand, and an output of an earlier run
        File(tests, "_1.in").writeText("9 9\n")
        File(tests, "_1.ans").writeText("18\n")
        File(tests, "big.in").writeText("1000000\n")
        File(tests, "2.out").writeText("10\n")
        val read = RustTaskSettings.readTests(workspace, "b_second")
        assertEquals(listOf("1", "2", "_1", "big"), read.map { it.name })
        assertNull(read[3].answer)

        val dialog = RustEditTestsDialog(project, read)
        try {
            dialog.select(1)
            dialog.removeTest()
            dialog.select(1)
            dialog.edit("8 8\n", "16\n", false)
            dialog.addTest()
            dialog.edit("4 4\n", null, true)
            val edited = dialog.result()
            assertEquals(listOf("1", "_1", "big", null), edited.map { it.name })
            RustTaskSettings.writeTests(workspace, "b_second", edited)
        } finally {
            dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE)
        }
        // tests keep their names, the removed one is gone with its output, the new one gets the next number
        assertEquals(listOf("1.ans", "1.in", "2.in", "_1.ans", "_1.in", "big.in"), tests.list()!!.sorted())
        assertEquals("8 8\n", File(tests, "_1.in").readText())
        assertEquals("16\n", File(tests, "_1.ans").readText())
        assertEquals("4 4\n", File(tests, "2.in").readText())
        assertEquals(listOf("_1"), RustTaskSettings.disabledTests(workspace, "b_second"))

        // a normal run is told which tests are off; a run of chosen tests and a stress run are not
        val configuration = RustSupport.configuration(project, "b_second", false).configuration as RustTaskConfiguration
        assertEquals("_1", configuration.testerEnvironment(workspace, null, false)["CHELPER_SKIP_TESTS"])
        assertEquals("1", configuration.testerEnvironment(workspace, null, false)["CHELPER_TEAMCITY"])
        val chosen = configuration.testerEnvironment(workspace, "_1,2", false)
        assertEquals("_1,2", chosen["CHELPER_TESTS"])
        assertNull(chosen["CHELPER_SKIP_TESTS"])
        val stress = configuration.testerEnvironment(workspace, null, true)
        assertEquals("1", stress["CHELPER_STRESS"])
        assertNull(stress["CHELPER_SKIP_TESTS"])
        assertNull(configuration.testerEnvironment(workspace, null, false)["CHELPER_STRESS"])
        RustSupport.removeConfigurations(project, "b_second")
    }

    fun testGettingReadyForStressTesting() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        oldTester("b_second", 3000)
        val file = File(root, "tasks/b_second/src/tester.rs")
        assertFalse(file.readText().contains("stress_requested"))
        // first press: the tester learns to hand over to the stress set, which is still to be written
        assertEquals(RustTaskSettings.Stress.GENERATOR_NOT_WRITTEN, RustTaskSettings.prepareStress(workspace, "b_second"))
        val prepared = file.readText()
        assertTrue(prepared, prepared.contains("    if tester::stress_requested() {\n"))
        assertTrue(prepared, prepared.contains("        return tester.test_generated(\"Stress test\", false, StressTest);\n    }\n    let passed = tester.test_samples();"))
        assertTrue(RustTaskSettings.stressSet(workspace, "b_second").second > 0)
        // pressing again changes nothing more
        assertEquals(RustTaskSettings.Stress.GENERATOR_NOT_WRITTEN, RustTaskSettings.prepareStress(workspace, "b_second"))
        assertEquals(prepared, file.readText())
        // once the stress set is written the task is ready
        file.writeText(prepared.replace("let mut r = Random::new();", "let mut r = Random::new();\n        out.print_line(r.gen_range(1..10));"))
        assertEquals(RustTaskSettings.Stress.READY, RustTaskSettings.prepareStress(workspace, "b_second"))

        // a tester that is not shaped like the template is left alone
        file.writeText("pub(crate) fn run_tests() -> bool {\n    true\n}\n")
        assertEquals(RustTaskSettings.Stress.NO_PLACE_FOR_THE_HOOK, RustTaskSettings.prepareStress(workspace, "b_second"))
        assertEquals("pub(crate) fn run_tests() -> bool {\n    true\n}\n", file.readText())
        // neither a tester.rs nor the main.rs of a task that takes its parts from files
        file.delete()
        File(root, "tasks/b_second/src/main.rs").writeText("fn main() {}\n")
        assertEquals(RustTaskSettings.Stress.NO_TESTER, RustTaskSettings.prepareStress(workspace, "b_second"))
        assertFalse(File(root, "tasks/b_second/src/stress.rs").exists())
    }

    fun testOrdinaryProjectIsNotAWorkspace() {
        File(root, "templates").deleteRecursively()
        project.getService(RustWorkspace.Holder::class.java).forget()
        assertNull(RustWorkspace.of(project))
    }
}
