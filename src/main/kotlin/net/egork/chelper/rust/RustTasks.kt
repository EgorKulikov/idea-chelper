package net.egork.chelper.rust

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.egork.chelper.submit.Web
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/**
 * Creating and archiving task crates, done the way the rust-competitive-helper command line tool does it,
 * so that the tool and the plugin can be used on the same workspace.
 */
object RustTasks {
    private val GSON = GsonBuilder().setPrettyPrinting().serializeNulls().disableHtmlEscaping().create()

    /**
     * A task that was created, or was there already. [problems] is what could not be done about the way it
     * is interacted with: the task is there all the same, and the user is to be told.
     */
    class Created(val task: String, val line: Int, val column: Int, val existed: Boolean,
                  val problems: List<String> = emptyList())

    /** More tests than this in a description is not a task: something else was sent to the port. */
    const val MAX_TESTS = 100

    /** A name from outside is not taken whole: this many characters of it are the name of the task. */
    const val MAX_NAME = 64

    /** The names Windows keeps for its devices, with any extension: no file or directory can have one. */
    private val DEVICES = setOf("con", "prn", "aux", "nul") + (1..9).map { "com$it" } + (1..9).map { "lpt$it" }

    /**
     * Crate name for a task: lower case letters, digits and underscores, [MAX_NAME] of them at most, and
     * not the name of a device of Windows, which gets `task_` before it.
     */
    fun taskName(name: String): String {
        val res = StringBuilder()
        for (c in name) {
            if (c in 'a'..'z' || c in 'A'..'Z') {
                res.append(c.lowercaseChar())
            } else if (c in '0'..'9') {
                if (res.isEmpty()) {
                    res.append("task_")
                }
                res.append(c)
            } else if (res.isNotEmpty() && !res.endsWith("_")) {
                res.append('_')
            }
        }
        if (res.isEmpty()) {
            res.append("task_").append(Random.nextInt(65536))
        }
        val cut = res.toString().take(MAX_NAME)
        return if (cut.lowercase() in DEVICES) "task_$cut" else cut
    }

    /** A task description in the format Competitive Companion sends. */
    fun manualTask(name: String, testType: String, interactive: Boolean, tests: Int): JsonObject {
        val task = JsonObject()
        task.addProperty("name", name)
        task.addProperty("group", "Manual")
        task.addProperty("url", "")
        task.addProperty("interactive", interactive)
        task.addProperty("timeLimit", 2000)
        val array = JsonArray()
        repeat(tests) {
            val test = JsonObject()
            test.addProperty("input", "")
            test.addProperty("output", "")
            array.add(test)
        }
        task.add("tests", array)
        task.addProperty("testType", testType)
        return task
    }

    fun parse(json: String): JsonObject = JsonParser.parseString(json).asJsonObject

    fun load(workspace: RustWorkspace, task: String): JsonObject? {
        val content = RustWorkspace.readOrNull(workspace.taskDirectory(task).resolve("task.json")) ?: return null
        return try {
            parse(content)
        } catch (e: Exception) {
            null
        }
    }

    fun save(workspace: RustWorkspace, task: String, description: JsonObject) {
        Files.writeString(workspace.taskDirectory(task).resolve("task.json"), GSON.toJson(description))
    }

    /** Anything but a plain value counts as absent: the description comes from outside. */
    private fun JsonObject.string(key: String, default: String = ""): String {
        val value = get(key)
        return if (value == null || !value.isJsonPrimitive) default else value.asString
    }

    /** The file of the templates directory with the short pieces of the templates, see [snippets]. */
    const val SNIPPETS = "snippets.rs"
    private val SNIPPET_START = listOf("//===", "#===")

    /**
     * The pieces of a snippets file by name: a piece starts after its "//=== name" line ("#=== name" where
     * that is what a comment looks like) and runs to the next such line, without the blank lines at its end. What is before the first piece is a comment.
     */
    fun snippets(text: String?): Map<String, String> {
        val result = HashMap<String, String>()
        var name: String? = null
        val piece = ArrayList<String>()
        fun close() {
            name?.let { result[it] = piece.dropLastWhile(String::isBlank).joinToString("\n") }
            piece.clear()
        }
        for (line in text.orEmpty().lines()) {
            val start = SNIPPET_START.firstOrNull { line.startsWith(it) }
            if (start != null) {
                close()
                name = line.removePrefix(start).trim().trim('=').trim()
            } else {
                piece.add(line)
            }
        }
        close()
        return result
    }

    /**
     * The text as the inside of a string literal of the language. File names and patterns of a task come
     * from the browser and are put between quotes by the templates.
     */
    fun rustLiteral(text: String, language: Language = Language.RUST): String {
        val result = StringBuilder()
        for (c in text) {
            when (c) {
                '\\' -> result.append("\\\\")
                '"' -> result.append("\\\"")
                '\n' -> result.append("\\n")
                '\r' -> result.append("\\r")
                '\t' -> result.append("\\t")
                else -> when {
                    c >= ' ' -> result.append(c)
                    language == Language.RUST -> result.append("\\u{").append(Integer.toHexString(c.code)).append('}')
                    // three octal digits: the same in C++ and in Python, and nothing after them is taken for more
                    else -> result.append('\\').append(String.format("%03o", c.code))
                }
            }
        }
        return result.toString()
    }

    private fun JsonObject.child(key: String): JsonObject? {
        val value = get(key)
        return if (value != null && value.isJsonObject) value.asJsonObject else null
    }

    /**
     * Whether the text is the name of a file and nothing more: no directory in it, no "..", no drive. The
     * name of the file a task reads or writes comes from the browser and ends up in the source of the task.
     */
    fun isBareFileName(name: String): Boolean =
        name.isNotBlank() && !name.contains('/') && !name.contains('\\') && !name.contains("..") && name != "." &&
            !name.matches(Regex("[A-Za-z]:.*"))

    private fun stream(source: JsonObject?, default: String): JsonObject {
        val res = JsonObject()
        var type = source?.string("type", default) ?: default
        // a file that is not just a name is not opened: the task reads and writes the standard streams
        val named = type != "file" || isBareFileName(source?.string("fileName") ?: "")
        if (!named) {
            type = default
        }
        res.addProperty("type", type)
        for (key in listOf("fileName", "pattern")) {
            val value = source?.get(key)
            res.add(key, if (value != null && value.isJsonPrimitive && (named || key != "fileName")) value else JsonNull.INSTANCE)
        }
        return res
    }

