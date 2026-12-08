package net.egork.chelper.rust

import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/**
 * Settings of a Rust project: the chelper.properties file in its root, the same file a Java or Kotlin
 * project has, with `language=rust`. Directories and files are relative to the project.
 */
class RustSettings(properties: Properties = Properties()) {
    /** What the file says that cannot be: for each, the default is used and the user is told. */
    val problems = ArrayList<String>()

    /** Where the crates of the tasks are. */
    var tasksDirectory = directory(properties, "defaultDirectory", "tasks")

    /** Where the templates of a task and of its parts are. */
    var templatesDirectory = directory(properties, "templatesDirectory", "templates")

    /** Where solutions are archived. */
    var archiveDirectory = directory(properties, "archiveDirectory", "archive")

    /** The single-file submission that building a task writes. */
    var outputFile = directory(properties, "outputFile", "main/src/main.rs")

    /** Whether a task can be archived with its tests, as a test in [testDirectory]. */
    var enableUnitTests = properties.getProperty("enableUnitTests", "false").trim().toBoolean()
    var testDirectory = directory(properties, "testDirectory", "")

    var inputExtension = extension(properties, "inputExtension", ".in")
    var answerExtension = extension(properties, "answerExtension", ".ans")

    /** Extra arguments for `cargo run`, such as `--features x` or `--profile y`. */
    var cargoArguments = properties.getProperty("cargoArguments", "").trim()

    // submitting through https://github.com/EgorKulikov/submitter
    var submitterCommand = properties.getProperty("submitterCommand", "submitter").trim()
    var rustSubmitLanguage = properties.getProperty("rustSubmitLanguage", "rust").trim()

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
     * tool or of a later version, stays.
     */
    fun save(root: Path) {
        val properties = try {
            properties(root) ?: Properties()
        } catch (e: Exception) {
            Properties()
        }
        properties.setProperty("language", LANGUAGE)
        properties.setProperty("defaultDirectory", tasksDirectory)
        properties.setProperty("templatesDirectory", templatesDirectory)
        properties.setProperty("archiveDirectory", archiveDirectory)
        properties.setProperty("outputFile", outputFile)
        properties.setProperty("enableUnitTests", enableUnitTests.toString())
        properties.setProperty("testDirectory", testDirectory)
        properties.setProperty("inputExtension", inputExtension)
        properties.setProperty("answerExtension", answerExtension)
        properties.setProperty("cargoArguments", cargoArguments)
        properties.setProperty("submitterCommand", submitterCommand)
        properties.setProperty("rustSubmitLanguage", rustSubmitLanguage)
        Files.newOutputStream(root.resolve(FILE)).use { properties.store(it, "") }
    }

    companion object {
        const val FILE = "chelper.properties"
        const val LANGUAGE = "rust"
        private val EXTENSION = Regex("\\.[A-Za-z0-9_.-]+")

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

        fun isRust(properties: Properties): Boolean =
            properties.getProperty("language", "").trim().lowercase() == LANGUAGE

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
