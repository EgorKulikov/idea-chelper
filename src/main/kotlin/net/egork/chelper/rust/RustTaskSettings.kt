package net.egork.chelper.rust

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.nio.file.Files
import java.nio.file.Path

/**
 * What can be changed about a Rust task after it was created, and where each thing lives: the description
 * in task.json, the test and task types as constants in main.rs, the time limit and the choice of checker
 * and interactor in tester.rs, the tests as files.
 */
object RustTaskSettings {
    val TEST_TYPES = listOf("Single", "MultiNumber", "MultiEof", "RunTwiceSingle", "RunTwiceMultiNumber")
    val TEST_TYPE_NAMES = listOf("Single test", "Number of tests given", "Read until EOF", "Run twice, single test",
        "Run twice, number of tests given")

    private val TEST_TYPE = Regex("(pub static TEST_TYPE: TestType = TestType::)(\\w+)(;)")
    private val TASK_TYPE = Regex("(pub static TASK_TYPE: TaskType = TaskType::)(\\w+)(;)")
    private val TIME_LIMIT = Regex("(let tl = )(\\d+)(;)")
    private val TESTER_LINE = Regex("^(\\s*)(// ?)?(Tester::(new_classic|new_interactive)\\(.*,\\s*(\\w+)\\))\\s*$")

    /**
     * The optional parts of a task: each is a file in src/ made from the template of the same name, and
     * is used by the tester if it is there (the task's build.rs and main.rs see to that).
     */
    enum class Part(val file: String, val title: String) {
        CHECKER("checker.rs", "Checker"),
        INTERACTOR("interactor.rs", "Interactor"),
        STRESS("stress.rs", "Stress set"),
        EXTRA_TESTS("extra_tests.rs", "Extra tests")
    }

    fun partFile(workspace: RustWorkspace, task: String, part: Part): Path =
        workspace.taskDirectory(task).resolve("src").resolve(part.file)

    fun hasPart(workspace: RustWorkspace, task: String, part: Part): Boolean =
        Files.isRegularFile(partFile(workspace, task, part))

    /**
     * Whether the task takes its parts from files, as tasks do now; a task with a tester.rs of its own
     * wires everything there by hand.
     */
    fun usesParts(workspace: RustWorkspace, task: String): Boolean =
        !Files.isRegularFile(testerFile(workspace, task)) &&
            (RustWorkspace.readOrNull(workspace.mainFile(task)) ?: "").contains("tester::Task::new")

    private fun partTemplate(workspace: RustWorkspace, task: String, part: Part): String? =
        RustWorkspace.readOrNull(workspace.root.resolve("templates").resolve(part.file))?.replace("\$TASK", task)

    /**
     * Creates a part of the task from its template, if it is not there yet.
     *
     * @return the file
     */
    fun createPart(workspace: RustWorkspace, task: String, part: Part): Path {
        val file = partFile(workspace, task, part)
        if (!Files.isRegularFile(file)) {
            val template = partTemplate(workspace, task, part)
                ?: throw java.io.IOException("templates/${part.file} not found")
            Files.writeString(file, template)
        }
        return file
    }

    /** Whether the part is still what its template gives: created, but not written yet. */
    fun isUntouched(workspace: RustWorkspace, task: String, part: Part): Boolean {
        val mine = RustWorkspace.readOrNull(partFile(workspace, task, part)) ?: return false
        val template = partTemplate(workspace, task, part) ?: return false
        fun normalized(text: String) = text.replace(Regex("\\s+"), " ").trim()
        return normalized(mine) == normalized(template)
    }

    class Settings {
        var name = ""
        var group = ""
        var url = ""
        var timeLimit = 2000L

        /** One of [TEST_TYPES]; null if main.rs does not say. */
        var testType: String? = null
        var interactive = false

        /** The function given to the tester as checker, e.g. default_checker or check; null if not found. */
        var checker: String? = null
        var checkers: List<String> = emptyList()

        /** The same for the interactor: std_interactor, interact, run_twice. */
        var interactor: String? = null
        var interactors: List<String> = emptyList()

        /** Whether the task takes its parts from files; then the two choices above do not apply. */
        var usesParts = false

