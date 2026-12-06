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

    /** Compiles a Java submission whose public class is `mainClass`, runs it and returns what it printed. */
    fun java(source: String, mainClass: String, input: String): String {
        val directory = Files.createTempDirectory("chelper-java").toFile()
        try {
            val file = File(directory, "$mainClass.java")
            file.writeText(source)
            val errors = java.io.ByteArrayOutputStream()
            val status = ToolProvider.getSystemJavaCompiler().run(null, errors, errors, "-nowarn", "-d", directory.path, file.path)
            if (status != 0) {
                throw AssertionError("The Java submission does not compile:\n$errors\n$source")
            }
            return run(listOf(javaBinary, "-cp", directory.path, mainClass), input, "Running the Java submission")
        } finally {
            directory.deleteRecursively()
        }
    }
}
