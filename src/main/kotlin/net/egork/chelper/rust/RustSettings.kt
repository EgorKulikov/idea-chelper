package net.egork.chelper.rust

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/**
 * The languages whose tasks the project itself builds and tests, with tools of its own: the plugin
 * creates the files and starts the build. The classes of this package are named after the first of them.
 *
 * @param id what chelper.properties calls it
 * @param extension of its source files
 * @param manifest the file in the root of a project that makes it a project of this language
 */
enum class Language(val id: String, val title: String, val extension: String, val manifest: String,
                    val outputFile: String, val submitLanguage: String, val argumentsKey: String) {
    /** A cargo workspace with a crate per task. */
    RUST("rust", "Rust", "rs", "Cargo.toml", "main/src/main.rs", "rust", "cargoArguments"),

    /** A CMake project with a directory per task. */
    CPP("cpp", "C++", "cpp", "CMakeLists.txt", "output/main.cpp", "c++", "cmakeArguments"),

    /** A directory per task, and one script, the manifest, that runs a task and writes its submission. */
    PYTHON("python", "Python", "py", "tools/chelper.py", "output/main.py", "pypy3", "pythonCommand");

    override fun toString(): String = title
}

/**
 * Settings of a Rust, C++ or Python project: the chelper.properties file in its root, the same file a
 * Java or Kotlin project has, with `language=rust`, `language=cpp` or `language=python`. Directories and
 * files are relative to the project.
 */
class RustSettings(properties: Properties = Properties(), val language: Language = languageOf(properties) ?: Language.RUST) {
    /** What the file says that cannot be: for each, the default is used and the user is told. */
    val problems = ArrayList<String>()

    /** Where the tasks are, each in a directory of its own. */
    var tasksDirectory = directory(properties, "defaultDirectory", "tasks")

    /** Where the templates of a task and of its parts are. */
    var templatesDirectory = directory(properties, "templatesDirectory", "templates")

    /** Where solutions are archived. */
    var archiveDirectory = directory(properties, "archiveDirectory", "archive")

    /** The single-file submission that building a task writes. */
    var outputFile = directory(properties, "outputFile", language.outputFile)

    /** Whether a task can be archived with its tests, as a test in [testDirectory]. */
    var enableUnitTests = properties.getProperty("enableUnitTests", "false").trim().toBoolean()
    var testDirectory = directory(properties, "testDirectory", "")

    var inputExtension = extension(properties, "inputExtension", ".in")
    var answerExtension = extension(properties, "answerExtension", ".ans")

    /**
     * How much memory a solution may use when it is run here, in megabytes: one that uses more is stopped by
     * the tester. It is no limit of a task: it keeps a solution that goes wrong from taking all the memory
     * of the machine. 0 is no limit.
     */
    var memoryLimit = memory(properties.getProperty("memoryLimit", DEFAULT_MEMORY_LIMIT.toString()))

    /**
     * Extra arguments for the build. Rust: for `cargo run`, such as `--features x` or `--profile y`. C++:
     * for configuring the project with cmake, such as `-G Ninja` or `-DCMAKE_CXX_COMPILER=clang++`.
     * Python: the command that runs Python, such as `pypy3` or `py -3`; empty for `python3`, or `python`
     * on Windows.
     */
    var cargoArguments = properties.getProperty(language.argumentsKey, "").trim()

    // submitting through https://github.com/EgorKulikov/submitter
    var submitterCommand = properties.getProperty("submitterCommand", "submitter").trim()
    var submitLanguage = properties.getProperty(language.id + "SubmitLanguage", language.submitLanguage).trim()

    init {
        if (inputExtension == answerExtension) {
            problems.add("inputExtension and answerExtension are the same")
            inputExtension = ".in"
            answerExtension = ".ans"
        }
    }

    private fun directory(properties: Properties, key: String, default: String): String {
        val value = normalized(properties.getProperty(key, default))
        if (value.isNotEmpty() && !isInside(value)) {
            problems.add("$key is not a path inside the project: $value")
            return default
        }
        return value.ifEmpty { default }
    }

    private fun memory(text: String): Long {
        if (!isMemoryLimit(text)) {
            problems.add("memoryLimit is not a number of megabytes, 0 for no limit: ${stripped(text)}")
            return DEFAULT_MEMORY_LIMIT
        }
        return stripped(text).toLong()
    }

    private fun extension(properties: Properties, key: String, default: String): String {
        val value = properties.getProperty(key, default).trim()
        if (!value.matches(EXTENSION) || value == ".out") {
            problems.add("$key is not a file extension such as $default: $value")
            return default
        }
        return value
    }

