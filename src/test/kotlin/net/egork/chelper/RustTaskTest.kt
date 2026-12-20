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
 * With chelper.test.rustCargo, a directory for cargo to build in, the real workspace is copied whole and
 * the test a task is archived as is compiled with cargo.
 */
class RustTaskTest : JavaCodeInsightFixtureTestCase() {
    private val CARET_MARK = ""
    private lateinit var root: File

    /** Where cargo builds, when asked to; only a real workspace has the crates for it. */
    private val cargoDirectory: String?
        get() = if (System.getProperty("chelper.test.rustWorkspace") == null) null else System.getProperty("chelper.test.rustCargo")

    override fun setUp() {
        super.setUp()
        root = File(project.basePath!!)
        root.mkdirs()
        val source = File(System.getProperty("chelper.test.rustWorkspace") ?: "src/test/testData/rust")
        if (cargoDirectory != null) {
            // what cargo needs and nothing else: the crates of the workspace, less its tasks
            for (file in source.listFiles()!!) {
                val crate = file.isDirectory && File(file, "Cargo.toml").isFile
                if (crate || file.name in setOf("Cargo.toml", "Cargo.lock", "chelper.properties", "templates")) {
                    file.copyRecursively(File(root, file.name), true)
                }
            }
            val manifest = File(root, "Cargo.toml")
            manifest.writeText(manifest.readLines().filter { !it.trim().startsWith("\"tasks/") }.joinToString("\n") + "\n")
        } else {
            for (name in listOf("Cargo.toml", "chelper.properties", "templates")) {
                File(source, name).copyRecursively(File(root, name), true)
            }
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
        // next to the solution, the description and the tests: what Restore Task needs
        assertEquals(listOf("b_second.json", "b_second.rs"),
            File(root, "archive").walkTopDown().filter { it.isFile }.map { it.name }.sorted().toList())
        val archived = File(root, "archive").walkTopDown().filter { it.isFile && it.extension == "rs" }.toList()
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
        // No machine is asked for a workspace of the command line tool: this is said, and never a failure.
        // What the plugin's own projects archive is compiled in RustStarterTest and ScenarioTest.
        val target = cargoDirectory
        if (!missing("${javaClass.simpleName}.$name: compiling the archived test", if (target != null) null else
                "it takes a real workspace, the chelper.test.rustWorkspace system property, and chelper.test.rustCargo", true)) {
            // the real thing: the test compiles in the workspace it was made for
            val cargo = ProcessBuilder("bash", "-lc", "cargo test -p algo_lib --test b_second --no-run 2>&1")
                .directory(root).redirectErrorStream(true)
            cargo.environment()["CARGO_TARGET_DIR"] = target!!
            val process = cargo.start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(output, 0, process.waitFor())
        }
        // The workspace's library_test template, with the source of the task put in: what is only for
        // running the task locally is switched on, the part the task has is a module in place and its
        // wiring stays, the wiring of parts it does not have is switched off.
        assertTrue(test, test.startsWith("#![allow(unexpected_cfgs)]\n"))
        assertTrue(test, test.contains("\nmod checker {\n") && test.contains("pub(crate) fn check("))
        assertFalse(test, test.contains("mod checker;") || test.contains("#[cfg(checker)]") || test.contains("feature = \"local\""))
        assertTrue(test, test.contains("    let mut tester = tester::Task::new(\"b_second\", run, &TEST_TYPE, &TASK_TYPE);\n    tester.checker(checker::check);\n    #[cfg(any())]\n    tester.interactor(interactor::interact);\n"))
        assertTrue(test, test.contains("#[cfg(any())]\nmod interactor;"))
        assertTrue("the main for the judge is switched off", test.contains("#[cfg(any())]\nfn main() {\n    #[cfg(debug_assertions)]"))
        assertTrue(test, test.endsWith("#[test]\nfn b_second() {\n    let mut tester = tester();\n    tester.time_limit(3000);\n    assert!(tester.run());\n}\n"))
        assertFalse(test, test.contains("\$"))
        // the solution is archived with its part in the directory of the task, where it was
        val folder = File(root, "archive").walkTopDown().single { it.name == "b_second.rs" }.parentFile
        assertEquals(listOf("b_second.json", "b_second.rs", "b_second/src/checker.rs"),
            folder.walkTopDown().filter { it.isFile }.map { it.relativeTo(folder).path.replace('\\', '/') }.sorted().toList())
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
        assertTrue(main, main.contains("(\"in\\\"); std::process::exit(1); (\\\".txt\")"))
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
        assertEquals(listOf("b_second.rs"), File(root, "archive").walkTopDown().filter { it.isFile && it.extension == "rs" }.map { it.name }.toList())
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
        // the file every task writes its submission to is this build's if it was written since the build began
        val written = File(root, second).toPath()
        java.nio.file.Files.setLastModifiedTime(written, java.nio.file.attribute.FileTime.fromMillis(1_000_000_123L))
        assertTrue(RustActions.isWrittenSince(written, 1_000_000_123L))
        assertFalse(RustActions.isWrittenSince(written, 1_000_000_124L))
        assertTrue(RustActions.writtenSince(5001, 5001) && !RustActions.writtenSince(5001, 5002))
        // a time in whole seconds is one of a file system that drops the rest, up to two seconds of it
        assertTrue(RustActions.writtenSince(4000, 5999) && RustActions.writtenSince(6000, 6001))
        assertFalse(RustActions.writtenSince(4000, 6000) || RustActions.writtenSince(3000, 5999))
        assertFalse(RustActions.isWrittenSince(File(root, "no such file").toPath(), 0))
        // what a build is asked to write its submission to is a file of that build alone, under what the
        // build of the project makes: the build script of a Rust task copies the submission there
        val own = RustActions.ownSubmission(workspace)
        assertTrue(own, own.matches(Regex("target/chelper/built-\\d+-[0-9a-f-]+/main\\.rs")))
        assertFalse(own == RustActions.ownSubmission(workspace))
        assertEquals("CHELPER_SUBMISSION", RustActions.SUBMISSION_VARIABLE)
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
        assertTrue(main, main.contains("(\"${'$'}OUT_FILE\")"))
        assertTrue(main, main.contains("(\"out\\\").x(\\\".txt\")"))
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
        assertTrue(File(source, "checker.rs").readText().contains("pub(crate) fn check("))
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
        assertTrue(File(source, "interactor.rs").readText().contains("pub(crate) fn interact("))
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

    fun testWhatCargoSaysOfABuildIsReadForTheBuildWindow() {
        val build = net.egork.chelper.rust.RustBuild
        // what is not for tools is shown as it is
        assertEquals("   Compiling a v0.1.0", (build.parse("   Compiling a v0.1.0") as net.egork.chelper.rust.RustBuild.Line.Text).text)
        assertEquals("{not json", (build.parse("{not json") as net.egork.chelper.rust.RustBuild.Line.Text).text)
        // what was built and that the build ended is for tools only
        assertSame(net.egork.chelper.rust.RustBuild.Line.Silent, build.parse("""{"reason":"compiler-artifact","executable":"/t/a"}"""))
        assertSame(net.egork.chelper.rust.RustBuild.Line.Silent, build.parse("""{"reason":"compiler-artifact","target":{"kind":["lib"],"name":"algo_lib"},"executable":null}"""))
        assertSame(net.egork.chelper.rust.RustBuild.Line.Silent, build.parse("""{"reason":"compiler-artifact","target":{"kind":["example"],"name":"a"},"executable":"/t/examples/a"}"""))
        // but for the programs, which the tester is told of
        val program = build.parse("""{"reason":"compiler-artifact","target":{"kind":["bin"],"name":"a_sum"},"fresh":true,"executable":"/t/debug/a_sum"}""") as net.egork.chelper.rust.RustBuild.Line.Program
        assertEquals("a_sum" to "/t/debug/a_sum", program.name to program.file)
        assertSame(net.egork.chelper.rust.RustBuild.Line.Silent, build.parse("""{"reason":"build-finished","success":true}"""))
        // a warning has its place, counted from 0 here
        val warning = (build.parse("""{"reason":"compiler-message","message":{"rendered":"\u001b[33mwarning\u001b[0m: unused variable: `x`\n --> tasks/a/src/main.rs:7:9\n","level":"warning","message":"unused variable: `x`","spans":[{"file_name":"other.rs","is_primary":false,"line_start":1,"line_end":1,"column_start":1,"column_end":2},{"file_name":"tasks/a/src/main.rs","is_primary":true,"line_start":7,"line_end":7,"column_start":9,"column_end":10}]}}""")
            as net.egork.chelper.rust.RustBuild.Line.Compiler).message
        assertEquals(com.intellij.build.events.MessageEvent.Kind.WARNING, warning.kind)
        assertEquals("unused variable: `x`", warning.title)
        assertEquals("tasks/a/src/main.rs", warning.file)
        assertEquals(listOf(6, 8, 6, 9), listOf(warning.line, warning.column, warning.endLine, warning.endColumn))
        assertEquals("warning: unused variable: `x`\n --> tasks/a/src/main.rs:7:9\n", build.plain(warning.rendered))
        val error = (build.parse("""{"reason":"compiler-message","message":{"rendered":"error[E0425]: no x\n","level":"error","message":"no x","spans":[{"file_name":"/home/u/.cargo/registry/src/lib.rs","is_primary":true,"line_start":1,"line_end":2,"column_start":1,"column_end":3}]}}""")
            as net.egork.chelper.rust.RustBuild.Line.Compiler).message
        assertEquals(com.intellij.build.events.MessageEvent.Kind.ERROR, error.kind)
        // the count of the warnings has no place: it is shown, and is no warning of its own
        val count = (build.parse("""{"reason":"compiler-message","message":{"rendered":"warning: 1 warning emitted\n","level":"warning","message":"1 warning emitted","spans":[]}}""")
            as net.egork.chelper.rust.RustBuild.Line.Compiler).message
        assertNull(count.kind)
        assertEquals("warning: 1 warning emitted\n", count.rendered)
        // an error with no place in the code, of the linker say, is an error all the same
        val linker = (build.parse("""{"reason":"compiler-message","message":{"rendered":"error: linking with `cc` failed\n","level":"error","message":"linking with `cc` failed","spans":[]}}""")
            as net.egork.chelper.rust.RustBuild.Line.Compiler).message
        assertEquals(com.intellij.build.events.MessageEvent.Kind.ERROR, linker.kind)
        assertNull(linker.file)
        assertNull((build.parse("""{"reason":"compiler-message","message":{"rendered":"error: aborting due to 2 previous errors\n","level":"error","message":"aborting due to 2 previous errors","spans":[]}}""")
            as net.egork.chelper.rust.RustBuild.Line.Compiler).message.kind)
        assertEquals(com.intellij.build.events.MessageEvent.Kind.ERROR, (build.parse("""{"reason":"compiler-message","message":{"rendered":"x","level":"error: internal compiler error","message":"it broke","spans":[]}}""")
            as net.egork.chelper.rust.RustBuild.Line.Compiler).message.kind)
        // a note is shown, and is neither
        assertNull((build.parse("""{"reason":"compiler-message","message":{"rendered":"note: so\n","level":"note","message":"so","spans":[{"file_name":"a.rs","is_primary":true,"line_start":1,"line_end":1,"column_start":1,"column_end":2}]}}""")
            as net.egork.chelper.rust.RustBuild.Line.Compiler).message.kind)
        // what a macro of another crate expands to is where the macro is used
        val macro = (build.parse("""{"reason":"compiler-message","message":{"rendered":"error: no\n","level":"error","message":"no","spans":[{"file_name":"/rustc/abc/library/std/src/macros.rs","is_primary":true,"line_start":100,"line_end":100,"column_start":1,"column_end":2,"expansion":{"span":{"file_name":"tasks/a/src/main.rs","is_primary":false,"line_start":3,"line_end":3,"column_start":5,"column_end":9}}}]}}""")
            as net.egork.chelper.rust.RustBuild.Line.Compiler).message
        assertEquals("tasks/a/src/main.rs", macro.file)
        assertEquals(listOf(2, 4), listOf(macro.line, macro.column))
        // a place that is not as cargo writes it is the first line, and the error is one still
        val odd = (build.parse("""{"reason":"compiler-message","message":{"rendered":"x","level":"error","message":"m","spans":[{"file_name":"a.rs","is_primary":true,"line_start":"first","line_end":1,"column_start":true,"column_end":2}]}}""")
            as net.egork.chelper.rust.RustBuild.Line.Compiler).message
        assertEquals(com.intellij.build.events.MessageEvent.Kind.ERROR, odd.kind)
        assertEquals(listOf(0, 0, 0, 1), listOf(odd.line, odd.column, odd.endLine, odd.endColumn))
        // what is not as cargo writes it at all is shown as it is, and breaks nothing
        val broken = """{"reason":"compiler-message","message":{"level":3,"spans":7}}"""
        assertEquals(broken, (build.parse(broken) as net.egork.chelper.rust.RustBuild.Line.Text).text)
        assertEquals("[1]", (build.parse("[1]") as net.egork.chelper.rust.RustBuild.Line.Text).text)
        // the output of a process comes in pieces: lines are put together, each stream by itself
        val read = ArrayList<String>()
        val lines = net.egork.chelper.rust.RustBuild.Lines { text, standard -> read.add((if (standard) "out:" else "err:") + text) }
        lines.feed("one\r\ntw", true)
        lines.feed("Comp", false)
        lines.feed("o\n\nthr", true)
        lines.feed("iling\n", false)
        assertEquals(listOf("out:one", "out:two", "out:", "err:Compiling"), read)
        lines.end()
        lines.end()
        assertEquals(listOf("out:one", "out:two", "out:", "err:Compiling", "out:thr"), read)
        // a file of the workspace is named from its root, another from the root of the disk
        val workspace = RustWorkspace.of(project)!!
        assertEquals(workspace.root.resolve("tasks/a/src/main.rs"), build.location(workspace, "tasks/a/src/main.rs"))
        if (!com.intellij.openapi.util.SystemInfo.isWindows) {
            assertEquals(java.nio.file.Path.of("/home/u/lib.rs"), build.location(workspace, "/home/u/lib.rs"))
        }
        assertEquals(listOf("cargo", "build", "--message-format=json-diagnostic-rendered-ansi"), build.command(listOf("cargo", "build")))
        // the run of a Rust task is this runner's, which builds first; the debug run is not
        val configuration = net.egork.chelper.rust.RustTaskConfigurationType.instance().configurationFactories[0]
            .createTemplateConfiguration(project) as RustTaskConfiguration
        assertTrue(net.egork.chelper.rust.RustBuildRunner().canRun("Run", configuration))
        // and the IDE gives the run of a Rust task to it, before the runner of every run
        configuration.taskName = "b_second"
        assertTrue(com.intellij.execution.runners.ProgramRunner.getRunner("Run", configuration) is net.egork.chelper.rust.RustBuildRunner)
        assertFalse(com.intellij.execution.runners.ProgramRunner.getRunner("Debug", configuration) is net.egork.chelper.rust.RustBuildRunner)
        // the project of this test has a tester that is a library: its runs build in their console
        assertFalse(net.egork.chelper.rust.RustBuildRunner.takesPrograms(workspace))
        assertFalse(net.egork.chelper.rust.RustBuildRunner().canRun("Debug", configuration))
        // the tests that failed, run once more, are a run of the profile that stands for the configuration
        val standsFor = object : com.intellij.execution.configurations.RunProfile,
            com.intellij.execution.configurations.WrappingRunConfiguration<RustTaskConfiguration> {
            override fun getPeer(): RustTaskConfiguration = configuration
            override fun getState(executor: com.intellij.execution.Executor, environment: com.intellij.execution.runners.ExecutionEnvironment) = null
            override fun getName(): String = "failed"
            override fun getIcon(): javax.swing.Icon? = null
        }
        assertSame(configuration, net.egork.chelper.rust.RustBuildRunner.configuration(standsFor))
        assertTrue(net.egork.chelper.rust.RustBuildRunner().canRun("Run", standsFor))
        assertFalse(net.egork.chelper.rust.RustBuildRunner().canRun("Debug", standsFor))
        assertSame(configuration, net.egork.chelper.rust.RustBuildRunner.configuration(configuration))
        assertNull(net.egork.chelper.rust.RustBuildRunner.configuration(object : com.intellij.execution.configurations.RunProfile {
            override fun getState(executor: com.intellij.execution.Executor, environment: com.intellij.execution.runners.ExecutionEnvironment) = null
            override fun getName(): String = "other"
            override fun getIcon(): javax.swing.Icon? = null
        }))
        // the command of a run and what it is told: after a build done for it, of that build
        configuration.tests = null
        val plain = configuration.runCommand(workspace, null, false, null)
        assertEquals(configuration.cargoCommand(workspace, true), plain.first)
        assertEquals("" to "", plain.second["CHELPER_BUILT"] to plain.second["CHELPER_PROGRAMS"])
        val after = configuration.runCommand(workspace, "2", false,
            RustTaskConfiguration.Built("b_second", listOf("cargo", "run", "as", "built"), mapOf("b_second" to "/t/b_second")))
        assertEquals(listOf("cargo", "run", "as", "built"), after.first)
        assertEquals(listOf("1", "b_second=/t/b_second", "2"), listOf("CHELPER_BUILT", "CHELPER_PROGRAMS", "CHELPER_TESTS").map { after.second[it] })
        try {
            configuration.runCommand(workspace, null, false, RustTaskConfiguration.Built("a_first", listOf("cargo"), emptyMap()))
            fail("the programs of another task were taken")
        } catch (e: com.intellij.execution.ExecutionException) {
            assertTrue(e.message, e.message!!.contains("a_first"))
        }
        try {
            configuration.launch(workspace, "a_first")
            fail("a launch of another task than the configuration's")
        } catch (e: com.intellij.execution.ExecutionException) {
            assertTrue(e.message, e.message!!.contains("a_first"))
        }
        assertEquals("b_second", configuration.launch(workspace).task)
        // the tester is told of a build only by the run the build was done for
        assertNull(configuration.testerEnvironment(workspace, null, false)["CHELPER_BUILT"])
        val told = configuration.testerEnvironment(workspace, null, false, linkedMapOf("a" to "/t/a", "a_checker" to "/t/a=b/a_checker"))
        assertEquals("1", told["CHELPER_BUILT"])
        assertEquals("a=/t/a,a_checker=/t/a=b/a_checker", told["CHELPER_PROGRAMS"])
        assertNull(configuration.testerEnvironment(workspace, null, false)["CHELPER_PROGRAMS"])
        // programs that cannot be named there are not: the tester builds them, without a word
        for (unnamed in listOf(emptyMap(), mapOf("a" to "/t,u/a"), mapOf("a,b" to "/t/a"), mapOf("a=b" to "/t/a"))) {
            val quiet = configuration.testerEnvironment(workspace, null, false, unnamed)
            assertEquals("1", quiet["CHELPER_BUILT"])
            // none, said so: not the ones the IDE itself may have been told of
            assertEquals("", quiet["CHELPER_PROGRAMS"])
        }
        assertEquals("1", configuration.testerEnvironment(workspace, "2", true, emptyMap())["CHELPER_STRESS"])
        // a build that is not cargo's is one all the same: shown, waited for, and stopped when it is to be
        if (com.intellij.openapi.util.SystemInfo.isWindows) {
            System.err.println("SKIPPED: ${javaClass.simpleName}.$name: builds of a shell script, which Windows has no shell for")
        } else {
            val events = ArrayList<String>()
            val window = object : net.egork.chelper.rust.RustBuild.Window {
                override fun start(title: String, directory: String, stop: () -> Unit, running: () -> Boolean) {
                    synchronized(events) { events.add("start:$title") }
                }

                override fun output(text: String) {
                    synchronized(events) { events.add("output:" + text.trim()) }
                }

                override fun message(title: String, text: String, kind: com.intellij.build.events.MessageEvent.Kind, place: com.intellij.build.FilePosition?) {
                    synchronized(events) { events.add(if (place == null) "message:$kind:$title" else "file:$kind:$title:${place.file?.name}:${place.startLine}") }
                }

                override fun finish() {
                    synchronized(events) { events.add("finish:Success") }
                }

                override fun cancel() {
                    synchronized(events) { events.add("finish:Cancelled") }
                }

                override fun fail() {
                    synchronized(events) { events.add("finish:Failure") }
                }
            }
            fun shown(): List<String> = synchronized(events) { ArrayList(events).also { events.clear() } }
            java.nio.file.Files.createDirectories(workspace.root.resolve("tasks/a/src"))
            java.nio.file.Files.writeString(workspace.root.resolve("tasks/a/src/main.rs"), "fn main() {}\n")
            assertEquals(mapOf("a" to "/t/a"), build.build(workspace, "passes", listOf("sh", "-c",
                """printf '%s\n' '{"reason":"compiler-artifact","target":{"kind":["bin"],"name":"a"},"executable":"/t/a"}'; printf '%s\n' '{"reason":"compiler-message","message":{"rendered":"warning: w\n","level":"warning","message":"w","spans":[{"file_name":"tasks/a/src/main.rs","is_primary":true,"line_start":4,"line_end":4,"column_start":1,"column_end":2}]}}'; echo Compiling >&2"""), testRootDisposable, window))
            val passed = shown()
            assertEquals(passed.toString(), "start:passes", passed.first())
            assertTrue(passed.toString(), passed.last().startsWith("finish:Success"))
            assertTrue(passed.toString(), "file:WARNING:w:main.rs:3" in passed && "output:warning: w" in passed && "output:Compiling" in passed)
            // a place in a file that is not there, of the standard library as the compiler names it, is none
            assertNotNull(build.build(workspace, "placeless", listOf("sh", "-c",
                """printf '%s\n' '{"reason":"compiler-message","message":{"rendered":"warning: v\n","level":"warning","message":"v","spans":[{"file_name":"/rustc/abc/library/core/src/x.rs","is_primary":true,"line_start":4,"line_end":4,"column_start":1,"column_end":2}]}}'"""), testRootDisposable, window))
            val placeless = shown()
            assertTrue(placeless.toString(), "message:WARNING:v" in placeless && placeless.none { it.startsWith("file:") })
            // a build that fails with an error of the compiler says that; one cargo ends by itself says how
            assertNull(build.build(workspace, "fails", listOf("sh", "-c",
                """printf '%s\n' '{"reason":"compiler-message","message":{"rendered":"error: linking\n","level":"error","message":"linking","spans":[]}}'; exit 101"""), testRootDisposable, window))
            val failed = shown()
            assertTrue(failed.toString(), "message:ERROR:linking" in failed && failed.last().startsWith("finish:Failure"))
            assertTrue(failed.toString(), failed.none { "exit code" in it })
            assertNull(build.build(workspace, "fails", listOf("sh", "-c", "echo no such package >&2; exit 3"), testRootDisposable, window))
            val ended = shown()
            assertTrue(ended.toString(), "message:ERROR:cargo ended with the exit code 3" in ended && "output:no such package" in ended)
            assertTrue(ended.toString(), ended.last().startsWith("finish:Failure"))
            val began = System.currentTimeMillis()
            assertNull(build.build(workspace, "stopped", listOf("sh", "-c", "sleep 60"), testRootDisposable, window) { true })
            assertTrue(System.currentTimeMillis() - began < 30000)
            val stopped = shown()
            assertEquals(stopped.toString(), "finish:Cancelled", stopped.last())
            // stopped the moment it is shown, before there is a process to stop: none is left behind
            var pressed = 0
            val impatient = object : net.egork.chelper.rust.RustBuild.Window by window {
                override fun start(title: String, directory: String, stop: () -> Unit, running: () -> Boolean) {
                    window.start(title, directory, stop, running)
                    assertFalse(running())
                    stop()
                    pressed++
                }
            }
            val marker = workspace.root.resolve("ran-to-its-end")
            val early = System.currentTimeMillis()
            assertNull(build.build(workspace, "early", listOf("sh", "-c", "sleep 5; touch \"\$1\"", "sh", marker.toString()), testRootDisposable, impatient))
            assertEquals(1, pressed)
            assertTrue(System.currentTimeMillis() - early < 4000)
            assertEquals("finish:Cancelled", shown().last())
            // stopped by its button once it runs: what it started is ended with it
            val late = workspace.root.resolve("its-child-ran-on")
            val pressing = object : net.egork.chelper.rust.RustBuild.Window by window {
                override fun output(text: String) {
                    window.output(text)
                    if (text.trim() == "running") {
                        button()
                    }
                }

                var button: () -> Unit = {}

                override fun start(title: String, directory: String, stop: () -> Unit, running: () -> Boolean) {
                    window.start(title, directory, stop, running)
                    button = stop
                }
            }
            val pressedAt = System.currentTimeMillis()
            assertNull(build.build(workspace, "pressed", listOf("sh", "-c", "echo running >&2; (sleep 4; touch \"\$1\") & wait", "sh", late.toString()),
                testRootDisposable, pressing))
            assertTrue(System.currentTimeMillis() - pressedAt < 3500)
            assertEquals("finish:Cancelled", shown().last())
            // what the build is for ends while it runs: the build is stopped
            val brief = com.intellij.openapi.util.Disposer.newDisposable()
            com.intellij.openapi.util.Disposer.register(testRootDisposable, brief)
            val ender = Thread {
                Thread.sleep(500)
                com.intellij.openapi.util.Disposer.dispose(brief)
            }
            ender.start()
            val mid = System.currentTimeMillis()
            assertNull(build.build(workspace, "ended", listOf("sh", "-c", "sleep 60"), brief, window))
            ender.join()
            assertTrue(System.currentTimeMillis() - mid < 30000)
            assertEquals("finish:Cancelled", shown().last())
            Thread.sleep(5200 - minOf(5200, System.currentTimeMillis() - early))
            assertFalse("the build that was stopped early ran on", java.nio.file.Files.exists(marker))
            Thread.sleep(4500 - minOf(4500, System.currentTimeMillis() - pressedAt))
            assertFalse("what the stopped build had started ran on", java.nio.file.Files.exists(late))
            // the Build window of the IDE takes all of it, here where there is no window to see
            val real = net.egork.chelper.rust.RustBuild.BuildWindow(project)
            real.start("Build a", workspace.rootPath, {}, { false })
            real.output("Compiling\n")
            real.message("w", "warning: w", com.intellij.build.events.MessageEvent.Kind.WARNING,
                com.intellij.build.FilePosition(workspace.root.resolve("tasks/a/src/main.rs"), 0, 0, 0, 1))
            real.message("linking", "error: linking", com.intellij.build.events.MessageEvent.Kind.ERROR, null)
            real.fail()
            com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            assertNotNull(build.build(workspace, "in the window", listOf("sh", "-c", "echo built"), testRootDisposable))
            // what the build is for is over before it began: nothing is started, and nothing shown
            val over = com.intellij.openapi.util.Disposer.newDisposable()
            com.intellij.openapi.util.Disposer.dispose(over)
            assertNull(build.build(workspace, "over", listOf("sh", "-c", "touch ${workspace.root.resolve("started-all-the-same")}"), over, window))
            assertFalse(java.nio.file.Files.exists(workspace.root.resolve("started-all-the-same")))
            assertEquals(emptyList<String>(), shown())
            try {
                build.build(workspace, "not there", listOf("no-such-program-of-chelper"), testRootDisposable, window)
                fail("a program that is not there was started")
            } catch (e: com.intellij.execution.ExecutionException) {
                // as it should be, and the Build window says so too
                val not = shown()
                assertTrue(not.toString(), "message:ERROR:cargo could not be started" in not && not.last().startsWith("finish:Failure"))
            }
        }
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
            net.egork.chelper.rust.RustDebugRunner.debugEnvironment(configuration, workspace))
        assertEquals(mapOf("CHELPER_TEAMCITY" to "1", "CARGO_TERM_COLOR" to "always", "RUST_BACKTRACE" to "1", "CHELPER_STRESS" to "1"),
            configuration.testerEnvironment(workspace, "2", true))
        // the build is a setting of the task: debug to begin with, switched by the toolbar button or in
        // the settings of the task, where the task's own arguments for cargo are too
        assertEquals(listOf("cargo", "run", "--package", "b_second", "--bin", "b_second"), configuration.cargoCommand(workspace, true))
        assertFalse(RustTaskSettings.isRelease(workspace, "b_second"))
        RustTaskSettings.setRelease(workspace, "b_second", true)
        assertTrue(RustTaskSettings.read(workspace, "b_second").release)
        assertEquals(3000L, RustTaskSettings.read(workspace, "b_second").timeLimit)
        val form = net.egork.chelper.rust.RustTaskForm(RustTaskSettings.read(workspace, "b_second"))
        form.build(true, "--features  x --config \"a b\" --release")
        RustTaskSettings.write(workspace, "b_second", form.result())
        workspace.settings.cargoArguments = "--locked"
        // arguments are split as a shell splits them; which build it is is not theirs to say
        assertEquals(listOf("cargo", "run", "--release", "--locked", "--features", "x", "--config", "a b", "--package", "b_second", "--bin", "b_second"),
            configuration.cargoCommand(workspace, true))
        // debugging takes the debug build
        assertEquals(listOf("cargo", "run", "--locked", "--features", "x", "--config", "a b", "--package", "b_second", "--bin", "b_second"),
            configuration.cargoCommand(workspace, false))
        workspace.settings.cargoArguments = ""
        // a profile named among the arguments is the build, whatever the switch says
        assertEquals(listOf("cargo", "run", "--profile", "fast", "--package", "b_second", "--bin", "b_second"),
            configuration.cargoCommand(true, "--profile fast"))
        assertEquals(listOf("cargo", "run", "--profile=fast", "--package", "b_second", "--bin", "b_second"),
            configuration.cargoCommand(false, "--profile=fast -r"))
        // no Rust plugin here: nothing to debug with, so Debug is not offered
        assertFalse(net.egork.chelper.rust.RustDebugRunner().canRun("Debug", configuration))
        assertFalse(net.egork.chelper.rust.RustDebugRunner().canRun("Run", configuration))
    }

    /** A cargo configuration as the Rust plugin has it, as far as the hand-over goes. */
    private class FakeCargo(project: com.intellij.openapi.project.Project, factory: com.intellij.execution.configurations.ConfigurationFactory) :
        com.intellij.execution.configurations.RunConfigurationBase<Any>(project, factory, "cargo"),
        com.intellij.execution.CommonProgramRunConfigurationParameters {
        private var parameters: String? = null
        private var directory: String? = null
        private var variables: MutableMap<String, String> = HashMap()
        private var parent = false
        override fun getConfigurationEditor(): com.intellij.openapi.options.SettingsEditor<out com.intellij.execution.configurations.RunConfiguration> =
            throw UnsupportedOperationException()
        override fun getState(executor: com.intellij.execution.Executor, environment: com.intellij.execution.runners.ExecutionEnvironment): com.intellij.execution.configurations.RunProfileState? = null
        override fun setProgramParameters(value: String?) { parameters = value }
        override fun getProgramParameters(): String? = parameters
        override fun setWorkingDirectory(value: String?) { directory = value }
        override fun getWorkingDirectory(): String? = directory
        override fun setEnvs(envs: MutableMap<String, String>) { variables = envs }
        override fun getEnvs(): MutableMap<String, String> = variables
        override fun setPassParentEnvs(passParentEnvs: Boolean) { parent = passParentEnvs }
        override fun isPassParentEnvs(): Boolean = parent
    }

    fun testAGeneratedTestOfTheTestTreeIsRunByItsNumber() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        val part = RustTaskSettings.createPart(workspace, "b_second", "extra_tests")
        val file = workspace.virtualFile(part)!!
        val psi = com.intellij.psi.PsiManager.getInstance(project).findFile(file)!!
        // what Run and Debug on a node of the test tree are given: where the test is said to be, and the node
        fun context(url: String?): com.intellij.execution.actions.ConfigurationContext {
            val data = com.intellij.openapi.actionSystem.impl.SimpleDataContext.builder()
                .add(com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT, project)
                .add(com.intellij.execution.Location.DATA_KEY, com.intellij.execution.PsiLocation(project, psi))
            if (url != null) {
                data.add(com.intellij.execution.testframework.AbstractTestProxy.DATA_KEY,
                    com.intellij.execution.testframework.sm.runner.SMTestProxy("Extra test 3", false, url))
            }
            return com.intellij.execution.actions.ConfigurationContext.getFromContext(data.build(), com.intellij.openapi.actionSystem.ActionPlaces.UNKNOWN)
        }
        // the test tree has a generated test where the program that makes it is, and a stored one at its input
        val scope = com.intellij.psi.search.GlobalSearchScope.allScope(project)
        val located = RustTaskConfiguration.LOCATOR.getLocation(RustTaskConfiguration.EXTRA_PROTOCOL, "b_second/3", project, scope)
        assertEquals(listOf(file), located.map { it.virtualFile })
        assertEquals(emptyList<Any>(), RustTaskConfiguration.LOCATOR.getLocation(RustTaskConfiguration.EXTRA_PROTOCOL, "no_such_task/3", project, scope))
        assertEquals(emptyList<Any>(), RustTaskConfiguration.LOCATOR.getLocation("java:test", "b_second/3", project, scope))
        val producer = net.egork.chelper.rust.RustSingleTestProducer()
        val made = producer.createConfigurationFromContext(context("chelper-extra://b_second/3"))
        assertNotNull(made)
        val configuration = made!!.configuration as RustTaskConfiguration
        assertEquals(listOf("b_second", "extra/3", "b_second #extra/3"), listOf(configuration.taskName, configuration.tests, configuration.name))
        assertTrue(producer.isConfigurationFromContext(configuration, context("chelper-extra://b_second/3")))
        // (it is the test that is meant, and not what else the file of the program that makes it may be run as)
        assertTrue(producer.isPreferredConfiguration(made, made))
        assertTrue(producer.shouldReplace(made, made))
        assertFalse(producer.isConfigurationFromContext(configuration, context("chelper-extra://b_second/4")))
        // the tester is told the number, and no stored test
        val told = configuration.testerEnvironment(workspace, configuration.tests, false)
        assertEquals(listOf("3", ""), listOf(told["CHELPER_EXTRA_TESTS"], told["CHELPER_TESTS"]))
        // the program that makes the tests is not a test by itself, nor is a generated test of a task that is not there
        assertNull(producer.createConfigurationFromContext(context(null)))
        assertNull(producer.createConfigurationFromContext(context("chelper-extra://no_such_task/3")))
        // A tester that is older says no more of a generated test than what it is called, among the tests that
        // are made: it is of the task whose run it is in, and is asked for by its number all the same.
        val suite = com.intellij.execution.testframework.sm.runner.SMTestProxy("Extra tests", true, null)
        val unlocated = com.intellij.execution.testframework.sm.runner.SMTestProxy("Extra test 5", false, null)
        suite.addChild(unlocated)
        fun older(test: com.intellij.execution.testframework.AbstractTestProxy) = com.intellij.execution.actions.ConfigurationContext.getFromContext(
            com.intellij.openapi.actionSystem.impl.SimpleDataContext.builder()
                .add(com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT, project)
                .add(com.intellij.execution.Location.DATA_KEY, com.intellij.execution.PsiLocation(project, psi))
                .add(com.intellij.execution.testframework.AbstractTestProxy.DATA_KEY, test)
                .add(com.intellij.execution.configurations.RunConfiguration.DATA_KEY, configuration)
                .build(), com.intellij.openapi.actionSystem.ActionPlaces.UNKNOWN)
        assertEquals("extra/5", (producer.createConfigurationFromContext(older(unlocated))?.configuration as? RustTaskConfiguration)?.tests)
        assertNull(producer.createConfigurationFromContext(older(suite)))
        RustSupport.removeConfigurations(project, "b_second")
    }