        /** The parts the task has. */
        var parts: Set<Part> = emptySet()

        /** The parts to create when the settings are written. */
        var create: Set<Part> = emptySet()
    }

    /**
     * A test of a task. Its name is the name of its files (1, 2, _1, big); null for a test that has no
     * files yet.
     */
    class TestData(var input: String, var answer: String?, var active: Boolean, val name: String? = null)

    private fun testerFile(workspace: RustWorkspace, task: String): Path =
        workspace.taskDirectory(task).resolve("src").resolve("tester.rs")

    private fun JsonObject.text(key: String): String {
        val value = get(key)
        return if (value == null || !value.isJsonPrimitive) "" else value.asString
    }

    /** The choices a tester.rs offers: for classic or interactive, the function names and which is active. */
    private fun choices(tester: String, kind: String): Pair<List<String>, String?> {
        val all = ArrayList<String>()
        var active: String? = null
        for (line in tester.lines()) {
            val match = TESTER_LINE.matchEntire(line) ?: continue
            if (match.groupValues[4] != kind) {
                continue
            }
            val function = match.groupValues[5]
            if (function !in all) {
                all.add(function)
            }
            if (match.groupValues[2].isEmpty()) {
                active = function
            }
        }
        return all to active
    }

    fun read(workspace: RustWorkspace, task: String): Settings {
        val settings = Settings()
        val description = RustTasks.load(workspace, task)
        if (description != null) {
            settings.name = description.text("name")
            settings.group = description.text("group")
            settings.url = description.text("url")
            settings.timeLimit = description.text("timeLimit").toDoubleOrNull()?.toLong() ?: 2000L
            settings.interactive = description.text("interactive") == "true"
        }
        val main = RustWorkspace.readOrNull(workspace.mainFile(task)) ?: ""
        settings.testType = TEST_TYPE.find(main)?.groupValues?.get(2)
        TASK_TYPE.find(main)?.let { settings.interactive = it.groupValues[2] == "Interactive" }
        val tester = RustWorkspace.readOrNull(testerFile(workspace, task)) ?: ""
        TIME_LIMIT.find(tester)?.let { settings.timeLimit = it.groupValues[2].toLong() }
        settings.usesParts = usesParts(workspace, task)
        settings.parts = Part.values().filter { hasPart(workspace, task, it) }.toSet()
        choices(tester, "new_classic").let { settings.checkers = it.first; settings.checker = it.second }
        choices(tester, "new_interactive").let { settings.interactors = it.first; settings.interactor = it.second }
        return settings
    }

    /**
     * Writes the settings to the files of the task.
     *
     * @return what could not be applied because the file does not have the line it belongs to
     */
    fun write(workspace: RustWorkspace, task: String, settings: Settings): List<String> {
        val problems = ArrayList<String>()
        val description = RustTasks.load(workspace, task) ?: JsonObject()
        description.addProperty("name", settings.name)
        description.addProperty("group", settings.group)
        description.addProperty("url", settings.url)
        description.addProperty("timeLimit", settings.timeLimit)
        description.addProperty("interactive", settings.interactive)
        // the description only knows the three ways of reading tests; "run twice" lives in main.rs alone
        settings.testType?.let { type ->
            description.addProperty("testType", when (type) {
                "MultiNumber", "RunTwiceMultiNumber" -> "multiNumber"
                "MultiEof" -> "multiEof"
                else -> "single"
            })
        }
        RustTasks.save(workspace, task, description)

        val mainFile = workspace.mainFile(task)
        val main = RustWorkspace.readOrNull(mainFile)
        if (main != null) {
            var changed: String = main
            val type = settings.testType
            if (type != null) {
                if (TEST_TYPE.containsMatchIn(changed)) {
                    changed = TEST_TYPE.replace(changed) { it.groupValues[1] + type + it.groupValues[3] }
                } else {
                    problems.add("main.rs has no TEST_TYPE constant, the test type was not changed")
                }
            }
            if (TASK_TYPE.containsMatchIn(changed)) {
                val kind = if (settings.interactive) "Interactive" else "Classic"
                changed = TASK_TYPE.replace(changed) { it.groupValues[1] + kind + it.groupValues[3] }
            } else if (settings.interactive) {
                problems.add("main.rs has no TASK_TYPE constant, the task was not made interactive")
            }
            if (changed != main) {
                Files.writeString(mainFile, changed)
            }
        }

        val testerFile = testerFile(workspace, task)
        val tester = RustWorkspace.readOrNull(testerFile)
        if (tester != null) {
            var changed: String = tester
            if (TIME_LIMIT.containsMatchIn(changed)) {
                changed = TIME_LIMIT.replace(changed) { it.groupValues[1] + settings.timeLimit + it.groupValues[3] }
            }
            changed = choose(changed, "new_classic", settings.checker)
            changed = choose(changed, "new_interactive", settings.interactor)
            if (changed != tester) {
                Files.writeString(testerFile, changed)
            }
        }
        for (part in settings.create) {
            try {
                createPart(workspace, task, part)
            } catch (e: Exception) {
                problems.add("Could not create ${part.file}: ${e.message}")
            }
        }
        return problems
    }

