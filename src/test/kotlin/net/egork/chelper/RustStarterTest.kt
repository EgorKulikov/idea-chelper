package net.egork.chelper

import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import net.egork.chelper.rust.RustActions
import net.egork.chelper.rust.RustSettings
import net.egork.chelper.rust.RustStarter
import net.egork.chelper.rust.RustTaskSettings
import net.egork.chelper.rust.RustTasks
import net.egork.chelper.rust.RustWorkspace
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * A project with nothing in it becomes a Rust project of tasks by saving the project settings. With the
 * chelper.test.rustCargo system property, a directory for cargo to build in, a task of such a project is
 * also built and run (the first time this downloads what its build script needs).
 */
class RustStarterTest : JavaCodeInsightFixtureTestCase() {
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

    fun testTheListOfFilesIsWhatThereIs() {
        val directory = File("src/main/resources/starter/rust")
        val files = directory.walkTopDown().filter { it.isFile && it.name != "files.txt" }
            .map { it.relativeTo(directory).path.replace('\\', '/') }.sorted().toList()
        assertEquals(files, RustStarter.files().sorted())
    }

    fun testEmptyProject() {
        assertNull(RustWorkspace.of(project))
        assertTrue(RustStarter.isNeeded(root.toPath(), RustSettings()))

        RustActions.configure(project, RustSettings(), true)

        val workspace = RustWorkspace.of(project)
        assertNotNull("the project is a Rust project now", workspace)
        workspace!!
        assertFalse(RustStarter.isNeeded(root.toPath(), workspace.settings))
        assertTrue(File(root, "chelper.properties").readText().contains("language=rust"))
        val manifest = File(root, "Cargo.toml").readText()
        for (crate in listOf("algo_lib", "main", "tester")) {
            assertTrue(manifest, manifest.contains("    \"$crate\",\n"))
            assertTrue(File(root, "$crate/Cargo.toml").isFile)
        }
        assertEquals("target/\n*.out\n", File(root, ".gitignore").readText())
        assertEquals(listOf("brute", "checker", "extra_tests", "interactor", "run_twice", "stress"), RustTaskSettings.parts(workspace))
        // the tester is a program that runs a solution as a process, and the parts of a task are programs too
        assertTrue(workspace.processTester)

        // and tasks can be made
        val created = RustTasks.create(workspace, RustTasks.parse(task))
        assertEquals("a_sum", created.task)
        val main = File(root, "tasks/a_sum/src/main.rs").readText()
        assertTrue(main, main.contains("pub static TEST_TYPE: TestType = TestType::MultiNumber;"))
        assertFalse(main, main.contains("$"))
        assertTrue(File(root, "Cargo.toml").readText().contains("    \"tasks/a_sum\",\n"))
        assertEquals("2\n1 2\n-3 4\n", File(root, "tasks/a_sum/tests/1.in").readText())
        assertEquals(File(root, "tasks/a_sum/src/bin/a_sum_stress.rs"), RustTaskSettings.createPart(workspace, "a_sum", "stress").toFile())
        assertTrue(File(root, "tasks/a_sum/src/bin/a_sum_stress.rs").readText().startsWith("// The stress set of a_sum: prints a test."))
        assertEquals(listOf("cargo", "run", "--quiet", "--package", "tester", "--", "run", "a_sum", "--release"),
            (net.egork.chelper.rust.RustSupport.configuration(project, "a_sum", false).configuration as net.egork.chelper.rust.RustTaskConfiguration).testerCommand(true))

        // a task that would have the name of a part of another gets a name of its own
        val namesake = RustTasks.create(workspace, RustTasks.parse(task.replace("A. Sum", "X checker").replace("problem/A", "problem/X")))
        assertEquals("x_checker_2", namesake.task)
        assertFalse(namesake.existed)
        RustTasks.archive(workspace, "x_checker_2", RustTasks.Archive.DELETE)

        // nothing of the project is written over when it is set up again
        File(root, "templates/main.rs").appendText("// mine\n")
        File(root, "algo_lib/src/lib.rs").appendText("// mine\n")
        File(root, "templates/snippets.rs").delete()
        assertEquals(listOf("the templates in templates"), RustStarter.create(root.toPath(), workspace.settings))
        assertTrue(File(root, "templates/main.rs").readText().endsWith("// mine\n"))
        assertTrue(File(root, "algo_lib/src/lib.rs").readText().endsWith("// mine\n"))
        val snippets = RustTasks.snippets(File(root, "templates/snippets.rs").readText())
        assertEquals("Single", snippets["single"])
        assertEquals("    let input = algo_lib::io::input::Input::new(Box::new(std::io::stdin()));", snippets["main/stdin"])
        assertTrue(snippets.getValue("main/regex").endsWith("Input::new(Box::new(in_file));"))
        assertEquals(10, snippets.size)

        // a file of its own is used instead of the piece
        File(root, "templates/multi_number.rs").writeText("MultiEof")
        val other = RustTasks.create(workspace, RustTasks.parse(task.replace("A. Sum", "B. Sum").replace("problem/A", "problem/B")))
        assertTrue(File(root, "tasks/${other.task}/src/main.rs").readText().contains("TestType::MultiEof;"))
        File(root, "templates/multi_number.rs").delete()
        assertEquals(1, Regex("\"algo_lib\"").findAll(File(root, "Cargo.toml").readText()).count())

        cargo(workspace)
    }

