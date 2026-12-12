package net.egork.chelper

import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import net.egork.chelper.rust.Language
import net.egork.chelper.rust.RustActions
import net.egork.chelper.rust.RustSettings
import net.egork.chelper.rust.RustTaskSettings
import net.egork.chelper.rust.RustTasks
import net.egork.chelper.rust.RustWorkspace
import java.io.File

/**
 * What an archive keeps of a task and what it refuses, what Restore Task brings back, and how the part of
 * an interactor comes and goes. The Visual Studio Code extension follows the same rules, to the letter of
 * the messages: a change here is a change there.
 */
class ArchiveRulesTest : JavaCodeInsightFixtureTestCase() {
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

    /** The task of another name, of the same contest. */
    private fun named(name: String) = task.replace("A. Sum", name).replace("problem/A", "problem/" + name.replace(Regex("[^A-Za-z]"), ""))

    private val test: String get() = "${javaClass.simpleName}.$name"

    private fun workspace(language: Language): RustWorkspace {
        RustActions.configure(project, RustSettings(language = language), true)
        return RustWorkspace.of(project)!!
    }

    private fun refused(what: String, action: () -> Unit): String = try {
        action()
        fail(what)
        ""
    } catch (e: java.io.IOException) {
        e.message!!
    }

    /** The folder of the contest in the archive, and how a message names it. */
    private fun folder(): File = File(root, "archive").walkTopDown()
        .first { it.isFile && it.name.endsWith(".json") && it.parentFile.name.matches(Regex("\\d{4}\\.\\d{2}\\.\\d{2} - .*")) }.parentFile

    private fun shown(file: File): String = file.relativeTo(root).path.replace('\\', '/')

    private fun files(directory: File): List<String> = directory.list()!!.sorted()

    /** The files under a directory, however deep, by their paths from it. */
    private fun tree(directory: File): List<String> = directory.walkTopDown().filter { it.isFile }
        .map { it.relativeTo(directory).path.replace('\\', '/') }.sorted().toList()

    private fun listed(description: File): String? = RustTasks.parse(description.readText()).get("files")?.toString()

    /**
     * E1 and E3 for a task whose sources are the files of its directory: the solution and the description
     * next to each other, everything else under its path in the directory of the task, byte for byte, and
     * back where it was.
     */
    fun testEveryFileOfATaskIsArchivedUnderItsPath() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        val directory = File(root, "tasks/a_sum")
        // a source that is not UTF-8 is archived as it is
        val main = File(directory, "main.py").readBytes() + "# caf".toByteArray() + byteArrayOf(-23, 13, 10)
        File(directory, "main.py").writeBytes(main)
        File(directory, "helper.py").writeText("def help():\r\n    pass\r\n")
        File(directory, "helper.h").writeBytes(byteArrayOf(0, 13, 10, -1))
        File(directory, "notes").mkdirs()
        File(directory, "notes/readme.txt").writeText("kept\n")
        File(directory, "judge/tools").mkdirs()
        File(directory, "judge/tools/judge.py").writeText("import sys\n")
        // what a build or a run leaves is no part of the task
        for (left in listOf("__pycache__/main.pyc", "build/x.o", "target/y", ".git/config", "judge/__pycache__/judge.pyc",
            "tests/1.out")) {
            File(directory, left).parentFile.mkdirs()
            File(directory, left).writeText("left\n")
        }
        File(directory, "empty").mkdirs()
        RustTaskSettings.createPart(workspace, "a_sum", "checker")
        val checker = File(directory, "checker.py").readText()

        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertFalse(directory.exists())
        val archive = folder()
        assertEquals(listOf("a_sum", "a_sum.json", "a_sum.py"), files(archive))
        assertEquals(listOf("checker.py", "helper.h", "helper.py", "judge/tools/judge.py", "notes/readme.txt"), tree(File(archive, "a_sum")))
        assertNull("the files are found, not listed", listed(File(archive, "a_sum.json")))
        assertTrue(main.contentEquals(File(archive, "a_sum.py").readBytes()))
        assertEquals("def help():\r\n    pass\r\n", File(archive, "a_sum/helper.py").readText())
        assertTrue(byteArrayOf(0, 13, 10, -1).contentEquals(File(archive, "a_sum/helper.h").readBytes()))

        // what restore makes itself is not written over by what the directory of the archive has
        File(archive, "a_sum/main.py").writeText("# not the solution\n")
        File(archive, "a_sum/task.json").writeText("not a description\n")
        File(archive, "a_sum/tests").mkdirs()
        File(archive, "a_sum/tests/1.in").writeText("not the test\n")
        File(archive, "a_sum/tests/more.txt").writeText("more\n")
        val restored = RustTasks.restore(workspace, File(archive, "a_sum.py").toPath())
        assertEquals(emptyList<String>(), restored.notices)
        assertEquals(listOf("checker.py", "helper.h", "helper.py", "judge/tools/judge.py", "main.py", "notes/readme.txt", "task.json",
            "tests/1.ans", "tests/1.in", "tests/more.txt"), tree(directory))
        assertTrue(main.contentEquals(File(directory, "main.py").readBytes()))
        assertEquals("def help():\r\n    pass\r\n", File(directory, "helper.py").readText())
        assertTrue(byteArrayOf(0, 13, 10, -1).contentEquals(File(directory, "helper.h").readBytes()))
        assertEquals(checker, File(directory, "checker.py").readText())
        assertEquals("2\n1 2\n-3 4\n", File(directory, "tests/1.in").readText())
        assertEquals("A. Sum", RustTaskSettings.read(workspace, "a_sum").name)
        assertFalse(File(directory, "task.json").readText().contains("\"files\""))

