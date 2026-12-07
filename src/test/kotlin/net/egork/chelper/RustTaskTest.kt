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
import net.egork.chelper.rust.RustSettingsDialog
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
        for (name in listOf("Cargo.toml", "chelper.properties", "templates")) {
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

        assertTrue(RustTasks.canArchiveWithTests(workspace))
        RustTaskSettings.createPart(workspace, "b_second", "checker")
        RustTasks.archive(workspace, "b_second", RustTasks.Archive.SOLUTION_AND_TESTS)
        assertFalse(File(root, "tasks/b_second").exists())
        assertEquals("2\n1 2\n3 4\n", File(root, "algo_lib/tests/b_second/1.in").readText())
        val test = File(root, "algo_lib/tests/b_second.rs").readText()
        // for trying the result with a real workspace and cargo, see the class comment
        System.getProperty("chelper.test.rustOutput")?.let {
            File(root, "algo_lib/tests/b_second.rs").copyTo(File(it, "archived_test.rs"), true)
        }
        // The workspace's library_test template, with the source of the task put in: what is only for
        // running the task locally is switched on, the part the task has is a module in place and its
        // wiring stays, the wiring of parts it does not have is switched off.
        assertTrue(test, test.startsWith("#![allow(unexpected_cfgs)]\nfn solve() {"))
        assertTrue(test, test.contains("\nmod checker {\npub(crate) fn check("))
        assertFalse(test, test.contains("mod checker;") || test.contains("#[cfg(checker)]") || test.contains("feature = \"local\""))
        assertTrue(test, test.contains("    let mut tester = tester::Task::new(\"b_second\", run, &TEST_TYPE, &TASK_TYPE);\n    tester.checker(checker::check);\n    #[cfg(any())]\n    tester.interactor(interactor::interact);\n    tester\n}"))
        assertTrue(test, test.contains("#[cfg(any())]\nmod interactor;"))
        assertTrue("the main for the judge is switched off", test.contains("#[cfg(any())]\nfn main() {\n    let input = stdin();"))
        assertTrue(test, test.endsWith("#[test]\nfn b_second() {\n    let mut tester = tester();\n    tester.time_limit(3000);\n    assert!(tester.run());\n}\n"))
        assertFalse(test, test.contains("\$"))
        // without the template, or with unit tests switched off in the settings, there is no archiving with tests
        File(root, "templates/library_test.rs").delete()
        assertFalse(RustTasks.canArchiveWithTests(workspace))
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

    fun testTaskWithPartsAsFiles() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        val source = File(root, "tasks/b_second/src")
        val settings = RustTaskSettings.read(workspace, "b_second")
        // the parts a task can have are the workspace's templates/parts, whatever they are
        assertEquals(listOf("checker", "extra_tests", "interactor", "stress"), settings.available)
        assertEquals("Extra tests", RustTaskSettings.title("extra_tests"))
        assertEquals(emptySet<String>(), settings.parts)
        assertEquals(3000L, settings.timeLimit)

        // Edit Task: two parts are asked for, the description changed
        val dialog = RustEditTaskDialog(project, settings)
        val edited = try {
            dialog.tick("checker")
            dialog.tick("extra_tests")
            dialog.result()
        } finally {
            dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE)
        }
        assertEquals(setOf("checker", "extra_tests"), edited.create)
        edited.timeLimit = 7000
        edited.name = "B. Second (hard)"
        val mainBefore = File(source, "main.rs").readText()
        assertEquals(emptyList<String>(), RustTaskSettings.write(workspace, "b_second", edited))
        assertEquals(listOf("checker.rs", "extra_tests.rs", "main.rs"), source.list()!!.sorted())
        assertTrue(File(source, "checker.rs").readText().startsWith("pub(crate) fn check("))
        val description = RustTasks.load(workspace, "b_second")!!
        assertEquals(7000L, description.get("timeLimit").asLong)
        assertEquals("B. Second (hard)", description.get("name").asString)
        assertEquals("the source of the task is its author's: settings never rewrite it", mainBefore, File(source, "main.rs").readText())
        val again = RustTaskSettings.read(workspace, "b_second")
        assertEquals(setOf("checker", "extra_tests"), again.parts)
        // a part that is there is not created again: what was written in it stays
        File(source, "checker.rs").writeText("// mine\n")
        again.create = setOf("checker", "interactor")
        RustTaskSettings.write(workspace, "b_second", again)
        assertEquals("// mine\n", File(source, "checker.rs").readText())
        assertTrue("the template is filled in for the task", File(source, "interactor.rs").readText().contains("// for b_second"))
        // a workspace can have any parts: a new template is a new part
        File(root, "templates/parts/visualizer.rs").writeText("// draws \$TASK\n")
        assertTrue("visualizer" in RustTaskSettings.read(workspace, "b_second").available)
        assertEquals("// draws b_second\n", RustTaskSettings.createPart(workspace, "b_second", "visualizer").toFile().readText())

        // Stress Test: the first press creates the stress part, to be written; then the task is ready
        assertFalse(File(source, "stress.rs").exists())
        assertEquals(RustTaskSettings.Stress.NOT_WRITTEN, RustTaskSettings.prepareStress(workspace, "b_second"))
        assertTrue(File(source, "stress.rs").isFile)
        assertEquals(RustTaskSettings.Stress.NOT_WRITTEN, RustTaskSettings.prepareStress(workspace, "b_second"))
        File(source, "stress.rs").writeText(File(source, "stress.rs").readText() + "// written\n")
        assertEquals(RustTaskSettings.Stress.READY, RustTaskSettings.prepareStress(workspace, "b_second"))
        // a workspace without a template for it has no stress testing
        File(root, "templates/parts/stress.rs").delete()
        File(source, "stress.rs").delete()
        assertEquals(RustTaskSettings.Stress.NO_TEMPLATE, RustTaskSettings.prepareStress(workspace, "b_second"))
        assertFalse(File(source, "stress.rs").exists())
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

    fun testProjectSettings() {
        // what the project's chelper.properties says
        val settings = RustWorkspace.of(project)!!.settings
        assertTrue(settings.enableUnitTests)
        assertEquals("algo_lib/tests", settings.testDirectory)
        assertEquals("tasks", settings.tasksDirectory)

        // Edit CHelper Project Settings: tasks go elsewhere, no archiving with tests
        val dialog = RustSettingsDialog(project, settings)
        val edited = try {
            dialog.fill("problems/current", false, "")
            dialog.result()
        } finally {
            dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE)
        }
        RustWorkspace.configure(project, edited)
        val properties = File(root, "chelper.properties").readText()
        assertTrue(properties, properties.contains("language=rust") && properties.contains("defaultDirectory=problems/current"))
        val workspace = RustWorkspace.of(project)!!
        assertFalse(RustTasks.canArchiveWithTests(workspace))
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        assertTrue(File(root, "problems/current/b_second/src/main.rs").isFile)
        assertTrue(File(root, "Cargo.toml").readText().contains("    \"problems/current/b_second\",\n"))
        RustTasks.archive(workspace, "b_second", RustTasks.Archive.DELETE)
        assertFalse(File(root, "problems/current/b_second").exists())
        assertFalse(File(root, "Cargo.toml").readText().contains("b_second"))

        // a project of another language is not a Rust one, whatever it looks like
        File(root, "chelper.properties").writeText("language=kotlin\n")
        project.getService(RustWorkspace.Holder::class.java).forget()
        assertNull(RustWorkspace.of(project))
        // and one without the file is taken for one if it is laid out the default way
        File(root, "chelper.properties").delete()
        project.getService(RustWorkspace.Holder::class.java).forget()
        val defaults = RustWorkspace.of(project)!!
        assertFalse(defaults.settings.enableUnitTests)
        assertEquals(File(root, "main/src/main.rs").toPath(), defaults.submissionFile)
    }

    fun testDebugHandsTheTaskToTheRustPlugin() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        val configuration = net.egork.chelper.rust.RustTaskConfigurationType.instance().configurationFactories[0]
            .createTemplateConfiguration(project) as RustTaskConfiguration
        configuration.taskName = "b_second"
        configuration.tests = "2"
        // the tests a run would take, reported as plain text
        assertEquals(mapOf("RUST_BACKTRACE" to "1", "CHELPER_TESTS" to "2"),
            net.egork.chelper.rust.RustDebugRunner.debugEnvironment(configuration, workspace, false))
        assertEquals(mapOf("RUST_BACKTRACE" to "1", "CHELPER_STRESS" to "1"),
            net.egork.chelper.rust.RustDebugRunner.debugEnvironment(configuration, workspace, true))
        // the build is a setting of the task: debug to begin with, switched by the toolbar button or in
        // the settings of the task, where the task's own arguments for cargo are too
        assertEquals(listOf("cargo", "run", "--package", "b_second", "--bin", "b_second"), configuration.cargoCommand(workspace, true))
        assertFalse(RustTaskSettings.isRelease(workspace, "b_second"))
        RustTaskSettings.setRelease(workspace, "b_second", true)
        assertTrue(RustTaskSettings.read(workspace, "b_second").release)
        assertEquals(3000L, RustTaskSettings.read(workspace, "b_second").timeLimit)
        val form = net.egork.chelper.rust.RustTaskForm(RustTaskSettings.read(workspace, "b_second"))
        form.build(true, "--features  x")
        RustTaskSettings.write(workspace, "b_second", form.result())
        workspace.settings.cargoArguments = "--locked"
        assertEquals(listOf("cargo", "run", "--release", "--locked", "--features", "x", "--package", "b_second", "--bin", "b_second"),
            configuration.cargoCommand(workspace, true))
        // debugging takes the debug build
        assertEquals(listOf("cargo", "run", "--locked", "--features", "x", "--package", "b_second", "--bin", "b_second"),
            configuration.cargoCommand(workspace, false))
        workspace.settings.cargoArguments = ""
        assertTrue(RustTaskSettings.same(RustTaskSettings.read(workspace, "b_second"), RustTaskSettings.read(workspace, "b_second")))
        // no Rust plugin here: nothing to debug with, so Debug is not offered
        assertFalse(net.egork.chelper.rust.RustDebugRunner().canRun("Debug", configuration))
        assertFalse(net.egork.chelper.rust.RustDebugRunner().canRun("Run", configuration))
    }

    fun testOrdinaryProjectIsNotAWorkspace() {
        File(root, "templates").deleteRecursively()
        File(root, "chelper.properties").delete()
        project.getService(RustWorkspace.Holder::class.java).forget()
        assertNull(RustWorkspace.of(project))
    }
}