    fun testWhatTheIdeSaysOfTheRunsOfADebugReachesTheirSequence() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        val configuration = RustSupport.configuration(project, "b_second", false).configuration as RustTaskConfiguration
        val runner = net.egork.chelper.rust.RustDebugRunner()
        // what a run is handed to its debugger as, each time another execution
        fun environment() = com.intellij.execution.runners.ExecutionEnvironmentBuilder
            .create(com.intellij.execution.executors.DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
            .runner(runner).build().also { it.assignNewExecutionId() }
        val handed = mutableListOf<com.intellij.execution.runners.ExecutionEnvironment>()
        val forgotten = mutableListOf<Any>()
        val chain = net.egork.chelper.rust.RustDebugRunner.Chain(project) { forgotten.add(it) }
        val directory = java.nio.file.Files.createTempDirectory("recording")
        chain.keep(directory)
        assertTrue(net.egork.chelper.rust.RustDebugRunner.isRecordingKept(directory))
        val after = net.egork.chelper.rust.RustDebugRunner.Companion.After.NEXT
        val sequence = net.egork.chelper.rust.RunSequence<com.intellij.execution.runners.ExecutionEnvironment>(2,
            net.egork.chelper.rust.RustDebugRunner::sameExecution,
            { environment().also { handed.add(it) } }, { true }, { _, _ -> after }, { it() }, { _, _, _ -> }, { chain.release() })
        // the Debug is starting from its first moment to the start of its session
        assertTrue(chain.starting)
        assertTrue(chain.follow(sequence))
        sequence.debug()
        chain.preparing = false
        assertTrue(chain.starting)
        val said = project.messageBus.syncPublisher(com.intellij.execution.ExecutionManager.EXECUTION_TOPIC)
        val handler = com.intellij.execution.process.NopProcessHandler()
        // what is said of another execution of the same configuration is not of this Debug
        val other = environment()
        said.processStarted("Debug", other, handler)
        assertTrue(chain.starting)
        said.processTerminated("Debug", other, handler, 0)
        assertEquals(1, handed.size)
        // the run is told of as a copy of what was handed over, which its runner made: the same execution
        val copy = com.intellij.execution.runners.ExecutionEnvironmentBuilder(handed[0]).executionId(handed[0].executionId).build()
        assertNotSame(handed[0], copy)
        assertEquals(handed[0].executionId, copy.executionId)
        assertTrue(net.egork.chelper.rust.RustDebugRunner.sameExecution(handed[0], copy))
        assertFalse(net.egork.chelper.rust.RustDebugRunner.sameExecution(handed[0], other))
        said.processStarted("Debug", copy, handler)
        assertFalse(chain.starting)
        // it ended well: the second run is handed over, and is starting
        said.processTerminated("Debug", copy, handler, 0)
        assertEquals(2, handed.size)
        assertTrue(chain.starting)
        // what the runs read stays while the last one is there, and goes when the IDE says that it is not
        assertTrue(net.egork.chelper.rust.RustDebugRunner.isRecordingKept(directory))
        said.processNotStarted("Debug", handed[1])
        assertFalse(net.egork.chelper.rust.RustDebugRunner.isRecordingKept(directory))
        assertFalse(chain.starting)
        assertTrue(chain.over)
        assertTrue(forgotten.contains(chain))
        // nothing is heard any more
        said.processTerminated("Debug", handed[1], handler, 0)
        assertEquals(2, handed.size)
        // a run that ended badly is the last one: decided as a Debug decides it, on what the IDE said of its end
        val failing = net.egork.chelper.rust.RustDebugRunner.Chain(project) { }
        val more = mutableListOf<com.intellij.execution.runners.ExecutionEnvironment>()
        val last = mutableListOf<String>()
        val failed = net.egork.chelper.rust.RunSequence<com.intellij.execution.runners.ExecutionEnvironment>(2,
            net.egork.chelper.rust.RustDebugRunner::sameExecution, { environment().also { more.add(it) } }, { true },
            { _, code -> net.egork.chelper.rust.RustDebugRunner.after(code, false, false) }, { it() },
            { index, how, code -> last.add("$index $how $code") }, { failing.release() })
        assertTrue(failing.follow(failed))
        failed.debug()
        failing.preparing = false
        said.processStarted("Debug", more[0], handler)
        said.processTerminated("Debug", more[0], handler, 3)
        assertEquals(1, more.size)
        assertEquals(listOf("0 FAILED 3"), last)
        assertTrue(failing.over)
        assertFalse(failing.starting)
        // a Debug that ends before it has a session keeps nothing, and is not starting
        val early = net.egork.chelper.rust.RustDebugRunner.Chain(project) { }
        early.keep(directory)
        early.end()
        // (once the run that comes before its sessions is over: it may still be writing there)
        assertTrue(net.egork.chelper.rust.RustDebugRunner.isRecordingKept(directory))
        early.ran()
        assertFalse(net.egork.chelper.rust.RustDebugRunner.isRecordingKept(directory))
        assertFalse(early.starting)
        assertFalse(early.follow(sequence))
        java.nio.file.Files.delete(directory)
        RustSupport.removeConfigurations(project, "b_second")
    }