    /** Leaves the line with the chosen function as code and turns its alternatives into comments. */
    private fun choose(tester: String, kind: String, function: String?): String {
        if (function == null || function !in choices(tester, kind).first) {
            return tester
        }
        return tester.lines().joinToString("\n") { line ->
            val match = TESTER_LINE.matchEntire(line)
            if (match == null || match.groupValues[4] != kind) {
                line
            } else if (match.groupValues[5] == function) {
                match.groupValues[1] + match.groupValues[3]
            } else {
                match.groupValues[1] + "// " + match.groupValues[3]
            }
        }
    }

    // ---- tests ----

    private fun testNames(workspace: RustWorkspace, task: String): List<String> {
        val directory = workspace.taskDirectory(task).resolve("tests")
        if (!Files.isDirectory(directory)) {
            return emptyList()
        }
        val names = ArrayList<String>()
        Files.newDirectoryStream(directory).use { files ->
            for (file in files) {
                val name = file.fileName.toString()
                if (Files.isRegularFile(file) && name.endsWith(workspace.inputExtension)) {
                    names.add(name.removeSuffix(workspace.inputExtension))
                }
            }
        }
        // numbered tests by number, then the rest (_1, _2, ... are the tests kept by stress testing)
        return names.sortedWith(net.egork.chelper.task.TaskFiles.TEST_ORDER)
    }

    /** Names of the tests that are switched off, as task.json lists them. */
    fun disabledTests(workspace: RustWorkspace, task: String): List<String> {
        val array = RustTasks.load(workspace, task)?.get("disabledTests") ?: return emptyList()
        return if (array.isJsonArray) array.asJsonArray.mapNotNull { if (it.isJsonPrimitive) it.asString else null } else emptyList()
    }

    fun readTests(workspace: RustWorkspace, task: String): List<TestData> {
        val directory = workspace.taskDirectory(task).resolve("tests")
        val disabled = disabledTests(workspace, task)
        return testNames(workspace, task).map { name ->
            TestData(
                RustWorkspace.readOrNull(directory.resolve(name + workspace.inputExtension)) ?: "",
                RustWorkspace.readOrNull(directory.resolve(name + workspace.answerExtension)),
                name !in disabled, name
            )
        }
    }