    /** Builds and runs the task for real: its tests pass, and the submission it wrote stands on its own. */
    private fun cargo(workspace: RustWorkspace) {
        if (missing("${javaClass.simpleName}.$name: building a task for real", Tools.noCargo())) {
            return
        }
        val target = Tools.cargoTarget!!
        val main = File(root, "tasks/a_sum/src/main.rs")
        main.writeText(main.readText().replaceFirst("    \n", "    let a: i64 = input.read();\n    let b: i64 = input.read();\n    out.println(a + b);\n"))
        fun run(vararg command: String, input: String = ""): String {
            val builder = ProcessBuilder(*command).directory(root).redirectErrorStream(true)
            builder.environment()["CARGO_TARGET_DIR"] = target
            val process = builder.start()
            process.outputStream.use { it.write(input.toByteArray()) }
            val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
            assertTrue(output, process.waitFor(20, TimeUnit.MINUTES))
            assertEquals(output, 0, process.exitValue())
            return output
        }
        val output = run("cargo", "run", "--quiet", "--package", "tester", "--", "run", "a_sum")
        assertTrue(output, output.contains("tests passed"))
        assertFalse(output, output.contains("failed"))
        val submission = File(root, "main/src/main.rs").readText()
        assertTrue(submission, submission.contains("fn solve(") && submission.contains("pub struct Input"))
        assertFalse(submission, submission.contains("tester") || submission.contains("feature"))
        assertEquals("7\n", run("cargo", "run", "--quiet", "--package", "main", input = "1\n3 4\n").takeLast(2))

        // archived with its tests, it is an example of the library, which the tester runs as a test
        File(root, "chelper.properties").appendText("enableUnitTests=true\ntestDirectory=algo_lib/tests\n")
        project.getService(RustWorkspace.Holder::class.java).forget()
        val testing = RustWorkspace.of(project)!!
        assertTrue(RustTasks.canArchiveWithTests(testing))
        RustTasks.archive(testing, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS)
        assertFalse(File(root, "tasks/a_sum").exists())
        assertTrue(File(root, "algo_lib/examples/a_sum.rs").isFile && File(root, "algo_lib/examples/a_sum_stress.rs").isFile)
        assertTrue(File(root, "algo_lib/tests/a_sum/task.json").isFile)
        assertEquals("2\n1 2\n-3 4\n", File(root, "algo_lib/tests/a_sum/tests/1.in").readText())
        assertFalse(File(root, "algo_lib/tests/a_sum/tests/1.out").exists())
        val kept = run("cargo", "run", "--quiet", "--package", "tester", "--", "tests")
        assertTrue(kept, kept.replace(Regex("\\u001B\\[[0-9;]*m"), "").contains("All 1 tasks passed"))
        // and the archive has the solution with its part, to restore the task from
        val archived = File(root, "archive").walkTopDown().filter { it.isFile }.map { it.name }.sorted().toList()
        assertEquals(listOf("a_sum.json", "a_sum.rs", "a_sum_stress.rs"), archived)
        val restored = RustTasks.restore(testing, File(root, "archive").walkTopDown().single { it.name == "a_sum.rs" }.toPath())
        assertEquals("a_sum", restored.task)
        assertTrue(File(root, "tasks/a_sum/src/bin/a_sum_stress.rs").isFile && !File(root, "tasks/a_sum/src/a_sum_stress.rs").exists())
    }

