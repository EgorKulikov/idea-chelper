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
        assertEquals("target/\n", File(root, ".gitignore").readText())
        assertEquals(listOf("checker", "extra_tests", "interactor", "stress"), RustTaskSettings.parts(workspace))

        // and tasks can be made
        val created = RustTasks.create(workspace, RustTasks.parse(task))
        assertEquals("a_sum", created.task)
        val main = File(root, "tasks/a_sum/src/main.rs").readText()
        assertTrue(main, main.contains("pub static TEST_TYPE: TestType = TestType::MultiNumber;"))
        assertFalse(main, main.contains("$"))
        assertTrue(File(root, "Cargo.toml").readText().contains("    \"tasks/a_sum\",\n"))
        assertEquals("2\n1 2\n-3 4\n", File(root, "tasks/a_sum/tests/1.in").readText())
        RustTaskSettings.createPart(workspace, "a_sum", "stress")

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
        val target = System.getProperty("chelper.test.rustCargo") ?: return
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
        val output = run("cargo", "run", "--package", "a_sum")
        assertTrue(output, output.contains("tests passed"))
        assertFalse(output, output.contains("failed"))
        val submission = File(root, "main/src/main.rs").readText()
        assertTrue(submission, submission.contains("fn solve(") && submission.contains("pub struct Input"))
        assertFalse(submission, submission.contains("tester::") || submission.contains("TaskIo"))
        assertEquals("7\n", run("cargo", "run", "--quiet", "--package", "main", input = "1\n3 4\n").takeLast(2))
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
        assertTrue(build, build.contains("\"../../my/templates/parts\""))
        assertFalse(build, build.contains("\"../../templates/"))

        properties.setProperty("defaultDirectory", "problems/current")
        assertNotNull(RustStarter.layoutProblem(RustSettings(properties)))
        properties.setProperty("defaultDirectory", "tasks")
        properties.setProperty("outputFile", "out/main.rs")
        assertNotNull(RustStarter.layoutProblem(RustSettings(properties)))
    }
}
