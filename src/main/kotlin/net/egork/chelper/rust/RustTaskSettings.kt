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

        /** Where the file of a part is, from the directory of the task: what the form says of it. */
        var partFiles: Map<String, String> = emptyMap()

        /** How the task is interacted with, and what the project lets it be. */
        var interaction = Interaction.NONE
        var interactions: List<Interaction> = listOf(Interaction.NONE, Interaction.CONSOLE)

        /** The command of the program of the problem setters, for [Interaction.EXTERNAL]. */
        var externalInteractor = ""
    }

    /**
     * How a task is interacted with; see e2e/INTERACTION.md for what the testers make of it. A custom
     * interactor and a "run twice" one are parts of the task, [part]: the second is an interactor that
     * comes written, for the usual way of running a solution twice.
     */
    enum class Interaction(val title: String, val part: String?) {
        NONE("None: the task is not interactive", null),
        CONSOLE("Default: you type what the solution reads", null),
        EXTERNAL("External: a program of the problem setters", null),
        CUSTOM("Custom interactor", "interactor"),
        RUN_TWICE("Run twice", "run_twice");

        override fun toString(): String = title
    }

    /** The interactions a task of the workspace can have: the ones its tester knows and it has templates for. */
    fun interactions(workspace: RustWorkspace): List<Interaction> {
        val parts = parts(workspace)
        return Interaction.values().filter {
            when (it) {
                // a tester that is a library of the tasks takes no program
                Interaction.EXTERNAL -> workspace.language != Language.RUST || workspace.processTester
                else -> it.part == null || it.part in parts
            }
        }
    }

    /**
     * Makes the task one that is interacted with that way: what its description says, and the part it has.
     * The part of another way goes if it is still what its template gave; one that was written is left, and
     * said to be.
     *
     * The part of the new way is made first: if it cannot be, that is what is returned and the task is as
     * it was. So it is if the description cannot be saved then: the part that was just made goes again.
     *
     * @return what could not be done
     * @throws java.io.IOException if the description cannot be read or saved
     */
    @Throws(java.io.IOException::class)
    fun setInteraction(workspace: RustWorkspace, task: String, interaction: Interaction, command: String): List<String> =
        synchronized(workspace.tasksLock) { setInteractionLocked(workspace, task, interaction, command) }

    private fun setInteractionLocked(workspace: RustWorkspace, task: String, interaction: Interaction, command: String): List<String> {
        val problems = ArrayList<String>()
        val description = descriptionToChange(workspace, task)
        // the part that is made here, to be taken away again if the description cannot be saved
        var made: Path? = null
        interaction.part?.let { part ->
            try {
                val there = hasPart(workspace, task, part)
                val file = createPart(workspace, task, part)
                if (!there) {
                    made = file
                }
            } catch (e: Exception) {
                return listOf("Could not create $part${workspace.sourceExtension}: ${e.message}")
            }
        }
        if (interaction != Interaction.RUN_TWICE || !description.has("interactive")) {
            // a "run twice" task is as interactive as it was: its solution reads a test either way
            description.addProperty("interactive", interaction != Interaction.NONE && interaction != Interaction.RUN_TWICE)
        }
        if (interaction == Interaction.EXTERNAL) {
            description.addProperty("externalInteractor", command.trim())
        } else {
            description.remove("externalInteractor")
        }
        try {
            RustTasks.save(workspace, task, description)
        } catch (e: Exception) {
            made?.let {
                try {
                    Files.deleteIfExists(it)
                } catch (ignored: Exception) {
                }
            }
            throw e
        }
        for (other in Interaction.values()) {
            val part = other.part ?: continue
            if (other != interaction && hasPart(workspace, task, part)) {
                val file = partFile(workspace, task, part)
                if (isUntouched(workspace, task, part)) {
                    try {
                        Files.delete(file)
                    } catch (e: Exception) {
                        problems.add("Could not delete ${workspace.taskDirectory(task).relativize(file)} of $task: ${e.message}")
                    }
                } else {
                    problems.add("${workspace.taskDirectory(task).relativize(file)} of $task was written and is still there: " +
                        "delete it for the task not to use it")
                }
            }
        }
        return problems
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

    /**
     * Whether the part is still what its template gives now: created, but not written yet. The two are
     * compared line by line, without the carriage returns and the spaces and tabs at the ends of the
     * lines, and without the blank lines at the end of the file. Indentation and the whitespace inside a
     * line count.
     */
    fun isUntouched(workspace: RustWorkspace, task: String, part: String): Boolean {
        val mine = RustWorkspace.readOrNull(partFile(workspace, task, part)) ?: return false
        val template = partTemplate(workspace, task, part) ?: return false
        fun normalized(text: String) = text.replace("\r", "").split('\n').map { it.trimEnd(' ', '\t') }.dropLastWhile { it.isEmpty() }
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
    fun setRelease(workspace: RustWorkspace, task: String, release: Boolean): Unit = synchronized(workspace.tasksLock) {
        val description = descriptionToChange(workspace, task)
        description.addProperty("release", release)
        RustTasks.save(workspace, task, description)
    }

    /** The address of the problem, given when the task was to be submitted and had none. */
    @Throws(java.io.IOException::class)
    fun setUrl(workspace: RustWorkspace, task: String, url: String): Unit = synchronized(workspace.tasksLock) {
        val description = descriptionToChange(workspace, task)
        description.addProperty("url", url)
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
        settings.partFiles = settings.available.associateWith {
            workspace.taskDirectory(task).relativize(partFile(workspace, task, it)).toString().replace('\\', '/')
        }
        settings.interactions = interactions(workspace)
        settings.externalInteractor = description?.text("externalInteractor") ?: ""
        settings.interaction = when {
            settings.externalInteractor.isNotBlank() -> Interaction.EXTERNAL
            hasPart(workspace, task, "run_twice") -> Interaction.RUN_TWICE
            hasPart(workspace, task, "interactor") -> Interaction.CUSTOM
            description?.text("interactive") == "true" -> Interaction.CONSOLE
            else -> Interaction.NONE
        }
        return settings
    }

    /** Whether writing the edited settings would change nothing. */
    fun same(edited: Settings, stored: Settings): Boolean =
        edited.name == stored.name && edited.group == stored.group && edited.url == stored.url &&
            edited.timeLimit == stored.timeLimit && edited.release == stored.release &&
            edited.cargoArguments == stored.cargoArguments && stored.parts.containsAll(edited.create) &&
            edited.interaction == stored.interaction &&
            (edited.interaction != Interaction.EXTERNAL || edited.externalInteractor == stored.externalInteractor)

    /**
     * Writes the description to task.json, makes the task one that is interacted with the way the settings
     * say and creates the parts asked for.
     *
     * @return what could not be done once the description was saved: the rest was
     * @throws java.io.IOException if the description could not be read or saved; nothing is changed then
     */
    @Throws(java.io.IOException::class)
    fun write(workspace: RustWorkspace, task: String, settings: Settings): List<String> =
        synchronized(workspace.tasksLock) { writeLocked(workspace, task, settings) }

    /** [write] for a caller that holds the lock and has read the settings under it. */
    internal fun writeLocked(workspace: RustWorkspace, task: String, settings: Settings): List<String> {
        val problems = ArrayList<String>()
        val description = descriptionToChange(workspace, task)
        description.addProperty("name", settings.name)
        description.addProperty("group", settings.group)
        description.addProperty("url", settings.url)
        description.addProperty("timeLimit", settings.timeLimit)
        description.addProperty("release", settings.release)
        description.addProperty("cargoArguments", settings.cargoArguments)
        RustTasks.save(workspace, task, description)
        val stored = read(workspace, task)
        if (settings.interaction != stored.interaction || (settings.interaction == Interaction.EXTERNAL &&
                settings.externalInteractor != stored.externalInteractor)) {
            // the description is saved by now: what goes wrong from here on is told, not thrown
            try {
                problems.addAll(setInteractionLocked(workspace, task, settings.interaction, settings.externalInteractor))
            } catch (e: Exception) {
                problems.add("Could not change how $task is interacted with: ${e.message}")
            }
        }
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

    /**
     * The stored tests of a task, by their names: `tests/<name><input extension>` is the input of one.
     * A file that is the extension and nothing more names no test, and neither does one whose name starts
     * with a dot: the rule of the extension, testNames of tasks.ts, and of the testers.
     */
    fun testNames(workspace: RustWorkspace, task: String): List<String> {
        val directory = workspace.taskDirectory(task).resolve("tests")
        if (!Files.isDirectory(directory)) {
            return emptyList()
        }
        val names = ArrayList<String>()
        Files.newDirectoryStream(directory).use { files ->
            for (file in files) {
                val name = file.fileName.toString()
                if (Files.isRegularFile(file) && name.endsWith(workspace.inputExtension) &&
                    name.length > workspace.inputExtension.length && !name.startsWith(".")) {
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
     * @param opened the names of the tests the list was made from, when it was edited meanwhile (the dialog
     * of Edit Tests): only a test of those that is no longer in the list is removed. A test that got to the
     * disk since, kept by a stress run, say, stays. Without it every test on disk that is not in the list goes.
     * @throws java.io.IOException also when task.json cannot be read, before anything is changed
     */
    @Throws(java.io.IOException::class)
    fun writeTests(workspace: RustWorkspace, task: String, tests: List<TestData>,
                   opened: Collection<String>? = null): Unit = synchronized(workspace.tasksLock) {
        val description = descriptionToChange(workspace, task)
        val directory = workspace.taskDirectory(task).resolve("tests")
        Files.createDirectories(directory)
        val extensions = listOf(workspace.inputExtension, workspace.answerExtension, ".out")
        val onDisk = testNames(workspace, task)
        val before = if (opened == null) onDisk else onDisk.filter { it in opened }
        val names = ArrayList<String>()
        // a new test does not get the name of one that stays on disk either
        val taken = HashSet(tests.mapNotNull { it.name } + onDisk.filter { it !in before })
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
        // a test that stays without having been in the list stays switched off if it was
        val stays = onDisk.filter { it !in before && it !in names }
        disabledTests(workspace, task).filter { it in stays }.forEach { disabled.add(it) }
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
     * none, and the task is ready once that file is more than the template. Works with files, under the
     * lock of the tasks: not for the UI thread.
     *
     * @throws java.io.IOException if the task is not there any more, archived meanwhile: nothing is made of it then
     */
    @Throws(java.io.IOException::class)
    fun prepareStress(workspace: RustWorkspace, task: String): Stress = synchronized(workspace.tasksLock) {
        if (STRESS !in parts(workspace)) {
            return Stress.NO_TEMPLATE
        }
        if (!workspace.hasTask(task)) {
            throw java.io.IOException("there is no such task any more")
        }
        createPart(workspace, task, STRESS)
        if (isUntouched(workspace, task, STRESS)) Stress.NOT_WRITTEN else Stress.READY
    }
}