    /**
     * Writes the settings to the project's chelper.properties. What else the file holds, a key of another
     * tool or of a later version, stays. A file that is there and cannot be read, one with an escape that
     * is no character, say, is not written over, as that would be the end of what it holds.
     *
     * @throws IOException saying that the file cannot be read, or written; it is as it was then
     */
    @Throws(IOException::class)
    fun save(root: Path) {
        val properties = try {
            properties(root) ?: Properties()
        } catch (e: Exception) {
            throw IOException("$FILE cannot be read (${e.message ?: e.toString()}), so the settings were not saved " +
                "and the file is as it was: make it a file that can be read, or delete it", e)
        }
        properties.setProperty("language", language.id)
        properties.setProperty("defaultDirectory", tasksDirectory)
        properties.setProperty("templatesDirectory", templatesDirectory)
        properties.setProperty("archiveDirectory", archiveDirectory)
        properties.setProperty("outputFile", outputFile)
        properties.setProperty("enableUnitTests", enableUnitTests.toString())
        properties.setProperty("testDirectory", testDirectory)
        properties.setProperty("inputExtension", inputExtension)
        properties.setProperty("answerExtension", answerExtension)
        properties.setProperty("memoryLimit", memoryLimit.toString())
        properties.setProperty(language.argumentsKey, cargoArguments)
        properties.setProperty("submitterCommand", submitterCommand)
        properties.setProperty(language.id + "SubmitLanguage", submitLanguage)
        val bytes = java.io.ByteArrayOutputStream().also { properties.store(it, "") }.toByteArray()
        replace(root.resolve(FILE), bytes)
    }

    companion object {
        const val FILE = "chelper.properties"
        private val EXTENSION = Regex("\\.[A-Za-z0-9_.-]+")

        /** 16 GB: what a solution may use where chelper.properties does not say. */
        const val DEFAULT_MEMORY_LIMIT = 16384L
        private val MEMORY_LIMIT = Regex("[0-9]{1,8}")

        /**
         * Whether the text is a memory limit: a number of megabytes written with digits and nothing else,
         * eight of them at most, 0 for none. No sign and no fraction: it is the rule of the Visual Studio
         * Code extension too, isMemoryLimit of workspace.ts, and of the file both read.
         *
         * The white space around it that does not count is what the testers of the projects strip, see
         * [stripped], and no more: with a no-break space before it the number is none to them, and a
         * dialog that showed it as one would show a limit that no run has.
         */
        fun isMemoryLimit(text: String): Boolean = stripped(text).matches(MEMORY_LIMIT)

        /**
         * The text without the ASCII white space around it: space, tab, line feed, carriage return,
         * vertical tab and form feed, the six the testers strip from a memory limit. `trim()` would take
         * the white space of Unicode too, which they leave.
         */
        private fun stripped(text: String): String = text.trim { it in ASCII_WHITE_SPACE }

        private const val ASCII_WHITE_SPACE = " \t\n\r\u000B\u000C"

        /**
         * Writes the file whole or not at all: to a file next to it, which is then moved over it. Written
         * in place the file would be emptied first, and a write that failed then (a full disk) would
         * leave the project without the settings it had, the ones of other tools among them. The move
         * is atomic where the file system has such a move, and a plain replacing one where it has not.
         */
        internal fun replace(file: Path, bytes: ByteArray) {
            // a link stays a link: what it leads to is what is replaced
            val target = if (Files.exists(file)) file.toRealPath() else file
            val staged = target.resolveSibling(".${target.fileName}.${java.util.UUID.randomUUID()}.tmp")
            try {
                Files.write(staged, bytes)
                try {
                    Files.move(staged, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                } catch (e: IOException) {
                    Files.move(staged, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                try {
                    Files.deleteIfExists(staged)
                } catch (ignored: IOException) {
                }
            }
        }

        /** The properties of the project, or null if it has no chelper.properties. */
        fun properties(root: Path): Properties? {
            val file = root.resolve(FILE)
            if (!Files.isRegularFile(file)) {
                return null
            }
            val properties = Properties()
            Files.newInputStream(file).use { properties.load(it) }
            return properties
        }

        /** The language the properties name, if it is one of [Language]. */
        fun languageOf(properties: Properties): Language? {
            val named = properties.getProperty("language", "").trim().lowercase()
            return Language.values().firstOrNull { it.id == named }
        }

        /** A path as the settings keep it: forward slashes, none at the end. */
        fun normalized(path: String): String = path.trim().replace('\\', '/').trimEnd('/')

        /** Whether the path stays inside the project: relative, with no drive and no way up. */
        fun isInside(path: String): Boolean {
            val value = normalized(path)
            return value.isNotEmpty() && !value.startsWith("/") && !value.contains(':') &&
                value.split('/').none { it == ".." || it == "." || it.isEmpty() }
        }
    }
}