        // a task with nothing but its solution has no directory in the archive, and the one it had goes
        for (gone in listOf("checker.py", "helper.h", "helper.py", "judge", "notes", "tests/more.txt")) {
            File(directory, gone).deleteRecursively()
        }
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertEquals(listOf("a_sum.json", "a_sum.py"), files(archive))
    }

    /**
     * E1 and E3 for a Rust task: the files of its crate under their paths, modules, parts and others alike,
     * two of one name in different directories among them; its manifest and its build script only when
     * they are not what the templates give.
     */
    fun testFilesOfARustTask() {
        val workspace = workspace(Language.RUST)
        RustTasks.create(workspace, RustTasks.parse(task))
        val directory = File(root, "tasks/a_sum")
        val main = File(directory, "src/main.rs")
        main.writeText("mod helper;\n" + main.readText())
        File(directory, "src/helper.rs").writeText("pub fn help() {}\n")
        File(directory, "src/extra.rs").writeText("// declared nowhere\r\n")
        // where the tester is a program, a tester.rs is a file like any other
        File(directory, "src/tester.rs").writeText("// mine\n")
        File(directory, "src/data.txt").writeText("of src\n")
        File(directory, "data.txt").writeText("of the task\n")
        File(directory, "notes.txt").writeText("notes\n")
        // a file of src and a part of one name, which were one name of the archive once
        RustTaskSettings.createPart(workspace, "a_sum", "checker")
        File(directory, "src/checker.rs").writeText("// declared nowhere\n")
        File(directory, "target/debug").mkdirs()
        File(directory, "target/debug/a_sum").writeText("built\n")
        // the manifest and the build script as the templates give them, the ends of the lines and of the file apart
        val manifest = File(directory, "Cargo.toml")
        val script = File(directory, "build.rs")
        manifest.writeText(manifest.readText().replace("\n", "\r\n") + "\r\n\r\n")
        script.writeText(script.readText().trimEnd('\n'))
        val solution = main.readText()

        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        val archive = folder()
        assertEquals(listOf("a_sum", "a_sum.json", "a_sum.rs"), files(archive))
        assertEquals(listOf("data.txt", "notes.txt", "src/bin/a_sum_checker.rs", "src/checker.rs", "src/data.txt", "src/extra.rs",
            "src/helper.rs", "src/tester.rs"), tree(File(archive, "a_sum")))
        assertNull(listed(File(archive, "a_sum.json")))
        assertEquals(solution, File(archive, "a_sum.rs").readText())
        assertEquals("// declared nowhere\r\n", File(archive, "a_sum/src/extra.rs").readText())

        RustTasks.restore(workspace, File(archive, "a_sum.rs").toPath())
        assertEquals(listOf("Cargo.toml", "build.rs", "data.txt", "notes.txt", "src/bin/a_sum_checker.rs", "src/checker.rs", "src/data.txt",
            "src/extra.rs", "src/helper.rs", "src/main.rs", "src/tester.rs", "task.json", "tests/1.ans", "tests/1.in"), tree(directory))
        assertEquals(solution, main.readText())
        assertEquals("of the task\n", File(directory, "data.txt").readText())
        assertEquals("of src\n", File(directory, "src/data.txt").readText())
        assertEquals("// mine\n", File(directory, "src/tester.rs").readText())
        assertTrue("the manifest of the templates", manifest.readText().contains("name = \"a_sum\"") && !manifest.readText().contains("\r"))
        assertTrue(File(root, "Cargo.toml").readText().contains("\"tasks/a_sum\","))

        // E2: archived again over its own archive, which replaces it: what the task has no more is not there.
        // A manifest and a build script that were changed are the task's own, archived and used again.
        File(directory, "notes.txt").delete()
        manifest.appendText("\n[features]\nmine = []\n")
        script.writeText("fn main() {\n    // mine\n}\n")
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertEquals(listOf("Cargo.toml", "build.rs", "data.txt", "src/bin/a_sum_checker.rs", "src/checker.rs", "src/data.txt", "src/extra.rs",
            "src/helper.rs", "src/tester.rs"), tree(File(archive, "a_sum")))
        RustTasks.restore(workspace, File(archive, "a_sum.rs").toPath())
        assertTrue(manifest.readText(), manifest.readText().endsWith("\n[features]\nmine = []\n"))
        assertEquals("fn main() {\n    // mine\n}\n", script.readText())
        assertFalse(File(directory, "notes.txt").exists())
    }

    private val earlier = """{"name": "A. Sum", "group": "Codeforces - Probe Round", "url": "https://codeforces.com/contest/1/problem/A",
        "interactive": false, "timeLimit": 1000, "tests": [{"name": "1", "input": "1\n", "output": "1\n"}],
        "testType": "single", "input": {"type": "stdin"}, "output": {"type": "stdout"}, "date": "2026-01-01",
        "files": ["notes.txt", "src/data.txt", "src/../../evil.rs", "src/bin/x.rs", "src/", "src/..", "bin/x.rs", "src\\x.rs", 7]}"""

    /**
     * E3 and E2 for an archive of an earlier version, which had the files of a task next to its solution
     * under the name of the task: it is restored as it was, and archiving the task again takes those files away.
     */
    fun testAnArchiveOfAnEarlierVersion() {
        val workspace = workspace(Language.RUST)
        val archive = File(root, "archive/2026/01/2026.01.01 - Codeforces - Probe Round")
        archive.mkdirs()
        File(archive, "a_sum.rs").writeText("mod helper;\nfn main() {}\n")
        File(archive, "a_sum.json").writeText(earlier)
        File(archive, "a_sum_helper.rs").writeText("pub fn help() {}\n")
        File(archive, "a_sum_checker.rs").writeText("// the checker\nfn main() {}\n")
        File(archive, "a_sum_notes.txt").writeText("notes\n")
        File(archive, "a_sum_data.txt").writeText("of src\n")
        File(archive, "a_sum_evil.rs").writeText("// evil\n")
        File(archive, "a_sum_x.rs").writeText("// x\n")
        File(archive, "b_other.rs").writeText("fn main() {}\n")

        // a part of a task is not a task
        assertEquals("it is the checker of the task a_sum: restore a_sum.rs",
            refused("a part as a task") { RustTasks.restore(workspace, File(archive, "a_sum_checker.rs").toPath()) })
        assertEquals("it is the helper of the task a_sum: restore a_sum.rs",
            refused("a module as a task") { RustTasks.restore(workspace, File(archive, "a_sum_helper.rs").toPath()) })

        val restored = RustTasks.restore(workspace, File(archive, "a_sum.rs").toPath())
        assertTrue(restored.described)
        val directory = File(root, "tasks/a_sum")
        // a name of the list is a name, or src/<a name>: nothing else is followed
        assertEquals(listOf("Cargo.toml", "build.rs", "notes.txt", "src/bin/a_sum_checker.rs", "src/data.txt", "src/helper.rs", "src/main.rs",
            "task.json", "tests/1.ans", "tests/1.in"), tree(directory))
        assertFalse(File(root, "tasks/evil.rs").exists() || File(root, "evil.rs").exists())
        assertFalse(File(directory, "task.json").readText().contains("\"files\""))

        // archived again, the task is in the archive as archives are made now, and has no files next to its solution
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertEquals(listOf("a_sum", "a_sum.json", "a_sum.rs", "a_sum_evil.rs", "a_sum_x.rs", "b_other.rs"), files(archive))
        assertEquals(listOf("notes.txt", "src/bin/a_sum_checker.rs", "src/data.txt", "src/helper.rs"), tree(File(archive, "a_sum")))
        assertNull(listed(File(archive, "a_sum.json")))
        assertEquals("a_sum", RustTasks.restore(workspace, File(archive, "a_sum.rs").toPath()).task)
        assertEquals(listOf("Cargo.toml", "build.rs", "notes.txt", "src/bin/a_sum_checker.rs", "src/data.txt", "src/helper.rs", "src/main.rs",
            "task.json", "tests/1.ans", "tests/1.in"), tree(directory))
    }

    /**
     * E4, and what is left of B2: a task is not archived under a name the folder has as a file of another,
     * the way earlier versions named them. Nothing else of two tasks can be one name of the archive.
     */
    fun testNamesInTheFolderOfAContest() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        val directory = File(root, "tasks/a_sum")
        // files that were the names of other tasks in the folder once: b.txt was a_sum_b.txt, c.py a_sum_c.py
        File(directory, "b.txt").writeText("mine\n")
        File(directory, "c.py").writeText("# a file of a_sum\n")
        assertEquals("a_sum_b", RustTasks.create(workspace, RustTasks.parse(named("A. Sum B"))).task)
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum_b", RustTasks.Archive.SOLUTION))
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        val archive = folder()
        assertEquals(listOf("a_sum", "a_sum.json", "a_sum.py", "a_sum_b.json", "a_sum_b.py"), files(archive))
        assertEquals(listOf("b.txt", "c.py"), tree(File(archive, "a_sum")))

        // a_sum_c.py with no description of its own, next to the description of a_sum: a file of a_sum
        File(archive, "a_sum_c.py").writeText("# a file of a_sum, of an earlier version\n")
        assertEquals("a_sum_c", RustTasks.create(workspace, RustTasks.parse(named("A. Sum C"))).task)
        for (mode in listOf(RustTasks.Archive.SOLUTION, RustTasks.Archive.SOLUTION_AND_TESTS)) {
            assertEquals("the archive ${shown(archive)} has a_sum_c.py as a file of the task a_sum: rename this task",
                refused("a task with the name of a file") { RustTasks.archive(workspace, "a_sum_c", mode) })
        }
        assertEquals("# a file of a_sum, of an earlier version\n", File(archive, "a_sum_c.py").readText())
        assertTrue(workspace.hasTask("a_sum_c"))
        // with a description of its own it is the task, archived before
        File(archive, "a_sum_c.json").writeText("{}\n")
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum_c", RustTasks.Archive.SOLUTION))
        assertFalse("the solution of the task now", File(archive, "a_sum_c.py").readText().contains("earlier version"))
    }

    /**
     * A task whose name is the name of another with the name of a part after it is a task of its own: it
     * is restored, and archiving the other again does not take it for a file of that one (E2).
     */
    fun testATaskThatIsNamedAsThePartOfAnotherIsItsOwn() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        RustTaskSettings.createPart(workspace, "a_sum", "checker")
        assertEquals("a_sum_checker", RustTasks.create(workspace, RustTasks.parse(named("A. Sum Checker"))).task)
        File(root, "tasks/a_sum_checker/main.py").appendText("# the task a_sum_checker\n")
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum_checker", RustTasks.Archive.SOLUTION))
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        val archive = folder()
        assertEquals(listOf("a_sum", "a_sum.json", "a_sum.py", "a_sum_checker.json", "a_sum_checker.py"), files(archive))
        assertEquals("a_sum", RustTasks.restore(workspace, File(archive, "a_sum.py").toPath()).task)
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertEquals(listOf("a_sum", "a_sum.json", "a_sum.py", "a_sum_checker.json", "a_sum_checker.py"), files(archive))
        assertTrue(File(archive, "a_sum_checker.py").readText().endsWith("# the task a_sum_checker\n"))
        assertEquals("a_sum_checker", RustTasks.restore(workspace, File(archive, "a_sum_checker.py").toPath()).task)
        // without a description of its own it is what an earlier version made of the checker of a_sum
        RustTasks.archive(workspace, "a_sum_checker", RustTasks.Archive.DELETE)
        File(archive, "a_sum_checker.json").delete()
        assertEquals("it is the checker of the task a_sum: restore a_sum.py",
            refused("a file with no description") { RustTasks.restore(workspace, File(archive, "a_sum_checker.py").toPath()) })
    }

    /**
     * E2: only what a build or a run leaves is left out of an archive, and only where it leaves it. A file
     * of the user that is called the same elsewhere is kept, and so is what the directory of the tests has
     * that is no test. Restored, each is where it was.
     *
     * @param kept where the task is kept as a test as well, if it is
     */
    private fun onlyWhatIsLeftIsLeftOut(workspace: RustWorkspace, mode: RustTasks.Archive, kept: File?) {
        RustTasks.create(workspace, RustTasks.parse(task))
        val directory = File(root, "tasks/a_sum")
        val before = tree(directory)
        // files of the user that are called as what a run or a build leaves, where neither leaves anything
        val mine = listOf("data/1.out", "expected.out", "judge/expected.out", "judge/target/keep.txt", "x/.git/keep.txt", "x/build/keep.txt",
            // and what the directory of the tests has that is no test: a file the tests read, a directory, an answer to nothing
            // and a `.out` that is the output of no test: a run writes one for a test it has, and no other
            "tests/5.ans", "tests/fixtures/graph.json", "tests/fixtures/old.out", "tests/notes.txt", "tests/other.out", "tests/.out")
        for (file in mine) {
            File(directory, file).parentFile.mkdirs()
            File(directory, file).writeText("$file\n")
        }
        // what a build and a run do leave
        for (left in listOf(".git/config", "build/x.o", "target/debug/a_sum", "tests/1.out", "x/__pycache__/tool.pyc")) {
            File(directory, left).parentFile.mkdirs()
            File(directory, left).writeText("left\n")
        }
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", mode))
        assertFalse(directory.exists())
        val archive = folder()
        assertEquals(mine.sorted(), tree(File(archive, "a_sum")))
        if (kept != null) {
            assertEquals((before + mine).sorted(), tree(kept))
        }
        RustTasks.restore(workspace, File(archive, "a_sum" + workspace.sourceExtension).toPath())
        assertEquals((before + mine).sorted(), tree(directory))
        for (file in mine) {
            assertEquals(file, "$file\n", File(directory, file).readText())
        }
    }

    fun testOnlyWhatABuildOrARunLeavesIsLeftOut() {
        // a Python task is kept as a test as it is, with all that is of it
        onlyWhatIsLeftIsLeftOut(testing(Language.PYTHON, "library_tests"), RustTasks.Archive.SOLUTION_AND_TESTS, File(root, "library_tests/a_sum"))
    }

    fun testOnlyWhatABuildOrARunLeavesIsLeftOutOfARustTask() {
        onlyWhatIsLeftIsLeftOut(workspace(Language.RUST), RustTasks.Archive.SOLUTION, null)
    }

    /**
     * The archived description keeps the tests as text, and the files of the tests are deleted with the
     * task: a test that is no UTF-8 text is not archived as something else. The archive is refused, the
     * file is named, and nothing is deleted.
     */
    fun testATestThatIsNoTextIsNotArchivedAsSomethingElse() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        val directory = File(root, "tasks/a_sum")
        // a byte order mark is text, and is archived as it is
        File(directory, "tests/1.in").writeText("\uFEFF1\n")
        val before = tree(directory)
        val bytes = byteArrayOf(0x31, -1, -2, 0x0a)
        for (stored in listOf("2.in", "1.ans")) {
            val file = File(directory, "tests/$stored")
            val text = if (file.exists()) file.readBytes() else null
            file.writeBytes(bytes)
            assertEquals("tasks/a_sum/tests/$stored is not UTF-8 text, and the archive keeps the tests as text: make it text, or delete the test",
                refused(stored) { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION) })
            assertTrue("nothing is deleted", bytes.contentEquals(file.readBytes()))
            assertTrue("and nothing is archived", File(root, "archive").walkTopDown().none { it.isFile })
            if (text == null) {
                file.delete()
            } else {
                file.writeBytes(text)
            }
            assertEquals(before, tree(directory))
        }
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        val described = RustTasks.parse(File(folder(), "a_sum.json").readText())
        assertEquals("\uFEFF1\n", described.getAsJsonArray("tests").get(0).asJsonObject.get("input").asString)
    }

    /**
     * The name of a contest is what the page of a judge says, and it becomes the name of a folder: what
     * cannot be in one is replaced, and it is cut. The rule of the extension, contestFolderName of tasks.ts.
     */
    fun testTheNameOfAContestAsTheNameOfAFolder() {
        val face = "\uD83D\uDE00"
        assertEquals("Codeforces Round 1", RustTasks.contestFolderName("Codeforces - Codeforces Round 1"))
        assertEquals("A_B_C_ _what__ _x_y__", RustTasks.contestFolderName("A/B\\C: \"what?\" <x|y>*"))
        assertEquals("Round_1_____end", RustTasks.contestFolderName("Round\t1\r\n\u0000\u001f\u007fend"))
        assertEquals("Round 1", RustTasks.contestFolderName("Round 1. . "))
        assertEquals("", RustTasks.contestFolderName("..."))
        assertEquals("x".repeat(120), RustTasks.contestFolderName("x".repeat(120)))
        assertEquals("x".repeat(120), RustTasks.contestFolderName("x".repeat(500)))
        // not half of a character, and no dot or space where it was cut
        assertEquals("x".repeat(119), RustTasks.contestFolderName("x".repeat(119) + face))
        assertEquals("x".repeat(118) + face, RustTasks.contestFolderName("x".repeat(118) + face + "!"))
        assertEquals("x".repeat(117), RustTasks.contestFolderName("x".repeat(117) + ". .y"))

        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task.replace("Codeforces - Probe Round", "A: B\\n" + "x".repeat(200))))
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertEquals("A_ B_" + "x".repeat(115), folder().name.substringAfter(" - "))
    }

    /** E5: a task kept as a test is copied whole, however deep its files are, less what a build or a run left. */
    fun testATaskKeptAsATestIsCopiedWhole() {
        val workspace = testing(Language.PYTHON, "library_tests")
        RustTasks.create(workspace, RustTasks.parse(task))
        val directory = File(root, "tasks/a_sum")
        File(directory, "judge/tools").mkdirs()
        File(directory, "judge/tools/judge.py").writeText("import sys\n")
        File(directory, "tests/big").mkdirs()
        File(directory, "tests/big/1.in").writeText("1\n")
        for (left in listOf("__pycache__/main.pyc", "judge/__pycache__/judge.pyc", "tests/1.out", "build/x")) {
            File(directory, left).parentFile.mkdirs()
            File(directory, left).writeText("left\n")
        }
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS))
        assertEquals(listOf("judge/tools/judge.py", "main.py", "task.json", "tests/1.ans", "tests/1.in", "tests/big/1.in"),
            tree(File(root, "library_tests/a_sum")))
        // and the archive has what is no test of it, what is in a directory of the tests too
        assertEquals(listOf("judge/tools/judge.py", "tests/big/1.in"), tree(File(folder(), "a_sum")))
    }

    /** E7: the name of a package of the workspace that is no task, or of one the tasks depend on, is no name of a task. */
    fun testATaskIsNotCalledAsAPackageOfTheWorkspaceIs() {
        val workspace = workspace(Language.RUST)
        val template = File(root, "templates/Cargo.toml")
        assertTrue(template.readText().contains("[dependencies]\n"))
        template.writeText(template.readText().replace("[dependencies]\n", "[dependencies]\n\"serde\" = \"1\" # a comment\n# gone = \"1\"\n") +
            "\n[dev-dependencies.proptest]\nversion = \"1\"\n")
        val packages = RustTasks.packageNames(workspace)
        assertTrue(packages.toString(), packages.containsAll(listOf("main", "tester", "algo_lib", "rand", "serde", "proptest", "rust_competitive_helper_util")))
        assertFalse(packages.toString(), listOf("version", "a_sum", "tasks", "local", "default", "gone", "name").any { it in packages })
        assertEquals("a_sum", RustTasks.create(workspace, RustTasks.parse(task)).task)
        assertFalse(RustTasks.packageNames(workspace).contains("a_sum"))
        for (name in listOf("Main", "Tester", "algo_lib", "Rand", "Serde", "Proptest")) {
            assertEquals(RustTasks.taskName(name) + "_2", RustTasks.create(workspace, RustTasks.parse(named(name))).task)
        }
        assertEquals("the same task again is the task that is there", "main_2", RustTasks.create(workspace, RustTasks.parse(named("Main"))).task)
        val archive = File(root, "archive/2026/01/2026.01.01 - Somewhere")
        archive.mkdirs()
        val manifest = File(root, "Cargo.toml").readText()
        for (name in listOf("main", "tester", "algo_lib", "rand", "serde", "proptest")) {
            File(archive, "$name.rs").writeText("fn main() {}\n")
            assertEquals("a task cannot be called $name in this project: it is the name of a package of the workspace",
                refused("a task called as a package is") { RustTasks.restore(workspace, File(archive, "$name.rs").toPath()) })
            assertFalse(File(root, "tasks/$name").exists())
        }
        assertEquals(manifest, File(root, "Cargo.toml").readText())
    }

    /** E8: saving the tests of Edit Tests removes only tests the dialog was opened with. */
    fun testATestThatCameWhileTheTestsWereEditedStays() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        val tests = File(root, "tasks/a_sum/tests")
        val opened = RustTaskSettings.readTests(workspace, "a_sum")
        assertEquals(listOf("1"), opened.map { it.name })
        // while the dialog is up, a stress run keeps a test, and a test is added by hand
        File(tests, "_1.in").writeText("kept\n")
        File(tests, "_1.ans").writeText("kept\n")
        File(tests, "2.in").writeText("by hand\n")
        val description = RustTasks.load(workspace, "a_sum")!!
        description.add("disabledTests", com.google.gson.JsonArray().also { it.add("_1") })
        RustTasks.save(workspace, "a_sum", description)
        // the first test is removed in the dialog and a new one added
        RustTaskSettings.writeTests(workspace, "a_sum", listOf(RustTaskSettings.TestData("new\n", "new\n", true)), opened.mapNotNull { it.name })
        assertEquals(listOf("2.in", "3.ans", "3.in", "_1.ans", "_1.in"), files(tests))
        assertEquals("new\n", File(tests, "3.in").readText())
        assertEquals("kept\n", File(tests, "_1.in").readText())
        assertEquals("by hand\n", File(tests, "2.in").readText())
        assertEquals("the one that stays is switched off still", listOf("_1"), RustTaskSettings.disabledTests(workspace, "a_sum"))
        // a save that is not of a dialog replaces the tests, as it did
        RustTaskSettings.writeTests(workspace, "a_sum", emptyList())
        assertEquals(emptyList<String>(), files(tests))
    }

    /**
     * B4: a task whose directory cannot be deleted is archived, and that is told; what is left of it is
     * not taken for a task by New Task and Restore Task.
     */
    fun testATaskWhoseDirectoryCannotBeDeletedIsArchived() {
        val workspace = workspace(Language.RUST)
        RustTasks.create(workspace, RustTasks.parse(task))
        // a directory nothing can be deleted from, where the machine has such
        val locked = File(root, "tasks/a_sum/locked")
        locked.mkdirs()
        File(locked, "file.txt").writeText("stays\n")
        locked.setWritable(false, false)
        try {
            val stays = try {
                java.nio.file.Files.delete(File(locked, "file.txt").toPath())
                false
            } catch (e: java.io.IOException) {
                true
            }
            if (missing(test, if (stays) null else "a directory cannot be closed to deleting here", true)) {
                return
            }
            val problems = RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION)
            assertEquals(problems.toString(), 1, problems.size)
            assertTrue(problems[0], problems[0].startsWith("the task was archived, but its directory could not be deleted: ") &&
                problems[0].endsWith("; delete tasks/a_sum yourself"))
            assertTrue(File(folder(), "a_sum.rs").isFile && File(folder(), "a_sum.json").isFile)
            assertFalse(File(root, "Cargo.toml").readText().contains("tasks/a_sum"))
            assertTrue(File(locked, "file.txt").isFile)

            assertEquals("there is a directory tasks/a_sum left of a task that was archived: delete it",
                refused("a task over what is left") { RustTasks.create(workspace, RustTasks.parse(task)) })
            assertEquals("there is a directory tasks/a_sum left of a task that was archived: delete it",
                refused("a restored task over what is left") { RustTasks.restore(workspace, File(folder(), "a_sum.rs").toPath()) })
            assertFalse(File(root, "Cargo.toml").readText().contains("tasks/a_sum"))
        } finally {
            locked.setWritable(true, false)
        }
        File(root, "tasks/a_sum").deleteRecursively()
        assertEquals("a_sum", RustTasks.restore(workspace, File(folder(), "a_sum.rs").toPath()).task)
    }

    /** B4 and B5: the order of an archive, and the line of the manifest that names the task, however it is written. */
    fun testTheWorkspaceForgetsATaskHoweverItsLineIsWritten() {
        val workspace = workspace(Language.RUST)
        RustTasks.create(workspace, RustTasks.parse(task))
        val manifest = File(root, "Cargo.toml")
        manifest.writeText(manifest.readText().replace("    \"tasks/a_sum\",\n", "  \"tasks/a_sum\" , # the first\n"))
        assertTrue(manifest.readText().contains("# the first"))
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertFalse(manifest.readText(), manifest.readText().contains("a_sum"))
        assertTrue(manifest.readText(), manifest.readText().contains("    \"algo_lib\",\n"))
    }

    /** B6: a part is untouched if its lines are the lines of its template, the ends of the lines and of the file apart. */
    fun testWhatAnUntouchedPartIs() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        val part = RustTaskSettings.createPart(workspace, "a_sum", "checker").toFile()
        val template = part.readText()
        assertTrue(template, template.lines().count { it.startsWith("    ") } > 0 && template.contains("a_sum"))
        assertTrue(RustTaskSettings.isUntouched(workspace, "a_sum", "checker"))
        // carriage returns, spaces and tabs at the ends of lines, blank lines at the end of the file
        part.writeText(template.trimEnd('\n').replace("\n", " \t\r\n") + "  \r\n\r\n \t\n\n")
        assertTrue(RustTaskSettings.isUntouched(workspace, "a_sum", "checker"))
        part.writeText(template.trimEnd('\n'))
        assertTrue(RustTaskSettings.isUntouched(workspace, "a_sum", "checker"))
        // indentation counts
        part.writeText(template.replaceFirst("\n    ", "\n  "))
        assertFalse(RustTaskSettings.isUntouched(workspace, "a_sum", "checker"))
        part.writeText(template.replaceFirst("\n    ", "\n\t"))
        assertFalse(RustTaskSettings.isUntouched(workspace, "a_sum", "checker"))
        // and so does the whitespace inside a line, and a blank line that is not at the end
        val spaced = template.lines().first { it.trim().contains(' ') }
        part.writeText(template.replaceFirst(spaced, spaced.trim().replaceFirst(" ", "  ").prependIndent(spaced.takeWhile { it == ' ' })))
        assertFalse(RustTaskSettings.isUntouched(workspace, "a_sum", "checker"))
        part.writeText(template.replaceFirst("\n", "\n\n"))
        assertFalse(RustTaskSettings.isUntouched(workspace, "a_sum", "checker"))
        part.writeText("\n" + template)
        assertFalse(RustTaskSettings.isUntouched(workspace, "a_sum", "checker"))
        // what the template gives now: a template that was changed since is not what the part is
        part.writeText(template)
        val file = File(root, "templates/parts/checker.py")
        file.appendText("# changed\n")
        assertFalse(RustTaskSettings.isUntouched(workspace, "a_sum", "checker"))
    }

    /** B7: a part that was made for an interaction the description could then not be saved with goes again. */
    fun testThePartOfAnInteractionThatCouldNotBeSavedGoesAgain() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        val description = File(root, "tasks/a_sum/task.json")
        val before = description.readText()
        description.setWritable(false, false)
        try {
            val closed = try {
                java.nio.file.Files.writeString(description.toPath(), before)
                false
            } catch (e: java.io.IOException) {
                true
            }
            if (missing(test, if (closed) null else "a file cannot be closed to writing here", true)) {
                return
            }
            refused("a description that cannot be saved") {
                RustTaskSettings.setInteraction(workspace, "a_sum", RustTaskSettings.Interaction.CUSTOM, "")
            }
            assertFalse("the part that was just made", File(root, "tasks/a_sum/interactor.py").exists())
            assertEquals(before, description.readText())
            // a part that was there before is the task's, and stays
            RustTaskSettings.createPart(workspace, "a_sum", "run_twice")
            refused("a description that cannot be saved") {
                RustTaskSettings.setInteraction(workspace, "a_sum", RustTaskSettings.Interaction.RUN_TWICE, "")
            }
            assertTrue(File(root, "tasks/a_sum/run_twice.py").isFile)
        } finally {
            description.setWritable(true, false)
        }
        assertEquals(emptyList<String>(), RustTaskSettings.setInteraction(workspace, "a_sum", RustTaskSettings.Interaction.CUSTOM, ""))
        assertTrue(File(root, "tasks/a_sum/interactor.py").isFile)
        assertFalse("the part of the other way, as its template gave it", File(root, "tasks/a_sum/run_twice.py").exists())
    }

    /** B8: a restored task that runs a program says so. */
    fun testARestoredTaskThatRunsAProgramSaysSo() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task), RustTaskSettings.Interaction.EXTERNAL, "python3 judge.py {input}")
        File(root, "tasks/a_sum/judge.py").writeText("import sys\n")
        RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION)
        val restored = RustTasks.restore(workspace, File(folder(), "a_sum.py").toPath())
        assertEquals(listOf("the task runs a program of its own as its interactor: python3 judge.py {input}"), restored.notices)
        assertTrue(File(root, "tasks/a_sum/judge.py").isFile)
        assertEquals("python3 judge.py {input}", RustTaskSettings.read(workspace, "a_sum").externalInteractor)
    }

    /** A project that keeps tasks as tests, in the directory the starter of the language would have them in. */
    private fun testing(language: Language, tests: String): RustWorkspace {
        workspace(language)
        File(root, "chelper.properties").appendText("enableUnitTests=true\ntestDirectory=$tests\n")
        project.getService(RustWorkspace.Holder::class.java).forget()
        return RustWorkspace.of(project)!!.also { assertTrue(RustTasks.canArchiveWithTests(it)) }
    }

    /** Whether a file can be closed to reading here: not on Windows, and not for root. */
    private fun unreadable(file: File): Boolean {
        file.setReadable(false, false)
        return try {
            file.readBytes()
            file.setReadable(true, false)
            false
        } catch (e: java.io.IOException) {
            true
        }
    }

    private val already = "it cannot be archived with tests: there is a test called a_sum already. Archive it without them"

    /** D1: every name an archive with tests writes among the tests is looked for before anything is written. */
    fun testEveryNameAmongTheTestsIsChecked() {
        val workspace = testing(Language.RUST, "algo_lib/tests")
        RustTasks.create(workspace, RustTasks.parse(task))
        RustTaskSettings.createPart(workspace, "a_sum", "checker")
        val examples = File(root, "algo_lib/examples")
        examples.mkdirs()
        val taken = listOf(File(examples, "a_sum_checker.rs"), File(examples, "a_sum.rs"), File(root, "algo_lib/tests/a_sum"))
        for (file in taken) {
            file.writeText("// of somebody else\n")
            assertEquals(file.name, already, refused(file.name) { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS) })
            assertFalse("nothing is written", File(root, "archive").exists())
            assertEquals("// of somebody else\n", file.readText())
            file.delete()
            assertEquals(emptyList<String>(), taken.filter { it.exists() })
            assertTrue(File(root, "Cargo.toml").readText().contains("\"tasks/a_sum\","))
        }
        // the example of a part the task does not have is nothing it would write
        File(examples, "a_sum_interactor.rs").writeText("// of somebody else\n")
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS))
        assertEquals(listOf("a_sum.rs", "a_sum_checker.rs", "a_sum_interactor.rs"), files(examples))
    }

    /** D2: an archive with tests that fails once it has written among the tests takes that away again. */
    fun testAnArchiveThatFailsAmongTheTestsIsRolledBack() {
        val workspace = testing(Language.RUST, "algo_lib/tests")
        RustTasks.create(workspace, RustTasks.parse(task))
        RustTaskSettings.createPart(workspace, "a_sum", "checker")
        val manifest = File(root, "Cargo.toml")
        val listed = manifest.readText()
        val input = File(root, "tasks/a_sum/tests/1.in")
        // a test that cannot be copied: the example, the part and the description are written by then
        if (!missing("$test: a step among the tests that fails", if (unreadable(input)) null else "a file cannot be closed to reading here", true)) {
            try {
                refused("a test that cannot be read") { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS) }
            } finally {
                input.setReadable(true, false)
            }
            assertFalse(File(root, "algo_lib/tests/a_sum").exists())
            assertEquals("nothing of it among the examples", emptyList<String>(),
                (File(root, "algo_lib/examples").list() ?: emptyArray()).filter { it.startsWith("a_sum") })
            assertEquals(listed, manifest.readText())
            assertTrue(workspace.hasTask("a_sum") && File(root, "tasks/a_sum/src/bin/a_sum_checker.rs").isFile)
            // (a test that cannot be read is refused before anything is written, by now: nothing is in
            // the folder of the contest either; the step that fails later is the manifest, below)
        }
        // a manifest that cannot be rewritten: everything among the tests is written by then
        manifest.setWritable(false, false)
        val closed = try {
            java.nio.file.Files.writeString(manifest.toPath(), listed)
            false
        } catch (e: java.io.IOException) {
            true
        }
        if (!missing("$test: a manifest that cannot be rewritten", if (closed) null else "a file cannot be closed to writing here", true)) {
            try {
                refused("a manifest that cannot be written") { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS) }
            } finally {
                manifest.setWritable(true, false)
            }
            assertFalse(File(root, "algo_lib/tests/a_sum").exists())
            assertEquals(emptyList<String>(), File(root, "algo_lib/examples").list()!!.filter { it.startsWith("a_sum") })
            assertEquals(listed, manifest.readText())
            assertTrue(workspace.hasTask("a_sum"))
        }
        manifest.setWritable(true, false)
        // the task is as it was, and is archived again
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS))
        assertEquals(listOf("task.json", "tests"), files(File(root, "algo_lib/tests/a_sum")))
        assertEquals(listOf("a_sum.rs", "a_sum_checker.rs"), files(File(root, "algo_lib/examples")).filter { it.startsWith("a_sum") })
        assertFalse(manifest.readText().contains("tasks/a_sum"))
    }

    /** D2 where a task is kept as it is: what was copied of it goes again. */
    fun testAKeptTaskThatCannotBeCopiedWholeIsNotKept() {
        val workspace = testing(Language.PYTHON, "library_tests")
        RustTasks.create(workspace, RustTasks.parse(task))
        val input = File(root, "tasks/a_sum/tests/1.in")
        if (missing(test, if (unreadable(input)) null else "a file cannot be closed to reading here", true)) {
            return
        }
        try {
            refused("a test that cannot be read") { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS) }
        } finally {
            input.setReadable(true, false)
        }
        assertFalse(File(root, "library_tests/a_sum").exists())
        assertTrue(workspace.hasTask("a_sum"))
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS))
        assertEquals(listOf("main.py", "task.json", "tests"), files(File(root, "library_tests/a_sum")))
    }

    /** D4: a task the manifest lists and that has no directory is not there, and is not made over the line. */
    fun testATaskThatIsOnlyALineOfTheManifest() {
        val workspace = workspace(Language.RUST)
        val manifest = File(root, "Cargo.toml")
        manifest.writeText(manifest.readText().replace("members = [\n", "members = [\n    \"tasks/a_sum\",\n"))
        assertTrue(manifest.readText().contains("\"tasks/a_sum\","))
        val before = manifest.readText()
        assertEquals("Cargo.toml lists the task tasks/a_sum, which has no directory: remove that line",
            refused("a task over a line of the manifest") { RustTasks.create(workspace, RustTasks.parse(task)) })
        assertFalse(File(root, "tasks/a_sum").exists())
        assertEquals(before, manifest.readText())
        manifest.writeText(before.replace("    \"tasks/a_sum\",\n", ""))
        assertFalse(RustTasks.create(workspace, RustTasks.parse(task)).existed)
    }

    /** D5: Restore Task has the rule of New Task: where the parts are programs, the name of one is no name of a task. */
    fun testARestoredTaskIsNotCalledAsAPartIs() {
        val workspace = workspace(Language.RUST)
        val archive = File(root, "archive/2026/01/2026.01.01 - Somewhere")
        archive.mkdirs()
        File(archive, "x_checker.rs").writeText("fn main() {}\n")
        val manifest = File(root, "Cargo.toml").readText()
        assertEquals("a task cannot be called x_checker in this project: it is the name of the checker of a task x; rename the file",
            refused("a task called as a part is") { RustTasks.restore(workspace, File(archive, "x_checker.rs").toPath()) })
        assertFalse(File(root, "tasks/x_checker").exists())
        assertEquals(manifest, File(root, "Cargo.toml").readText())
        // as New Task has it, which gives such a name a number
        assertEquals("x_checker_2", RustTasks.create(workspace, RustTasks.parse(named("X Checker"))).task)
    }

    /** D6: a restored task that has arguments for cargo of its own says so, after what it says of its program. */
    fun testARestoredTaskWithArgumentsOfItsOwnSaysSo() {
        val workspace = workspace(Language.RUST)
        RustTasks.create(workspace, RustTasks.parse(task), RustTaskSettings.Interaction.EXTERNAL, "python3 judge.py {input}")
        val settings = RustTaskSettings.read(workspace, "a_sum")
        settings.cargoArguments = "--config build.rustc-wrapper=\"x\""
        assertEquals(emptyList<String>(), RustTaskSettings.write(workspace, "a_sum", settings))
        RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION)
        assertEquals(listOf("the task runs a program of its own as its interactor: python3 judge.py {input}",
            "the task has arguments for cargo of its own: --config build.rustc-wrapper=\"x\""),
            RustTasks.restore(workspace, File(folder(), "a_sum.rs").toPath()).notices)
        // blank ones are none
        val description = File(folder(), "a_sum.json")
        RustTasks.archive(workspace, "a_sum", RustTasks.Archive.DELETE)
        description.writeText(description.readText().replace("--config build.rustc-wrapper=\\\"x\\\"", "  ")
            .replace("python3 judge.py {input}", ""))
        assertTrue(description.readText(), description.readText().contains("\"cargoArguments\": \"  \""))
        assertEquals(emptyList<String>(), RustTasks.restore(workspace, File(folder(), "a_sum.rs").toPath()).notices)
    }

    /** D7: a name from outside is cut, and is not the name of a device of Windows. */
    fun testNamesFromOutside() {
        assertEquals("a".repeat(64), RustTasks.taskName("A".repeat(80)))
        assertEquals("ab_" + "c".repeat(61), RustTasks.taskName("ab " + "c".repeat(100)))
        for (device in listOf("con", "PRN", "Aux", "nul", "COM1", "com9", "lpt1", "LPT9")) {
            assertEquals("task_" + device.lowercase(), RustTasks.taskName(device))
        }
        // only the names themselves, as they are after the cut
        assertEquals("com10", RustTasks.taskName("COM10"))
        assertEquals("com0", RustTasks.taskName("com0"))
        assertEquals("con_", RustTasks.taskName("con."))
        assertEquals("console", RustTasks.taskName("Console"))
        assertEquals("a_con", RustTasks.taskName("A. Con"))
    }

    /** The stress set of a task that was archived meanwhile is not made: its directory does not come back. */
    fun testNoStressSetForATaskThatIsGone() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        RustTasks.archive(workspace, "a_sum", RustTasks.Archive.DELETE)
        assertEquals("there is no such task any more", refused("a part of no task") { RustTaskSettings.prepareStress(workspace, "a_sum") })
        assertFalse(File(root, "tasks/a_sum").exists())
    }

    /** What the folder of the contest has, by the paths from it, each with its text. */
    private fun content(folder: File): Map<String, String> = tree(folder).associateWith { File(folder, it).readText() }

    /**
     * An earlier archive of the task is replaced by the new one once that is written whole: every file
     * of it is replaced or gone, and nothing but the archive is in the folder.
     */
    fun testAnEarlierArchiveIsReplacedWhole() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        val directory = File(root, "tasks/a_sum")
        File(directory, "notes.txt").writeText("first\n")
        File(directory, "main.py").writeText("print(1)\n")
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        val archive = folder()
        assertEquals(listOf("a_sum.json", "a_sum.py", "a_sum/notes.txt"), tree(archive))
        RustTasks.restore(workspace, File(archive, "a_sum.py").toPath())
        File(directory, "notes.txt").delete()
        File(directory, "data.txt").writeText("second\n")
        File(directory, "main.py").writeText("print(2)\n")
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertEquals(listOf("a_sum.json", "a_sum.py", "a_sum/data.txt"), tree(archive))
        assertEquals("print(2)\n", File(archive, "a_sum.py").readText())
        assertEquals(listOf("a_sum", "a_sum.json", "a_sum.py"), files(archive))
        // one with no other files has no directory there, and the one of the earlier archive goes
        RustTasks.restore(workspace, File(archive, "a_sum.py").toPath())
        File(directory, "data.txt").delete()
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertEquals(listOf("a_sum.json", "a_sum.py"), files(archive))
    }

    /**
     * A file of the task that cannot be copied: the archive fails, and the earlier archive of the task is
     * as it was, with nothing of the one that failed next to it.
     */
    fun testAnArchiveThatFailsLeavesTheEarlierOne() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        val directory = File(root, "tasks/a_sum")
        File(directory, "notes.txt").writeText("first\n")
        File(directory, "main.py").writeText("print(1)\n")
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        val archive = folder()
        val earlier = content(archive)
        RustTasks.restore(workspace, File(archive, "a_sum.py").toPath())
        File(directory, "main.py").writeText("print(2)\n")
        File(directory, "a.txt").writeText("copied before the one that fails\n")
        val closed = File(directory, "closed.txt")
        closed.writeText("not to be read\n")
        if (missing(test, if (unreadable(closed)) null else "a file cannot be closed to reading here", true)) {
            return
        }
        try {
            refused("a file that cannot be read") { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION) }
        } finally {
            closed.setReadable(true, false)
        }
        assertEquals(earlier, content(archive))
        assertEquals("nothing of the archive that failed is left", listOf("a_sum", "a_sum.json", "a_sum.py"), files(archive))
        assertEquals("print(2)\n", File(directory, "main.py").readText())
        // and it is archived once the file can be read
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertEquals(listOf("a_sum.json", "a_sum.py", "a_sum/a.txt", "a_sum/closed.txt", "a_sum/notes.txt"), tree(archive))
        assertEquals("print(2)\n", File(archive, "a_sum.py").readText())
    }

    /**
     * A replacement that was stopped after the earlier archive was moved aside and before the new one was
     * in place: `.a_sum.old` has the only copy of the earlier archive. The next archive of the task puts
     * it back before it writes anything, so one that fails then leaves the earlier archive, whole.
     */
    fun testAnArchiveThatWasStoppedBetweenItsMovesIsPutBack() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        val directory = File(root, "tasks/a_sum")
        File(directory, "notes.txt").writeText("first\n")
        File(directory, "main.py").writeText("print(1)\n")
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        val archive = folder()
        val earlier = content(archive)
        assertEquals(listOf("a_sum", "a_sum.json", "a_sum.py"), files(archive))
        RustTasks.restore(workspace, File(archive, "a_sum.py").toPath())
        // as the editor that is killed between the two moves leaves the folder
        val aside = File(archive, ".a_sum.old")
        assertTrue(aside.mkdir())
        for (one in listOf("a_sum", "a_sum.json", "a_sum.py")) {
            assertTrue(one, File(archive, one).renameTo(File(aside, one)))
        }
        File(archive, ".a_sum.json.new").writeText("{}\n")
        assertEquals(listOf(".a_sum.json.new", ".a_sum.old"), files(archive))
        File(directory, "main.py").writeText("print(2)\n")
        val closed = File(directory, "closed.txt")
        closed.writeText("not to be read\n")
        if (missing(test, if (unreadable(closed)) null else "a file cannot be closed to reading here", true)) {
            return
        }
        try {
            refused("a file that cannot be read") { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION) }
        } finally {
            closed.setReadable(true, false)
        }
        assertEquals("the earlier archive is back", earlier, content(archive))
        assertEquals("and nothing else is there", listOf("a_sum", "a_sum.json", "a_sum.py"), files(archive))
        // and the archive that gets through replaces it
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertEquals(listOf("a_sum.json", "a_sum.py", "a_sum/closed.txt", "a_sum/notes.txt"), tree(archive))
        assertEquals("print(2)\n", File(archive, "a_sum.py").readText())
        assertEquals(listOf("a_sum", "a_sum.json", "a_sum.py"), files(archive))
    }

    /**
     * Restore Task gives a test whose name is no name of a test here a number: where it was switched off,
     * it is switched off under that number, and a name of no test does not switch off the one that is
     * called so now.
     */
    fun testARenamedTestIsSwitchedOffUnderItsNewName() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        val directory = File(root, "tasks/a_sum")
        for (name in listOf("edge-case", "big.one", "plain")) {
            File(directory, "tests/$name${workspace.inputExtension}").writeText("$name\n")
        }
        val description = RustTasks.load(workspace, "a_sum")!!
        // 2 and 3 are no tests now, and are the names the renamed ones get
        description.add("disabledTests", com.google.gson.JsonArray().also { names ->
            listOf("edge-case", "plain", "gone", "2", "3").forEach { names.add(it) }
        })
        RustTasks.save(workspace, "a_sum", description)
        assertEquals(setOf("1", "big.one", "edge-case", "plain"), RustTaskSettings.testNames(workspace, "a_sum").toSet())
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        RustTasks.restore(workspace, File(folder(), "a_sum.py").toPath())
        assertEquals(setOf("1", "2", "3", "plain"), RustTaskSettings.testNames(workspace, "a_sum").toSet())
        val renamed = listOf("2", "3").first { File(directory, "tests/$it${workspace.inputExtension}").readText() == "edge-case\n" }
        assertEquals(listOf(renamed, "plain"), RustTaskSettings.disabledTests(workspace, "a_sum"))

        // where no test is renamed the list is as it was, in an archive that does not name its tests too
        val flat = File(root, "archive/2026/01/2026.01.02 - Round")
        flat.mkdirs()
        File(flat, "b_two.py").writeText("print(1)\n")
        File(flat, "b_two.json").writeText("""{"name": "B", "tests": [{"input": "1\n", "output": "1\n"}, {"input": "2\n"}],
            "disabledTests": ["2", "gone"]}""")
        RustTasks.restore(workspace, File(flat, "b_two.py").toPath())
        assertEquals(listOf("2", "gone"), RustTaskSettings.disabledTests(workspace, "b_two"))
    }

    /**
     * A name with a `:` in it is a drive on Windows, or no name: a task that has such a file is not
     * archived, with the file named, and an archive that has one is not restored. One rule on every
     * system, and the rule of the extension.
     */
    fun testANameWithAColonIsRefused() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        val directory = File(root, "tasks/a_sum")
        // on Windows such a name is a stream of another file, or refused: there is no file to archive
        if (missing(test, if (com.intellij.openapi.util.SystemInfo.isWindows) "a file cannot have a colon in its name here" else null, true)) {
            return
        }
        File(directory, "data").mkdirs()
        File(directory, "data/c:x.txt").writeText("mine\n")
        assertEquals("the task has the file data/c:x.txt, and a name with a ':' in it cannot be archived: rename it",
            refused("a file with a colon in its name") { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION) })
        assertFalse(File(root, "archive").exists())
        assertEquals("mine\n", File(directory, "data/c:x.txt").readText())
        assertTrue(File(directory, "data/c:x.txt").renameTo(File(directory, "data/x.txt")))
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        val archive = folder()
        for (name in listOf("C:evil.txt", "a:b", ":")) {
            File(archive, "a_sum/$name").writeText("evil\n")
            assertEquals(name, "the archive has $name as a file of the task, which is no place in a task",
                refused("an archive with $name") { RustTasks.restore(workspace, File(archive, "a_sum.py").toPath()) })
            assertFalse(name, directory.exists())
            assertTrue(File(archive, "a_sum/$name").delete())
        }
        RustTasks.restore(workspace, File(archive, "a_sum.py").toPath())
        assertEquals("mine\n", File(directory, "data/x.txt").readText())
    }

    /**
     * A file of the directory of the tests that is the extension of an input and nothing more, or that
     * starts with a dot, names no test: the rule of the extension and of the testers.
     */
    fun testAFileThatStartsWithADotNamesNoTest() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        val tests = File(root, "tasks/a_sum/tests")
        File(tests, workspace.inputExtension).writeText("no test\n")
        File(tests, ".hidden${workspace.inputExtension}").writeText("no test\n")
        File(tests, "2${workspace.inputExtension}").writeText("a test\n")
        assertEquals(listOf("1", "2"), RustTaskSettings.testNames(workspace, "a_sum"))
    }

    /**
     * An archive made before tasks had directories there gives its solution back as it is, byte for byte:
     * the ends of its lines and the end of the file are not made over.
     */
    fun testAnOldArchiveGivesTheSolutionBackAsItIs() {
        val workspace = workspace(Language.PYTHON)
        val flat = File(root, "archive/2026/01/2026.01.02 - Round")
        flat.mkdirs()
        File(flat, "a_sum.py").writeText("print(1)\r\nprint(2)")
        RustTasks.restore(workspace, File(flat, "a_sum.py").toPath())
        assertEquals("print(1)\r\nprint(2)", File(root, "tasks/a_sum/main.py").readText())
    }
}