    fun testDebugWithTheRustPluginThere() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        // stand-ins for the Rust plugin: its cargo configuration type and its debugger
        val type = object : com.intellij.execution.configurations.ConfigurationTypeBase(
            net.egork.chelper.rust.RustDebugRunner.CARGO, "Cargo", "", null as javax.swing.Icon?) {
            init {
                addFactory(object : com.intellij.execution.configurations.ConfigurationFactory(this) {
                    override fun getId(): String = "cargo"
                    override fun createTemplateConfiguration(project: com.intellij.openapi.project.Project) = FakeCargo(project, this)
                })
            }
        }
        com.intellij.execution.configurations.ConfigurationType.CONFIGURATION_TYPE_EP.point.registerExtension(type, testRootDisposable)
        val debugger = object : com.intellij.execution.runners.ProgramRunner<com.intellij.execution.configurations.RunnerSettings> {
            override fun getRunnerId(): String = "FakeCargoDebug"
            override fun canRun(executorId: String, profile: com.intellij.execution.configurations.RunProfile): Boolean =
                executorId == "Debug" && profile is FakeCargo
            override fun execute(environment: com.intellij.execution.runners.ExecutionEnvironment) {
            }
        }
        com.intellij.execution.runners.ProgramRunner.PROGRAM_RUNNER_EP.point.registerExtension(debugger, testRootDisposable)