    private fun refused(what: String, action: () -> Unit): String = try {
        action()
        fail(what)
        ""
    } catch (e: java.io.IOException) {
        e.message!!
    }

    /** A task is made whole or not at all, and what could not be done about its interactor is told. */
    fun testCreatingATaskLeavesNoHalfOfOne() {
        RustActions.configure(project, RustSettings(), true)
        val workspace = RustWorkspace.of(project)!!
        val manifest = File(root, "Cargo.toml").readText()

        // more tests than a task has: something else was sent
        val tests = (1..101).joinToString(",") { "{\"input\": \"$it\\n\", \"output\": \"\"}" }
        val many = task.replace(Regex("\"tests\": \\[.*?]"), "\"tests\": [$tests, \"not a test\"]")
        assertEquals("it has 101 tests: more than 100 is not a task", refused("101 tests") { RustTasks.create(workspace, RustTasks.parse(many)) })
        assertFalse(File(root, "tasks/a_sum").exists())
        assertEquals(manifest, File(root, "Cargo.toml").readText())

        // a template that is not there is found out before anything is made
        val cargo = File(root, "templates/Cargo.toml")
        val kept = cargo.readText()
        cargo.delete()
        assertEquals("templates/Cargo.toml not found", refused("no template") { RustTasks.create(workspace, RustTasks.parse(task)) })
        assertFalse(File(root, "tasks/a_sum").exists())
        assertEquals(manifest, File(root, "Cargo.toml").readText())
        // and what fails once the directory is there takes the directory away again
        cargo.writeText(kept)
        // a test that cannot be written, its file being in a directory that is not there
        val extension = workspace.settings.inputExtension
        workspace.settings.inputExtension = "/no/such/directory.in"
        try {
            refused("a test that cannot be written") { RustTasks.create(workspace, RustTasks.parse(task)) }
        } finally {
            workspace.settings.inputExtension = extension
        }
        assertFalse(File(root, "tasks/a_sum").exists())
        assertEquals(manifest, File(root, "Cargo.toml").readText())

        // the part of the interactor cannot be made: the task is there, as one with no interactor, and it is said
        val interactor = File(root, "templates/parts/interactor.rs")
        val template = interactor.readText()
        interactor.delete()
        val created = RustTasks.create(workspace, RustTasks.parse(task), RustTaskSettings.Interaction.CUSTOM)
        assertEquals("a_sum", created.task)
        assertFalse(created.existed)
        assertEquals(listOf("Could not create interactor.rs: <templates>/parts/interactor.rs not found"), created.problems)
        assertTrue(File(root, "tasks/a_sum/src/main.rs").isFile)
        assertTrue(File(root, "tasks/a_sum/task.json").readText().contains("\"interactive\": false"))
        assertEquals(RustTaskSettings.Interaction.NONE, RustTaskSettings.read(workspace, "a_sum").interaction)
        // the same of a task that is there: nothing of it is changed
        val before = File(root, "tasks/a_sum/task.json").readText()
        assertEquals(created.problems, RustTaskSettings.setInteraction(workspace, "a_sum", RustTaskSettings.Interaction.CUSTOM, ""))
        assertEquals(before, File(root, "tasks/a_sum/task.json").readText())
        // with the template there is nothing to tell
        interactor.writeText(template)
        val other = RustTasks.create(workspace, RustTasks.parse(task.replace("A. Sum", "B. Sum").replace("problem/A", "problem/B")),
            RustTaskSettings.Interaction.RUN_TWICE)
        assertEquals(emptyList<String>(), other.problems)
        assertTrue(File(root, "tasks/b_sum/src/bin/b_sum_run_twice.rs").isFile)
        assertEquals(emptyList<String>(), RustTasks.create(workspace, RustTasks.parse(task)).problems)
    }

    /** The lock of the tasks is the project's: it outlives the workspace object, which settings replace. */
    fun testOneLockForTheTasksOfAProject() {
        RustActions.configure(project, RustSettings(), true)
        val first = RustWorkspace.of(project)!!
        project.getService(RustWorkspace.Holder::class.java).forget()
        val second = RustWorkspace.of(project)!!
        assertNotSame(first, second)
        assertSame(first.tasksLock, second.tasksLock)
        assertSame(project.getService(RustWorkspace.Holder::class.java).tasksLock, second.tasksLock)
        // and so is the lock of the builds: every task writes its submission to the one file
        assertSame(first.buildLock, second.buildLock)
        assertSame(project.getService(RustWorkspace.Holder::class.java).buildLock, second.buildLock)
    }

