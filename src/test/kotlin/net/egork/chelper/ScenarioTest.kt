package net.egork.chelper

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import net.egork.chelper.rust.Language
import net.egork.chelper.rust.RustActions
import net.egork.chelper.rust.RustSettings
import net.egork.chelper.rust.RustSupport
import net.egork.chelper.rust.RustTaskConfiguration
import net.egork.chelper.rust.RustTasks
import net.egork.chelper.rust.RustWorkspace
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * The walk of e2e/scenario.json (see e2e/README.md), done with the code of the plugin: an empty project is
 * set up, a task is created in it, solved, run, submitted, failed, stressed, archived and restored, with the
 * real tools of the language. The Visual Studio Code extension does the same walk from the same file.
 *
 * A language whose tools are not there is passed over, and said so on the standard error. The Rust one
 * also needs the chelper.test.rustCargo system property, a directory for cargo to build in.
 */
class ScenarioTest : JavaCodeInsightFixtureTestCase() {
    private lateinit var root: File
    private lateinit var scenario: JsonObject

    override fun setUp() {
        super.setUp()
        root = File(project.basePath!!)
        root.mkdirs()
        project.getService(RustWorkspace.Holder::class.java).forget()
        val file = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "e2e/scenario.json") }.first { it.isFile }
        scenario = JsonParser.parseString(file.readText()).asJsonObject
    }

    fun testPython() {
        if (!available("python3", "--version")) {
            return skipped("python", "python3 is not there")
        }
        walk(Language.PYTHON)
    }

    fun testCpp() {
        if (!available("cmake", "--version") || !(available("c++", "--version") || available("cl"))) {
            return skipped("cpp", "cmake or a compiler is not there")
        }
        walk(Language.CPP)
    }

    fun testRust() {
        val target = System.getProperty("chelper.test.rustCargo") ?: return skipped("rust", "chelper.test.rustCargo is not set")
        if (!available("cargo", "--version")) {
            return skipped("rust", "cargo is not there")
        }
        walk(Language.RUST, mapOf("CARGO_TARGET_DIR" to target))
    }

    private fun skipped(language: String, why: String) {
        System.err.println("ScenarioTest: $language is not walked: $why")
    }

    private fun available(vararg command: String) = try {
        ProcessBuilder(*command).redirectErrorStream(true).start().also { it.outputStream.close(); it.inputStream.readBytes() }.waitFor() == 0
    } catch (e: Exception) {
        false
    }

    private class Ran(val output: String, val code: Int)

    private fun execute(command: List<String>, directory: File, environment: Map<String, String>, input: String = "",
                        errors: Boolean = true): Ran {
        val builder = ProcessBuilder(command).directory(directory)
        if (errors) {
            builder.redirectErrorStream(true)
        } else {
            builder.redirectError(ProcessBuilder.Redirect.DISCARD)
        }
        builder.environment().putAll(environment)
        val process = builder.start()
        process.outputStream.use { it.write(input.toByteArray()) }
        val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
        assertTrue(output, process.waitFor(20, TimeUnit.MINUTES))
        return Ran(output, process.exitValue())
    }

    private fun text(file: File) = file.readText().replace("\r\n", "\n")

    private fun strings(array: JsonArray) = array.map { it.asString }

    private fun walk(language: Language, tools: Map<String, String> = emptyMap()) {
        val data = scenario.getAsJsonObject("languages").getAsJsonObject(language.id)
        val name = scenario.get("directory").asString
        val expected = scenario.get("output").asString
        val main = File(root, data.get("main").asString)
        val tests = File(root, data.get("tests").asString)
        val submission = File(root, data.get("submission").asString)

        // 1. set up
        assertNull(RustWorkspace.of(project))
        RustActions.configure(project, RustSettings(language = language), true)
        val workspace = RustWorkspace.of(project)
        assertNotNull("the project is one of ${language.id}", workspace)
        workspace!!
        assertEquals(language, workspace.language)
        for (file in strings(data.getAsJsonArray("setup"))) {
            assertTrue("$file is made", File(root, file).isFile)
        }

        // 2. create
        val created = RustTasks.create(workspace, scenario.getAsJsonObject("task").deepCopy())
        assertEquals(name, created.task)
        assertTrue(main.path, main.isFile)
        assertFalse(main.readText(), main.readText().contains("$"))

        // 3. the solution
        for (file in data.getAsJsonArray("library")) {
            val target = File(root, file.asJsonObject.get("file").asString)
            target.parentFile.mkdirs()
            target.writeText(file.asJsonObject.get("text").asString)
        }
        for (file in data.getAsJsonArray("append")) {
            File(root, file.asJsonObject.get("file").asString).appendText(file.asJsonObject.get("text").asString)
        }
        var solution = text(main)
        for (edit in data.getAsJsonArray("edits")) {
            val find = edit.asJsonObject.get("find").asString
            assertEquals("once in ${main.name}: $find\n$solution", 1, solution.split(find).size - 1)
            solution = solution.replace(find, edit.asJsonObject.get("replace").asString)
        }
        main.writeText(solution)

        fun run(stress: Boolean = false): Ran {
            val configuration = RustSupport.configuration(project, name, false).configuration as RustTaskConfiguration
            return execute(configuration.cargoCommand(workspace, true), root,
                configuration.testerEnvironment(workspace, null, stress) + tools)
        }
        fun passes(what: String) {
            val ran = run()
            assertTrue("$what: ${ran.output}", ran.code == 0 && ran.output.contains("##teamcity[testFinished name='Test 1'") &&
                !ran.output.contains("##teamcity[testFailed"))
        }

        // 4. run
        passes("the run of the solution")
        assertEquals(expected, text(File(tests, "1.out")))

        // 5. the submission
        assertTrue("${submission.path} is written", submission.isFile)
        val source = text(submission)
        for (has in strings(data.getAsJsonArray("submissionHas"))) {
            assertTrue("the submission has $has:\n$source", source.contains(has))
        }
        for (lacks in strings(data.getAsJsonArray("submissionLacks"))) {
            assertFalse("the submission has no $lacks:\n$source", source.contains(lacks))
        }
        standalone(data.getAsJsonObject("standalone"), submission, text(File(tests, "1.in")), expected)

        // 6. a wrong answer
        val answer = File(tests, "1.ans")
        val right = answer.readText()
        answer.writeText(scenario.getAsJsonObject("wrong").get("answer").asString)
        val wrong = run()
        val failed = "##teamcity[testFailed name='Test ${scenario.getAsJsonObject("wrong").get("test").asString}'"
        assertTrue(wrong.output, wrong.output.contains(failed))
        answer.writeText(right)

        // 7. stress
        val stressFiles = data.getAsJsonArray("stressFiles").map { File(root, it.asJsonObject.get("file").asString) to it.asJsonObject.get("text").asString }
        stressFiles.forEach { (file, text) -> file.parentFile.mkdirs(); file.writeText(text) }
        val stressed = run(true)
        val kept = scenario.getAsJsonObject("stress")
        assertTrue(stressed.output, File(tests, "_1.in").isFile)
        assertEquals(stressed.output, kept.get("in").asString, text(File(tests, "_1.in")))
        assertEquals(stressed.output, kept.get("ans").asString, text(File(tests, "_1.ans")))
        tests.listFiles()!!.filter { it.name.startsWith("_1.") }.forEach { it.delete() }
        stressFiles.forEach { (file, _) -> file.delete() }

        // 8. archive
        RustTasks.archive(workspace, name, RustTasks.Archive.SOLUTION)
        assertFalse("the task is gone", main.exists() || workspace.hasTask(name))
        val archived = File(root, workspace.settings.archiveDirectory).walkTopDown()
            .filter { it.isFile && it.name == data.get("archived").asString }.toList()
        assertEquals(1, archived.size)

        // 9. restore
        val restored = RustTasks.restore(workspace, archived[0].toPath())
        assertEquals(name, restored.task)
        assertEquals(solution.trimEnd('\n'), text(main).trimEnd('\n'))
        passes("the run of the restored task")
    }

    /** The submission built and run by itself, away from the project, on the first test. */
    private fun standalone(how: JsonObject, submission: File, input: String, expected: String) {
        val directory = Files.createTempDirectory("chelper-scenario").toFile()
        try {
            val source = File(directory, submission.name)
            submission.copyTo(source)
            val executable = File(directory, "solution").path
            fun filled(command: JsonArray) = strings(command).map { it.replace("{source}", source.path).replace("{exe}", executable) }
            if (!how.get("build").isJsonNull) {
                val build = filled(how.getAsJsonArray("build"))
                if (!available(build[0], "--version")) {
                    return skipped(submission.name, "${build[0]} is not there to build the submission by itself")
                }
                val built = execute(build, directory, emptyMap())
                assertEquals(built.output, 0, built.code)
            }
            // what it says on the standard error is its own business
            val ran = execute(filled(how.getAsJsonArray("run")), directory, emptyMap(), input, false)
            assertEquals(ran.output, 0, ran.code)
            assertEquals(expected, ran.output.replace("\r\n", "\n"))
        } finally {
            directory.deleteRecursively()
        }
    }
}
