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

    /** Crate name for a task: lower case letters, digits and underscores. */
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
        return res.toString()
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
        task.addProperty("url", source.string("url").takeIf { Web.isWebAddress(it) } ?: "")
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
     */
    /**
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
        while (manifest.any { it.contains("\"${workspace.member(name)}\"") } || Files.exists(workspace.taskDirectory(name)) ||
            (workspace.language == Language.CPP && isTakenTarget(name)) || isPartName(workspace, name)) {
            // a name that is only in the way of the build is no task
            if (manifest.any { it.contains("\"${workspace.member(name)}\"") } || Files.exists(workspace.taskDirectory(name))) {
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
        val site = task.string("group").split(' ').firstOrNull()?.lowercase() ?: "default"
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
    private fun isPartName(workspace: RustWorkspace, name: String): Boolean =
        workspace.processTester && RustTaskSettings.parts(workspace).any { name.endsWith("_$it") }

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
     * Removes the crate of a task. Unless it is just deleted, the solution is kept in
     * `archive/<year>/<month>/<date> - <contest>/`; with tests, the task also becomes a test in the
     * directory the workspace names for that, made from the workspace's library_test template.
     */
    @Throws(IOException::class)
    fun archive(workspace: RustWorkspace, name: String, mode: Archive) = synchronized(workspace.tasksLock) {
        archiveLocked(workspace, name, mode)
    }

    private fun archiveLocked(workspace: RustWorkspace, name: String, mode: Archive) {
        val root = workspace.root
        val rust = workspace.language == Language.RUST
        val directory = workspace.taskDirectory(name)
        if (mode != Archive.DELETE) {
            val main = lines(workspace.mainFile(name))
            val task = load(workspace, name)
            val date = try {
                LocalDate.parse(task?.string("date") ?: "")
            } catch (e: Exception) {
                LocalDate.now()
            }
            val contest = contestName(task?.string("group") ?: "").replace(Regex("[:/\\\\*?\"<>|]"), "_")
            val folder = String.format("%d.%02d.%02d - %s", date.year, date.monthValue, date.dayOfMonth, contest)
            val path = workspace.archive.resolve(date.year.toString())
                .resolve(String.format("%02d", date.monthValue)).resolve(folder.trimEnd(' ', '.'))
            // a part that is a program is archived under the name it has, <task>_<part>.rs, and so is a
            // module of the solution: a task that has both of one name cannot keep both
            if (workspace.processTester) {
                val declared = MODULE.findAll(main.joinToString("\n")).map { it.groupValues[3] }.toSet()
                for (part in RustTaskSettings.parts(workspace)) {
                    if (part in declared && RustTaskSettings.hasPart(workspace, name, part) &&
                        Files.isRegularFile(workspace.sourceDirectory(name).resolve("$part.rs"))) {
                        throw IOException("it has both the module src/$part.rs and the part ${name}_$part.rs, which " +
                            "would be archived under one name: rename the module")
                    }
                }
            }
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
                if (Files.exists(tests.resolve(name)) || Files.exists(keptSources(tests).resolve("$name.rs"))) {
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
            // the description of the task with the tests it has now: what Restore Task needs besides the sources
            val description = archivedDescription(workspace, name, task)
            description.remove(FILES)
            Files.createDirectories(path)
            val extension = workspace.sourceExtension
            // the files of a program of the setters are archived as they are, the other sources as their lines
            val given = settersFiles(workspace, name, task)
            // the names this task is archived under: no two of its files get one
            val written = HashSet<String>()
            written.add(name + extension)
            written.add("$name.json")
            writeLines(path.resolve(name + extension), main)
            // the other files of the task, a part or a module, go next to it under its name, as
            // <task>_<file>: the folder is the one of the whole contest
            Files.newDirectoryStream(workspace.sourceDirectory(name)).use { files ->
                for (file in files) {
                    val fileName = file.fileName.toString()
                    if (Files.isRegularFile(file) && fileName.endsWith(extension) && fileName != "main$extension" && fileName != "tester.rs" &&
                        (rust || fileName !in given)) {
                        writeLines(path.resolve("${name}_$fileName"), lines(file))
                        written.add("${name}_$fileName")
                    }
                }
            }
            val parts = if (workspace.processTester) RustTaskSettings.parts(workspace)
                .filter { RustTaskSettings.hasPart(workspace, name, it) } else emptyList()
            // the parts that are programs have the name of the task in theirs already
            for (part in parts) {
                val file = RustTaskSettings.partFile(workspace, name, part)
                writeLines(path.resolve(file.fileName.toString()), lines(file))
                written.add(file.fileName.toString())
            }
            // the program of the setters and what it needs, byte for byte: they may be anything. One whose
            // name in the archive is taken, by a module or a part, is not kept.
            val setters = ArrayList<String>()
            for (fileName in given) {
                if (written.add("${name}_$fileName")) {
                    Files.copy(directory.resolve(fileName), path.resolve("${name}_$fileName"),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    setters.add(fileName)
                }
            }
            if (setters.isNotEmpty()) {
                val names = JsonArray()
                setters.forEach { names.add(it) }
                description.add(FILES, names)
            }
            Files.writeString(path.resolve("$name.json"), GSON.toJson(description) + "\n")
            if (example != null) {
                val tests = workspace.libraryTests!!
                val sources = keptSources(tests)
                Files.createDirectories(sources)
                Files.createDirectories(tests.resolve(name))
                Files.writeString(sources.resolve("$name.rs"), example + "\n")
                for (part in parts) {
                    val file = RustTaskSettings.partFile(workspace, name, part)
                    Files.copy(file, sources.resolve(file.fileName.toString()))
                }
                Files.writeString(tests.resolve(name).resolve("task.json"), GSON.toJson(description) + "\n")
                // the tester runs the program of the setters there
                for (fileName in setters) {
                    Files.copy(directory.resolve(fileName), tests.resolve(name).resolve(fileName))
                }
                Files.createDirectories(tests.resolve(name).resolve("tests"))
                if (Files.isDirectory(directory.resolve("tests"))) {
                    Files.newDirectoryStream(directory.resolve("tests")).use { files ->
                        for (file in files) {
                            if (Files.isRegularFile(file) && !file.fileName.toString().endsWith(".out")) {
                                Files.copy(file, tests.resolve(name).resolve("tests").resolve(file.fileName.toString()))
                            }
                        }
                    }
                }
            }
            if (test != null) {
                val tests = workspace.libraryTests!!
                Files.createDirectories(tests)
                Files.writeString(tests.resolve("$name.rs"), test)
                Files.move(directory.resolve("tests"), tests.resolve(name))
            }
            if (kept != null) {
                // the task as it is: its sources, its description and its tests, less what a run left
                Files.createDirectories(kept.resolve("tests"))
                Files.newDirectoryStream(directory).use { files ->
                    for (file in files) {
                        if (Files.isRegularFile(file)) {
                            Files.copy(file, kept.resolve(file.fileName.toString()))
                        }
                    }
                }
                if (Files.isDirectory(directory.resolve("tests"))) {
                    Files.newDirectoryStream(directory.resolve("tests")).use { files ->
                        for (file in files) {
                            if (Files.isRegularFile(file) && !file.fileName.toString().endsWith(".out")) {
                                Files.copy(file, kept.resolve("tests").resolve(file.fileName.toString()))
                            }
                        }
                    }
                }
            }
        }
        // the workspace forgets the task before its files go: a directory that cannot be deleted whole
        // must not be left as a member that has no manifest
        if (workspace.language == Language.RUST) {
            val manifest = root.resolve("Cargo.toml")
            writeLines(manifest, lines(manifest).filter { it.trim() != "\"${workspace.member(name)}\"," })
        }
        deleteRecursively(directory)
    }

    /** The key of an archived description that names the files of the setters' program archived with the task. */
    private const val FILES = "files"

    /** A name that is the name of a file in a directory and nothing else. */
    private fun isPlainName(name: String): Boolean =
        name.isNotEmpty() && !name.contains('/') && !name.contains('\\') && name != "." && name != ".."

    /**
     * The files of a task with a program of the problem setters that are neither the task's own nor
     * archived as its sources: the program and what it needs, by name, in alphabetical order. They are
     * the regular files of the task directory itself; a directory there is not kept.
     */
    private fun settersFiles(workspace: RustWorkspace, name: String, task: JsonObject?): List<String> {
        if (task == null || task.string("externalInteractor").isBlank()) {
            return emptyList()
        }
        val extension = workspace.sourceExtension
        val own = HashSet<String>()
        own.add("task.json")
        if (workspace.language == Language.RUST) {
            own.add("Cargo.toml")
            own.add("build.rs")
        } else {
            own.add("main$extension")
            RustTaskSettings.parts(workspace).forEach { own.add(it + extension) }
        }
        val result = ArrayList<String>()
        Files.newDirectoryStream(workspace.taskDirectory(name)).use { files ->
            for (file in files) {
                val fileName = file.fileName.toString()
                if (Files.isRegularFile(file) && fileName !in own) {
                    result.add(fileName)
                }
            }
        }
        return result.sorted()
    }

    /** The description of a task as it is archived: its task.json with the tests the task has now. */
    private fun archivedDescription(workspace: RustWorkspace, name: String, task: JsonObject?): JsonObject {
        val description = task?.deepCopy() ?: JsonObject()
        val tests = JsonArray()
        for (test in RustTaskSettings.readTests(workspace, name)) {
            val entry = JsonObject()
            entry.addProperty("name", test.name)
            entry.addProperty("input", test.input)
            entry.addProperty("output", test.answer)
            tests.add(entry)
        }
        description.add("tests", tests)
        return description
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

    /** A task that was brought back from the archive; [described] if its description and tests were there. */
    class Restored(val task: String, val described: Boolean)

    /**
     * Brings an archived task back: the crate is made again from the archived solution, `<task>.rs`,
     * with the modules archived next to it as `<task>_<module>.rs`, and with the description and the
     * tests of `<task>.json`. An archive without that file, as older versions and the command line tool
     * made them, gives a task with no tests, of the contest and the date the folder is named after.
     * The archive is left as it is.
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
        val main = lines(file)
        // a module of a task is not a task
        Files.newDirectoryStream(folder, "*$extension").use { files ->
            for (other in files) {
                val owner = other.fileName.toString().removeSuffix(extension)
                if (owner != name && name.startsWith(owner + "_") && Files.isRegularFile(other) &&
                    name.removePrefix(owner + "_") in modules(workspace, Files.readString(other))) {
                    throw IOException("it is the ${name.removePrefix(owner + "_")} of the task $owner: restore $owner$extension")
                }
            }
        }
        val root = workspace.root
        val manifest = if (rust) lines(root.resolve("Cargo.toml")) else ArrayList()
        val directory = workspace.taskDirectory(name)
        if (Files.exists(directory) || manifest.any { it.contains("\"${workspace.member(name)}\"") }) {
            throw IOException("there is a task $name already")
        }
        if (workspace.language == Language.CPP && isTakenTarget(name)) {
            throw IOException("a task cannot be called $name in this project: rename the file")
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
            cargo = required("Cargo.toml").replace("\$TASK", name)
            build = required("build.rs")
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
            val given: JsonElement? = description.get("tests")
            if (given != null && given.isJsonArray) {
                for (element in given.asJsonArray) {
                    if (!element.isJsonObject) {
                        continue
                    }
                    val test = element.asJsonObject
                    var testName = test.string("name")
                    if (!testName.matches(Regex("[A-Za-z0-9_]+")) || testName in names) {
                        testName = net.egork.chelper.task.TaskFiles.freeName(names, "")
                    }
                    names.add(testName)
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
            if (rust) {
                Files.writeString(directory.resolve("build.rs"), build)
                Files.writeString(directory.resolve("Cargo.toml"), cargo)
            }
            writeLines(workspace.mainFile(name), main)
            val declared = if (rust) MODULE.findAll(main.joinToString("\n")).map { it.groupValues[3] }.toSet() else emptySet()
            for (module in modules(workspace, main.joinToString("\n"))) {
                val archived = folder.resolve("${name}_$module$extension")
                if (Files.isRegularFile(archived)) {
                    // a module of the solution is a file next to it; a part that is a program has a place of its own
                    val restored = if (workspace.processTester && module !in declared) RustTaskSettings.partFile(workspace, name, module)
                        else workspace.sourceDirectory(name).resolve(module + extension)
                    Files.createDirectories(restored.parent)
                    writeLines(restored, lines(archived))
                }
            }
            // the list of the files of the setters' program is the archive's own, not the task's
            val listed = description.remove(FILES)
            // a workspace whose templates have a tester file for every task, as the command line tool's do
            (if (rust) RustWorkspace.readOrNull(templates.resolve("tester.rs")) else null)?.let { template ->
                var tester = template.replace("\$TIME_LIMIT", (description.string("timeLimit").toDoubleOrNull()?.toLong() ?: 2000L).toString())
                    .replace("\$TASK", name)
                val interactive = description.string("interactive") == "true"
                RustWorkspace.readOrNull(templates.resolve(if (interactive) "interactive.rs" else "classic.rs"))?.let {
                    tester = tester.replace("\$INTERACTIVE", it)
                }
                Files.writeString(directory.resolve("src").resolve("tester.rs"), tester)
            }
            save(workspace, name, description)
            // the files of the setters' program come back under their names: a name that is not just a
            // name is not followed out of the directory, and nothing of the task is written over
            if (listed != null && listed.isJsonArray) {
                for (element in listed.asJsonArray) {
                    val listedName = if (element.isJsonPrimitive && element.asJsonPrimitive.isString) element.asString else continue
                    if (!isPlainName(listedName)) {
                        continue
                    }
                    val archived = folder.resolve("${name}_$listedName")
                    if (Files.isRegularFile(archived) && !Files.exists(directory.resolve(listedName))) {
                        Files.copy(archived, directory.resolve(listedName))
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
        return Restored(name, stored != null)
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
