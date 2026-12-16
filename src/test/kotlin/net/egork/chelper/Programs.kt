package net.egork.chelper

import com.intellij.openapi.application.PathManager
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import javax.tools.ToolProvider

/**
 * Compiles and runs generated submissions the way a judge would: one source file, standard input and
 * output, nothing else on the class path but the standard libraries.
 */
object Programs {
    private val javaBinary = File(System.getProperty("java.home"), "bin/java").path

    private fun kotlinc(): File {
        val home = File(PathManager.getHomePath(), "plugins/Kotlin/kotlinc/lib")
        check(File(home, "kotlin-compiler.jar").isFile) { "No Kotlin compiler in the test IDE at $home" }
        return home
    }

    private fun run(command: List<String>, input: String, what: String): String {
        val output = Files.createTempFile("chelper-out", ".txt").toFile()
        val inputFile = Files.createTempFile("chelper-in", ".txt").toFile()
        try {
            inputFile.writeText(input)
            val process = ProcessBuilder(command).redirectErrorStream(true).redirectInput(inputFile)
                .redirectOutput(output).start()
            if (!process.waitFor(300, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw AssertionError("$what timed out")
            }
            val text = output.readText()
            if (process.exitValue() != 0) {
                throw AssertionError("$what failed with exit status ${process.exitValue()}:\n$text")
            }
            return text
        } finally {
            output.delete()
            inputFile.delete()
        }
    }

    /** Compiles Main.kt, runs it on the input and returns what it printed. */
    fun kotlin(source: String, input: String): String {
        val directory = Files.createTempDirectory("chelper-kotlin").toFile()
        try {
            val file = File(directory, "Main.kt")
            file.writeText(source)
            val classes = File(directory, "classes")
            val lib = kotlinc()
            run(listOf(javaBinary, "-cp", File(lib, "kotlin-compiler.jar").path, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                "-no-reflect", "-nowarn", "-d", classes.path, file.path), "", "Compiling the Kotlin submission")
            return run(listOf(javaBinary, "-Xss64m", "-cp", classes.path + File.pathSeparator + File(lib, "kotlin-stdlib.jar").path,
                "MainKt"), input, "Running the Kotlin submission")
        } finally {
            directory.deleteRecursively()
        }
    }

    /** What a moved task needs to compile and run: the tester with its libraries, and JUnit. */
    private val classPath: String = System.getProperty("java.class.path").split(File.pathSeparator)
        .filter { entry ->
            // the whole class path of the test run is too long to pass on to another process
            val name = entry.replace('\\', '/').lowercase()
            name.contains("/runtime/") || listOf("chelper-runtime", "junit", "hamcrest", "jackson").any { File(entry).name.lowercase().contains(it) }
        }.joinToString(File.pathSeparator)

    /**
     * Compiles Java sources against the class path of the tests and runs a main class with the given
     * arguments in the given directory; returns what it printed.
     */
    fun javaProject(sources: List<File>, mainClass: String, arguments: List<String>, directory: File,
                    options: List<String> = emptyList()): String {
        val classes = Files.createTempDirectory("chelper-classes").toFile()
        try {
            val errors = java.io.ByteArrayOutputStream()
            val status = ToolProvider.getSystemJavaCompiler().run(null, errors, errors,
                *(listOf("-nowarn", "-proc:none", "-cp", classPath, "-d", classes.path) + sources.map { it.path }).toTypedArray())
            if (status != 0) {
                throw AssertionError("The sources do not compile:\n$errors")
            }
            return runIn(listOf(javaBinary) + options + listOf("-cp", classes.path + File.pathSeparator + classPath, mainClass) +
                arguments, directory)
        } finally {
            classes.deleteRecursively()
        }
    }

    /** The same for Kotlin sources. */
    fun kotlinProject(sources: List<File>, mainClass: String, arguments: List<String>, directory: File): String {
        val classes = Files.createTempDirectory("chelper-classes").toFile()
        try {
            val lib = kotlinc()
            val libraries = listOf("kotlin-stdlib.jar", "kotlin-test.jar", "kotlin-test-junit.jar").map { File(lib, it) }.filter { it.isFile }
                .joinToString(File.pathSeparator) { it.path }
            run(listOf(javaBinary, "-cp", File(lib, "kotlin-compiler.jar").path, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                "-no-reflect", "-nowarn", "-cp", classPath + File.pathSeparator + libraries, "-d", classes.path) +
                sources.map { it.path }, "", "Compiling Kotlin sources")
            return runIn(listOf(javaBinary, "-cp", listOf(classes.path, libraries, classPath).joinToString(File.pathSeparator),
                mainClass) + arguments, directory)
        } finally {
            classes.deleteRecursively()
        }
    }

    /** Whether the Kotlin compiler of the test IDE comes with kotlin.test. */
    fun hasKotlinTest(): Boolean = File(kotlinc(), "kotlin-test.jar").isFile && File(kotlinc(), "kotlin-test-junit.jar").isFile

    private fun runIn(command: List<String>, directory: File): String {
        val output = Files.createTempFile("chelper-out", ".txt").toFile()
        try {
            val process = ProcessBuilder(command).directory(directory).redirectErrorStream(true)
                .redirectInput(ProcessBuilder.Redirect.from(File(if (File("/dev/null").exists()) "/dev/null" else "NUL")))
                .redirectOutput(output).start()
            if (!process.waitFor(300, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw AssertionError("${command.last()} timed out")
            }
            return output.readText() + "\nexit status ${process.exitValue()}\n"
        } finally {
            output.delete()
        }
    }

    /**
     * Compiles a Java submission whose public class is `mainClass`, runs it and returns what it printed.
     *
     * @param options for the JVM that runs it
     * @param others further sources, by their paths
     * @param prepared called with the directory of the classes once they are compiled
     */
    fun java(source: String, mainClass: String, input: String, options: List<String> = emptyList(),
             others: Map<String, String> = emptyMap(), prepared: (File) -> Unit = {}): String {
        val directory = Files.createTempDirectory("chelper-java").toFile()
        try {
            val file = File(directory, "$mainClass.java")
            file.writeText(source)
            val further = others.map { (path, text) ->
                File(directory, path).apply {
                    parentFile.mkdirs()
                    writeText(text)
                }
            }
            val errors = java.io.ByteArrayOutputStream()
            val status = ToolProvider.getSystemJavaCompiler().run(null, errors, errors,
                *(listOf("-nowarn", "-d", directory.path, file.path) + further.map { it.path }).toTypedArray())
            if (status != 0) {
                throw AssertionError("The Java submission does not compile:\n$errors\n$source")
            }
            prepared(directory)
            return run(listOf(javaBinary) + options + listOf("-cp", directory.path, mainClass), input, "Running the Java submission")
        } finally {
            directory.deleteRecursively()
        }
    }
}