    /** Keeps the fields the Rust tooling knows about, in its order. */
    private fun normalize(source: JsonObject): JsonObject {
        val task = JsonObject()
        task.addProperty("name", source.string("name"))
        task.addProperty("group", source.string("group"))
        task.addProperty("url", Web.address(source.string("url")) ?: "")
        task.addProperty("interactive", source.string("interactive", "false") == "true")
        task.addProperty("timeLimit", source.string("timeLimit", "2000").toDoubleOrNull()?.toLong() ?: 2000L)
        val tests = JsonArray()
        val given: JsonElement? = source.get("tests")
        if (given != null && given.isJsonArray) {
            for (element in given.asJsonArray) {
                if (!element.isJsonObject) {
                    continue
                }
                val test = JsonObject()
                test.addProperty("input", element.asJsonObject.string("input"))
                test.addProperty("output", element.asJsonObject.string("output"))
                tests.add(test)
            }
        }
        task.add("tests", tests)
        val testType = source.string("testType", "single")
        task.addProperty("testType", if (testType == "multiNumber" || testType == "multiEof") testType else "single")
        task.add("input", stream(source.child("input"), "stdin"))
        task.add("output", stream(source.child("output"), "stdout"))
        task.addProperty("date", source.string("date", LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)))
        return task
    }

    private fun lines(path: Path): MutableList<String> =
        Files.readString(path).split('\n').map { it.trimEnd('\r') }.toMutableList().also {
            if (it.isNotEmpty() && it.last().isEmpty()) {
                it.removeAt(it.size - 1)
            }
        }

    private fun writeLines(path: Path, lines: List<String>) {
        Files.writeString(path, lines.joinToString("") { it + "\n" })
    }

    /**
     * Creates the crate of a task from the templates of the workspace and adds it to the workspace members.
     * If the task is there already, nothing changes.
     *
     * @param interaction how the task is interacted with, as New Task says it: a part to make, or the command
     * of a program. It is no part of the description: a description comes from the browser too, and what a
     * page sends must not become a command that is run. What could not be done about it does not undo the
     * task: it is in [Created.problems].
     * @throws IOException saying why the task was not created; nothing of it is left then
     */
    @Throws(IOException::class)
    fun create(workspace: RustWorkspace, source: JsonObject, interaction: RustTaskSettings.Interaction? = null,
               command: String = ""): Created = synchronized(workspace.tasksLock) {
        val created = createLocked(workspace, source)
        if (!created.existed && interaction != null && interaction != RustTaskSettings.Interaction.NONE &&
            interaction != RustTaskSettings.Interaction.CONSOLE &&
            (interaction != RustTaskSettings.Interaction.EXTERNAL || command.isNotBlank())) {
            val problems = try {
                RustTaskSettings.setInteraction(workspace, created.task, interaction, command)
            } catch (e: Exception) {
                listOf(e.message ?: e.toString())
            }
            Created(created.task, created.line, created.column, false, problems)
        } else {
            created
        }
    }

    private fun createLocked(workspace: RustWorkspace, source: JsonObject): Created {
        val task = normalize(source)
        val count = task.getAsJsonArray("tests").size()
        if (count > MAX_TESTS) {
            throw IOException("it has $count tests: more than $MAX_TESTS is not a task")
        }
        val root = workspace.root
        val rust = workspace.language == Language.RUST
        // only a cargo workspace lists its tasks: a CMake project finds them itself
        val manifest = if (rust) lines(root.resolve("Cargo.toml")) else ArrayList()
        // A crate that is there already is this task only if it says so: names that differ in
        // characters a crate name drops, or the same letter in another contest, get a crate of their own.
        val base = taskName(task.string("name"))
        var name = base
        var suffix = 2
        // the name of another package of the workspace, or of one the tasks depend on, is taken as well
        val packages = packageNames(workspace)
        while (manifest.any { it.contains("\"${workspace.member(name)}\"") } || Files.exists(workspace.taskDirectory(name)) ||
            (workspace.language == Language.CPP && isTakenTarget(name)) || isPartName(workspace, name) || name in packages) {
            // a name that is only in the way of the build is no task
            if (manifest.any { it.contains("\"${workspace.member(name)}\"") } || Files.exists(workspace.taskDirectory(name))) {
                // a line of the manifest with nothing behind it is no task either
                if (!Files.exists(workspace.taskDirectory(name))) {
                    throw IOException("Cargo.toml lists the task ${workspace.member(name)}, which has no directory: remove that line")
                }
                // what an archive could not delete is no task, and is not taken for one silently
                if (isLeftover(workspace, name)) {
                    throw leftover(workspace, name)
                }
                val existing = load(workspace, name)
                if (existing == null || isSameTask(existing, task)) {
                    return Created(name, 0, 0, true)
                }
            }
            name = base + "_" + suffix++
        }
        val templates = workspace.templates
        val extension = workspace.sourceExtension
        val snippets = snippets(RustWorkspace.readOrNull(templates.resolve("snippets$extension")))
        // a file of its own first, as in the workspaces of the command line tool, then the piece of the snippets file
        fun template(path: String): String? =
            RustWorkspace.readOrNull(templates.resolve(path + extension)) ?: snippets[path]
        fun required(path: String): String = template(path) ?: throw IOException("templates/$path$extension not found")
        fun file(path: String): String =
            RustWorkspace.readOrNull(templates.resolve(path)) ?: throw IOException("templates/$path not found")

        if (rust) {
            val members = manifest.indexOf("members = [")
            if (members == -1) {
                throw IOException("No 'members = [' line in Cargo.toml")
            }
            manifest.add(members + 1, "    \"${workspace.member(name)}\",")
        }

        // every template is read before anything is made: a project that lacks one gets no half of a task
        val directory = workspace.taskDirectory(name)
        val build = if (rust) file("build.rs") else ""
        val cargo = if (rust) file("Cargo.toml").replace("\$TASK", name) else ""

        val interactive = task.get("interactive").asBoolean
        val interactiveText = template(if (interactive) "interactive" else "classic")
        val site = task.string("group").split(' ').first().lowercase()
        var solve = (if (site.matches(Regex("[a-z0-9_-]+"))) template("sites/$site") else null)
            ?: required("sites/default")
        val invoke = template(when (task.string("testType")) {
            "multiNumber" -> "multi_number"
            "multiEof" -> "multi_eof"
            else -> "single"
        })
        if (invoke != null) {
            solve = fill(solve, "\$INVOKE", invoke)
        }
        if (interactiveText != null) {
            solve = fill(solve, "\$INTERACTIVE", interactiveText)
        }
        val input = task.getAsJsonObject("input")
        val output = task.getAsJsonObject("output")
        var main = required("main")
        main = main.replace("\$SOLVE", solve)
        if (interactiveText != null) {
            main = fill(main, "\$INTERACTIVE", interactiveText)
        }
        main = main.replace("//\$JSON\r\n", "").replace("//\$JSON\n", "").replace("\$JSON", "")
        var line = 1
        var column = 1
        val caret = main.indexOf("\$CARET")
        if (caret != -1) {
            for (c in main.substring(0, caret)) {
                if (c == '\n') {
                    line++
                    column = 0
                }
                column++
            }
        }
        main = main.replace("\$CARET", "")
        main = main.replace("\$TASK", name)
        main = when (input.string("type")) {
            "regex" -> fill(main, "\$INPUT", required("main/regex"))
            "file" -> fill(main, "\$INPUT", required("main/file_in"))
            else -> fill(main, "\$INPUT", required("main/stdin"))
        }
        main = fill(main, "\$OUTPUT", required(if (output.string("type") == "file") "main/file_out" else "main/stdout"))
        // What comes from the browser goes in last and in one pass, so that a value that looks like a
        // placeholder is never expanded itself. It goes between the quotes the templates put around it.
        val values = HashMap<String, String>()
        values["\$IN_FILE"] = rustLiteral(input.string("fileName"), workspace.language)
        values["\$OUT_FILE"] = rustLiteral(output.string("fileName"), workspace.language)
        if (input.string("pattern").isNotEmpty()) {
            values["\$PATTERN"] = rustLiteral(input.string("pattern"), workspace.language)
        }
        main = Regex("\\$(IN_FILE|OUT_FILE|PATTERN)").replace(main) { values[it.value] ?: it.value }
        // a workspace whose templates have a tester file for every task, as the command line tool's do
        var tester = if (rust) template("tester") else null
        if (tester != null) {
            tester = tester.replace("\$TIME_LIMIT", task.get("timeLimit").asLong.toString())
            tester = tester.replace("\$TASK", name)
            if (interactiveText != null) {
                tester = tester.replace("\$INTERACTIVE", interactiveText)
            }
        }

        // the task is made, and unmade if it cannot be made whole; the workspace is told of it last
        try {
            Files.createDirectories(workspace.sourceDirectory(name))
            Files.createDirectories(directory.resolve("tests"))
            task.getAsJsonArray("tests").forEachIndexed { i, test ->
                Files.writeString(directory.resolve("tests").resolve("${i + 1}${workspace.inputExtension}"),
                    test.asJsonObject.string("input"))
                Files.writeString(directory.resolve("tests").resolve("${i + 1}${workspace.answerExtension}"),
                    test.asJsonObject.string("output"))
            }
            Files.writeString(workspace.mainFile(name), main)
            save(workspace, name, task)
            if (tester != null) {
                Files.writeString(directory.resolve("src").resolve("tester.rs"), tester)
            }
            if (rust) {
                Files.writeString(directory.resolve("build.rs"), build)
                Files.writeString(directory.resolve("Cargo.toml"), cargo)
                writeLines(root.resolve("Cargo.toml"), manifest)
            }
        } catch (e: Exception) {
            try {
                deleteRecursively(directory)
            } catch (ignored: Exception) {
            }
            throw e
        }
        return Created(name, line, column, false)
    }

    /**
     * Puts a piece in the place of its placeholder. A piece that is empty takes the line of a
     * placeholder that is alone on it away, so that it leaves no empty line behind.
     */
    private fun fill(text: String, placeholder: String, piece: String): String =
        if (piece.isBlank()) {
            text.replace(Regex("(?m)^[ \\t]*" + Regex.escape(placeholder) + "[ \\t]*\\r?\\n"), "").replace(placeholder, "")
        } else {
            text.replace(placeholder, piece)
        }

    /**
     * Whether a C++ task of that name would get in the way: a task is a program of the CMake project,
     * next to the tools of the project, the parts of the other tasks and what cmake itself calls so.
     */
    private fun isTakenTarget(name: String): Boolean =
        name in setOf("all", "clean", "help", "install", "test", "package", "tasks", "chelper_tester", "chelper_inliner",
            "chelper_tests") ||
            listOf("_all", "_submission", "_inlined", "_checked", "_checker", "_interactor", "_run_twice", "_stress", "_extra_tests",
                "_brute").any { name.endsWith(it) }

    private fun isSameTask(existing: JsonObject, created: JsonObject): Boolean {
        val url = existing.string("url")
        if (url.isNotEmpty() && created.string("url").isNotEmpty()) {
            return url == created.string("url")
        }
        return existing.string("name") == created.string("name") && existing.string("group") == created.string("group")
    }

    /** "Codeforces - Round 1 (Codeforces)" style groups are reduced to the contest name. */
    fun contestName(group: String): String {
        val at = group.indexOf('-')
        if (at == -1) {
            return group
        }
        val before = group.substring(0, at).trim()
        val after = group.substring(at + 1).trim()
        return if (before.isNotEmpty() && after.contains(before)) after else group
    }

    /** How long the name of a contest may be in the name of its folder, in UTF-16 units. */
    private const val LONGEST_CONTEST = 120

    /** What is no part of the name of a file: what Windows or any system has no names with, and the control characters. */
    private val NOT_IN_NAMES = Regex("[:/\\\\*?\"<>|\\u0000-\\u001f\\u007f]")

    /**
     * The name of a contest as it is in the name of its folder in the archive. It is what the page of a
     * judge says, so anything may be in it: a character that cannot be in the name of a file, on Windows or
     * anywhere, and a control character become `_`, no more than [LONGEST_CONTEST] of it is taken, never
     * half of a character that is two units, and it does not end with a dot or a space, which Windows drops.
     */
    fun contestFolderName(group: String): String {
        var contest = contestName(group).replace(NOT_IN_NAMES, "_")
        if (contest.length > LONGEST_CONTEST) {
            contest = contest.substring(0, if (Character.isHighSurrogate(contest[LONGEST_CONTEST - 1])) LONGEST_CONTEST - 1 else LONGEST_CONTEST)
        }
        return contest.trimEnd(' ', '.')
    }

    enum class Archive { DELETE, SOLUTION, SOLUTION_AND_TESTS }

    private fun libraryTestTemplate(workspace: RustWorkspace): String? =
        if (workspace.libraryTests == null || workspace.language != Language.RUST) null
        else RustWorkspace.readOrNull(workspace.templates.resolve("library_test.rs"))

    /**
     * Whether the workspace is set up for tasks to be archived as tests. A Rust one says how a task becomes
     * a test with a template; in a C++ or Python one the task is kept as it is, in the directory of the
     * tests, and the tools of the project run every task there as a test.
     */
    fun canArchiveWithTests(workspace: RustWorkspace): Boolean =
        if (workspace.language != Language.RUST || workspace.processTester) workspace.libraryTests != null
        else libraryTestTemplate(workspace) != null

    /**
     * Whether a task of that name would have the name of a part of another: where the parts of a Rust task
     * are programs, the checker of the task a is the program a_checker.
     */
    private fun isPartName(workspace: RustWorkspace, name: String): Boolean = partNamed(workspace, name) != null

    /** The part a task of that name would have the name of, see [isPartName]: the first of them by name. */
    private fun partNamed(workspace: RustWorkspace, name: String): String? =
        if (!workspace.processTester) null else RustTaskSettings.parts(workspace).firstOrNull { name.endsWith("_$it") }

    /** Where the sources of the tasks that are kept as tests are: the examples of the crate the tests are of. */
    private fun keptSources(tests: Path): Path = tests.toAbsolutePath().parent.resolve("examples")

    private fun attribute(condition: String): String = "#\\s*\\[\\s*cfg\\s*\\(\\s*$condition\\s*\\)\\s*\\]"

    private const val FEATURE = "feature\\s*=\\s*\"[^\"]*\""
    private val MODULE = Regex("(?m)^([ \\t]*)((?:pub(?:\\s*\\([^)]*\\))?\\s+)?mod\\s+)([A-Za-z_][A-Za-z0-9_]*)\\s*;")

    /**
     * A task as one source file that stands on its own outside its crate, for the library_test template:
     * its main.rs with the modules it keeps in other files of its src directory put in place, and with
     * the conditions that only its own build knows settled. Those are `#[cfg(feature = "...")]`, which
     * marks what is for running the task locally and holds there, `#[cfg(<part>)]`, which holds if the
     * task has that part, and `#[cfg(not(...))]` of either.
     *
     * Only those plain attributes are understood. A source that would not stand on its own is refused:
     * one that uses a feature or a part in another way (`all(...)`, `cfg_attr`, `cfg!`), one with a
     * module whose file is not found, and one with a tester.rs the workspace has no template for.
     *
     * @throws IOException saying why the task cannot be made into one file
     */
    @Throws(IOException::class)
    fun standaloneSource(workspace: RustWorkspace, name: String): String {
        val sources = workspace.taskDirectory(name).resolve("src")
        if (Files.isRegularFile(sources.resolve("tester.rs")) && !Files.isRegularFile(workspace.templates.resolve("tester.rs"))) {
            throw IOException("it has a tester.rs of its own, which the templates of the project no longer make; " +
                "move what it sets up to parts of the task")
        }
        val parts = RustTaskSettings.parts(workspace)
        var source = lines(workspace.mainFile(name)).joinToString("\n")
        // the modules main.rs keeps in files of their own
        val problems = ArrayList<String>()
        source = MODULE.replace(source) { match ->
            val module = match.groupValues[3]
            val file = sources.resolve("$module.rs")
            if (!Files.isRegularFile(file)) {
                // a part the task does not have is still named, under a condition that is settled below
                if (module !in parts) {
                    problems.add("the file of its module $module is not src/$module.rs")
                }
                match.value
            } else {
                val text = lines(file).joinToString("\n")
                MODULE.find(text)?.let {
                    problems.add("its module $module has a module in a file of its own, ${it.groupValues[3]}")
                }
                match.groupValues[1] + match.groupValues[2] + module + " {\n" + text + "\n}"
            }
        }
        if (problems.isNotEmpty()) {
            throw IOException(problems[0])
        }
        fun settle(condition: String, holds: Boolean) {
            for ((written, value) in listOf(condition to holds, "not\\s*\\(\\s*$condition\\s*\\)" to !holds)) {
                source = if (value) {
                    // the attribute goes: alone on its line with the line, otherwise just itself
                    source.replace(Regex("(?m)^[ \\t]*${attribute(written)}[ \\t]*\\r?\\n"), "")
                        .replace(Regex("${attribute(written)}[ \\t]*"), "")
                } else {
                    source.replace(Regex(attribute(written)), "#[cfg(any())]")
                }
            }
        }
        settle(FEATURE, true)
        for (part in parts) {
            settle(Regex.escape(part), Files.isRegularFile(RustTaskSettings.partFile(workspace, name, part)))
        }
        // what is left of them is written in a way that is not understood
        val word = Regex("\\b(${(listOf("feature") + parts).joinToString("|") { Regex.escape(it) }})\\b")
        for (use in Regex("\\bcfg(?:_attr)?\\s*!?\\s*\\(").findAll(source)) {
            var depth = 1
            var end = use.range.last + 1
            while (end < source.length && depth > 0) {
                when (source[end]) {
                    '(' -> depth++
                    ')' -> depth--
                }
                end++
            }
            val condition = source.substring(use.range.first, end)
            val found = word.find(condition.substring(use.value.length))
            if (found != null) {
                val line = source.substring(0, use.range.first).count { it == '\n' } + 1
                throw IOException("${found.value} is used in a condition that is not a plain #[cfg(...)] attribute: " +
                    condition.replace(Regex("\\s+"), " ").take(80) + " (line $line of the task as one file)")
            }
        }
        return source
    }

    /** The test a task becomes when archived with tests: the workspace's template, filled in. */
    fun libraryTest(workspace: RustWorkspace, name: String, template: String, timeLimit: Long): String {
        // the source of the task goes in last: whatever it contains is not a placeholder
        return template.replace("\$TASK", name).replace("\$TIME_LIMIT", timeLimit.toString())
            .replace("\$MAIN", standaloneSource(workspace, name))
    }

    /** The tasks of the workspace by contest, contests and tasks in alphabetical order. */
    fun contests(workspace: RustWorkspace): Map<String, List<String>> {
        val result = java.util.TreeMap<String, MutableList<String>>()
        val tasks = workspace.tasks
        if (!Files.isDirectory(tasks)) {
            return result
        }
        Files.newDirectoryStream(tasks).use { directories ->
            for (directory in directories) {
                val name = directory.fileName.toString()
                if (!workspace.hasTask(name)) {
                    continue
                }
                val contest = contestName(load(workspace, name)?.string("group") ?: "")
                result.getOrPut(contest.ifBlank { net.egork.chelper.ArchiveDialog.NO_CONTEST }) { ArrayList() }.add(name)
            }
        }
        result.values.forEach { it.sort() }
        return result
    }

    /**
     * Removes the crate of a task. Unless it is just deleted, the task is kept in the folder of its contest,
     * `archive/<year>/<month>/<date> - <contest>/`: its solution as `<task>.<ext>`, its description with its
     * tests as `<task>.json`, and everything else it has in the directory `<task>/`, under its path in the
     * task ([archivedFiles]). With tests, the task also becomes a test in the directory the workspace
     * names for that.
     *
     * Everything is checked before anything is written; then the archive is written, then what goes to the
     * directory of the tests, then the workspace forgets the task, and its directory goes last. A task
     * whose directory could not be deleted is archived all the same: that is what is returned.
     *
     * @return what could not be done once the task was archived, for the user to be told
     * @throws IOException saying why the task was not archived, or not deleted
     */
    @Throws(IOException::class)
    fun archive(workspace: RustWorkspace, name: String, mode: Archive): List<String> = synchronized(workspace.tasksLock) {
        archiveLocked(workspace, name, mode)
    }

    /** A path as it is said to the user: from the root of the project, with forward slashes. */
    private fun shown(workspace: RustWorkspace, path: Path): String = try {
        workspace.root.relativize(path).toString().replace('\\', '/')
    } catch (e: IllegalArgumentException) {
        path.toString()
    }

    /**
     * The directories a build makes, and the one of a checkout: they are that in the directory of a task
     * itself only. Deeper in it, a directory called so is the user's, and is kept as any other.
     */
    private val BUILT = setOf("target", "build", ".git")

    /**
     * Whether a path of a task, from its directory with forward slashes, is what a build or a run leaves,
     * and no part of the task: the directories of [BUILT] in the directory of the task, a `__pycache__`
     * wherever it is, which nobody makes but Python, and the outputs a run writes next to the tests, see
     * [runOutputs]. Any other file ending `.out`, in the directory of the tests too, is a file of the user.
     */
    private fun isLeftByRuns(path: String, isDirectory: Boolean, outputs: Set<String>): Boolean {
        val name = path.substringAfterLast('/')
        return if (isDirectory) name == "__pycache__" || (path == name && name in BUILT) else path in outputs
    }

    /**
     * What a run of a task writes next to its tests, by the paths from its directory: `tests/<test>.out`
     * for every test it has. A `.out` there that is of no test was not written by a run: it is kept with
     * the task.
     */
    private fun runOutputs(workspace: RustWorkspace, name: String): Set<String> =
        RustTaskSettings.testNames(workspace, name).map { "tests/$it.out" }.toSet()

    /** The files of the stored tests of a task, by their paths from its directory: its inputs and its answers. */
    private fun testFiles(workspace: RustWorkspace, name: String): Set<String> =
        RustTaskSettings.testNames(workspace, name)
            .flatMap { listOf("tests/$it${workspace.inputExtension}", "tests/$it${workspace.answerExtension}") }.toSet()

    /**
     * The files under a directory by their paths from it, with forward slashes, in alphabetical order.
     * What [skipped] says of the path of a file leaves it out, and of a directory all that is in it. A link
     * is followed to a file, and not to a directory.
     */
    private fun tree(directory: Path, skipped: (path: String, isDirectory: Boolean) -> Boolean = { _, _ -> false }): List<String> {
        val result = ArrayList<String>()
        if (!Files.isDirectory(directory)) {
            return result
        }
        fun relative(path: Path) = directory.relativize(path).toString().replace('\\', '/')
        Files.walkFileTree(directory, object : java.nio.file.SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult =
                if (dir != directory && skipped(relative(dir), true))
                    java.nio.file.FileVisitResult.SKIP_SUBTREE
                else java.nio.file.FileVisitResult.CONTINUE

            override fun visitFile(file: Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                val path = relative(file)
                if ((attrs.isRegularFile || (attrs.isSymbolicLink && Files.isRegularFile(file))) && !skipped(path, false)) {
                    result.add(path)
                }
                return java.nio.file.FileVisitResult.CONTINUE
            }
        })
        return result.sorted()
    }

    /** A text as it is compared with what a template gives: without `\r` and without the empty lines at its end. */
    private fun compared(text: String): List<String> = text.replace("\r", "").split('\n').dropLastWhile { it.isEmpty() }

    /** Whether the file is what the template gives; a file that cannot be read as text is not. */
    private fun isAsTemplate(file: Path, template: String?): Boolean {
        val text = RustWorkspace.readOrNull(file) ?: return false
        return template != null && compared(text) == compared(template)
    }

    /** The tester file the templates of a project whose tester is a library give a task now, if they give one. */
    private fun testerTemplate(workspace: RustWorkspace, name: String, task: JsonObject?): String? {
        val templates = workspace.templates
        val snippets = snippets(RustWorkspace.readOrNull(templates.resolve("snippets.rs")))
        fun template(path: String): String? = RustWorkspace.readOrNull(templates.resolve("$path.rs")) ?: snippets[path]
        var tester = template("tester") ?: return null
        tester = tester.replace("\$TIME_LIMIT", (task?.string("timeLimit")?.toDoubleOrNull()?.toLong() ?: 2000L).toString())
            .replace("\$TASK", name)
        template(if (task?.string("interactive") == "true") "interactive" else "classic")?.let {
            tester = tester.replace("\$INTERACTIVE", it)
        }
        return tester
    }

    /**
     * What is archived of a task besides its main file and its description: the files of its directory,
     * however deep, by their paths from it. Not its task.json and not its main source, which are archived
     * under the name of the task; not the inputs and the answers of its stored tests, which are in the
     * archived description, while whatever else its directory `tests` has, a file the tests read or a
     * directory, is a file as any other; not what a build or a run left ([isLeftByRuns]). Of a Rust task not
     * the Cargo.toml and the build.rs that are what the templates give for it now, and not the
     * src/tester.rs of a project whose tester is a library that is.
     */
    private fun archivedFiles(workspace: RustWorkspace, name: String, task: JsonObject?): List<String> {
        val directory = workspace.taskDirectory(name)
        val main = directory.relativize(workspace.mainFile(name)).toString().replace('\\', '/')
        val tests = testFiles(workspace, name)
        val outputs = runOutputs(workspace, name)
        val result = tree(directory) { path, isDirectory ->
            isLeftByRuns(path, isDirectory, outputs) || (!isDirectory && (path == "task.json" || path == main || path in tests))
        }.toMutableList()
        if (workspace.language == Language.RUST) {
            val templates = workspace.templates
            if (isAsTemplate(directory.resolve("Cargo.toml"), RustWorkspace.readOrNull(templates.resolve("Cargo.toml"))?.replace("\$TASK", name))) {
                result.remove("Cargo.toml")
            }
            if (isAsTemplate(directory.resolve("build.rs"), RustWorkspace.readOrNull(templates.resolve("build.rs")))) {
                result.remove("build.rs")
            }
            if (!workspace.processTester && isAsTemplate(directory.resolve("src").resolve("tester.rs"), testerTemplate(workspace, name, task))) {
                result.remove("src/tester.rs")
            }
        }
        return result
    }

    /**
     * A file of a task is not archived under a name with a `:` in it, in any of the directories it is in:
     * on Windows that is a drive, or no name at all, so the archive could not be read back there, and
     * Restore Task refuses such a path wherever it runs. It is said while the task is still there, with
     * the file named.
     */
    private fun checkArchivable(files: List<String>) {
        files.firstOrNull { it.contains(':') }?.let {
            throw IOException("the task has the file $it, and a name with a ':' in it cannot be archived: rename it")
        }
    }

    /** Copies files of one directory to another by their paths from it, making the directories they are in. */
    private fun copyTree(from: Path, to: Path, files: List<String>) {
        for (file in files) {
            val target = to.resolve(file)
            Files.createDirectories(target.parent)
            Files.copy(from.resolve(file), target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /**
     * A task is not archived under a name that is in the folder as a file of another: `<task>.<ext>` is
     * there without a `<task>.json`, and the folder has the description of a task P with `P_` the start of
     * the name. That is how the archives of earlier versions named the files of a task.
     */
    private fun checkName(workspace: RustWorkspace, name: String, folder: Path) {
        val extension = workspace.sourceExtension
        if (Files.isRegularFile(folder.resolve(name + extension)) && !Files.isRegularFile(folder.resolve("$name.json"))) {
            // the shortest of them
            var end = name.indexOf('_')
            while (end != -1) {
                val owner = name.substring(0, end)
                if (owner.isNotEmpty() && Files.isRegularFile(folder.resolve("$owner.json"))) {
                    throw IOException("the archive ${shown(workspace, folder)} has $name$extension as a file of the task " +
                        "$owner: rename this task")
                }
                end = name.indexOf('_', end + 1)
            }
        }
    }

    /**
     * What an earlier archive of the task has in the folder, by the names there, for the new one to replace
     * it: its solution and its description, its directory `<task>/`, and the files an earlier version
     * wrote next to the solution: `<task>_<name>` for the names in "files" of the old description,
     * `<task>_<module>.<ext>` for the modules the old archived solution declares and for the parts the
     * project has. A module or a part that has a description of its own, `<task>_<module>.json`, is a task
     * of the folder that is called so, and is none of them. Nothing more than the directory is where the
     * folder has neither the solution nor the description of the task.
     */
    private fun earlierArchive(workspace: RustWorkspace, name: String, folder: Path): List<String> {
        val extension = workspace.sourceExtension
        val rust = workspace.language == Language.RUST
        val result = LinkedHashSet<String>()
        if (Files.isDirectory(folder.resolve(name))) {
            result.add(name)
        }
        val solution = RustWorkspace.readOrNull(folder.resolve(name + extension))
        val description = RustWorkspace.readOrNull(folder.resolve("$name.json"))
        if (solution != null || description != null) {
            val flat = LinkedHashSet<String>()
            val listed = try {
                description?.let { parse(it).get(FILES) }
            } catch (e: Exception) {
                // a description that cannot be read lists nothing
                null
            }
            if (listed != null && listed.isJsonArray) {
                for (element in listed.asJsonArray) {
                    if (element.isJsonPrimitive && element.asJsonPrimitive.isString) {
                        val plain = if (rust && element.asString.startsWith("src/")) element.asString.substring(4) else element.asString
                        if (isPlainName(plain)) {
                            flat.add("${name}_$plain")
                        }
                    }
                }
            }
            val modules = (if (rust) MODULE.findAll(solution ?: "").map { it.groupValues[3] }.toList() else emptyList()) +
                RustTaskSettings.parts(workspace)
            for (module in modules) {
                if (!Files.isRegularFile(folder.resolve("${name}_$module.json"))) {
                    flat.add("${name}_$module$extension")
                }
            }
            flat.filterTo(result) { Files.isRegularFile(folder.resolve(it)) }
        }
        listOf(name + extension, "$name.json").filterTo(result) { Files.exists(folder.resolve(it)) }
        return result.toList()
    }

    /**
     * Writes the archive of a task to the folder of its contest, in place of an earlier one of it, see
     * [earlierArchive], so that the folder has one of the two whole, whatever fails: a disk that fills up
     * while the new one is copied must not have cost the one that was there.
     *
     * The new one is written next to where it goes first, as `.<name>.new` for each of its three names,
     * the solution, the description and the directory of the files: no task is called so. Only when all
     * of it is there is the earlier one moved aside, to the directory `.<task>.old`, the new one moved in,
     * and the earlier one deleted. If a move fails, what was moved is moved back, and the folder is as it
     * was. A replacement that was stopped between the two moves is undone by the next archive of the
     * task, before it writes anything. The rule of the extension, replaceArchive of tasks.ts.
     *
     * @param write writes the new archive: it is given where the solution, the description and the
     * directory of the files go for now
     */
    private fun replaceArchive(workspace: RustWorkspace, name: String, folder: Path,
                               write: (solution: Path, description: Path, files: Path) -> Unit) {
        // the solution, the description, the directory of the files
        val names = listOf(name + workspace.sourceExtension, "$name.json", name)
        fun staged(one: String): Path = folder.resolve(".$one.new")
        val aside = folder.resolve(".$name.old")
        fun clear() {
            for (one in names) {
                deleteRecursively(staged(one))
            }
        }
        Files.createDirectories(folder)
        // A replacement that was stopped (the editor was killed) after the earlier archive was moved aside
        // and before the new one was in place left the only copy of the earlier one in `.<task>.old`:
        // what the folder does not have is moved back from there before anything is deleted. If that
        // fails, so does the archive, and the copy stays where it is.
        if (Files.isDirectory(aside, LinkOption.NOFOLLOW_LINKS)) {
            for (one in (aside.toFile().list() ?: emptyArray()).sorted()) {
                if (!Files.exists(folder.resolve(one), LinkOption.NOFOLLOW_LINKS)) {
                    Files.move(aside.resolve(one), folder.resolve(one))
                }
            }
        }
        // what is left of an archive that was stopped half way: the folder has its archive in place now
        clear()
        deleteRecursively(aside)
        try {
            write(staged(names[0]), staged(names[1]), staged(names[2]))
        } catch (e: Exception) {
            attempt { clear() }
            throw e
        }
        val earlier = earlierArchive(workspace, name, folder)
        val movedAside = ArrayList<String>()
        val movedIn = ArrayList<String>()
        try {
            if (earlier.isNotEmpty()) {
                Files.createDirectory(aside)
            }
            for (one in earlier) {
                Files.move(folder.resolve(one), aside.resolve(one))
                movedAside.add(one)
            }
            for (one in names) {
                // a task with no other files has no directory in the archive
                if (Files.exists(staged(one))) {
                    Files.move(staged(one), folder.resolve(one))
                    movedIn.add(one)
                }
            }
        } catch (e: Exception) {
            // What cannot be put back is left: the error that is told is the one that stopped the archive.
            for (one in movedIn.reversed()) {
                attempt { deleteRecursively(folder.resolve(one)) }
            }
            for (one in movedAside.reversed()) {
                attempt { Files.move(aside.resolve(one), folder.resolve(one)) }
            }
            // only if it is empty: what could not be moved back stays where it can be found
            attempt { Files.deleteIfExists(aside) }
            attempt { clear() }
            throw e
        }
        // the new archive is in place: an earlier one that cannot be deleted is taken away by the next archive
        attempt { deleteRecursively(aside) }
    }

    /**
     * The names a task of a Rust project cannot have because a package of the workspace has them: the
     * members of the workspace manifest that are outside the directory of the tasks, by the name of their
     * directory, and the dependencies the template of the manifest of a task names.
     */
    internal fun packageNames(workspace: RustWorkspace): Set<String> {
        if (workspace.language != Language.RUST) {
            return emptySet()
        }
        val result = HashSet<String>()
        fun uncommented(text: String) = text.replace("\r", "").split('\n').joinToString("\n") { it.substringBefore('#') }
        val manifest = uncommented(RustWorkspace.readOrNull(workspace.root.resolve("Cargo.toml")) ?: "")
        Regex("(?s)(?:^|\\n)\\s*members\\s*=\\s*\\[(.*?)]").find(manifest)?.let { members ->
            for (member in Regex("\"([^\"]*)\"|'([^']*)'").findAll(members.groupValues[1])) {
                val path = (member.groupValues[1] + member.groupValues[2]).replace('\\', '/').trimEnd('/')
                if (!path.startsWith(workspace.settings.tasksDirectory + "/")) {
                    result.add(path.substringAfterLast('/'))
                }
            }
        }
        var dependencies = false
        for (line in uncommented(RustWorkspace.readOrNull(workspace.templates.resolve("Cargo.toml")) ?: "").split('\n')) {
            val header = Regex("\\s*\\[+\\s*([^\\]]*?)\\s*]+\\s*").matchEntire(line)
            if (header != null) {
                val keys = header.groupValues[1].split('.').map { it.trim().trim('"', '\'') }
                val at = keys.indexOfLast { it == "dependencies" || it == "dev-dependencies" || it == "build-dependencies" }
                dependencies = at != -1 && at == keys.size - 1
                if (at != -1 && at == keys.size - 2) {
                    result.add(keys.last())
                }
            } else if (dependencies) {
                Regex("\\s*([A-Za-z0-9_-]+|\"[^\"]*\"|'[^']*')\\s*(?:\\.[^=]*)?=.*").matchEntire(line)?.let {
                    result.add(it.groupValues[1].trim('"', '\''))
                }
            }
        }
        result.remove("")
        return result
    }

    private fun archiveLocked(workspace: RustWorkspace, name: String, mode: Archive): List<String> {
        val root = workspace.root
        val rust = workspace.language == Language.RUST
        val directory = workspace.taskDirectory(name)
        // the test a task becomes is moved only once the archive is written and the workspace has forgotten the task
        var move: Pair<Path, Path>? = null
        // what goes to the directory of the tests, written once the archive is; and what was made there by then
        var toTests: (() -> Unit)? = null
        val made = ArrayList<Path>()
        if (mode != Archive.DELETE) {
            // ---- 1. everything that can be found out is found out before anything is written ----
            if (!Files.isRegularFile(workspace.mainFile(name))) {
                throw java.nio.file.NoSuchFileException(workspace.mainFile(name).toString())
            }
            val task = load(workspace, name)
            val date = try {
                LocalDate.parse(task?.string("date") ?: "")
            } catch (e: Exception) {
                LocalDate.now()
            }
            val contest = contestFolderName(task?.string("group") ?: "")
            val folder = String.format("%d.%02d.%02d - %s", date.year, date.monthValue, date.dayOfMonth, contest)
            val path = workspace.archive.resolve(date.year.toString())
                .resolve(String.format("%02d", date.monthValue)).resolve(folder.trimEnd(' ', '.'))
            val files = archivedFiles(workspace, name, task)
            checkArchivable(files)
            checkName(workspace, name, path)
            // the test is made first: a task that cannot become one is left as it is
            val kept = if (mode == Archive.SOLUTION_AND_TESTS && !rust) {
                val tests = workspace.libraryTests
                    ?: throw IOException("The project does not say where tasks are kept as tests: switch that on " +
                        "in the project settings")
                if (Files.exists(tests.resolve(name))) {
                    throw IOException("it cannot be archived with tests: there is a test called $name already. " +
                        "Archive it without them")
                }
                tests.resolve(name)
            } else null
            // where the tester runs programs, a Rust task is kept as an example of the library, a program
            // that is built with it, next to its description and its tests
            val example = if (mode == Archive.SOLUTION_AND_TESTS && workspace.processTester) {
                val tests = workspace.libraryTests
                    ?: throw IOException("The project does not say where tasks are kept as tests: switch that on " +
                        "in the project settings")
                // every name that is written there: the example, the parts next to it, the directory of the tests
                val written = listOf(tests.resolve(name), keptSources(tests).resolve("$name.rs")) +
                    RustTaskSettings.parts(workspace).filter { RustTaskSettings.hasPart(workspace, name, it) }
                        .map { keptSources(tests).resolve(RustTaskSettings.partFile(workspace, name, it).fileName.toString()) }
                if (written.any { Files.exists(it) }) {
                    throw IOException("it cannot be archived with tests: there is a test called $name already. " +
                        "Archive it without them")
                }
                try {
                    standaloneSource(workspace, name)
                } catch (e: IOException) {
                    throw IOException("it cannot be archived with tests: ${e.message}. Archive it without them", e)
                }
            } else null
            val test = if (mode != Archive.SOLUTION_AND_TESTS || !rust || workspace.processTester) null else {
                val template = libraryTestTemplate(workspace)
                    ?: throw IOException("The project does not say how a task becomes a test: it needs " +
                        "the library_test.rs template, and unit tests switched on in the project settings")
                val tests = workspace.libraryTests!!
                if (Files.exists(tests.resolve("$name.rs")) || Files.exists(tests.resolve(name))) {
                    throw IOException("it cannot be archived with tests: there is a test called $name already. " +
                        "Archive it without them")
                }
                val timeLimit = task?.string("timeLimit")?.toDoubleOrNull()?.toLong() ?: 2000L
                try {
                    libraryTest(workspace, name, template, timeLimit)
                } catch (e: IOException) {
                    throw IOException("it cannot be archived with tests: ${e.message}. Archive it without them", e)
                }
            }
            // the description of the task with the tests it has now: what Restore Task needs besides the
            // files. It names none of them: they are in the directory of the task in the folder.
            val description = archivedDescription(workspace, name, task)
            description.remove(FILES)

            // ---- 2. the archive: the solution, the description, and the files of the task under their
            // paths, all as they are, byte for byte; and only when they are written does what an earlier
            // archive of this task left go ----
            replaceArchive(workspace, name, path) { solution, described, others ->
                Files.copy(workspace.mainFile(name), solution)
                Files.writeString(described, GSON.toJson(description) + "\n")
                copyTree(directory, others, files)
            }

            // ---- 3. what goes to the directory of the tests; nothing of the task is moved yet. Nothing
            // that is written there was there, and each is noted before it is made: see the roll back ----
            toTests = {
            if (example != null) {
                val tests = workspace.libraryTests!!
                val sources = keptSources(tests)
                Files.createDirectories(sources)
                made.add(tests.resolve(name))
                Files.createDirectories(tests.resolve(name))
                made.add(sources.resolve("$name.rs"))
                Files.writeString(sources.resolve("$name.rs"), example + "\n")
                for (part in RustTaskSettings.parts(workspace)) {
                    if (RustTaskSettings.hasPart(workspace, name, part)) {
                        val file = RustTaskSettings.partFile(workspace, name, part)
                        made.add(sources.resolve(file.fileName.toString()))
                        Files.copy(file, sources.resolve(file.fileName.toString()))
                    }
                }
                Files.writeString(tests.resolve(name).resolve("task.json"), GSON.toJson(description) + "\n")
                // the tester runs a program of the setters there: the files of the task that are outside
                // its sources, where they were, its tests and what else their directory has among them.
                // The manifest and the build script of its crate are none.
                Files.createDirectories(tests.resolve(name).resolve("tests"))
                val outputs = runOutputs(workspace, name)
                copyTree(directory, tests.resolve(name), tree(directory) { file, isDirectory ->
                    isLeftByRuns(file, isDirectory, outputs) || file == "task.json" || file == "src" || file == "Cargo.toml" || file == "build.rs"
                })
            }
            if (test != null) {
                val tests = workspace.libraryTests!!
                Files.createDirectories(tests)
                made.add(tests.resolve("$name.rs"))
                Files.writeString(tests.resolve("$name.rs"), test)
                move = directory.resolve("tests") to tests.resolve(name)
            }
            if (kept != null) {
                // the task as it is, however deep its files are: its sources, its description and its
                // tests, less what a build or a run left
                made.add(kept)
                Files.createDirectories(kept.resolve("tests"))
                val outputs = runOutputs(workspace, name)
                copyTree(directory, kept, tree(directory) { file, isDirectory -> isLeftByRuns(file, isDirectory, outputs) })
            }
            }
        }
        // the text of the manifest before the task was taken off it, and whether its tests were moved
        var listed: String? = null
        var moved = false
        try {
            toTests?.invoke()
            // ---- 4. the workspace forgets the task before its files go: a directory that cannot be deleted
            // whole must not be left as a member that has no manifest. Its line is found the way it is when a
            // task is created: the one that names the member.
            if (rust) {
                val manifest = root.resolve("Cargo.toml")
                val before = Files.readString(manifest)
                val left = lines(manifest).filter { !it.contains("\"${workspace.member(name)}\"") }
                listed = before
                writeLines(manifest, left)
            }
            // ---- 5. the tests of the task become the tests of the test it became ----
            move?.let { (from, to) ->
                Files.move(from, to)
                moved = true
            }
        } catch (e: Exception) {
            // The task is put back as it was, to be archived again: its tests where they were, its line in
            // the manifest, and nothing of it among the tests. The archive that was written may stay.
            // What cannot be put back is left: the error that is told is the one that stopped the archive.
            if (moved) {
                move?.let { (from, to) -> attempt { Files.move(to, from) } }
            }
            listed?.let { text -> attempt { Files.writeString(root.resolve("Cargo.toml"), text) } }
            for (path in made.reversed()) {
                attempt { deleteRecursively(path) }
            }
            throw e
        }
        // ---- 6. the directory of the task ----
        if (mode == Archive.DELETE) {
            try {
                deleteRecursively(directory)
            } catch (e: Exception) {
                // A task that was to be deleted and could not be is a task still: the workspace knows it
                // again. Not one whose manifest went before the rest could not: a member with none is in
                // the way of every build of the workspace.
                if (Files.isRegularFile(directory.resolve("Cargo.toml"))) {
                    listed?.let { text -> attempt { Files.writeString(root.resolve("Cargo.toml"), text) } }
                }
                throw e
            }
            return emptyList()
        }
        return try {
            deleteRecursively(directory)
            emptyList()
        } catch (e: Exception) {
            listOf("the task was archived, but its directory could not be deleted: ${e.message ?: e.toString()}; " +
                "delete ${shown(workspace, directory)} yourself")
        }
    }

    private inline fun attempt(action: () -> Unit) {
        try {
            action()
        } catch (ignored: Exception) {
        }
    }

    /** The key of an archived description that names the files archived with the task that are not its sources. */
    private const val FILES = "files"

    /** A name that is the name of a file in a directory and nothing else. */
    private fun isPlainName(name: String): Boolean =
        name.isNotEmpty() && !name.contains('/') && !name.contains('\\') && name != "." && name != ".."

    /**
     * Whether what is where the task would be is a directory with nothing of a task in it, no description
     * and no main file: what is left of a task that was archived and could not be deleted whole.
     */
    private fun isLeftover(workspace: RustWorkspace, name: String): Boolean {
        val directory = workspace.taskDirectory(name)
        return Files.isDirectory(directory) && !Files.exists(directory.resolve("task.json")) &&
            !Files.isRegularFile(workspace.mainFile(name))
    }

    private fun leftover(workspace: RustWorkspace, name: String): IOException =
        IOException("there is a directory ${shown(workspace, workspace.taskDirectory(name))} left of a task that was " +
            "archived: delete it")

    /**
     * The description of a task as it is archived: its task.json with the tests the task has now.
     *
     * @throws IOException naming the file of a test that cannot be archived as it is, see [testText]
     */
    private fun archivedDescription(workspace: RustWorkspace, name: String, task: JsonObject?): JsonObject {
        val description = task?.deepCopy() ?: JsonObject()
        val directory = workspace.taskDirectory(name).resolve("tests")
        val tests = JsonArray()
        for (test in RustTaskSettings.testNames(workspace, name)) {
            val entry = JsonObject()
            entry.addProperty("name", test)
            entry.addProperty("input", testText(workspace, directory.resolve(test + workspace.inputExtension)) ?: "")
            entry.addProperty("output", testText(workspace, directory.resolve(test + workspace.answerExtension)))
            tests.add(entry)
        }
        description.add("tests", tests)
        return description
    }

    /**
     * A file of a test as the text the archived description has of it, or null if there is no such file.
     * The description is text, and the file is deleted once the task is archived: one that is no UTF-8 text
     * would be archived as something else than it is, so it is an error that names it, and nothing is
     * archived.
     */
    private fun testText(workspace: RustWorkspace, file: Path): String? {
        if (!Files.isRegularFile(file)) {
            return null
        }
        return try {
            Files.readString(file)
        } catch (e: java.nio.charset.CharacterCodingException) {
            throw IOException("${shown(workspace, file)} is not UTF-8 text, and the archive keeps the tests as text: " +
                "make it text, or delete the test", e)
        }
    }

    /**
     * The other source files a task may have been archived with: for Rust the modules its source keeps
     * in files of their own, for C++ the parts the project has templates for.
     */
    private fun modules(workspace: RustWorkspace, source: String): List<String> =
        if (workspace.language != Language.RUST) RustTaskSettings.parts(workspace)
        else (MODULE.findAll(source).map { it.groupValues[3] }.toList() +
            (if (workspace.processTester) RustTaskSettings.parts(workspace) else emptyList())).distinct()

    private val ARCHIVE_FOLDER = Regex("(\\d{4})\\.(\\d{2})\\.(\\d{2}) - (.*)")

    /**
     * A task that was brought back from the archive; [described] if its description and tests were there.
     * [notices] is what the user is to know about the task that is back.
     */
    class Restored(val task: String, val described: Boolean, val notices: List<String> = emptyList())

    /**
     * Brings an archived task back: the crate is made again from the archived solution, `<task>.rs`,
     * with the description and the tests of `<task>.json` and with the files of the directory `<task>/`
     * next to them, each where it was in the task, those of its directory `tests` that are no tests among
     * them. An archive without that directory is one of an earlier
     * version, or of a task that has nothing but its solution: the modules and parts archived next to the
     * solution as `<task>_<module>.rs` and the "files" its description lists come back as they did. An
     * archive without a description, as older versions and the command line tool made them, gives a task
     * with no tests, of the contest and the date the folder is named after. The archive is left as it is.
     *
     * @throws IOException saying why the task cannot be restored; nothing is changed then
     */
    @Throws(IOException::class)
    fun restore(workspace: RustWorkspace, file: Path): Restored = synchronized(workspace.tasksLock) {
        restoreLocked(workspace, file)
    }

    private fun restoreLocked(workspace: RustWorkspace, file: Path): Restored {
        val fileName = file.fileName.toString()
        val extension = workspace.sourceExtension
        val rust = workspace.language == Language.RUST
        if (!fileName.endsWith(extension) || !Files.isRegularFile(file)) {
            throw IOException("it is not an archived solution")
        }
        val name = fileName.removeSuffix(extension)
        if (!name.matches(Regex("[a-z][a-z0-9_]*"))) {
            throw IOException("its name cannot be the name of a task")
        }
        val folder = file.toAbsolutePath().parent
        // the files of the task under their paths, as archives are made now; without it, an archive of an
        // earlier version, with the files of the task next to the solution under the name of the task
        val files = folder.resolve(name)
        val layout = Files.isDirectory(files)
        // what is archived of it besides the solution, each path looked at before anything is made
        val archived = if (layout) tree(files) else emptyList()
        for (path in archived) {
            // one rule wherever it runs, and the one of the extension: a `:` is a drive on Windows, see [checkArchivable]
            if (path.split('/').any { it.isEmpty() || it == "." || it == ".." || it.contains(':') }) {
                throw IOException("the archive has $path as a file of the task, which is no place in a task")
            }
        }
        // of an archive that has the files next to the solution: what the solution says its modules are
        val main = if (layout) emptyList() else lines(file)
        // a module of a task is not a task: in an archive of an earlier version it is a file next to the
        // solution of its task. One with a description of its own is a task whatever it is called.
        if (!layout && !Files.isRegularFile(folder.resolve("$name.json"))) {
            Files.newDirectoryStream(folder, "*$extension").use { others ->
                for (other in others) {
                    val owner = other.fileName.toString().removeSuffix(extension)
                    if (owner != name && name.startsWith(owner + "_") && Files.isRegularFile(other) &&
                        name.removePrefix(owner + "_") in modules(workspace, RustWorkspace.readOrNull(other) ?: "")) {
                        throw IOException("it is the ${name.removePrefix(owner + "_")} of the task $owner: restore $owner$extension")
                    }
                }
            }
        }
        val root = workspace.root
        val manifest = if (rust) lines(root.resolve("Cargo.toml")) else ArrayList()
        val directory = workspace.taskDirectory(name)
        if (isLeftover(workspace, name)) {
            throw leftover(workspace, name)
        }
        if (Files.exists(directory) || manifest.any { it.contains("\"${workspace.member(name)}\"") }) {
            throw IOException("there is a task $name already")
        }
        if (workspace.language == Language.CPP && isTakenTarget(name)) {
            throw IOException("a task cannot be called $name in this project: rename the file")
        }
        // the rules of a new task: the name of another package of the workspace, or of one the tasks depend on, is none of a task
        if (name in packageNames(workspace)) {
            throw IOException("a task cannot be called $name in this project: it is the name of a package of the workspace")
        }
        // and where the parts are programs, neither is the name of one
        partNamed(workspace, name)?.let { part ->
            throw IOException("a task cannot be called $name in this project: it is the name of the $part of a task " +
                "${name.removeSuffix("_$part")}; rename the file")
        }
        val templates = workspace.templates
        fun required(path: String): String =
            RustWorkspace.readOrNull(templates.resolve(path)) ?: throw IOException("templates/$path not found")
        var cargo = ""
        var build = ""
        if (rust) {
            val members = manifest.indexOf("members = [")
            if (members == -1) {
                throw IOException("No 'members = [' line in Cargo.toml")
            }
            manifest.add(members + 1, "    \"${workspace.member(name)}\",")
            // the ones that were archived are the ones of the task
            cargo = if ("Cargo.toml" in archived) "" else required("Cargo.toml").replace("\$TASK", name)
            build = if ("build.rs" in archived) "" else required("build.rs")
        }

        val stored = RustWorkspace.readOrNull(folder.resolve("$name.json"))?.let {
            try {
                parse(it)
            } catch (e: Exception) {
                throw IOException("its description, $name.json, cannot be read", e)
            }
        }
        val description = stored ?: JsonObject().let { made ->
            made.addProperty("name", name)
            ARCHIVE_FOLDER.matchEntire(folder.fileName.toString())?.let {
                made.addProperty("group", it.groupValues[4])
                made.addProperty("date", "${it.groupValues[1]}-${it.groupValues[2]}-${it.groupValues[3]}")
            }
            normalize(made)
        }
        try {
            Files.createDirectories(workspace.sourceDirectory(name))
            Files.createDirectories(directory.resolve("tests"))
            // the tests become files again; task.json keeps them the way a new task has them
            val tests = JsonArray()
            val names = HashSet<String>()
            // what the test that had a name in the archive is called now: the first one of that name
            val called = HashMap<String, String>()
            var renamed = false
            val given: JsonElement? = description.get("tests")
            if (given != null && given.isJsonArray) {
                for (element in given.asJsonArray) {
                    if (!element.isJsonObject) {
                        continue
                    }
                    val test = element.asJsonObject
                    val archivedName = test.string("name")
                    var testName = archivedName
                    if (!testName.matches(Regex("[A-Za-z0-9_]+")) || testName in names) {
                        testName = net.egork.chelper.task.TaskFiles.freeName(names, "")
                        // a test the archive does not name has not had another name
                        renamed = renamed || archivedName.isNotEmpty()
                    }
                    names.add(testName)
                    called.putIfAbsent(archivedName.ifEmpty { testName }, testName)
                    Files.writeString(directory.resolve("tests").resolve(testName + workspace.inputExtension), test.string("input"))
                    val kept = JsonObject()
                    kept.addProperty("input", test.string("input"))
                    val output = test.get("output")
                    if (output != null && output.isJsonPrimitive) {
                        Files.writeString(directory.resolve("tests").resolve(testName + workspace.answerExtension), output.asString)
                    }
                    kept.addProperty("output", test.string("output"))
                    tests.add(kept)
                }
            }
            description.add("tests", tests)
            val disabled: JsonElement? = description.get("disabledTests")
            if (renamed && disabled != null && disabled.isJsonArray) {
                // the tests that are switched off are named: one that was renamed is switched off under its
                // new name, and a name of no test of the archive must not switch off the test that is called
                // so now
                val still = JsonArray()
                disabled.asJsonArray.filter { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                    .mapNotNull { called[it.asString] }.distinct().forEach { still.add(it) }
                description.add("disabledTests", still)
            }
            if (rust) {
                Files.writeString(directory.resolve("build.rs"), build)
                Files.writeString(directory.resolve("Cargo.toml"), cargo)
            }
            // as it was archived, byte for byte, however its lines end, in an archive of either kind
            Files.copy(file, workspace.mainFile(name))
            if (!layout) {
                val declared = if (rust) MODULE.findAll(main.joinToString("\n")).map { it.groupValues[3] }.toSet() else emptySet()
                for (module in modules(workspace, main.joinToString("\n"))) {
                    val flat = folder.resolve("${name}_$module$extension")
                    // one with a description of its own is a task of the folder, called as a module of this one would be
                    if (Files.isRegularFile(flat) && !Files.isRegularFile(folder.resolve("${name}_$module.json"))) {
                        // a module of the solution is a file next to it; a part that is a program has a place of its own
                        val restored = if (workspace.processTester && module !in declared) RustTaskSettings.partFile(workspace, name, module)
                            else workspace.sourceDirectory(name).resolve(module + extension)
                        Files.createDirectories(restored.parent)
                        writeLines(restored, lines(flat))
                    }
                }
            }
            // the list of the files archived with the task is the archive's own, not the task's
            val listed = description.remove(FILES)
            // a workspace whose templates have a tester file for every task, as the command line tool's do
            // (one that was archived was the task's own, and comes back with the files of the task)
            (if (rust && "src/tester.rs" !in archived) RustWorkspace.readOrNull(templates.resolve("tester.rs")) else null)?.let { template ->
                var tester = template.replace("\$TIME_LIMIT", (description.string("timeLimit").toDoubleOrNull()?.toLong() ?: 2000L).toString())
                    .replace("\$TASK", name)
                val interactive = description.string("interactive") == "true"
                RustWorkspace.readOrNull(templates.resolve(if (interactive) "interactive.rs" else "classic.rs"))?.let {
                    tester = tester.replace("\$INTERACTIVE", it)
                }
                Files.writeString(directory.resolve("src").resolve("tester.rs"), tester)
            }
            save(workspace, name, description)
            if (layout) {
                // The files of the task come back where they were. A manifest and a build script that were
                // archived are the task's own, and are used and not the ones of the templates, and so is
                // its tester file where the tester is a library; nothing that was made here is written over.
                for (path in archived) {
                    val target = directory.resolve(path)
                    val own = rust && (path == "Cargo.toml" || path == "build.rs")
                    if (!own && Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        continue
                    }
                    Files.createDirectories(target.parent)
                    Files.copy(files.resolve(path), target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }
            } else if (listed != null && listed.isJsonArray) {
                // The files an earlier version archived with the task come back under their names: one of
                // the task directory by its name, one of the src of a Rust task as src/<name>. Anything else
                // is not a name of the list and is not followed out of the directory, and nothing of the
                // task is written over.
                for (element in listed.asJsonArray) {
                    val listedName = if (element.isJsonPrimitive && element.asJsonPrimitive.isString) element.asString else continue
                    val plain = if (rust && listedName.startsWith("src/")) listedName.substring(4) else listedName
                    if (!isPlainName(plain)) {
                        continue
                    }
                    val target = if (plain == listedName) directory.resolve(plain) else directory.resolve("src").resolve(plain)
                    val flat = folder.resolve("${name}_$plain")
                    if (Files.isRegularFile(flat) && !Files.exists(target)) {
                        Files.copy(flat, target)
                    }
                }
            }
            if (rust) {
                writeLines(root.resolve("Cargo.toml"), manifest)
            }
        } catch (e: Exception) {
            try {
                deleteRecursively(directory)
            } catch (ignored: Exception) {
            }
            throw e
        }
        // a command of the archive is run on this machine when the task is: the user is to know of it
        val command = description.string("externalInteractor").trim()
        // and so are arguments the archive gives to cargo, or to what builds the task in its place
        val arguments = description.string("cargoArguments").trim()
        return Restored(name, stored != null, listOfNotNull(
            if (command.isEmpty()) null else "the task runs a program of its own as its interactor: $command",
            if (arguments.isEmpty()) null else "the task has arguments for cargo of its own: $arguments"))
    }

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) {
            return
        }
        Files.walk(path).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
        }
    }
}
