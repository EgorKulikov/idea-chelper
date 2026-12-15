package net.egork.chelper.rust

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * What a Rust project needs before its first task, for a project that has none of it: the templates
 * tasks are made from, and the crates those refer to. The crates are a small library, `algo_lib`, with
 * the input, the output and the test types; the `tester` that runs a task on its tests and reports to
 * the IDE; and `main`, where the submission of a task is written. All of it comes with the plugin, in
 * resources/starter/rust, and belongs to the project once it is there: nothing is written over.
 *
 * The build script of a task takes the code that puts the library into the submission from
 * https://github.com/rust-competitive-helper/rust-competitive-helper, which expects a task two
 * directories below the root and the submission in main/src/main.rs.
 *
 * A C++ project gets, from resources/starter/cpp, its templates, `tools` with the tester, the inliner
 * and the script that builds and runs a task, a `library` directory for the headers solutions include,
 * and the CMakeLists.txt that makes a program of every task.
 *
 * A Python project gets, from resources/starter/python, its templates, `tools/chelper.py`, which runs a
 * task on its tests and writes its submission, and a `library` directory for the modules solutions import.
 */
object RustStarter {
    private val CRATES = listOf("algo_lib", "main", "tester")
    private val DIRECTORIES = listOf("library", "tools")

    private fun resource(language: Language, path: String): String =
        RustStarter::class.java.getResourceAsStream("/starter/${language.id}/$path")?.use { String(it.readAllBytes(), Charsets.UTF_8) }
            ?: throw IOException("The plugin has no $path for a new project")

    private fun resource(path: String): String = resource(Language.RUST, path)

    /** The files of the starter, as paths in it. */
    fun files(language: Language = Language.RUST): List<String> =
        resource(language, "files.txt").lines().map { it.trim() }.filter { it.isNotEmpty() }

    /** Whether the project has no templates to make tasks from yet. */
    fun isNeeded(root: Path, settings: RustSettings): Boolean =
        !Files.isRegularFile(root.resolve(settings.templatesDirectory).resolve("main." + settings.language.extension))

    /** What about the settings the templates of the starter do not fit, if anything. */
    fun layoutProblem(settings: RustSettings): String? = when {
        // the tools of a C++ or Python project read the settings themselves
        settings.language != Language.RUST -> null
        settings.tasksDirectory.contains('/') ->
            "the templates expect the tasks directory right in the project, not at ${settings.tasksDirectory}"
        settings.outputFile != "main/src/main.rs" ->
            "the build script of a task writes the submission to main/src/main.rs, not to ${settings.outputFile}"
        else -> null
    }

    /**
     * Creates what the project does not have: a crate whose directory is not there, a template that is
     * not there, and the workspace manifest or its members.
     *
     * @return what was created, for the user to be told
     */
    @Throws(IOException::class)
    fun create(root: Path, settings: RustSettings): List<String> {
        if (settings.language != Language.RUST) {
            return createPlain(root, settings)
        }
        val created = ArrayList<String>()
        // before anything is written: a manifest that members cannot be added to stops it all
        val manifest = RustWorkspace.readOrNull(root.resolve("Cargo.toml"))
        if (manifest != null && manifest.lines().any { it.trim() == "[workspace]" } && manifest.lines().none { it.trimEnd() == "members = [" }) {
            throw IOException("the [workspace] of Cargo.toml has no line 'members = [' that tasks could be added after: " +
                "write its members one per line")
        }
        val missing = CRATES.filter { !Files.exists(root.resolve(it)) }
        var templates = 0
        for (file in files()) {
            val top = file.substringBefore('/')
            val target = when {
                file == "Cargo.toml" || file == "files.txt" -> continue
                file == "gitignore" -> root.resolve(".gitignore")
                top == "templates" -> root.resolve(settings.templatesDirectory).resolve(file.substringAfter('/'))
                top in missing -> root.resolve(file)
                else -> continue
            }
            if (Files.exists(target)) {
                continue
            }
            var text = resource(file)
            if (file == "templates/build.rs") {
                text = text.replace("../../templates/", "../../${settings.templatesDirectory}/")
            }
            Files.createDirectories(target.parent)
            Files.writeString(target, text)
            if (top == "templates") {
                templates++
            }
        }
        if (templates > 0) {
            created.add("the templates in ${settings.templatesDirectory}")
        }
        missing.mapTo(created) { "the $it crate" }
        if (manifest(root)) {
            created.add(0, "Cargo.toml")
        }
        return created
    }

