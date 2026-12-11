package net.egork.chelper.rust

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.nio.file.Files
import java.nio.file.Path

/**
 * What can be changed about a Rust task after it was created: its description in task.json, its tests,
 * which are files, and its parts.
 *
 * A part is an optional source file of a task, such as a checker or a stress set. What parts there are is
 * up to the workspace: every file in <templates>/parts is the template of one, and creating the part of a
 * task copies it to the task's src directory. How a part is put to use is up to the workspace as well (its
 * task templates and its tester); the plugin only knows the part called "stress" by name, as the one the
 * Stress Test button is about.
 */
object RustTaskSettings {
    /** The part that holds the stress set of a task. */
    const val STRESS = "stress"

    class Settings {
        var name = ""
        var group = ""
        var url = ""
        var timeLimit = 2000L

        /** Whether the task is run with `cargo run --release`. */
        var release = false

        /** Arguments for `cargo run` of this task, after the ones of the project settings. */
        var cargoArguments = ""

        /** The language of the project, for the form to say the right things. */
        var language = Language.RUST

        /** The parts the workspace has templates for. */
        var available: List<String> = emptyList()

        /** The parts the task has. */
        var parts: Set<String> = emptySet()

        /** The parts to create when the settings are written. */
        var create: Set<String> = emptySet()
    }

    /**
     * A test of a task. Its name is the name of its files (1, 2, _1, big); null for a test that has no
     * files yet.
     */
    class TestData(var input: String, var answer: String?, var active: Boolean, val name: String? = null)

    private fun JsonObject.text(key: String): String {
        val value = get(key)
        return if (value == null || !value.isJsonPrimitive) "" else value.asString
    }

    // ---- parts ----

    private fun partTemplates(workspace: RustWorkspace): Path = workspace.templates.resolve("parts")

    /** Names of the parts the workspace has templates for, in alphabetical order. */
    fun parts(workspace: RustWorkspace): List<String> {
        val directory = partTemplates(workspace)
        if (!Files.isDirectory(directory)) {
            return emptyList()
        }
        val names = ArrayList<String>()
        Files.newDirectoryStream(directory).use { files ->
            for (file in files) {
                val name = file.fileName.toString()
                val extension = workspace.sourceExtension
                if (Files.isRegularFile(file) && name.endsWith(extension) && name.removeSuffix(extension).matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) {
                    names.add(name.removeSuffix(extension))
                }
            }
        }
        return names.sorted()
    }

    /** "extra_tests" is shown as "Extra tests". */
    fun title(part: String): String = part.replace('_', ' ').replaceFirstChar { it.uppercase() }

    /**
     * The file of a part. Where the tester runs programs, a part of a Rust task is a program of its crate,
     * named after the task so that no two programs of the project have one name.
     */
    fun partFile(workspace: RustWorkspace, task: String, part: String): Path =
        if (workspace.processTester) workspace.sourceDirectory(task).resolve("bin").resolve("${task}_$part${workspace.sourceExtension}")
        else workspace.sourceDirectory(task).resolve(part + workspace.sourceExtension)

    fun hasPart(workspace: RustWorkspace, task: String, part: String): Boolean =
        Files.isRegularFile(partFile(workspace, task, part))

    private fun partTemplate(workspace: RustWorkspace, task: String, part: String): String? =
        RustWorkspace.readOrNull(partTemplates(workspace).resolve(part + workspace.sourceExtension))?.replace("\$TASK", task)

    /**
     * Creates a part of the task from its template, if it is not there yet.
     *
     * @return the file
     */
    fun createPart(workspace: RustWorkspace, task: String, part: String): Path {
        val file = partFile(workspace, task, part)
        if (!Files.isRegularFile(file)) {
            val template = partTemplate(workspace, task, part)
                ?: throw java.io.IOException("<templates>/parts/$part${workspace.sourceExtension} not found")
            Files.createDirectories(file.parent)
            Files.writeString(file, template)
        }
        return file
    }

    /** Whether the part is still what its template gives: created, but not written yet. */
    fun isUntouched(workspace: RustWorkspace, task: String, part: String): Boolean {
        val mine = RustWorkspace.readOrNull(partFile(workspace, task, part)) ?: return false
        val template = partTemplate(workspace, task, part) ?: return false
        fun normalized(text: String) = text.replace(Regex("\\s+"), " ").trim()
        return normalized(mine) == normalized(template)
    }