    /**
     * Replaces the tests of the task. A test keeps its name, a new one gets the next free number; the
     * files of tests that are gone are removed, their outputs included.
     */
    fun writeTests(workspace: RustWorkspace, task: String, tests: List<TestData>) {
        val directory = workspace.taskDirectory(task).resolve("tests")
        Files.createDirectories(directory)
        val extensions = listOf(workspace.inputExtension, workspace.answerExtension, ".out")
        val before = testNames(workspace, task)
        val names = ArrayList<String>()
        val taken = HashSet(tests.mapNotNull { it.name })
        for (test in tests) {
            var name = test.name
            if (name == null || name in names) {
                name = net.egork.chelper.task.TaskFiles.freeName(taken, "")
                taken.add(name)
                // an output left under this name belongs to a test that is gone
                Files.deleteIfExists(directory.resolve("$name.out"))
            }
            names.add(name!!)
        }
        for (name in before) {
            if (name !in names) {
                for (extension in extensions) {
                    Files.deleteIfExists(directory.resolve(name + extension))
                }
            }
        }
        val disabled = JsonArray()
        tests.forEachIndexed { index, test ->
            val name = names[index]
            Files.writeString(directory.resolve(name + workspace.inputExtension), test.input)
            val answer = directory.resolve(name + workspace.answerExtension)
            if (test.answer == null) {
                Files.deleteIfExists(answer)
            } else {
                Files.writeString(answer, test.answer!!)
            }
            if (!test.active) {
                disabled.add(name)
            }
        }
        val description = RustTasks.load(workspace, task) ?: return
        if (disabled.size() == 0) {
            description.remove("disabledTests")
        } else {
            description.add("disabledTests", disabled)
        }
        RustTasks.save(workspace, task, description)
    }

    // ---- stress testing ----

    private const val HOOK = "tester::stress_requested()"
    private val SAMPLES = Regex("^(\\s*)let passed = tester\\.test_samples\\(\\);\\s*$", RegexOption.MULTILINE)
    private val STRESS_SET = Regex("impl GeneratedTestSet for StressTest \\{.*?\\n\\}", RegexOption.DOT_MATCHES_ALL)

    enum class Stress { READY, GENERATOR_NOT_WRITTEN, NO_TESTER, NO_PLACE_FOR_THE_HOOK }

    /**
     * Gets a task ready for the Stress Test button. A task that takes its parts from files gets its
     * src/stress.rs from the template if it has none; it is ready once that file is more than the
     * template. A task with a tester.rs of its own: its run_tests has to hand over to the stress set when
     * the IDE asks (that line is added if it is missing), and the stress set there has to be more than the
     * empty one of the template it came from.
     */
    fun prepareStress(workspace: RustWorkspace, task: String): Stress {
        if (usesParts(workspace, task)) {
            createPart(workspace, task, Part.STRESS)
            return if (isUntouched(workspace, task, Part.STRESS)) Stress.GENERATOR_NOT_WRITTEN else Stress.READY
        }
        val file = testerFile(workspace, task)
        var tester = RustWorkspace.readOrNull(file) ?: return Stress.NO_TESTER
        if (!tester.contains(HOOK)) {
            val samples = SAMPLES.find(tester) ?: return Stress.NO_PLACE_FOR_THE_HOOK
            val indent = samples.groupValues[1]
            val hook = "${indent}if $HOOK {\n" +
                "$indent    // the Stress Test button of the IDE: generated tests until one fails; that one is kept as a test\n" +
                "$indent    return tester.test_generated(\"Stress test\", false, StressTest);\n" +
                "$indent}\n"
            tester = tester.substring(0, samples.range.first) + hook + tester.substring(samples.range.first)
            Files.writeString(file, tester)
        }
        val mine = STRESS_SET.find(tester)?.value ?: return Stress.GENERATOR_NOT_WRITTEN
        fun normalized(text: String) = text.replace(Regex("\\s+"), " ").trim()
        // what an empty stress set looks like: neither prints anything nor has an answer
        val empty = !mine.contains("print") && Regex("fn output\\([^)]*\\) -> bool \\{\\s*false\\s*\\}").containsMatchIn(mine)
        return if (empty || normalized(mine).isEmpty()) Stress.GENERATOR_NOT_WRITTEN else Stress.READY
    }

    /** The file that holds the stress set of the task, and the line, counted from 0, where it starts. */
    fun stressSet(workspace: RustWorkspace, task: String): Pair<Path, Int> {
        val file = if (usesParts(workspace, task)) partFile(workspace, task, Part.STRESS) else testerFile(workspace, task)
        val text = RustWorkspace.readOrNull(file) ?: return file to 0
        val at = text.indexOf("impl GeneratedTestSet for StressTest")
        return file to (if (at == -1) 0 else text.substring(0, at).count { it == '\n' })
    }

    fun testerPath(workspace: RustWorkspace, task: String): Path = testerFile(workspace, task)
}