    /**
     * What a C++ or Python project does not have: a template that is not there, `library` and `tools` if
     * their directories are not there, and for C++ CMakeLists.txt. A CMakeLists.txt that is there stays as
     * it is: the project is then to make programs of the tasks itself, the way the starter's does.
     */
    private fun createPlain(root: Path, settings: RustSettings): List<String> {
        val language = settings.language
        val created = ArrayList<String>()
        val missing = DIRECTORIES.filter { !Files.exists(root.resolve(it)) }
        var templates = 0
        for (file in files(language)) {
            val top = file.substringBefore('/')
            val target = when {
                file == "CMakeLists.txt" -> root.resolve(file)
                file == "gitignore" -> root.resolve(".gitignore")
                top == "templates" -> root.resolve(settings.templatesDirectory).resolve(file.substringAfter('/'))
                top in missing -> root.resolve(file)
                else -> continue
            }
            if (Files.exists(target)) {
                continue
            }
            val text = resource(language, file)
            if (file == "CMakeLists.txt") {
                // where the tasks are and where the submission goes it reads from chelper.properties
                created.add("CMakeLists.txt")
            }
            Files.createDirectories(target.parent)
            Files.writeString(target, text)
            if (top == "templates") {
                templates++
            }
        }
        if (templates > 0) {
            created.add("the templates in ${settings.templatesDirectory}")
        }
        missing.mapTo(created) { "the $it directory" }
        return created
    }

    /** A file of the starter in a project: where it is there, and what it is today. */
    class Item(val file: String, val target: Path, val text: String)

    /**
     * What of a project is not what a new project is given today, see [outdated].
     *
     * @param stale the files that are as an earlier version of the plugin made them: nobody changed them
     * @param added the files a new version has more, in a directory whose other files are as they were made
     * @param changed the files that are neither what the plugin gives today nor what it ever gave: somebody
     * changed them, or wrote them. With them are the files that could be replaced but work only together
     * with one of these, the others of their crate.
     */
    class Outdated(val stale: List<Item>, val added: List<Item>, val changed: List<Item>) {
        val isEmpty: Boolean get() = stale.isEmpty() && added.isEmpty() && changed.isEmpty()
        val hasUpdates: Boolean get() = stale.isNotEmpty() || added.isNotEmpty()
    }

    /** The text as it is compared: with the line ends of the starter. */
    private fun plain(text: String): String = text.replace("\r\n", "\n")

