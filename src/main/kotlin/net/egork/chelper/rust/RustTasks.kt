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

    class Created(val task: String, val line: Int, val column: Int, val existed: Boolean)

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

    /**
     * The text as the inside of a Rust string literal. File names and patterns of a task come from the
     * browser and are put between quotes by the templates.
     */
    fun rustLiteral(text: String): String {
        val result = StringBuilder()
        for (c in text) {
            when (c) {
                '\\' -> result.append("\\\\")
                '"' -> result.append("\\\"")
                '\n' -> result.append("\\n")
                '\r' -> result.append("\\r")
                '\t' -> result.append("\\t")
                else -> if (c < ' ') result.append("\\u{").append(Integer.toHexString(c.code)).append('}') else result.append(c)
            }
        }
        return result.toString()
    }

    private fun JsonObject.child(key: String): JsonObject? {
        val value = get(key)
        return if (value != null && value.isJsonObject) value.asJsonObject else null
    }

    private fun stream(source: JsonObject?, default: String): JsonObject {
        val res = JsonObject()
        res.addProperty("type", source?.string("type", default) ?: default)
        for (key in listOf("fileName", "pattern")) {
            val value = source?.get(key)
            res.add(key, if (value != null && value.isJsonPrimitive) value else JsonNull.INSTANCE)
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
    @Throws(IOException::class)
    fun create(workspace: RustWorkspace, source: JsonObject): Created = synchronized(workspace.tasksLock) {
        createLocked(workspace, source)
    }

    private fun createLocked(workspace: RustWorkspace, source: JsonObject): Created {
        val task = normalize(source)
        val root = workspace.root
        val manifest = lines(root.resolve("Cargo.toml"))
        // A crate that is there already is this task only if it says so: names that differ in
        // characters a crate name drops, or the same letter in another contest, get a crate of their own.
        val base = taskName(task.string("name"))
        var name = base
        var suffix = 2
        while (manifest.any { it.contains("\"tasks/$name\"") } || Files.exists(workspace.taskDirectory(name))) {
            val existing = load(workspace, name)
            if (existing == null || isSameTask(existing, task)) {
                return Created(name, 0, 0, true)
            }
            name = base + "_" + suffix++
        }
        val templates = root.resolve("templates")
        fun template(path: String): String? = RustWorkspace.readOrNull(templates.resolve(path))
        fun required(path: String): String = template(path) ?: throw IOException("templates/$path not found")

        val members = manifest.indexOf("members = [")
        if (members == -1) {
            throw IOException("No 'members = [' line in Cargo.toml")
        }
        manifest.add(members + 1, "    \"tasks/$name\",")

        val directory = workspace.taskDirectory(name)
        Files.createDirectories(directory.resolve("src"))
        Files.createDirectories(directory.resolve("tests"))
        task.getAsJsonArray("tests").forEachIndexed { i, test ->
            Files.writeString(directory.resolve("tests").resolve("${i + 1}${workspace.inputExtension}"),
                test.asJsonObject.string("input"))
            Files.writeString(directory.resolve("tests").resolve("${i + 1}${workspace.answerExtension}"),
                test.asJsonObject.string("output"))
        }
        Files.writeString(directory.resolve("build.rs"), required("build.rs"))

        val interactive = task.get("interactive").asBoolean
        val interactiveText = template(if (interactive) "interactive.rs" else "classic.rs")
        val site = task.string("group").split(' ').firstOrNull()?.lowercase() ?: "default"
        var solve = (if (site.matches(Regex("[a-z0-9_-]+"))) template("sites/$site.rs") else null)
            ?: required("sites/default.rs")
        val invoke = template(when (task.string("testType")) {
            "multiNumber" -> "multi_number.rs"
            "multiEof" -> "multi_eof.rs"
            else -> "single.rs"
        })
        if (invoke != null) {
            solve = solve.replace("\$INVOKE", invoke)
        }
        if (interactiveText != null) {
            solve = solve.replace("\$INTERACTIVE", interactiveText)
        }
        val input = task.getAsJsonObject("input")
        val output = task.getAsJsonObject("output")
        var main = required("main.rs")
        main = main.replace("\$SOLVE", solve)
        main = main.replace("//\$JSON\r\n", "").replace("//\$JSON\n", "").replace("\$JSON", "")
        main = main.replace("\$IO_SETTINGS", ioSettings(interactive, input, output))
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
        when (input.string("type")) {
            "regex" -> main = main.replace("\$INPUT", required("main/regex.rs"))
            "file" -> main = main.replace("\$INPUT", required("main/file_in.rs"))
            else -> main = main.replace("\$INPUT", required("main/stdin.rs"))
        }
        main = main.replace("\$OUTPUT", required(if (output.string("type") == "file") "main/file_out.rs" else "main/stdout.rs"))
        // What comes from the browser goes in last and in one pass, so that a value that looks like a
        // placeholder is never expanded itself.
        val values = HashMap<String, String>()
        values["\$IN_FILE"] = rustLiteral(input.string("fileName"))
        values["\$OUT_FILE"] = rustLiteral(output.string("fileName"))
        if (input.string("pattern").isNotEmpty()) {
            values["\$PATTERN"] = rustLiteral(input.string("pattern"))
        }
        main = Regex("\\$(IN_FILE|OUT_FILE|PATTERN)").replace(main) { values[it.value] ?: it.value }
        Files.writeString(workspace.mainFile(name), main)
        save(workspace, name, task)
        var tester = template("tester.rs")
        if (tester != null) {
            tester = tester.replace("\$TIME_LIMIT", task.get("timeLimit").asLong.toString())
            tester = tester.replace("\$TASK", name)
            if (interactiveText != null) {
                tester = tester.replace("\$INTERACTIVE", interactiveText)
            }
            Files.writeString(directory.resolve("src").resolve("tester.rs"), tester)
        }
        Files.writeString(directory.resolve("Cargo.toml"), required("Cargo.toml").replace("\$TASK", name))
        writeLines(root.resolve("Cargo.toml"), manifest)
        return Created(name, line, column, false)
    }

    private fun isSameTask(existing: JsonObject, created: JsonObject): Boolean {
        val url = existing.string("url")
        if (url.isNotEmpty() && created.string("url").isNotEmpty()) {
            return url == created.string("url")
        }
        return existing.string("name") == created.string("name") && existing.string("group") == created.string("group")
    }

    private fun ioSettings(interactive: Boolean, input: JsonObject, output: JsonObject): String {
        // the file names themselves are filled in later, see create
        fun type(stream: JsonObject, placeholder: String) = if (stream.string("type") == "file") {
            "TaskIoType::File(\"$placeholder\".to_string())"
        } else {
            "TaskIoType::Std"
        }
        return "TaskIoSettings {\n        is_interactive: $interactive,\n        input: ${type(input, "\$IN_FILE")},\n" +
            "        output: ${type(output, "\$OUT_FILE")},\n    }"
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

    /** The tasks of the workspace by contest, contests and tasks in alphabetical order. */
    fun contests(workspace: RustWorkspace): Map<String, List<String>> {
        val result = java.util.TreeMap<String, MutableList<String>>()
        val tasks = workspace.root.resolve("tasks")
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
     * `archive/<year>/<month>/<date> - <contest>/`; with tests, they become a test of the library under
     * `algo_lib/tests`.
     */
    @Throws(IOException::class)
    fun archive(workspace: RustWorkspace, name: String, mode: Archive) = synchronized(workspace.tasksLock) {
        archiveLocked(workspace, name, mode)
    }

    private fun archiveLocked(workspace: RustWorkspace, name: String, mode: Archive) {
        val root = workspace.root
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
            val path = root.resolve("archive").resolve(date.year.toString())
                .resolve(String.format("%02d", date.monthValue)).resolve(folder.trimEnd(' ', '.'))
            Files.createDirectories(path)
            writeLines(path.resolve("$name.rs"), main)
            Files.newDirectoryStream(directory.resolve("src")).use { files ->
                for (file in files) {
                    val fileName = file.fileName.toString()
                    if (fileName.endsWith("rs") && fileName != "main.rs" && fileName != "tester.rs") {
                        writeLines(path.resolve("$fileName.rs"), lines(file))
                    }
                }
            }
            if (mode == Archive.SOLUTION_AND_TESTS) {
                val test = ArrayList<String>()
                if (RustTaskSettings.usesParts(workspace, name)) {
                    // The task as a test of the library: its main.rs, the parts it has as modules, and a
                    // test that sets up the tester the way the task's own main does. In the library the
                    // "local" feature is not there, so the main functions of the task do not get in the way.
                    test.add("#![allow(unexpected_cfgs)]")
                    test.addAll(main)
                    val wiring = ArrayList<String>()
                    for (part in RustTaskSettings.Part.values()) {
                        val file = RustTaskSettings.partFile(workspace, name, part)
                        if (!Files.isRegularFile(file)) {
                            continue
                        }
                        val module = part.file.removeSuffix(".rs")
                        test.add("")
                        test.add("mod $module {")
                        test.addAll(lines(file))
                        test.add("}")
                        wiring.add(when (part) {
                            RustTaskSettings.Part.CHECKER -> "    tester.checker(checker::check);"
                            RustTaskSettings.Part.INTERACTOR -> "    tester.interactor(interactor::interact);"
                            RustTaskSettings.Part.STRESS -> "    tester.stress(stress::StressTest);"
                            RustTaskSettings.Part.EXTRA_TESTS -> "    tester.extra_tests(\"Extra tests\", extra_tests::ExtraTests);"
                        })
                    }
                    val timeLimit = task?.string("timeLimit")?.toDoubleOrNull()?.toLong() ?: 2000L
                    test.add("")
                    test.add("#[test]")
                    test.add("fn $name() {")
                    test.add("    #[allow(unused_mut)]")
                    test.add("    let mut tester = tester::Task::new(\"$name\", run, &TEST_TYPE, &TASK_TYPE);")
                    test.add("    tester.time_limit($timeLimit);")
                    test.addAll(wiring)
                    test.add("    assert!(tester.run());")
                    test.add("}")
                } else {
                    val all = ArrayList(main)
                    all.add("mod tester {")
                    all.addAll(lines(directory.resolve("src").resolve("tester.rs")))
                    all.add("}")
                    test.add("#![allow(unexpected_cfgs)]")
                    var inMain = false
                    for (original in all) {
                        var line = original
                        if (line.trim().startsWith("let mut paths = std::fs::read_dir(")) {
                            line = "    let mut paths = std::fs::read_dir(\"./tests/$name/\")"
                        }
                        if (line == "//START MAIN") {
                            inMain = true
                        }
                        if (!inMain) {
                            test.add(line)
                        }
                        if (line == "//END MAIN") {
                            inMain = false
                        }
                    }
                    test.add("#[test]")
                    test.add("fn $name() {")
                    test.add("    assert!(tester::run_tests());")
                    test.add("}")
                }
                val tests = root.resolve("algo_lib").resolve("tests")
                Files.createDirectories(tests)
                writeLines(tests.resolve("$name.rs"), test)
                Files.move(directory.resolve("tests"), tests.resolve(name))
            }
        }
        deleteRecursively(directory)
        val manifest = root.resolve("Cargo.toml")
        writeLines(manifest, lines(manifest).filter { it != "    \"tasks/$name\"," })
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
