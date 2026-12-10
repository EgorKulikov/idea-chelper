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
 */
object RustStarter {
    private val CRATES = listOf("algo_lib", "main", "tester")
    private val CPP_DIRECTORIES = listOf("library", "tools")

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
        // the CMakeLists.txt of a C++ project is written for the settings, see createCpp
        settings.language == Language.CPP -> null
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
        if (settings.language == Language.CPP) {
            return createCpp(root, settings)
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
     * What a C++ project does not have: a template that is not there, `library` and `tools` if their
     * directories are not there, and CMakeLists.txt. A CMakeLists.txt that is there stays as it is: the
     * project is then to make programs of the tasks itself, the way the starter's does.
     */
    private fun createCpp(root: Path, settings: RustSettings): List<String> {
        val created = ArrayList<String>()
        val missing = CPP_DIRECTORIES.filter { !Files.exists(root.resolve(it)) }
        var templates = 0
        for (file in files(Language.CPP)) {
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
            var text = resource(Language.CPP, file)
            if (file == "CMakeLists.txt") {
                // where the tasks are and where the submission goes is what the settings say
                text = text.replace("\${CMAKE_SOURCE_DIR}/tasks/", "\${CMAKE_SOURCE_DIR}/${settings.tasksDirectory}/")
                    .replace("of tasks/ with", "of ${settings.tasksDirectory}/ with")
                    .replace("output/main.cpp", settings.outputFile)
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