    private fun digest(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(plain(text).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** Every version of every starter file a project was ever given, see starter/history.txt: `<language>/<file>` to digests. */
    private val history: Map<String, Set<String>> by lazy {
        val read = HashMap<String, MutableSet<String>>()
        val text = RustStarter::class.java.getResourceAsStream("/starter/history.txt")?.use { String(it.readAllBytes(), Charsets.UTF_8) } ?: ""
        for (line in text.lines()) {
            val parts = line.trim().split(' ')
            if (parts.size == 2 && !line.startsWith("#")) {
                read.getOrPut(parts[0]) { HashSet() }.add(parts[1])
            }
        }
        read
    }

    /** Whether the text is a version of that starter file that a project was given once. */
    fun wasGiven(language: Language, file: String, text: String): Boolean =
        history["${language.id}/$file"]?.contains(digest(text)) == true

    /**
     * The files that are updated together or not at all: a crate of a Rust project, the tools of another
     * one with the CMakeLists.txt that uses them. A template, and any other file, is a group of its own.
     */
    private fun group(language: Language, file: String): String {
        val top = file.substringBefore('/')
        return when {
            language == Language.RUST && top in CRATES -> top
            language != Language.RUST && (top == "tools" || file == "CMakeLists.txt") -> "tools"
            else -> file
        }
    }

    /**
     * Compares the project with what a new project is given today. A project keeps what it was given, and
     * its owner may have changed any of it: only a file that is still, to the letter (line ends aside), a
     * version the plugin once gave is taken for one that can be replaced.
     *
     * The workspace manifest of a Rust project, .gitignore and the file the submission is written to are not
     * looked at: they are the project's.
     *
     * @param given says whether a text is an earlier version of a starter file; the tests have their own
     */
    fun outdated(root: Path, settings: RustSettings,
                 given: (String, String) -> Boolean = { file, text -> wasGiven(settings.language, file, text) }): Outdated {
        val language = settings.language
        class Seen(val item: Item, val state: Int) // 0 as today, 1 stale, 2 missing, 3 changed
        val seen = ArrayList<Seen>()
        for (file in files(language)) {
            val top = file.substringBefore('/')
            // main/src/main.rs is where the submission of a task is written: it is never as it was made
            if (file == "files.txt" || file == "gitignore" || (language == Language.RUST && (file == "Cargo.toml" || file == "main/src/main.rs"))) {
                continue
            }
            val target = if (top == "templates") root.resolve(settings.templatesDirectory).resolve(file.substringAfter('/')) else root.resolve(file)
            val today = plain(resource(language, file))
            // the build script of a task names the templates directory, see `create`
            val moved = language == Language.RUST && file == "templates/build.rs" && settings.templatesDirectory != "templates"
            val written = if (moved) today.replace("../../templates/", "../../${settings.templatesDirectory}/") else today
            val item = Item(file, target, written)
            val there = if (Files.isRegularFile(target)) RustWorkspace.readOrNull(target) else null
            if (there == null) {
                seen.add(Seen(item, if (Files.exists(target)) 3 else 2))
                continue
            }
            val text = plain(there)
            val original = if (moved) text.replace("../../${settings.templatesDirectory}/", "../../templates/") else text
            seen.add(Seen(item, when {
                text == written -> 0
                given(file, original) -> 1
                else -> 3
            }))
        }
        val stale = ArrayList<Item>()
        val added = ArrayList<Item>()
        val changed = ArrayList<Item>()
        for ((_, members) in seen.groupBy { group(language, it.item.file) }) {
            // nothing of it is there: it is not of this project, or `create` makes it
            if (members.all { it.state == 2 }) {
                continue
            }
            val touched = members.any { it.state == 3 }
            for (member in members) {
                when {
                    member.state == 0 -> Unit
                    member.state == 3 -> changed.add(member.item)
                    // what is with a changed file is to fit that one, not the one of today
                    touched -> if (member.state == 1) changed.add(member.item)
                    member.state == 1 -> stale.add(member.item)
                    else -> added.add(member.item)
                }
            }
        }
        return Outdated(stale, added, changed)
    }

    /**
     * Replaces the files that nobody changed and adds the new ones, see [outdated]: each only if it is
     * still what it was when it was looked at.
     *
     * @return the files that were written, as the starter names them
     */
    @Throws(IOException::class)
    fun update(root: Path, settings: RustSettings,
               given: (String, String) -> Boolean = { file, text -> wasGiven(settings.language, file, text) }): List<String> {
        val outdated = outdated(root, settings, given)
        val written = ArrayList<String>()
        for (item in outdated.stale + outdated.added) {
            Files.createDirectories(item.target.parent)
            Files.writeString(item.target, item.text)
            written.add(item.file)
        }
        return written
    }

    /** What stands for the starter of a language as it is today: another one means there is something new to offer. */
    fun version(language: Language): String =
        digest(files(language).joinToString("\n") { it + " " + digest(resource(language, it)) })

    /**
     * Makes the manifest of the project one of a workspace with the crates of the starter as members.
     *
     * @return whether the manifest was created
     */
    private fun manifest(root: Path): Boolean {
        val file = root.resolve("Cargo.toml")
        val existing = RustWorkspace.readOrNull(file)
        if (existing == null) {
            if (Files.exists(file)) {
                throw IOException("Cargo.toml cannot be read")
            }
            Files.writeString(file, resource("Cargo.toml"))
            return true
        }
        val lines = existing.split('\n').map { it.trimEnd('\r') }.toMutableList()
        val crates = CRATES.filter { crate ->
            Files.isRegularFile(root.resolve(crate).resolve("Cargo.toml")) && lines.none { it.trim().trimEnd(',') == "\"$crate\"" }
        }
        val members = lines.indexOf("members = [")
        if (members != -1) {
            lines.addAll(members + 1, crates.map { "    \"$it\"," })
        } else {
            // a package of its own, as `cargo init` makes it: it stays, and becomes the root of a workspace
            while (lines.isNotEmpty() && lines.last().isEmpty()) {
                lines.removeAt(lines.size - 1)
            }
            lines.addAll(listOf("", "[workspace]", "resolver = \"2\"", "members = ["))
            lines.addAll(crates.map { "    \"$it\"," })
            lines.addAll(listOf("]", ""))
        }
        Files.writeString(file, lines.joinToString("\n"))
        return false
    }
}