    // ---- description ----

    fun isRelease(workspace: RustWorkspace, task: String): Boolean =
        RustTasks.load(workspace, task)?.text("release") == "true"

    /**
     * The description of the task to change and save: an empty one for a task that has no task.json. One
     * that is there and cannot be read is not written over, as that would lose what is in it.
     */
    @Throws(java.io.IOException::class)
    private fun descriptionToChange(workspace: RustWorkspace, task: String): JsonObject {
        val loaded = RustTasks.load(workspace, task)
        if (loaded == null && Files.exists(workspace.taskDirectory(task).resolve("task.json"))) {
            throw java.io.IOException("task.json of $task cannot be read: it is not valid JSON. Fix or delete it first")
        }
        return loaded ?: JsonObject()
    }

    @Throws(java.io.IOException::class)
    fun setRelease(workspace: RustWorkspace, task: String, release: Boolean) {
        val description = descriptionToChange(workspace, task)
        description.addProperty("release", release)
        RustTasks.save(workspace, task, description)
    }

    fun read(workspace: RustWorkspace, task: String): Settings {
        val settings = Settings()
        val description = RustTasks.load(workspace, task)
        if (description != null) {
            settings.name = description.text("name")
            settings.group = description.text("group")
            settings.url = description.text("url")
            settings.timeLimit = description.text("timeLimit").toDoubleOrNull()?.toLong() ?: 2000L
            settings.release = description.text("release") == "true"
            settings.cargoArguments = description.text("cargoArguments")
        }
        settings.language = workspace.language
        settings.available = parts(workspace)
        settings.parts = settings.available.filter { hasPart(workspace, task, it) }.toSet()
        return settings
    }

    /** Whether writing the edited settings would change nothing. */
    fun same(edited: Settings, stored: Settings): Boolean =
        edited.name == stored.name && edited.group == stored.group && edited.url == stored.url &&
            edited.timeLimit == stored.timeLimit && edited.release == stored.release &&
            edited.cargoArguments == stored.cargoArguments && stored.parts.containsAll(edited.create)

    /**
     * Writes the description to task.json and creates the parts asked for.
     *
     * @return what could not be done
     * @throws java.io.IOException if the description could not be saved; nothing is changed then
     */
    @Throws(java.io.IOException::class)
    fun write(workspace: RustWorkspace, task: String, settings: Settings): List<String> {
        val problems = ArrayList<String>()
        val description = descriptionToChange(workspace, task)
        description.addProperty("name", settings.name)
        description.addProperty("group", settings.group)
        description.addProperty("url", settings.url)
        description.addProperty("timeLimit", settings.timeLimit)
        description.addProperty("release", settings.release)
        description.addProperty("cargoArguments", settings.cargoArguments)
        RustTasks.save(workspace, task, description)
        for (part in settings.create) {
            try {
                createPart(workspace, task, part)
            } catch (e: Exception) {
                problems.add("Could not create $part${workspace.sourceExtension}: ${e.message}")
            }
        }
        return problems
    }

    // ---- tests ----

    fun testNames(workspace: RustWorkspace, task: String): List<String> {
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
     *
     * @throws java.io.IOException also when task.json cannot be read, before anything is changed
     */
    @Throws(java.io.IOException::class)
    fun writeTests(workspace: RustWorkspace, task: String, tests: List<TestData>) {
        val description = descriptionToChange(workspace, task)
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
        if (disabled.size() == 0) {
            description.remove("disabledTests")
        } else {
            description.add("disabledTests", disabled)
        }
        // a task without a description does not get one just to say that no test is switched off
        if (description.size() > 0) {
            RustTasks.save(workspace, task, description)
        }
    }

    // ---- stress testing ----

    enum class Stress { READY, NOT_WRITTEN, NO_TEMPLATE }

    /**
     * Gets a task ready for the Stress Test button: its stress part is created from the template if it has
     * none, and the task is ready once that file is more than the template.
     */
    fun prepareStress(workspace: RustWorkspace, task: String): Stress {
        if (STRESS !in parts(workspace)) {
            return Stress.NO_TEMPLATE
        }
        createPart(workspace, task, STRESS)
        return if (isUntouched(workspace, task, STRESS)) Stress.NOT_WRITTEN else Stress.READY
    }
}