        val settings = RustSupport.configuration(project, "b_second", false)
        val configuration = settings.configuration as RustTaskConfiguration
        configuration.tests = "2"
        RustTaskSettings.setRelease(workspace, "b_second", true)
        val runner = net.egork.chelper.rust.RustDebugRunner()
        assertTrue(runner.canRun("Debug", configuration))
        assertFalse(runner.canRun("Run", configuration))
        val environment = com.intellij.execution.runners.ExecutionEnvironmentBuilder
            .create(com.intellij.execution.executors.DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
            .runner(runner).build()
        val handed = runner.handOver(environment)
        val cargo = handed.runProfile as FakeCargo
        // the debug build of the task, in the workspace, on the tests a run would take
        assertEquals("run --package b_second --bin b_second", cargo.programParameters)
        assertEquals(workspace.rootPath, cargo.workingDirectory)
        assertEquals(mapOf("RUST_BACKTRACE" to "1", "CHELPER_TESTS" to "2"), cargo.envs)
        assertSame(debugger, handed.runner)
        assertTrue(handed.runnerAndConfigurationSettings!!.isTemporary)
        assertEquals("b_second (debug)", handed.runnerAndConfigurationSettings!!.name)
        // a run of a run twice task is called by its number, and a Debug that is started though another is starting, or
        // while a session of an earlier one has not been heard of, otherwise than that one: the IDE starts a name once
        val file = java.nio.file.Files.createTempFile("run", ".in")
        assertEquals("b_second (debug, run 2)", runner.handOver(environment, file, 2, "header", "2").runnerAndConfigurationSettings!!.name)
        assertEquals("b_second (debug, run 1, anew 3)", runner.handOver(environment, file, 1, "header", "2", 3).runnerAndConfigurationSettings!!.name)
        assertEquals("b_second (debug, anew 4)", runner.handOver(environment, null, 0, null, null, 4).runnerAndConfigurationSettings!!.name)
        // (a generated test, read as it is, is the one session of its Debug: called as a Debug of a stored test is)
        assertEquals("b_second (debug)", runner.handOver(environment, file, 0, "header", net.egork.chelper.rust.RustDebugRunner.GENERATED)
            .runnerAndConfigurationSettings!!.name)
        java.nio.file.Files.delete(file)
        RustSupport.removeConfigurations(project, "b_second")
    }

