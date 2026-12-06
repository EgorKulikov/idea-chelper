package net.egork.chelper

import com.intellij.execution.RunManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import net.egork.chelper.rust.RustActions
import net.egork.chelper.rust.RustSupport
import net.egork.chelper.rust.RustTaskConfiguration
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
        val tester = File(task, "src/tester.rs").readText()
        assertTrue(tester, tester.contains("./b_second") && tester.contains("3000") && !tester.contains('$'))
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

        RustTasks.archive(workspace, "b_second", RustTasks.Archive.SOLUTION_AND_TESTS)
        assertFalse(File(root, "tasks/b_second").exists())
        assertEquals("2\n1 2\n3 4\n", File(root, "algo_lib/tests/b_second/1.in").readText())
        val test = File(root, "algo_lib/tests/b_second.rs").readText()
        assertTrue(test, test.startsWith("#![allow(unexpected_cfgs)]\n") && test.contains("mod tester {")
            && test.endsWith("#[test]\nfn b_second() {\n    assert!(tester::run_tests());\n}\n"))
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
        } finally {
            dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE)
        }
    }

    fun testOrdinaryProjectIsNotAWorkspace() {
        File(root, "templates").deleteRecursively()
        project.getService(RustWorkspace.Holder::class.java).forget()
        assertNull(RustWorkspace.of(project))
    }
}
