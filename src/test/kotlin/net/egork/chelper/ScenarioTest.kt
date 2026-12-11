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
import net.egork.chelper.rust.RustTaskSettings
import net.egork.chelper.rust.RustTasks
import net.egork.chelper.rust.RustWorkspace
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * The walk of e2e/scenario.json (see e2e/README.md), done with the code of the plugin: an empty project is
 * set up, a task is created in it, solved, run, submitted, failed, stressed, archived and restored, with the
 * real tools of the language. The Visual Studio Code extension does the same walk from the same file.
 * Then the interactions of that file: tasks that are interacted with in every way there is, set up with
 * the code of the plugin and run by the tester of the language.
 *
 * A language whose tools are not there is passed over, and said so, see [missing]; where the tests are run
 * for everybody that is a failure. The Rust one also needs the chelper.test.rustCargo system property, a
 * directory for cargo to build in.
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

    private val test: String get() = "${javaClass.simpleName}.$name"

    /** What the tools of a language are told besides what the plugin tells them, or null if they are not there. */
    private fun tools(language: Language): Map<String, String>? = when (language) {
        Language.PYTHON -> if (missing(test, Tools.noPython())) null else emptyMap()
        Language.CPP -> if (missing(test, Tools.noCpp())) null else emptyMap()
        Language.RUST -> if (missing(test, Tools.noCargo())) null else mapOf("CARGO_TARGET_DIR" to Tools.cargoTarget!!)
    }

    fun testPython() {
        walk(Language.PYTHON, tools(Language.PYTHON) ?: return)
    }

    fun testCpp() {
        walk(Language.CPP, tools(Language.CPP) ?: return)
    }

    fun testRust() {
        walk(Language.RUST, tools(Language.RUST) ?: return)
    }

    fun testPythonInteractions() {
        interactions(Language.PYTHON, tools(Language.PYTHON) ?: return)
    }

    fun testCppInteractions() {
        interactions(Language.CPP, tools(Language.CPP) ?: return)
    }

    fun testRustInteractions() {
        interactions(Language.RUST, tools(Language.RUST) ?: return)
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

    /**
     * Whether a run in which a test failed ends with an error. Of a Rust and a Python task it does; a C++
     * task is run by a script of cmake, for which a failed test is no failure of its own: the tests say.
     */
    private fun failedRunEndsWithError(language: Language): Boolean =
        scenario.getAsJsonObject("languages").getAsJsonObject(language.id).get("failedRunEndsWithError").asBoolean

    /** An empty directory becomes a project of the language. */
    private fun project(language: Language): RustWorkspace {
        assertNull(RustWorkspace.of(project))
        RustActions.configure(project, RustSettings(language = language), true)
        val workspace = RustWorkspace.of(project)
        assertNotNull("the project is one of ${language.id}", workspace)
        assertEquals(language, workspace!!.language)
        return workspace
    }

    /** Applies the edits of the scenario to a source: each text to find is there once. */
    private fun edited(file: File, edits: JsonArray): String {
        var source = text(file)
        for (edit in edits) {
            val find = edit.asJsonObject.get("find").asString
            assertEquals("once in ${file.name}: $find\n$source", 1, source.split(find).size - 1)
            source = source.replace(find, edit.asJsonObject.get("replace").asString)
        }
        file.writeText(source)
        return source
    }

    /** Runs the task the way the IDE does: the command and the environment of its run configuration. */
    private fun run(workspace: RustWorkspace, task: String, tools: Map<String, String>, stress: Boolean = false): Ran {
        val configuration = RustSupport.configuration(project, task, false).configuration as RustTaskConfiguration
        return execute(configuration.cargoCommand(workspace, true), root,
            configuration.testerEnvironment(workspace, null, stress) + tools)
    }

    private fun walk(language: Language, tools: Map<String, String>) {
        val data = scenario.getAsJsonObject("languages").getAsJsonObject(language.id)
        val name = scenario.get("directory").asString
        val expected = scenario.get("output").asString
        val main = File(root, data.get("main").asString)
        val tests = File(root, data.get("tests").asString)
        val submission = File(root, data.get("submission").asString)

        // 1. set up
        val workspace = project(language)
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
        val solution = edited(main, data.getAsJsonArray("edits"))

        fun run(stress: Boolean = false): Ran = run(workspace, name, tools, stress)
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
        assertEquals("how a run with a failed test ends\n${wrong.output}", failedRunEndsWithError(language), wrong.code != 0)
        answer.writeText(right)

        // 7. stress
        val stressFiles = data.getAsJsonArray("stressFiles").map { File(root, it.asJsonObject.get("file").asString) to it.asJsonObject.get("text").asString }
        stressFiles.forEach { (file, text) -> file.parentFile.mkdirs(); file.writeText(text) }
        val stressed = run(true)
        val kept = scenario.getAsJsonObject("stress")
        assertTrue(stressed.output, stressed.output.contains(kept.get("says").asString))
        assertEquals("how a stress run that found a failing test ends\n${stressed.output}", failedRunEndsWithError(language), stressed.code != 0)
        assertTrue(stressed.output, File(tests, "_1.in").isFile)
        assertEquals(stressed.output, kept.get("in").asString, text(File(tests, "_1.in")))
        assertEquals(stressed.output, kept.get("ans").asString, text(File(tests, "_1.ans")))
        tests.listFiles()!!.filter { it.name.startsWith("_1.") }.forEach { it.delete() }
        stressFiles.forEach { (file, _) -> file.delete() }

        // 8. archive
        RustTasks.archive(workspace, name, RustTasks.Archive.SOLUTION)
        assertFalse("the task is gone", main.exists() || workspace.hasTask(name))
        assertFalse("and so is its directory", File(root, data.get("taskDirectory").asString).exists())
        val archived = File(root, workspace.settings.archiveDirectory).walkTopDown()
            .filter { it.isFile && it.name == data.get("archived").asString }.toList()
        assertEquals(1, archived.size)

        // 9. restore
        val restored = RustTasks.restore(workspace, archived[0].toPath())
        assertEquals(name, restored.task)
        assertEquals(solution.trimEnd('\n'), text(main).trimEnd('\n'))
        passes("the run of the restored task")
    }

    /**
     * The interactions of the scenario, see e2e/README.md: each case is a task that is interacted with in
     * one way, made and changed with what New Task and Edit Task call, and run by the tester of the language.
     */
    private fun interactions(language: Language, tools: Map<String, String>) {
        val section = scenario.getAsJsonObject("interactions")
        val data = section.getAsJsonObject("languages").getAsJsonObject(language.id)
        val workspace = project(language)
        // the task the case is about; null once a case that was to make it was passed over
        var task: String? = null
        fun path(text: String) = File(root, text.replace("{task}", task!!))
        for (element in section.getAsJsonArray("cases")) {
            val case = element.asJsonObject
            val what = "${language.id}, ${case.get("name").asString}"
            val creates = case.has("create")
            // python3 in a command of the scenario is the Python of this machine
            val needs = case.get("needs")?.let { strings(it.asJsonArray) } ?: emptyList()
            val lacking = needs.firstOrNull { !Tools.available(*(Tools.local(listOf(it)) + "--version").toTypedArray()) }
            if (missing("$test: $what", lacking?.let { "$it is not there" } ?:
                    if (!creates && task == null) "the case before it, which makes its task, was passed over" else null)) {
                if (creates) {
                    task = null
                }
                continue
            }
            val interaction = case.get("interaction")?.let { RustTaskSettings.Interaction.valueOf(it.asString) }
            val command = Tools.local((case.get("command")?.asString ?: "").split(" ")).joinToString(" ")
            if (creates) {
                // as New Task does it: the description, and how the task is interacted with next to it
                val create = case.getAsJsonObject("create")
                val description = section.getAsJsonObject("task").deepCopy()
                description.addProperty("name", create.get("name").asString)
                description.addProperty("interactive", create.get("interactive").asBoolean)
                val created = RustTasks.create(workspace, description, interaction, command)
                assertEquals(what, create.get("directory").asString, created.task)
                assertEquals(what, emptyList<String>(), created.problems)
                task = created.task
                edited(path(data.get("main").asString), data.getAsJsonArray("edits"))
            } else if (interaction != null) {
                // as Edit Task does it
                assertEquals(what, emptyList<String>(), RustTaskSettings.setInteraction(workspace, task!!, interaction, command))
            }
            if (interaction != null) {
                val settings = RustTaskSettings.read(workspace, task!!)
                assertEquals(what, interaction, settings.interaction)
                assertEquals(what, if (interaction == RustTaskSettings.Interaction.EXTERNAL) command else "", settings.externalInteractor)
            }
            val tests = path(data.get("tests").asString)
            case.get("answer")?.let { File(tests, "1.ans").writeText(it.asString) }
            case.getAsJsonObject("part")?.getAsJsonObject(language.id)?.let { part ->
                val file = path(part.get("file").asString)
                assertTrue("$what: ${file.path} is the part the task was given", file.isFile)
                file.writeText(part.get("text").asString)
            }
            for (file in case.getAsJsonArray("files") ?: JsonArray()) {
                File(path(data.get("taskDirectory").asString), file.asJsonObject.get("file").asString)
                    .writeText(file.asJsonObject.get("text").asString)
            }
            File(tests, "1.out").delete()

            val ran = run(workspace, task!!, tools)
            val finished = ran.output.contains("##teamcity[testFinished name='Test 1'")
            val failed = ran.output.contains("##teamcity[testFailed name='Test 1'")
            if (case.get("passes").asBoolean) {
                assertTrue("$what passes:\n${ran.output}", ran.code == 0 && finished && !ran.output.contains("##teamcity[testFailed"))
            } else {
                assertTrue("$what fails:\n${ran.output}", failed && (ran.code != 0) == failedRunEndsWithError(language))
            }
            for (has in case.get("has")?.let { strings(it.asJsonArray) } ?: emptyList()) {
                assertTrue("$what says $has:\n${ran.output}", ran.output.contains(has))
            }
            case.get("out")?.let { assertEquals("$what\n${ran.output}", it.asString, text(File(tests, "1.out"))) }
        }
    }

    /** The submission built and run by itself, away from the project, on the first test. */
    private fun standalone(how: JsonObject, submission: File, input: String, expected: String) {
        val directory = Files.createTempDirectory("chelper-scenario").toFile()
        try {
            val source = File(directory, submission.name)
            submission.copyTo(source)
            val executable = File(directory, "solution").path
            // python3 in a command of the scenario is the Python of this machine
            fun filled(command: JsonArray) = Tools.local(strings(command)).map { it.replace("{source}", source.path).replace("{exe}", executable) }
            if (!how.get("build").isJsonNull) {
                val build = filled(how.getAsJsonArray("build"))
                // on Windows the project is built with what cmake finds, and nothing has to be on the PATH
                if (missing("$test: ${submission.name} built by itself", if (Tools.available(build[0], "--version")) null
                        else "${build[0]} is not there", com.intellij.openapi.util.SystemInfo.isWindows && build[0] == "c++")) {
                    return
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