    fun testStandingOnItsOwn() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        val source = File(root, "tasks/b_second/src")
        val main = File(source, "main.rs")
        fun standalone(text: String): String {
            main.writeText(text)
            return RustTasks.standaloneSource(workspace, "b_second")
        }
        fun refused(text: String): String = try {
            standalone(text)
            fail("should be refused:\n$text")
            ""
        } catch (e: java.io.IOException) {
            e.message!!
        }
        File(source, "checker.rs").writeText("// the checker\n")
        File(source, "helper.rs").writeText("pub fn help() {}\n")
        // conditions however they are spaced, their negations, and modules whatever their visibility;
        // a module that is no part of the workspace's is put in place just the same
        assertEquals("""
            fn a() {}
            pub mod checker {
            // the checker
            }
            #[cfg(any())]
            fn without_checker() {}
            #[cfg(any())]
            mod stress;
            fn without_stress() {}
            pub(crate) mod helper {
            pub fn help() {}
            }
            #[cfg(any())]
            fn judge() {}
            fn local() {}
            #[cfg(test)]
            fn untouched() {}
        """.trimIndent(), standalone("""
            #[cfg(feature = "local")] fn a() {}
            #[ cfg( checker ) ]
            pub mod checker;
            #[cfg(not(checker))]
            fn without_checker() {}
            #[cfg(stress)]
            mod stress;
            #[cfg(not( stress ))]
            fn without_stress() {}
            pub(crate) mod helper;
            #[cfg(not(feature = "local"))]
            fn judge() {}
            #[cfg(feature="anything")]
            fn local() {}
            #[cfg(test)]
            fn untouched() {}
        """.trimIndent()))
        // what is not understood is refused, and says where
        assertTrue(refused("#[cfg(all(feature = \"local\", checker))]\nmod checker;").contains("feature is used in a condition"))
        assertTrue(refused("fn f() -> bool {\n    cfg!(stress)\n}").contains("cfg!(stress) (line 2"))
        assertTrue(refused("#[cfg_attr(checker, allow(dead_code))]\nfn f() {}").contains("checker is used in a condition"))
        assertEquals("the file of its module absent is not src/absent.rs", refused("mod absent;"))
        File(source, "helper.rs").writeText("mod deeper;\n")
        assertEquals("its module helper has a module in a file of its own, deeper", refused("mod helper;"))
        File(source, "helper.rs").delete()
        // a task from templates that gave every task a tester file of its own
        File(source, "tester.rs").writeText("pub fn run_tests() {}\n")
        assertTrue(refused("mod tester;\nfn main() { tester::run_tests(); }").contains("tester.rs of its own"))

