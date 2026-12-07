package net.egork.chelper.rust

import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/**
 * Settings of a Rust project: the chelper.properties file in its root, the same file a Java or Kotlin
 * project has, with `language=rust`. Directories and files are relative to the project.
 */
class RustSettings(properties: Properties = Properties()) {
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

    var inputExtension = properties.getProperty("inputExtension", ".in").trim()
    var answerExtension = properties.getProperty("answerExtension", ".ans").trim()

    /** Extra arguments for `cargo run`, such as `--features x` or `--profile y`. */
    var cargoArguments = properties.getProperty("cargoArguments", "").trim()

    // submitting through https://github.com/EgorKulikov/submitter
    var submitterCommand = properties.getProperty("submitterCommand", "submitter").trim()
    var rustSubmitLanguage = properties.getProperty("rustSubmitLanguage", "rust").trim()

    fun save(root: Path) {
        val properties = Properties()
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

        /** A path inside the project: no leading or trailing slash, and no way out. */
        private fun directory(properties: Properties, key: String, default: String): String {
            val value = properties.getProperty(key, default).trim().replace('\\', '/').trim('/')
            return if (value.split('/').any { it == ".." }) default else value
        }
    }
}
