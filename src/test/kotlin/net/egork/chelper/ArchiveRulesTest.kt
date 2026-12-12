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
    private fun folder(): File = File(root, "archive").walkTopDown().first { it.isFile && it.name.endsWith(".json") }.parentFile

    private fun shown(file: File): String = file.relativeTo(root).path.replace('\\', '/')

    private fun files(directory: File): List<String> = directory.list()!!.sorted()

    private fun listed(description: File): String? = RustTasks.parse(description.readText()).get("files")?.toString()

    /** B1 for a task whose sources are the files of its directory: every file that is no source is one of its "files". */
    fun testEveryFileOfATaskIsArchivedAndListed() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        val directory = File(root, "tasks/a_sum")
        File(directory, "helper.py").writeText("def help():\r\n    pass\r\n")
        File(directory, "helper.h").writeBytes(byteArrayOf(0, 13, 10, -1))
        File(directory, "notes").mkdirs()
        File(directory, "notes/readme.txt").writeText("not kept\n")
        RustTaskSettings.createPart(workspace, "a_sum", "checker")
        val checker = File(directory, "checker.py").readText()

        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertFalse(directory.exists())
        val archive = folder()
        assertEquals(listOf("a_sum.json", "a_sum.py", "a_sum_checker.py", "a_sum_helper.h", "a_sum_helper.py"), files(archive))
        // the part is a source and is not listed; what is listed is kept byte for byte
        assertEquals("[\"helper.h\",\"helper.py\"]", listed(File(archive, "a_sum.json")))
        assertEquals("def help():\r\n    pass\r\n", File(archive, "a_sum_helper.py").readText())
        assertTrue(byteArrayOf(0, 13, 10, -1).contentEquals(File(archive, "a_sum_helper.h").readBytes()))

        // only a name is a name of the list here: there is no src of a Python task
        File(archive, "a_sum.json").writeText(File(archive, "a_sum.json").readText().replace("\"helper.h\",", "\"helper.h\", \"src/helper.h\","))
        val restored = RustTasks.restore(workspace, File(archive, "a_sum.py").toPath())
        assertEquals(emptyList<String>(), restored.notices)
        assertEquals(listOf("checker.py", "helper.h", "helper.py", "main.py", "task.json", "tests"), files(directory))
        assertEquals("def help():\r\n    pass\r\n", File(directory, "helper.py").readText())
        assertTrue(byteArrayOf(0, 13, 10, -1).contentEquals(File(directory, "helper.h").readBytes()))
        assertEquals(checker, File(directory, "checker.py").readText())
        assertFalse(File(directory, "task.json").readText().contains("\"files\""))
    }

    /** B1 and B3 for a Rust task: the files of src that are no module are listed as src/<name> and go back there. */
    fun testFilesOfTheSourcesOfARustTask() {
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
        File(directory, "src/zeta.txt").writeText("of src\n")
        File(directory, "data.txt").writeText("of the task\n")
        File(directory, "notes.txt").writeText("notes\n")

        // a file of src and a part of one name would be one file of the archive, declared or not
        RustTaskSettings.createPart(workspace, "a_sum", "checker")
        File(directory, "src/checker.rs").writeText("// declared nowhere\n")
        assertEquals("it has both the module src/checker.rs and the part a_sum_checker.rs, which would be archived " +
            "under one name: rename the module", refused("a file of src and a part") { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION) })
        assertFalse(File(root, "archive").exists())
        File(directory, "src/checker.rs").delete()

        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        val archive = folder()
        assertEquals(listOf("a_sum.json", "a_sum.rs", "a_sum_checker.rs", "a_sum_data.txt", "a_sum_extra.rs", "a_sum_helper.rs",
            "a_sum_notes.txt", "a_sum_tester.rs", "a_sum_zeta.txt"), files(archive))
        // of two files of one name the one of src is kept; the list is in alphabetical order
        assertEquals("[\"notes.txt\",\"src/data.txt\",\"src/extra.rs\",\"src/tester.rs\",\"src/zeta.txt\"]", listed(File(archive, "a_sum.json")))
        assertEquals("of src\n", File(archive, "a_sum_data.txt").readText())
        assertEquals("// declared nowhere\r\n", File(archive, "a_sum_extra.rs").readText())

        // a name of the list is a name, or src/<a name>: nothing else is followed
        File(archive, "a_sum_evil.rs").writeText("// evil\n")
        File(archive, "a_sum_x.rs").writeText("// x\n")
        File(archive, "a_sum.json").writeText(File(archive, "a_sum.json").readText().replace("\"notes.txt\",",
            "\"notes.txt\", \"src/../../evil.rs\", \"src/bin/x.rs\", \"src/\", \"src/..\", \"bin/x.rs\", \"src\\\\x.rs\","))
        RustTasks.restore(workspace, File(archive, "a_sum.rs").toPath())
        assertEquals(listOf("Cargo.toml", "build.rs", "notes.txt", "src", "task.json", "tests"), files(directory))
        assertEquals(listOf("bin", "data.txt", "extra.rs", "helper.rs", "main.rs", "tester.rs", "zeta.txt"), files(File(directory, "src")))
        assertEquals(listOf("a_sum_checker.rs"), files(File(directory, "src/bin")))
        assertEquals("// declared nowhere\r\n", File(directory, "src/extra.rs").readText())
        assertEquals("// mine\n", File(directory, "src/tester.rs").readText())
        assertFalse(File(root, "tasks/evil.rs").exists() || File(root, "evil.rs").exists())

        // archived again over its own archive, which is allowed
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertEquals("[\"notes.txt\",\"src/data.txt\",\"src/extra.rs\",\"src/tester.rs\",\"src/zeta.txt\"]", listed(File(archive, "a_sum.json")))
    }

    /** B2: a file of one task is not archived over another task, and a task is not archived over a file of another. */
    fun testNamesInTheFolderOfAContestBelongToOneTask() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        assertEquals("a_sum_b", RustTasks.create(workspace, RustTasks.parse(named("A. Sum B"))).task)
        RustTasks.archive(workspace, "a_sum_b", RustTasks.Archive.SOLUTION)
        val archive = folder()
        assertEquals(listOf("a_sum_b.json", "a_sum_b.py"), files(archive))

        // b.txt of a_sum would be a_sum_b.txt, a name of the task a_sum_b
        val directory = File(root, "tasks/a_sum")
        File(directory, "b.txt").writeText("mine\n")
        assertEquals("it would be archived over the task a_sum_b that is in ${shown(archive)} already: rename b.txt",
            refused("a file with the name of a task") { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION) })
        // whatever follows the name of the other task
        File(directory, "b.txt").renameTo(File(directory, "b.tar.gz"))
        assertEquals("it would be archived over the task a_sum_b that is in ${shown(archive)} already: rename b.tar.gz",
            refused("a file with the name of a task") { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION) })
        // nothing was written, and the task is as it was
        assertEquals(listOf("a_sum_b.json", "a_sum_b.py"), files(archive))
        assertTrue(workspace.hasTask("a_sum"))
        File(directory, "b.tar.gz").delete()

        // c.py of a_sum is archived as a_sum_c.py: a task a_sum_c is not archived over it
        File(directory, "c.py").writeText("# a file of a_sum\n")
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertEquals("[\"c.py\"]", listed(File(archive, "a_sum.json")))
        assertEquals("a_sum_c", RustTasks.create(workspace, RustTasks.parse(named("A. Sum C"))).task)
        assertEquals("the archive ${shown(archive)} has a_sum_c.py as a file of the task a_sum: rename this task",
            refused("a task with the name of a file") { RustTasks.archive(workspace, "a_sum_c", RustTasks.Archive.SOLUTION) })
        assertEquals("# a file of a_sum\n", File(archive, "a_sum_c.py").readText())
        assertTrue(workspace.hasTask("a_sum_c"))

        // a task is archived over its own archive, with a file whose name there ends in .json too
        RustTasks.restore(workspace, File(archive, "a_sum.py").toPath())
        File(directory, "data.json").writeText("{}\n")
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertEquals("[\"c.py\",\"data.json\"]", listed(File(archive, "a_sum.json")))
        RustTasks.restore(workspace, File(archive, "a_sum.py").toPath())
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertEquals("{}\n", File(archive, "a_sum_data.json").readText())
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

    /** The stress set of a task that was archived meanwhile is not made: its directory does not come back. */
    fun testNoStressSetForATaskThatIsGone() {
        val workspace = workspace(Language.PYTHON)
        RustTasks.create(workspace, RustTasks.parse(task))
        RustTasks.archive(workspace, "a_sum", RustTasks.Archive.DELETE)
        assertEquals("there is no such task any more", refused("a part of no task") { RustTaskSettings.prepareStress(workspace, "a_sum") })
        assertFalse(File(root, "tasks/a_sum").exists())
    }
}
