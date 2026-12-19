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

    /** Stops a program and the programs it started: the ones that were seen while it ran, and the ones it has now. */
    private fun kill(process: Process, seen: Set<ProcessHandle>) {
        val all = LinkedHashSet(seen)
        process.toHandle().descendants().forEach { all.add(it) }
        all.forEach { it.destroyForcibly() }
        process.destroyForcibly()
    }

    /**
     * Runs a program to its end and returns what it printed. What it prints is read while it runs, by a
     * thread of its own, and the wait has an end: a program that does not end in time is stopped with
     * everything it started, and the test fails with what was printed. Neither does a program that was
     * left behind holding the pipe make the test wait: once the program itself has ended, what it printed
     * is read for a few seconds more, then what it started is stopped.
     */
    private fun execute(command: List<String>, directory: File, environment: Map<String, String>, input: String = "",
                        errors: Boolean = true, minutes: Long = 20): Ran {
        val builder = ProcessBuilder(command).directory(directory)
        if (errors) {
            builder.redirectErrorStream(true)
        } else {
            builder.redirectError(ProcessBuilder.Redirect.DISCARD)
        }
        builder.environment().putAll(environment)
        val process = builder.start()
        val printed = java.io.ByteArrayOutputStream()
        val reader = Thread({
            try {
                process.inputStream.copyTo(printed)
            } catch (ignored: java.io.IOException) {
                // the stream was closed under it: what was read is what there is
            }
        }, "what ${command[0]} prints")
        reader.isDaemon = true
        reader.start()
        val writer = Thread({
            try {
                process.outputStream.use { it.write(input.toByteArray()) }
            } catch (ignored: java.io.IOException) {
                // it ended without reading its input
            }
        }, "what ${command[0]} reads")
        writer.isDaemon = true
        writer.start()
        // the programs it starts are looked for while it runs: once it has ended they are nobody's children
        val seen = LinkedHashSet<ProcessHandle>()
        val deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(minutes)
        while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
            process.toHandle().descendants().forEach { seen.add(it) }
            if (System.nanoTime() > deadline) {
                kill(process, seen)
                reader.join(5000)
                fail("${command.joinToString(" ")} did not end in $minutes minutes and was stopped. It printed:\n$printed")
            }
        }
        reader.join(5000)
        if (reader.isAlive) {
            kill(process, seen)
            reader.join(5000)
        }
        if (reader.isAlive) {
            process.inputStream.close()
            reader.join(1000)
        }
        return Ran(printed.toString(Charsets.UTF_8), process.exitValue())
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
    private fun run(workspace: RustWorkspace, task: String, tools: Map<String, String>, stress: Boolean = false,
                    typed: String = ""): Ran {
        val configuration = RustSupport.configuration(project, task, false).configuration as RustTaskConfiguration
        return execute(configuration.cargoCommand(workspace, true), root,
            configuration.testerEnvironment(workspace, null, stress) + tools, typed)
    }

    /** What a tool printed, without the colours it printed it in. */
    private fun plain(output: String) = output.replace(Regex("\u001B\\[[0-9;]*m"), "")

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
            // a key this walk does not know is something it would not do or not look at: a typo, or a newer scenario
            assertEquals("$what: keys of the case that are not known", emptySet<String>(), case.keySet() - CASE_KEYS)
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
            // the memory a solution may use is a setting of the project, as Project Settings writes it: that of
            // the case, and what a project has without one for every other
            File(root, "chelper.properties").let { file ->
                val limit = case.get("memoryLimit")?.asLong ?: net.egork.chelper.rust.RustSettings.DEFAULT_MEMORY_LIMIT
                val others = file.readLines().filterNot { it.startsWith("memoryLimit=") }
                file.writeText((others + "memoryLimit=$limit").joinToString("\n", postfix = "\n"))
            }
            // as Edit Task does it: the time limit, and the parts the task is given besides
            case.get("timeLimit")?.let {
                val settings = RustTaskSettings.read(workspace, task!!)
                settings.timeLimit = it.asLong
                assertEquals(what, emptyList<String>(), RustTaskSettings.write(workspace, task!!, settings))
                assertEquals(what, it.asLong, RustTaskSettings.read(workspace, task!!).timeLimit)
            }
            for (part in case.get("parts")?.let { strings(it.asJsonArray) } ?: emptyList()) {
                RustTaskSettings.createPart(workspace, task!!, part)
                assertTrue("$what: the part $part", RustTaskSettings.hasPart(workspace, task!!, part))
            }
            case.get("is")?.let {
                assertEquals(what, RustTaskSettings.Interaction.valueOf(it.asString), RustTaskSettings.read(workspace, task!!).interaction)
            }
            val tests = path(data.get("tests").asString)
            case.get("input")?.let { File(tests, "1.in").writeText(it.asString) }
            case.get("answer")?.let { File(tests, "1.ans").writeText(it.asString) }
            case.getAsJsonObject("part")?.getAsJsonObject(language.id)?.let { part ->
                val file = path(part.get("file").asString)
                assertTrue("$what: ${file.path} is the part the task was given", file.isFile)
                file.writeText(part.get("text").asString)
            }
            // a part as its template gave it, changed in one place
            case.getAsJsonObject("partEdits")?.getAsJsonObject(language.id)?.let { edit ->
                val file = path(edit.get("file").asString)
                assertTrue("$what: ${file.path} is the part the task was given", file.isFile)
                val text = file.readText()
                val find = edit.get("find").asString
                assertEquals("$what: ${file.name} has $find once", 1, text.split(find).size - 1)
                file.writeText(text.replace(find, edit.get("replace").asString))
            }
            for (file in case.getAsJsonArray("files") ?: JsonArray()) {
                File(path(data.get("taskDirectory").asString), file.asJsonObject.get("file").asString)
                    .writeText(file.asJsonObject.get("text").asString)
            }
            // The output of an earlier run is not taken away here: every tester does that itself when the
            // test starts. A case can leave one there to see that it goes.
            case.get("stale")?.let { File(tests, "1.out").writeText(it.asString) }
            // a directory where the output of the test would be, with a file in it: it cannot be written, nor taken away
            val blocked = case.get("outDirectory")?.asBoolean == true
            if (blocked) {
                File(tests, "1.out").delete()
                File(tests, "1.out").mkdirs()
                File(tests, "1.out/in the way").writeText("")
            }

            val started = System.nanoTime()
            // "kept": the run is one of a task that is kept as a test, which is what has its runs stopped
            val kept = if (case.get("kept")?.asBoolean == true) mapOf("CHELPER_KEPT" to "1") else emptyMap()
            // "stress": the run is a stress run, of tests the stress part of the task makes
            val stress = case.get("stress")?.asBoolean == true
            val ran = run(workspace, task!!, tools + kept, stress, typed = case.get("typed")?.asString ?: "")
            if (stress) {
                // the test a stress run kept is not one for the cases after this one
                tests.listFiles { file -> file.name.startsWith("_") }?.forEach { it.deleteRecursively() }
            }
            val took = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started)
            if (blocked) {
                File(tests, "1.out").deleteRecursively()
            }
            // a program that was to be gone with the run: stopped here if it is not, and then that is the failure
            case.get("gone")?.let {
                val file = File(path(data.get("taskDirectory").asString), it.asString)
                assertTrue("$what wrote ${it.asString}:\n${ran.output}", file.isFile)
                val left = ProcessHandle.of(file.readText().trim().toLong())
                val until = System.currentTimeMillis() + 5000
                while (left.isPresent && left.get().isAlive && System.currentTimeMillis() < until) {
                    Thread.sleep(20)
                }
                val there = left.isPresent && left.get().isAlive
                if (there) {
                    left.get().destroyForcibly()
                }
                assertFalse("$what: the program that was left behind is still running\n${ran.output}", there)
            }
            case.get("seconds")?.let {
                assertTrue("$what took $took s, and has ${it.asLong}:\n${ran.output}", took <= it.asLong)
            }
            // a stress run is one test to the IDE, whatever it generated
            val shown = if (stress) "Stress" else "Test 1"
            val finished = ran.output.contains("##teamcity[testFinished name='$shown'")
            val failed = ran.output.contains("##teamcity[testFailed name='$shown'")
            if (case.get("passes").asBoolean) {
                assertTrue("$what passes:\n${ran.output}", ran.code == 0 && finished && !ran.output.contains("##teamcity[testFailed"))
            } else {
                assertTrue("$what fails:\n${ran.output}", failed && (ran.code != 0) == failedRunEndsWithError(language))
            }
            // what this language says, where the languages or the systems differ
            val here = case.getAsJsonObject("hasOn")?.let { by ->
                assertEquals("$what: hasOn is by language", setOf("rust", "cpp", "python"), by.keySet())
                val mine = by.get(language.id)
                if (mine.isJsonArray) strings(mine.asJsonArray) else {
                    assertEquals("$what: hasOn of a language is a list, or one for each kind of system", setOf("posix", "windows"),
                        mine.asJsonObject.keySet())
                    strings(mine.asJsonObject.getAsJsonArray(if (com.intellij.openapi.util.SystemInfo.isWindows) "windows" else "posix"))
                }
            } ?: emptyList()
            for (has in (case.get("has")?.let { strings(it.asJsonArray) } ?: emptyList()) + here) {
                assertTrue("$what says $has:\n${ran.output}", ran.output.contains(has))
            }
            for (lacks in case.get("lacks")?.let { strings(it.asJsonArray) } ?: emptyList()) {
                assertFalse("$what does not say $lacks:\n${ran.output}", ran.output.contains(lacks))
            }
            case.get("out")?.let {
                if (it.isJsonNull) {
                    assertFalse("$what leaves no 1.out:\n${ran.output}", File(tests, "1.out").exists())
                } else {
                    assertEquals("$what\n${ran.output}", it.asString, text(File(tests, "1.out")))
                }
            }
            // what Debug has the runs of the solution read: what the tester leaves of every run
            case.get("runs")?.let { runs ->
                val configuration = RustSupport.configuration(project, task!!, false).configuration as RustTaskConfiguration
                assertTrue(what, net.egork.chelper.rust.RustDebugRunner.runsApart(configuration, workspace))
                assertTrue(what, net.egork.chelper.rust.RustDebugRunner.leavesRuns(workspace))
                // (a tester that is older than that is told from it: by what it is written of)
                val tester = net.egork.chelper.rust.RustDebugRunner.dialogueSource(workspace)
                val written = Files.readString(tester)
                val changed = Files.getLastModifiedTime(tester)
                Files.writeString(tester, written.replace("CHELPER_RUN_INPUTS", "CHELPER_RUN_NOTHING"))
                try {
                    assertFalse(what, net.egork.chelper.rust.RustDebugRunner.leavesRuns(workspace))
                } finally {
                    Files.writeString(tester, written)
                    Files.setLastModifiedTime(tester, changed)
                }
                // a run that is not told to leaves nothing: the runs before this were not
                val all = workspace.root.resolve(net.egork.chelper.rust.RustDebugRunner.recordDirectory(workspace, task!!))
                assertFalse("$what: nothing is left by a run that was not asked", Files.exists(all))
                // what an earlier Debug left is not taken for what this one has, and goes
                // (and what is not the directory of a Debug stays: only what Debugs left is removed)
                Files.createDirectories(all.resolve("kept by you"))
                Files.createDirectories(all)
                Files.writeString(all.resolve("notes_1"), "a file, called as the directory of a Debug is")
                val earlier = all.resolve("earlier_1")
                Files.createDirectories(earlier)
                Files.writeString(earlier.resolve("1.1.in"), "left")
                Files.writeString(earlier.resolve("1.3.in"), "left")
                // (what the solution printed in the run of the one who works on the task stays by the test)
                val printedBefore = File(tests, "1.out")
                val wasThere = if (printedBefore.isFile) printedBefore.readText() else null
                printedBefore.writeText("of the run before")
                val recorded = net.egork.chelper.rust.RustDebugRunner.recordRuns(configuration, workspace, "1", null, tools)
                assertEquals("$what: the run before a debugger leaves what the solution printed with what it was sent, and not by the test",
                    "of the run before", printedBefore.readText())
                if (wasThere != null) printedBefore.writeText(wasThere) else printedBefore.delete()
                if (recorded.inputs.size > 1 && case.get("passes")?.asBoolean != false && case.get("out")?.isJsonNull == false) {
                    // (and there it is what the test is told to have printed)
                    assertEquals("$what: what the solution printed, where the run before a debugger leaves it",
                        case.get("out").asString.trim(), text(recorded.inputs[0].parent.resolve("1.out").toFile()).trim())
                }
                assertEquals("$what: what the runs were sent\n${recorded.text}", strings(runs.asJsonArray), recorded.inputs.map { text(it.toFile()) })
                val kept = Files.list(all).use { it.toList() }
                assertEquals("$what: one directory, of this Debug, and what is no such directory",
                    setOf(recorded.inputs[0].parent, all.resolve("kept by you"), all.resolve("notes_1")), kept.toSet())
                Files.delete(all.resolve("kept by you"))
                Files.delete(all.resolve("notes_1"))
                assertEquals(what, (1..recorded.inputs.size).map { "1.$it.in" },
                    Files.list(recorded.inputs[0].parent).use { files -> files.map { it.fileName.toString() }.filter { it != "1.out" }.sorted().toList() })
                // the console of a run starts with what it reads; the answer of the test is said to the run that prints it
                recorded.inputs.forEachIndexed { index, input ->
                    val checked = net.egork.chelper.rust.RustDebugRunner.isChecked(index, recorded.inputs.size)
                    assertEquals(what, index == 1, checked)
                    val header = net.egork.chelper.rust.RustDebugRunner.runHeader(workspace, task!!, "1", input, index + 1, checked)
                    assertTrue("$what: $header", header.startsWith("Test 1, run ${index + 1}\nInput:\n" + text(input.toFile()).trimEnd() + "\n"))
                    assertEquals("$what: $header", checked && File(tests, "1.ans").exists(), header.contains("\nExpected:\n"))
                    assertTrue("$what: $header", header.endsWith("\nOutput:\n"))
                }
                if (case.get("lacks")?.let { strings(it.asJsonArray) }?.contains("stopped after") == true) {
                    // a run that only has what the runs read is not let run for as long as it likes, as the
                    // run of the one who works on the task is: the debugger is waiting for it
                    assertTrue("$what: ${recorded.text}", recorded.text.contains("stopped after"))
                }
                if (recorded.inputs.size > 1) {
                    // the files are named by the test as the project names it: an input may end in two extensions
                    val properties = workspace.root.resolve("chelper.properties")
                    val written = Files.readString(properties)
                    Files.writeString(properties, written.lines().filterNot { it.startsWith("inputExtension=") }.joinToString("\n") + "\ninputExtension=.in.txt\n")
                    Files.move(tests.toPath().resolve("1.in"), tests.toPath().resolve("1.in.txt"))
                    try {
                        project.getService(RustWorkspace.Holder::class.java).forget()
                        val renamed = RustWorkspace.of(project)!!
                        assertEquals(what, ".in.txt", renamed.inputExtension)
                        val again = net.egork.chelper.rust.RustDebugRunner.recordRuns(configuration, renamed, "1", null, tools)
                        assertEquals("$what, with inputs that are .in.txt\n${again.text}", strings(runs.asJsonArray), again.inputs.map { text(it.toFile()) })
                        assertEquals(what, (1..again.inputs.size).map { "1.$it.in" }, again.inputs.map { it.fileName.toString() })
                        // and by its own name, whatever that is
                        Files.copy(tests.toPath().resolve("1.in.txt"), tests.toPath().resolve("of a.kind.in.txt"))
                        try {
                            val other = net.egork.chelper.rust.RustDebugRunner.recordRuns(configuration, renamed, "of a.kind", null, tools)
                            assertEquals("$what, a test called otherwise\n${other.text}", (1..runs.asJsonArray.size()).map { "of a.kind.$it.in" },
                                other.inputs.map { it.fileName.toString() })
                        } finally {
                            Files.delete(tests.toPath().resolve("of a.kind.in.txt"))
                        }
                    } finally {
                        Files.move(tests.toPath().resolve("1.in.txt"), tests.toPath().resolve("1.in"))
                        Files.writeString(properties, written)
                        project.getService(RustWorkspace.Holder::class.java).forget()
                    }
                }
                if (recorded.inputs.size > 1) {
                    // A test that a program of the task makes, the second of three, is run by its number and
                    // left for a debugger, with what its runs read: it is the test that is in the file here.
                    val generator = net.egork.chelper.rust.RustTaskSettings.partFile(workspace, task!!, "extra_tests")
                    val input = text(File(tests, "1.in"))
                    val literal = input.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                    assertFalse(what, Files.exists(generator))
                    Files.writeString(generator, when (language) {
                        Language.PYTHON -> "import sys\nif len(sys.argv) < 2:\n    print(3)\nelif sys.argv[1] == '2':\n" +
                            "    sys.stdout.write(\"$literal\")\nelse:\n    print('no test')\n"
                        Language.CPP -> "#include <cstring>\n#include <iostream>\nint main(int argc, char** argv) {\n" +
                            "    if (argc < 2) { std::cout << 3 << std::endl; return 0; }\n" +
                            "    if (std::strcmp(argv[1], \"2\") == 0) { std::cout << \"$literal\"; } else { std::cout << \"no test\\n\"; }\n}\n"
                        else -> "fn main() {\n    match std::env::args().nth(1).as_deref() {\n        None => println!(\"3\"),\n" +
                            "        Some(\"2\") => print!(\"{}\", \"$literal\"),\n        _ => println!(\"no test\"),\n    }\n}\n"
                    })
                    try {
                        val name = net.egork.chelper.rust.RustDebugRunner.GENERATED
                        val made = net.egork.chelper.rust.RustDebugRunner.recordRuns(configuration, workspace, name, null, tools, 2)
                        assertEquals("$what, the generated test\n${made.text}", input, made.whole?.let { text(it.toFile()) })
                        assertEquals("$what, the generated test\n${made.text}", strings(runs.asJsonArray), made.inputs.map { text(it.toFile()) })
                        assertEquals(what, (1..made.inputs.size).map { "extra.$it.in" }, made.inputs.map { it.fileName.toString() })
                        assertNull("$what: a generated test has an answer where the task has a slow solution that is right", made.answer)
                        val header = net.egork.chelper.rust.RustDebugRunner.runHeader(workspace, task!!, name, made.whole!!, 0, true, "Extra test 2", made.answer)
                        assertEquals("$what: $header", "Extra test 2\nInput:\n" + input.trimEnd() + "\n\nOutput:\n", header)
                        val second = net.egork.chelper.rust.RustDebugRunner.runHeader(workspace, task!!, name, made.inputs[1], 2, true, "Extra test 2, run 2", made.answer)
                        assertTrue("$what: $second", second.startsWith("Extra test 2, run 2\nInput:\n" + text(made.inputs[1].toFile()).trimEnd() + "\n") &&
                            !second.contains("Expected:"))
                        // one that there is none of is a test that failed, and leaves nothing
                        val none = net.egork.chelper.rust.RustDebugRunner.recordRuns(configuration, workspace, name, null, tools, 7)
                        assertNull("$what\n${none.text}", none.whole)
                        assertEquals("$what\n${none.text}", emptyList<java.nio.file.Path>(), none.inputs)
                        assertTrue("$what: ${none.text}", none.text.contains("there is no generated test 7") && none.exitCode != 0 == failedRunEndsWithError(language))
                    } finally {
                        Files.deleteIfExists(generator)
                    }
                }
                com.intellij.openapi.util.io.FileUtil.delete(all.toFile())
                // what a Debug that goes on reads from stays when the task is debugged anew, and goes once it does not
                val first = net.egork.chelper.rust.RustDebugRunner.recordRuns(configuration, workspace, "1", null, tools)
                val read = first.inputs[0].parent
                net.egork.chelper.rust.RustDebugRunner.keepRecording(read)
                try {
                    val second = net.egork.chelper.rust.RustDebugRunner.recordRuns(configuration, workspace, "1", null, tools)
                    // (with the file beside it that says so to whoever else has the project open)
                    val says = read.resolveSibling(read.fileName.toString() + net.egork.chelper.rust.RustDebugRunner.IN_USE_MARK)
                    assertEquals(what, setOf(read, says, second.inputs[0].parent), Files.list(all).use { it.toList() }.toSet())
                    // and so does one that another IDE says it reads from, with such a file, for as long as that is not old
                    net.egork.chelper.rust.RustDebugRunner.freeRecording(read)
                    Files.writeString(says, "")
                    net.egork.chelper.rust.RustDebugRunner.recordRuns(configuration, workspace, "1", null, tools)
                    assertTrue("$what: what another IDE reads from stays", Files.isDirectory(read))
                    Files.setLastModifiedTime(says, java.nio.file.attribute.FileTime.from(java.time.Instant.now().minus(java.time.Duration.ofDays(2))))
                    assertEquals(what, strings(runs.asJsonArray), first.inputs.map { text(it.toFile()) })
                    // (the file that grew old is there, and believed no more: it goes with what it was for)
                    assertTrue(what, Files.exists(says))
                    val third = net.egork.chelper.rust.RustDebugRunner.recordRuns(configuration, workspace, "1", null, tools)
                    assertEquals("$what: what is read from no more is gone, with the file that said it was", listOf(third.inputs[0].parent), Files.list(all).use { it.toList() })
                } finally {
                    net.egork.chelper.rust.RustDebugRunner.freeRecording(read)
                }
                com.intellij.openapi.util.io.FileUtil.delete(all.toFile())
                // the first Debug of a task, of which nothing is there yet, says that it reads from its directory as any does
                val fresh = all.resolve("0_1")
                net.egork.chelper.rust.RustDebugRunner.keepRecording(fresh)
                try {
                    assertTrue("$what: a Debug of a task that was never debugged says what it reads from",
                        Files.exists(fresh.resolveSibling("0_1" + net.egork.chelper.rust.RustDebugRunner.IN_USE_MARK)))
                } finally {
                    net.egork.chelper.rust.RustDebugRunner.freeRecording(fresh)
                }
                com.intellij.openapi.util.io.FileUtil.delete(all.toFile())
                // (a file that says so of a directory that is not there goes once it is old)
                Files.createDirectories(all)
                val orphan = all.resolve("gone_7" + net.egork.chelper.rust.RustDebugRunner.IN_USE_MARK)
                Files.writeString(orphan, "")
                Files.setLastModifiedTime(orphan, java.nio.file.attribute.FileTime.from(java.time.Instant.now().minus(java.time.Duration.ofDays(2))))
                // and so does the run that comes before it, before anything is in the directory
                var said = false
                val firstEver = net.egork.chelper.rust.RustDebugRunner.recordRuns(configuration, workspace, "1", null, tools) {
                    net.egork.chelper.rust.RustDebugRunner.keepRecording(it)
                    said = Files.exists(it.resolveSibling(it.fileName.toString() + net.egork.chelper.rust.RustDebugRunner.IN_USE_MARK))
                }
                net.egork.chelper.rust.RustDebugRunner.freeRecording(firstEver.inputs[0].parent)
                assertTrue(what, said)
                assertFalse("$what: an old file of a directory that is not there", Files.exists(orphan))
                com.intellij.openapi.util.io.FileUtil.delete(all.toFile())
                // where nothing can be kept, nothing is, and the run says so: it is a run of the test all the same
                Files.writeString(all, "in the way")
                try {
                    val none = net.egork.chelper.rust.RustDebugRunner.recordRuns(configuration, workspace, "1", null, tools)
                    assertEquals("$what\n${none.text}", emptyList<java.nio.file.Path>(), none.inputs)
                    assertTrue("$what: ${none.text}", none.text.contains("could not be kept"))
                } finally {
                    Files.delete(all)
                }
            }
        }
        kept(language, tools, workspace, section.getAsJsonObject("kept"))
    }

    /**
     * The tasks of the interactions that are kept as tests, and the `tests` action of the project, which
     * runs them: the one that is talked to in the console is not run, and that is said, in the words every
     * tester has for it, and in the summary.
     */
    private fun kept(language: Language, tools: Map<String, String>, workspace: RustWorkspace, section: JsonObject) {
        val what = "${language.id}, the tasks kept as tests"
        val data = section.getAsJsonObject("languages").getAsJsonObject(language.id)
        val tasks = strings(section.getAsJsonArray("tasks"))
        if (missing("$test: $what", tasks.firstOrNull { !workspace.hasTask(it) }?.let { "the case that makes $it was passed over" })) {
            return
        }
        workspace.settings.enableUnitTests = true
        workspace.settings.testDirectory = data.get("testDirectory").asString
        workspace.settings.save(root.toPath())
        project.getService(RustWorkspace.Holder::class.java).forget()
        val testing = RustWorkspace.of(project)!!
        assertTrue(what, RustTasks.canArchiveWithTests(testing))
        assertEquals("$what: keys that are not known", emptySet<String>(), section.keySet() - setOf("tasks", "languages", "disabled", "stuck"))
        // a test that would fail and is switched off, as Edit Tests does it: a kept task is not run on it
        section.getAsJsonObject("disabled")?.let { disabled ->
            val task = disabled.get("task").asString
            val stored = RustTaskSettings.readTests(testing, task)
            assertTrue("$what: $task has no test ${disabled.get("test").asString} yet", stored.none { it.name == disabled.get("test").asString })
            RustTaskSettings.writeTests(testing, task, stored +
                RustTaskSettings.TestData(disabled.get("input").asString, disabled.get("answer").asString, false, disabled.get("test").asString))
            assertEquals(what, listOf(disabled.get("test").asString), RustTaskSettings.disabledTests(testing, task))
        }
        for (task in tasks) {
            assertEquals("$what: $task", emptyList<String>(), RustTasks.archive(testing, task, RustTasks.Archive.SOLUTION_AND_TESTS))
        }
        val ran = execute(Tools.local(strings(data.getAsJsonArray("command"))), root, tools)
        val output = plain(ran.output)
        assertEquals("$what\n$output", 0, ran.code)
        for (has in strings(data.getAsJsonArray("has"))) {
            assertTrue("$what says $has:\n$output", output.contains(has))
        }
        // a kept task whose solution does not end on a test: nobody is there to stop it, so the run of
        // the kept tasks does, by the same command and with nothing in the environment that says so
        section.getAsJsonObject("stuck")?.let { stuck ->
            val kept = File(root, "${data.get("testDirectory").asString}/${stuck.get("task").asString}")
            File(kept, "tests/1${testing.inputExtension}").writeText(stuck.get("input").asString)
            val described = File(kept, "task.json")
            val description = com.google.gson.JsonParser.parseString(described.readText()).asJsonObject
            description.addProperty("timeLimit", stuck.get("timeLimit").asLong)
            described.writeText(description.toString())
            val started = System.nanoTime()
            val again = execute(Tools.local(strings(data.getAsJsonArray("command"))), root, tools)
            val took = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started)
            val said = plain(again.output)
            assertTrue("$what, one of them stuck: the run fails\n$said", again.code != 0)
            assertTrue("$what, one of them stuck: took $took s\n$said", took <= stuck.get("seconds").asLong)
            for (has in strings(stuck.getAsJsonArray("has"))) {
                assertTrue("$what, one of them stuck, says $has:\n$said", said.contains(has))
            }
        }
    }

    companion object {
        /** The keys a case of the interactions can have, see e2e/README.md: a walk fails on any other. */
        val CASE_KEYS = setOf("name", "create", "interaction", "command", "timeLimit", "parts", "is", "input", "answer", "part",
            "partEdits", "files", "stale", "outDirectory", "typed", "passes", "has", "hasOn", "jvmHas", "lacks", "out", "gone",
            "seconds", "needs", "slow", "jvm", "kept", "memoryLimit", "stress", "runs")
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