        // a task that is refused stays where it is, with nothing archived
        val problem = try {
            RustTasks.archive(workspace, "b_second", RustTasks.Archive.SOLUTION_AND_TESTS)
            null
        } catch (e: java.io.IOException) {
            e.message
        }
        assertTrue(problem, problem!!.startsWith("it cannot be archived with tests: it has a tester.rs of its own"))
        assertTrue(main.isFile && File(root, "tasks/b_second/tests/1.in").isFile)
        assertFalse(File(root, "archive").exists() || File(root, "algo_lib/tests/b_second.rs").exists() ||
            File(root, "algo_lib/tests/b_second").exists())
        assertTrue(File(root, "Cargo.toml").readText().contains("\"tasks/b_second\""))
        // without its tests it is archived as ever; where the templates do make that file, it is a module as any other
        File(root, "templates/tester.rs").writeText("// \$TASK\n")
        assertTrue(standalone("mod tester;").startsWith("mod tester {\npub fn run_tests() {}\n}"))
    }

    fun testRestore() {
        val workspace = RustWorkspace.of(project)!!
        val task = RustTasks.create(workspace, RustTasks.parse(json("B. Second"))).task
        val directory = File(root, "tasks/$task")
        RustTaskSettings.createPart(workspace, task, "checker")
        File(directory, "src/checker.rs").appendText("// mine\n")
        File(directory, "src/main.rs").appendText("// solved\n")
        // a test kept by stress testing, with no answer, and one that is switched off
        File(directory, "tests/_1.in").writeText("9\n")
        val tests = RustTaskSettings.readTests(workspace, task)
        tests.single { it.name == "2" }.active = false
        RustTaskSettings.writeTests(workspace, task, tests)
        val main = File(directory, "src/main.rs").readText()
        val checker = File(directory, "src/checker.rs").readText()
        val manifest = File(root, "Cargo.toml").readText()
        val files = directory.walkTopDown().filter { it.isFile }.map { it.relativeTo(directory).path }.sorted().toList()
        RustTasks.archive(workspace, task, RustTasks.Archive.SOLUTION)
        assertFalse(directory.exists())
        val folder = File(root, "archive").walkTopDown().single { it.name == "$task.rs" }.parentFile

        // the part is in the directory of the task in the archive, under its path
        assertEquals(checker, File(folder, "$task/src/checker.rs").readText())
        assertFalse(File(folder, "${task}_checker.rs").exists())

        val restored = RustTasks.restore(workspace, File(folder, "$task.rs").toPath())
        assertEquals(task, restored.task)
        assertTrue(restored.described)
        assertEquals(files, directory.walkTopDown().filter { it.isFile }.map { it.relativeTo(directory).path }.sorted().toList())
        assertEquals(main, File(directory, "src/main.rs").readText())
        assertEquals(checker, File(directory, "src/checker.rs").readText())
        assertEquals(manifest, File(root, "Cargo.toml").readText())
        assertEquals("9\n", File(directory, "tests/_1.in").readText())
        assertFalse(File(directory, "tests/_1.ans").exists())
        assertEquals("10\n", File(directory, "tests/2.ans").readText())
        assertEquals(listOf("2"), RustTaskSettings.disabledTests(workspace, task))
        val settings = RustTaskSettings.read(workspace, task)
        assertEquals("B. Second", settings.name)
        assertEquals("https://codeforces.com/contest/1/problem/B", settings.url)
        // the archive is left as it is, and a task that is there is not restored over
        assertTrue(File(folder, "$task.rs").exists())
        try {
            RustTasks.restore(workspace, File(folder, "$task.rs").toPath())
            fail()
        } catch (e: java.io.IOException) {
            assertEquals("there is a task $task already", e.message)
        }
        assertEquals(main, File(directory, "src/main.rs").readText())

        // an archive with no description, as older versions made them: the sources, the contest of the folder
        RustTasks.archive(workspace, task, RustTasks.Archive.DELETE)
        File(folder, "$task.json").delete()
        val bare = RustTasks.restore(workspace, File(folder, "$task.rs").toPath())
        assertFalse(bare.described)
        assertEquals(main, File(directory, "src/main.rs").readText())
        assertEquals(checker, File(directory, "src/checker.rs").readText())
        assertEquals(0, File(directory, "tests").list()!!.size)
        assertEquals("Codeforces - Probe Round", RustTaskSettings.read(workspace, task).group)
        assertTrue(File(root, "Cargo.toml").readText().contains("\"tasks/$task\""))
    }

    /** An archive of an earlier version, with the modules of a task next to its solution, is restored as it was. */
    fun testRestoreOfAnArchiveOfAnEarlierVersion() {
        val workspace = RustWorkspace.of(project)!!
        val task = RustTasks.create(workspace, RustTasks.parse(json("B. Second"))).task
        val directory = File(root, "tasks/$task")
        RustTaskSettings.createPart(workspace, task, "checker")
        File(directory, "src/checker.rs").appendText("// mine\n")
        val main = File(directory, "src/main.rs").readText()
        val checker = File(directory, "src/checker.rs").readText()
        RustTasks.archive(workspace, task, RustTasks.Archive.DELETE)
        val folder = File(root, "archive/2026/01/2026.01.01 - Probe Round")
        folder.mkdirs()
        File(folder, "$task.rs").writeText(main)
        File(folder, "${task}_checker.rs").writeText(checker)
        // a part is not a task
        try {
            RustTasks.restore(workspace, File(folder, "${task}_checker.rs").toPath())
            fail()
        } catch (e: java.io.IOException) {
            assertEquals("it is the checker of the task $task: restore $task.rs", e.message)
        }
        assertFalse(File(root, "tasks/${task}_checker").exists())
        val restored = RustTasks.restore(workspace, File(folder, "$task.rs").toPath())
        assertFalse(restored.described)
        assertEquals(main, File(directory, "src/main.rs").readText())
        assertEquals(checker, File(directory, "src/checker.rs").readText())
        assertEquals("Probe Round", RustTaskSettings.read(workspace, task).group)
        // archived again, the module is not next to the solution any more
        RustTasks.archive(workspace, task, RustTasks.Archive.SOLUTION)
        val now = File(root, "archive").walkTopDown().single { it.name == "$task.rs" }.parentFile
        assertEquals(listOf(task, "$task.json", "$task.rs"), now.list()!!.sorted())
        assertEquals(checker, File(now, "$task/src/checker.rs").readText())
    }

    fun testPartsOfTheTasksOfAContestDoNotCollide() {
        val workspace = RustWorkspace.of(project)!!
        for (name in listOf("A. First", "B. Second")) {
            val task = RustTasks.create(workspace, RustTasks.parse(json(name).replace("/problem/B", "/problem/$name"))).task
            RustTaskSettings.createPart(workspace, task, "checker")
            File(root, "tasks/$task/src/checker.rs").appendText("// of $task\n")
            RustTasks.archive(workspace, task, RustTasks.Archive.SOLUTION)
        }
        val folder = File(root, "archive").walkTopDown().single { it.name == "a_first.rs" }.parentFile
        assertEquals(listOf("a_first.rs", "a_first/src/checker.rs", "b_second.rs", "b_second/src/checker.rs"),
            folder.walkTopDown().filter { it.isFile && it.extension == "rs" }.map { it.relativeTo(folder).path.replace('\\', '/') }.sorted().toList())
        assertTrue(File(folder, "a_first/src/checker.rs").readText().endsWith("// of a_first\n"))
        assertTrue(File(folder, "b_second/src/checker.rs").readText().endsWith("// of b_second\n"))
    }

    fun testADescriptionThatCannotBeReadIsNotWrittenOver() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        val file = File(root, "tasks/b_second/task.json")
        val broken = file.readText().let { it.substring(0, it.length / 2) }
        file.writeText(broken)
        val settings = RustTaskSettings.read(workspace, "b_second")
        settings.name = "Renamed"
        settings.create = setOf("checker")
        val attempts = listOf<() -> Unit>(
            { RustTaskSettings.write(workspace, "b_second", settings) },
            { RustTaskSettings.setRelease(workspace, "b_second", true) },
            { RustTaskSettings.writeTests(workspace, "b_second", emptyList()) })
        for (attempt in attempts) {
            try {
                attempt()
                fail("should not be written")
            } catch (e: java.io.IOException) {
                assertTrue(e.message, e.message!!.contains("task.json of b_second cannot be read"))
            }
        }
        // nothing was changed: not the file, not the parts, not the tests
        assertEquals(broken, file.readText())
        assertFalse(File(root, "tasks/b_second/src/checker.rs").exists())
        assertTrue(File(root, "tasks/b_second/tests/1.in").isFile)
        // a task with no description gets one when it is given settings
        file.delete()
        RustTaskSettings.setRelease(workspace, "b_second", true)
        assertTrue(RustTaskSettings.isRelease(workspace, "b_second"))
    }

    /** A task is not archived as a test over a test that is there. */
    fun testArchiveWithTestsDoesNotWriteOverATest() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        val manifest = File(root, "Cargo.toml").readText()
        for (taken in listOf("algo_lib/tests/b_second.rs", "algo_lib/tests/b_second")) {
            val there = File(root, taken)
            if (taken.endsWith(".rs")) {
                there.parentFile.mkdirs()
                there.writeText("// mine\n")
            } else {
                there.mkdirs()
            }
            try {
                RustTasks.archive(workspace, "b_second", RustTasks.Archive.SOLUTION_AND_TESTS)
                fail("over $taken")
            } catch (e: java.io.IOException) {
                assertEquals("it cannot be archived with tests: there is a test called b_second already. Archive it without them", e.message)
            }
            assertTrue(File(root, "tasks/b_second/tests/1.in").isFile)
            assertEquals(manifest, File(root, "Cargo.toml").readText())
            assertFalse(File(root, "archive").exists())
            there.deleteRecursively()
        }
        RustTasks.archive(workspace, "b_second", RustTasks.Archive.SOLUTION_AND_TESTS)
        assertTrue(File(root, "algo_lib/tests/b_second.rs").isFile)
    }

    /** The file a task reads or writes is a file where the solution runs: a name, and no way to another place. */
    fun testAFileOfATaskIsJustAName() {
        for (name in listOf("input.txt", "in put.txt", "ab:c", "std::in", ".hidden", "sum.in.txt")) {
            assertTrue(name, RustTasks.isBareFileName(name))
        }
        for (name in listOf("", " ", ".", "..", "../input.txt", "a/b.txt", "/etc/passwd", "a\\b.txt", "C:input.txt", "c:\\input.txt", "a:b", "a..b")) {
            assertFalse(name, RustTasks.isBareFileName(name))
        }
        val workspace = RustWorkspace.of(project)!!
        val created = RustTasks.create(workspace, RustTasks.parse("""{"name": "E. Elsewhere", "group": "X - Y", "tests": [],
            "input": {"type": "file", "fileName": "../../secret.txt"}, "output": {"type": "file", "fileName": "C:\\out.txt"}}"""))
        val main = File(root, "tasks/${created.task}/src/main.rs").readText()
        assertFalse(main, main.contains("secret") || main.contains("out.txt") || main.contains("file("))
        assertTrue(main, main.contains("let input = stdin();") && main.contains("let output = stdout();"))
        val description = RustTasks.load(workspace, created.task)!!
        assertEquals("stdin", description.getAsJsonObject("input").get("type").asString)
        assertTrue(description.getAsJsonObject("input").get("fileName").isJsonNull)
        assertEquals("stdout", description.getAsJsonObject("output").get("type").asString)
        // a name is a file still
        val named = RustTasks.create(workspace, RustTasks.parse("""{"name": "F. Named", "group": "X - Y", "tests": [],
            "input": {"type": "file", "fileName": "input.txt"}, "output": {"type": "stdout"}}"""))
        assertEquals("file", RustTasks.load(workspace, named.task)!!.getAsJsonObject("input").get("type").asString)
        assertTrue(File(root, "tasks/${named.task}/src/main.rs").readText().contains("file(\"input.txt\")"))
    }

    /** The interactor chosen in the editor of a run configuration is saved with the rest. */
    fun testInteractorChosenInTheRunConfigurationIsSaved() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        val file = File(root, "tasks/b_second/task.json")
        val settings = RustSupport.configuration(project, "b_second", false)
        val configuration = settings.configuration as RustTaskConfiguration
        val editor = configuration.configurationEditor as RustTaskConfiguration.Editor
        try {
            editor.component
            editor.resetFrom(configuration)
            val form = editor.form!!
            form.interact(RustTaskSettings.Interaction.CUSTOM)
            val copy = configuration.clone() as RustTaskConfiguration
            editor.applyTo(copy)
            assertNotNull("the choice is a change", copy.edited)
            fun written(c: RustTaskConfiguration) = org.jdom.Element("configuration").also { c.writeExternal(it) }.getAttributeValue("edited")
            assertTrue(written(copy), written(copy)!!.contains("CUSTOM"))
            assertFalse(File(root, "tasks/b_second/src/interactor.rs").exists())

            // a task whose description cannot be read is not saved to, and the edit is not taken for saved
            val description = file.readText()
            file.writeText("{ not json")
            editor.applyTo(configuration)
            configuration.saveEdited()
            assertNull(configuration.edited)
            assertEquals("{ not json", file.readText())
            assertFalse(File(root, "tasks/b_second/src/interactor.rs").exists())
            editor.applyTo(copy)
            assertNotNull("still to be saved", copy.edited)

            file.writeText(description)
            editor.applyTo(configuration)
            configuration.saveEdited()
            val saved = RustTaskSettings.read(workspace, "b_second")
            assertEquals(RustTaskSettings.Interaction.CUSTOM, saved.interaction)
            assertTrue(File(root, "tasks/b_second/src/interactor.rs").isFile)
            assertTrue(file.readText(), file.readText().contains("\"interactive\": true"))
            assertEquals("the rest is as it was", "B. Second", saved.name)
            // saved, the editor shows nothing to save
            editor.applyTo(copy)
            assertNull(copy.edited)
        } finally {
            com.intellij.openapi.util.Disposer.dispose(editor)
            RustSupport.removeConfigurations(project, "b_second")
        }
    }

    fun testSettingsInTheRunConfigurationAreSavedWhenItIsApplied() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        val file = File(root, "tasks/b_second/task.json")
        val before = file.readText()
        val settings = RustSupport.configuration(project, "b_second", false)
        val configuration = settings.configuration as RustTaskConfiguration
        val editor = configuration.configurationEditor as RustTaskConfiguration.Editor
        try {
            editor.component
            editor.resetFrom(configuration)
            val form = editor.form!!
            // the IDE applies the editor to copies of the configuration all the time: nothing is written
            form.build(true, "--features x")
            val copy = configuration.clone() as RustTaskConfiguration
            editor.applyTo(copy)
            assertNotNull(copy.edited)
            assertNull(configuration.edited)
            assertEquals(before, file.readText())
            // the copy is a changed configuration for the IDE, which is what makes Apply available
            fun written(c: RustTaskConfiguration) = org.jdom.Element("configuration").also { c.writeExternal(it) }.getAttributeValue("edited")
            assertNotNull(written(copy))
            assertNull(written(configuration))
            // meanwhile the task is changed elsewhere
            val elsewhere = RustTaskSettings.read(workspace, "b_second")
            elsewhere.timeLimit = 9000
            RustTaskSettings.write(workspace, "b_second", elsewhere)
            // Apply: the configuration itself is applied to and handed to the run manager, which saves
            editor.applyTo(configuration)
            RunManager.getInstance(project).addConfiguration(settings)
            if (configuration.edited != null) {
                // no listener in this project: what it would do
                configuration.saveEdited()
            }
            assertNull(configuration.edited)
            val saved = RustTaskSettings.read(workspace, "b_second")
            assertTrue(saved.release)
            assertEquals("--features x", saved.cargoArguments)
            assertEquals("only what was changed in the editor is written", 9000L, saved.timeLimit)
            assertEquals("B. Second", saved.name)
            // applied, the editor shows nothing to save
            editor.applyTo(copy)
            assertNull(copy.edited)
            // a form that cannot be saved says so
            form.describe("B. Second", "soon")
            try {
                editor.applyTo(copy)
                fail("an invalid time limit")
            } catch (e: com.intellij.openapi.options.ConfigurationException) {
                assertEquals("Time limit in milliseconds", e.message)
            }
            // the settings of one task are not saved to another
            form.describe("Other", "1000")
            configuration.taskName = "a_first"
            val other = configuration.clone() as RustTaskConfiguration
            editor.resetFrom(configuration)
            assertNull(editor.form)
            editor.applyTo(other)
            assertNull(other.edited)
        } finally {
            com.intellij.openapi.util.Disposer.dispose(editor)
            RustSupport.removeConfigurations(project, "b_second")
            RustSupport.removeConfigurations(project, "a_first")
        }
        // every field counts as a change, and a part to create too
        val base = RustTaskSettings.read(workspace, "b_second")
        fun changed(change: (RustTaskSettings.Settings) -> Unit): Boolean {
            val other = RustTaskSettings.read(workspace, "b_second")
            change(other)
            return !RustTaskSettings.same(other, base)
        }
        assertFalse(changed { })
        assertTrue(changed { it.name += "!" })
        assertTrue(changed { it.group += "!" })
        assertTrue(changed { it.url += "!" })
        assertTrue(changed { it.timeLimit++ })
        assertTrue(changed { it.release = !it.release })
        assertTrue(changed { it.cargoArguments += " -v" })
        assertTrue(changed { it.create = setOf("checker") })
        // Rerun Failed takes the stored tests by where they are, not by what they are called
        assertEquals("2,_1", RustTaskConfiguration.failedTests(listOf(
            "chelper-rust://b_second/2", null, "chelper-rust://./b_second/_1", "java:test://x/y", "chelper-rust://b_second/2")))
        // and the generated ones by their numbers: they are told to the tester apart from the stored ones
        assertEquals("2,extra/3", RustTaskConfiguration.failedTests(listOf("chelper-rust://b_second/2", "chelper-extra://b_second/3", "chelper-extra://b_second/x")))
        assertEquals("b_second" to "extra/3", RustTaskConfiguration.testAt("chelper-extra://./b_second/3"))
        assertEquals("b_second" to "_1", RustTaskConfiguration.testAt("chelper-rust://b_second/_1"))
        // (a number the tester said there is no test of is asked for again as it was said)
        assertEquals("b_second" to "extra/0", RustTaskConfiguration.testAt("chelper-extra://b_second/0"))
        assertEquals("b_second" to "extra/99999999999", RustTaskConfiguration.testAt("chelper-extra://b_second/99999999999"))
        assertNull(RustTaskConfiguration.testAt("chelper-extra://b_second/x"))
        // A failed test that is not said to be anywhere is a generated one by what it is called among the
        // tests that are made: so a tester that is older reports them all, and any tester what is no number.
        assertEquals(listOf("extra/3", "extra/x", "extra/3", "2", null, null, null),
            listOf(Triple(null, "Extra test 3", "Extra tests"), Triple(null, "Extra test x", "Extra tests"),
                Triple("chelper-extra://b_second/3", "anything", null), Triple("chelper-rust://b_second/2", "Extra test 9", "Extra tests"),
                Triple(null, "Extra test 3", "Sample tests"), Triple(null, "Extra tests", "Extra tests"), Triple(null, "Test 3", "Extra tests"))
                .map { RustTaskConfiguration.failedTest(it.first, it.second, it.third) })
        // (a generated test is run by itself by a tester that is a program: the one of this project is a library)
        val whole = RustSupport.configuration(project, "b_second", false).configuration as RustTaskConfiguration
        assertFalse(RustWorkspace.of(project)!!.processTester)
        try {
            whole.runCommand(RustWorkspace.of(project)!!, "extra/3", false, null)
            fail("a tester that is a library was asked for a generated test by itself")
        } catch (e: com.intellij.execution.ExecutionException) {
            assertTrue(e.message, e.message!!.contains("is a library"))
        }
        whole.runCommand(RustWorkspace.of(project)!!, "2", false, null)
        // what is written for a number and is none is a generated test all the same, which the tester says there is none of
        assertEquals(listOf("3", "0", "x", "", null, null), listOf("extra/3", "extra/0", "extra/x", "extra/", "extra", "3").map { RustTaskConfiguration.extraEntry(it) })
        assertEquals(listOf(3, null, null, null, null), listOf("extra/3", "extra/0", "extra/+3", "extra/99999999999", "extra/x").map { RustTaskConfiguration.extraNumber(it) })
        // what a debugger is given of a generated test: what the runs of a run twice task read, the test, or nothing
        fun of(older: Boolean, twice: Boolean, runs: Int, whole: Boolean) = net.egork.chelper.rust.RustDebugRunner.ofGenerated(older, twice, runs, whole)
        assertEquals(listOf(net.egork.chelper.rust.RustDebugRunner.Companion.OfGenerated.OLDER, net.egork.chelper.rust.RustDebugRunner.Companion.OfGenerated.OLDER), listOf(of(true, true, 2, true), of(true, false, 0, false)))
        assertEquals(listOf(net.egork.chelper.rust.RustDebugRunner.Companion.OfGenerated.RUNS, net.egork.chelper.rust.RustDebugRunner.Companion.OfGenerated.RUNS, net.egork.chelper.rust.RustDebugRunner.Companion.OfGenerated.RUNS), listOf(of(false, true, 2, true), of(false, true, 1, true), of(false, true, 2, false)))
        // (a task that is not run twice reads the test, whatever its interactor was sent, and nothing else in its place)
        assertEquals(listOf(net.egork.chelper.rust.RustDebugRunner.Companion.OfGenerated.TEST, net.egork.chelper.rust.RustDebugRunner.Companion.OfGenerated.TEST, net.egork.chelper.rust.RustDebugRunner.Companion.OfGenerated.NOTHING, net.egork.chelper.rust.RustDebugRunner.Companion.OfGenerated.NOTHING), listOf(of(false, false, 0, true), of(false, false, 2, true),
            of(false, false, 2, false), of(false, false, 0, false)))
        assertEquals(listOf(net.egork.chelper.rust.RustDebugRunner.Companion.OfGenerated.TEST_FOR_RUNS, net.egork.chelper.rust.RustDebugRunner.Companion.OfGenerated.NOTHING), listOf(of(false, true, 0, true), of(false, true, 0, false)))
        // a debugger takes one test, the first: a generated one if that is first
        assertEquals(listOf(3, 3, null, null), listOf("extra/3", " extra/3,extra/5,1", "1,extra/3", null).map { RustTaskConfiguration.firstExtra(it) })
        assertEquals(listOf(true, true, false, false), listOf("extra/3", "1, extra/3", "1,2", null).map { RustTaskConfiguration.hasExtra(it) })
        // (what is written first, whatever it is: a debugger says what is no number of a test)
        assertEquals(listOf("3", "x", "", "3", null, null), listOf("extra/3,1", " extra/x ", "extra/", "extra/ 3", "1,extra/3", null)
            .map { RustTaskConfiguration.firstExtraEntry(it) })
        assertEquals(3, RustTaskConfiguration.extraNumber("extra/ 3"))
        val generated = RustSupport.configuration(project, "b_second", false).configuration as RustTaskConfiguration
        val told = generated.testerEnvironment(RustWorkspace.of(project)!!, "extra/3,2,extra/1,extra/x,extra/", false)
        assertEquals(listOf("3,1,x,?", "2"), listOf(told["CHELPER_EXTRA_TESTS"], told["CHELPER_TESTS"]))
        val alone = generated.testerEnvironment(RustWorkspace.of(project)!!, "extra/3", false)
        // (and no stored test, said so: whatever the IDE itself was started with)
        assertEquals(listOf("3", ""), listOf(alone["CHELPER_EXTRA_TESTS"], alone["CHELPER_TESTS"]))
        assertNull(generated.testerEnvironment(RustWorkspace.of(project)!!, "2", false)["CHELPER_EXTRA_TESTS"])
        RustSupport.removeConfigurations(project, "b_second")
    }

    fun testBuildSwitch() {
        val workspace = RustWorkspace.of(project)!!
        // no current task: nothing to switch
        assertNull(BuildMode.isRelease(project))
        RustSupport.createAndOpen(workspace, RustTasks.parse(json("B. Second")))
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertEquals(false, BuildMode.isRelease(project))
        assertNull(BuildMode.setRelease(project, true))
        assertEquals(true, BuildMode.isRelease(project))
        assertTrue(RustTaskSettings.read(workspace, "b_second").release)
        // the button says which build is on
        val action = com.intellij.openapi.actionSystem.ActionManager.getInstance().getAction("chelperBuildMode")
        val event = com.intellij.testFramework.TestActionEvent.createTestEvent(action,
            com.intellij.openapi.actionSystem.impl.SimpleDataContext.getProjectContext(project))
        action.update(event)
        assertEquals("Release Build", event.presentation.text)
        assertTrue(event.presentation.isEnabledAndVisible)
        assertTrue(com.intellij.openapi.actionSystem.Toggleable.isSelected(event.presentation))
        // a description that cannot be read: the switch says what is wrong and changes nothing
        val file = File(root, "tasks/b_second/task.json")
        file.writeText("{")
        assertTrue(BuildMode.setRelease(project, false)!!.contains("cannot be read"))
        assertEquals("{", file.readText())
        RustSupport.removeConfigurations(project, "b_second")
    }

    fun testSettingsThatCannotBe() {
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(json("B. Second")))
        assertTrue(RustWorkspace.hasTasks(workspace))
        // the dialog: paths stay inside the project, and the tasks stay where they are while there are any
        fun problem(tasks: String, hasTasks: Boolean = false): String? {
            val dialog = RustSettingsDialog(project, workspace.settings, hasTasks)
            try {
                dialog.fill(tasks, true, "algo_lib/tests")
                return dialog.problem()
            } finally {
                dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE)
            }
        }
        assertNull(problem("tasks"))
        assertNull(problem("problems/now"))
        assertNull(problem("tasks/", true))
        for (outside in listOf("C:/x", "/abs", "../x", "a/../../x", "", "a//b")) {
            assertEquals(outside, "A path inside the project, such as a/b", problem(outside))
        }
        assertEquals("There are tasks in tasks: archive them first", problem("problems", true))
        // the file: what cannot be is told and replaced by the default
        val properties = java.util.Properties()
        properties.setProperty("defaultDirectory", "C:\\tasks")
        properties.setProperty("archiveDirectory", "../archive")
        properties.setProperty("inputExtension", "in")
        properties.setProperty("answerExtension", ".out")
        properties.setProperty("templatesDirectory", "my\\templates\\")
        val read = net.egork.chelper.rust.RustSettings(properties)
        assertEquals(listOf("tasks", "my/templates", "archive", ".in", ".ans"),
            listOf(read.tasksDirectory, read.templatesDirectory, read.archiveDirectory, read.inputExtension, read.answerExtension))
        assertEquals(4, read.problems.size)
        assertTrue(read.problems[0], read.problems[0].startsWith("defaultDirectory is not a path inside the project"))
        assertTrue(net.egork.chelper.rust.RustSettings().problems.isEmpty())

        // saving keeps what the file holds besides the settings
        File(root, "chelper.properties").appendText("somebodyElses=kept\n")
        val settings = workspace.settings
        settings.cargoArguments = "--locked"
        RustWorkspace.configure(project, settings)
        val saved = File(root, "chelper.properties").readText()
        assertTrue(saved, saved.contains("somebodyElses=kept") && saved.contains("cargoArguments=--locked"))
        // a change of the file made by hand is seen once the IDE sees the file change
        assertEquals("--locked", RustWorkspace.of(project)!!.settings.cargoArguments)
        val known = com.intellij.openapi.vfs.LocalFileSystem.getInstance().refreshAndFindFileByIoFile(File(root, "chelper.properties"))!!
        com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, false, false, known)
        assertEquals("--locked", RustWorkspace.of(project)!!.settings.cargoArguments)
        File(root, "chelper.properties").writeText(saved.replace("--locked", "--offline"))
        com.intellij.openapi.vfs.VfsUtil.markDirtyAndRefresh(false, false, false, known)
        assertEquals("--offline", RustWorkspace.of(project)!!.settings.cargoArguments)
    }

    fun testOrdinaryProjectIsNotAWorkspace() {
        File(root, "templates").deleteRecursively()
        File(root, "chelper.properties").delete()
        project.getService(RustWorkspace.Holder::class.java).forget()
        assertNull(RustWorkspace.of(project))
    }
}