    /** What was read of the settings before they were forgotten is not kept as the settings. */
    fun testALookThatLostToForgetIsNotKept() {
        RustActions.configure(project, RustSettings(), true)
        val holder = project.getService(RustWorkspace.Holder::class.java)
        val properties = File(root, "chelper.properties")
        assertEquals("archive", holder.workspace!!.settings.archiveDirectory)
        holder.forget()
        // the settings change, and are forgotten, right after the first look at them
        var looks = 0
        holder.detected = {
            if (++looks == 1) {
                properties.writeText(properties.readText() + "archiveDirectory=kept\n")
                holder.forget()
            }
        }
        try {
            assertEquals("the look that lost is taken again", "kept", holder.workspace!!.settings.archiveDirectory)
            assertEquals(2, looks)
            assertEquals("and what is kept is what is there", "kept", holder.workspace!!.settings.archiveDirectory)
            assertEquals(2, looks)
        } finally {
            holder.detected = null
        }
    }

    /** Edit Task: a part that was made, the one of the interactor among them, is opened to be written. */
    fun testEditTaskOpensThePartOfTheInteractor() {
        RustActions.configure(project, RustSettings(), true)
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(task))
        val settings = RustTaskSettings.read(workspace, "a_sum")
        assertEquals(emptySet<String>(), settings.create)
        settings.interaction = RustTaskSettings.Interaction.CUSTOM
        val editors = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project)
        fun open() = editors.openFiles.map { it.name }.sorted()
        fun settled(what: String, condition: () -> Boolean) {
            val end = System.currentTimeMillis() + 30000
            while (!condition()) {
                assertTrue("it did not happen: $what, with ${open()} open", System.currentTimeMillis() < end)
                com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
                Thread.sleep(20)
            }
        }
        // as the action does it: off the UI thread
        val application = com.intellij.openapi.application.ApplicationManager.getApplication()
        application.executeOnPooledThread { RustActions.writeSettings(workspace, "a_sum", settings) }
        settled("the interactor is open") { open() == listOf("a_sum_interactor.rs") }
        assertEquals(RustTaskSettings.Interaction.CUSTOM, RustTaskSettings.read(workspace, "a_sum").interaction)
        // another way, and a part asked for: the new parts are opened, the one that went is not
        val again = RustTaskSettings.read(workspace, "a_sum")
        again.interaction = RustTaskSettings.Interaction.RUN_TWICE
        again.create = setOf("checker")
        application.executeOnPooledThread { RustActions.writeSettings(workspace, "a_sum", again) }
        settled("the new parts are open") { open().containsAll(listOf("a_sum_checker.rs", "a_sum_run_twice.rs")) }
        assertFalse(File(root, "tasks/a_sum/src/bin/a_sum_interactor.rs").exists())
        editors.openFiles.forEach { editors.closeFile(it) }
    }

    /** What is archived of a task, and what is not: see the rules of RustTasks.archive. */
    fun testArchiveOfATaskWithAProgramOfTheSetters() {
        RustActions.configure(project, RustSettings(), true)
        File(root, "chelper.properties").appendText("enableUnitTests=true\ntestDirectory=algo_lib/tests\n")
        project.getService(RustWorkspace.Holder::class.java).forget()
        val workspace = RustWorkspace.of(project)!!
        RustTasks.create(workspace, RustTasks.parse(task), RustTaskSettings.Interaction.EXTERNAL, "python3 judge.py {input}")
        val directory = File(root, "tasks/a_sum")
        assertTrue(File(directory, "task.json").readText().contains("\"externalInteractor\": \"python3 judge.py {input}\""))
        File(directory, "judge.py").writeText("import sys\r\nsys.exit(0)\r\n")
        File(directory, "data.bin").writeBytes(byteArrayOf(0, 13, 10, -1))
        // a file whose name in the archive is the name of a part: the task is not archived with both
        File(directory, "checker.rs").writeText("// not the checker\n")
        File(directory, "notes").mkdirs()
        File(directory, "notes/readme.txt").writeText("not kept\n")
        RustTaskSettings.createPart(workspace, "a_sum", "checker")

        // a module and a part of one name would be one file of the archive: nothing is written
        val main = File(directory, "src/main.rs")
        val source = main.readText()
        File(directory, "src/checker.rs").writeText("pub fn check() {}\n")
        main.writeText("mod checker;\n$source")
        for (mode in listOf(RustTasks.Archive.SOLUTION, RustTasks.Archive.SOLUTION_AND_TESTS)) {
            assertEquals("it has both the module src/checker.rs and the part a_sum_checker.rs, which would be archived " +
                "under one name: rename the module", refused("a module and a part") { RustTasks.archive(workspace, "a_sum", mode) })
        }
        assertFalse(File(root, "archive").exists() || File(root, "algo_lib/tests/a_sum").exists())
        assertTrue(File(root, "Cargo.toml").readText().contains("\"tasks/a_sum\","))
        File(directory, "src/checker.rs").delete()
        main.writeText(source)
        // and so would a file of the task and the part: neither is dropped for the other
        for (mode in listOf(RustTasks.Archive.SOLUTION, RustTasks.Archive.SOLUTION_AND_TESTS)) {
            assertEquals("its files src/bin/a_sum_checker.rs and checker.rs would be archived under one name: rename one of them",
                refused("a file and a part") { RustTasks.archive(workspace, "a_sum", mode) })
        }
        assertFalse(File(root, "archive").exists() || File(root, "algo_lib/tests/a_sum").exists())
        File(directory, "checker.rs").delete()

        RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS)
        assertFalse(directory.exists())
        val archive = File(root, "archive").walkTopDown().single { it.name == "a_sum.rs" }.parentFile
        assertEquals(listOf("a_sum.json", "a_sum.rs", "a_sum_checker.rs", "a_sum_data.bin", "a_sum_judge.py"),
            archive.list()!!.sorted())
        assertTrue(File(archive, "a_sum_checker.rs").readText().startsWith("// The checker of a_sum"))
        assertEquals("as it was, byte for byte", "import sys\r\nsys.exit(0)\r\n", File(archive, "a_sum_judge.py").readText())
        assertTrue(byteArrayOf(0, 13, 10, -1).contentEquals(File(archive, "a_sum_data.bin").readBytes()))
        val archived = RustTasks.parse(File(archive, "a_sum.json").readText())
        assertEquals("[\"data.bin\",\"judge.py\"]", archived.get("files").toString())
        // the tester runs the command where the task is kept as a test
        assertEquals(listOf("data.bin", "judge.py", "task.json", "tests"), File(root, "algo_lib/tests/a_sum").list()!!.sorted())
        assertTrue(File(root, "algo_lib/examples/a_sum.rs").isFile)

        // Restored, the files are back under their names, and the list is not the task's
        File(archive, "a_sum.json").writeText(File(archive, "a_sum.json").readText().replace("\"data.bin\",",
            "\"data.bin\", \"../a_sum_judge.py\", \"Cargo.toml\", \"gone.txt\", 7, \".\", \"\","))
        File(archive, "a_sum_Cargo.toml").writeText("not a manifest\n")
        val restored = RustTasks.restore(workspace, File(archive, "a_sum.rs").toPath())
        assertEquals("a_sum", restored.task)
        assertEquals(listOf("the task runs a program of its own as its interactor: python3 judge.py {input}"), restored.notices)
        assertEquals(listOf("Cargo.toml", "build.rs", "data.bin", "judge.py", "src", "task.json", "tests"), directory.list()!!.sorted())
        assertEquals("import sys\r\nsys.exit(0)\r\n", File(directory, "judge.py").readText())
        assertTrue(byteArrayOf(0, 13, 10, -1).contentEquals(File(directory, "data.bin").readBytes()))
        assertTrue("nothing of the task is written over", File(directory, "Cargo.toml").readText().contains("name = \"a_sum\""))
        assertFalse(File(root, "tasks/a_sum_judge.py").exists())
        val description = File(directory, "task.json").readText()
        assertFalse(description, description.contains("\"files\""))
        assertTrue(description, description.contains("\"externalInteractor\": \"python3 judge.py {input}\""))
        assertTrue(File(directory, "src/bin/a_sum_checker.rs").isFile)
        // archived with tests again it would be a second test of that name
        assertEquals("it cannot be archived with tests: there is a test called a_sum already. " +
            "Archive it without them", refused("a second test") { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION_AND_TESTS) })

        // the files of a task are archived whether it has a program of the setters or not
        assertEquals(emptyList<String>(), RustTaskSettings.setInteraction(workspace, "a_sum", RustTaskSettings.Interaction.NONE, ""))
        assertEquals(emptyList<String>(), RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION))
        assertEquals("[\"data.bin\",\"judge.py\"]", RustTasks.parse(File(archive, "a_sum.json").readText()).get("files").toString())
        assertFalse(File(root, "Cargo.toml").readText().contains("tasks/a_sum"))
        // and one with none but its sources lists nothing
        assertEquals(emptyList<String>(), RustTasks.restore(workspace, File(archive, "a_sum.rs").toPath()).notices)
        File(directory, "data.bin").delete()
        File(directory, "judge.py").delete()
        RustTasks.archive(workspace, "a_sum", RustTasks.Archive.SOLUTION)
        assertFalse(File(archive, "a_sum.json").readText().contains("\"files\""))
    }

    /** The workspace forgets a task before the files of the task go. */
    fun testATaskThatCannotBeDeletedIsNoMemberWithoutFiles() {
        RustActions.configure(project, RustSettings(), true)
        val workspace = RustWorkspace.of(project)!!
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
            if (missing("${javaClass.simpleName}.$name", if (stays) null else "a directory cannot be closed to deleting here", true)) {
                return
            }
            refused("a file that cannot be deleted") { RustTasks.archive(workspace, "a_sum", RustTasks.Archive.DELETE) }
            assertTrue(File(locked, "file.txt").isFile)
            assertFalse(File(root, "Cargo.toml").readText().contains("tasks/a_sum"))
        } finally {
            locked.setWritable(true, false)
        }
    }

    fun testProjectThatCargoMade() {
        // what `cargo init` leaves
        File(root, "Cargo.toml").writeText("[package]\nname = \"mine\"\nversion = \"0.1.0\"\nedition = \"2021\"\n\n[dependencies]\n")
        File(root, "src").mkdirs()
        File(root, "src/main.rs").writeText("fn main() {}\n")
        File(root, ".gitignore").writeText("/target\n")

        RustActions.configure(project, RustSettings(), true)

        val workspace = RustWorkspace.of(project)!!
        val manifest = File(root, "Cargo.toml").readText()
        assertTrue(manifest, manifest.startsWith("[package]\nname = \"mine\""))
        assertTrue(manifest, manifest.contains("[workspace]\nresolver = \"2\"\nmembers = [\n    \"algo_lib\",\n    \"main\",\n    \"tester\",\n]\n"))
        assertEquals("/target\n", File(root, ".gitignore").readText())
        RustTasks.create(workspace, RustTasks.parse(task))
        assertTrue(File(root, "Cargo.toml").readText().contains("members = [\n    \"tasks/a_sum\",\n    \"algo_lib\","))
    }

    fun testWorkspaceThatTasksCannotBeAddedTo() {
        File(root, "Cargo.toml").writeText("[workspace]\nmembers = [\"a\", \"b\"]\n")
        try {
            RustStarter.create(root.toPath(), RustSettings())
            fail("members on one line")
        } catch (e: java.io.IOException) {
            assertTrue(e.message, e.message!!.contains("members = ["))
        }
        assertFalse(File(root, "templates").exists())
        assertFalse(File(root, "tester").exists())
    }

    fun testOtherNamesAndLayouts() {
        val properties = java.util.Properties()
        properties.setProperty("templatesDirectory", "my/templates")
        properties.setProperty("defaultDirectory", "problems")
        val settings = RustSettings(properties)
        assertNull(RustStarter.layoutProblem(settings))
        RustStarter.create(root.toPath(), settings)
        val build = File(root, "my/templates/build.rs").readText()
        assertTrue(build, build.contains("build_new(true)"))
        assertFalse(build, build.contains("\"../../templates/"))

        properties.setProperty("defaultDirectory", "problems/current")
        assertNotNull(RustStarter.layoutProblem(RustSettings(properties)))
        properties.setProperty("defaultDirectory", "tasks")
        properties.setProperty("outputFile", "out/main.rs")
        assertNotNull(RustStarter.layoutProblem(RustSettings(properties)))
    }
}
