package net.egork.chelper

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase
import net.egork.chelper.checkers.TokenChecker
import net.egork.chelper.codegeneration.KotlinSolutionGenerator
import net.egork.chelper.task.StreamConfiguration
import net.egork.chelper.task.Task
import net.egork.chelper.task.Test
import net.egork.chelper.task.TestType
import net.egork.chelper.util.Utilities
import org.jetbrains.kotlin.psi.KtFile
import java.io.File

/**
 * Inlines sample tasks against a real Kotlin library and writes the results to build/inlined, where a
 * separate step compiles and runs them. The library location comes from the "chelper.test.library"
 * system property (a directory that holds the "net" package directory).
 */
class KotlinInlinerTest : LightJavaCodeInsightFixtureTestCase() {
    private val stdlib: String
        get() = PathManager.getHomePath() + "/plugins/Kotlin/kotlinc/lib"

    override fun getProjectDescriptor(): LightProjectDescriptor = object : DefaultLightProjectDescriptor() {
        override fun getSdk(): Sdk = JavaSdk.getInstance().createJdk("test jdk", System.getProperty("java.home"), false)

        override fun configureModule(module: Module, model: ModifiableRootModel, contentEntry: ContentEntry) {
            super.configureModule(module, model, contentEntry)
            PsiTestUtil.addLibrary(model, "kotlin-stdlib", stdlib, "kotlin-stdlib.jar")
        }
    }

    override fun runInDispatchThread(): Boolean = false

    override fun setUp() {
        VfsRootAccess.allowRootAccess(testRootDisposable, System.getProperty("java.home"), stdlib)
        super.setUp()
    }

    fun testInlineSampleTasks() {
        val library = File(System.getProperty("chelper.test.library") ?: error("chelper.test.library is not set"))
        assertTrue(
            "The Kotlin library the sample tasks use was not found at ${library.absolutePath}. " +
                "Pass -PchelperTestLibrary=<its src/main/kotlin>.", File(library, "net").isDirectory
        )
        // a few declarations of the kinds the library has none of
        myFixture.addFileToProject(
            "testlib/Shapes.kt",
            "package testlib\n\ninterface Shape {\n    fun area(): Long\n    fun label(): String\n}\n\n" +
                "enum class Color { RED, GREEN }\n\nobject Consts {\n    const val BASE = 10\n" +
                "    fun twice(x: Long): Long = 2 * x\n    fun unusedInConsts(): Int = BASE\n}\n"
        )
        for (file in File(library, "net").walkTopDown().filter { it.isFile && it.extension == "kt" }) {
            myFixture.addFileToProject(file.relativeTo(library).invariantSeparatorsPath, file.readText())
        }
        Utilities.addProjectData(
            project,
            ProjectData(
                "net.egork.io.InputReader", "net.egork.io.OutputWriter", arrayOf("java.", "javax.", "com.sun."),
                "output", "tester", "archive", "tasks", "test", false, false, ProjectData.CURRENT_LIBRARY_VERSION,
                false, true, "kotlin"
            )
        )
        val output = File(System.getProperty("chelper.test.output") ?: "build/inlined")
        output.deleteRecursively()
        val tasks = File("src/test/testData/tasks").listFiles { f -> f.extension == "kt" }!!.sortedBy { it.name }
        assertTrue(tasks.isNotEmpty())
        val sources = LinkedHashMap<String, String>()
        for (taskSource in tasks) {
            val name = taskSource.nameWithoutExtension
            val psiFile = myFixture.addFileToProject("tasks/$name.kt", taskSource.readText()) as KtFile
            val testType = if (name == "TaskB") TestType.MULTI_NUMBER else TestType.SINGLE
            val task = Task(
                name, testType, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD, arrayOfNulls<Test>(0),
                "tasks", "", "Main", "tasks.$name", TokenChecker::class.java.canonicalName, "", arrayOfNulls<String>(0),
                "2026.12.05", "Test", true, "net.egork.io.InputReader", "net.egork.io.OutputWriter", false, false
            )
            val problems = ArrayList<String>()
            val source = ReadAction.compute<String, RuntimeException> {
                KotlinSolutionGenerator.generateSource(task, project, psiFile, problems)
            }
            assertEquals("problems reported for $name", emptyList<String>(), problems)
            val directory = File(output, name)
            directory.mkdirs()
            File(directory, "Main.kt").writeText(source)
            sources[name] = source
            assertTrue(source, source.contains("fun main()"))
            assertTrue(source, source.contains("class $name"))
            assertTrue(source, source.contains("class InputReader"))
            assertTrue(source, source.contains("fun readInt()"))
            assertFalse(source, source.contains("fun readBigInteger()"))
            assertFalse(source, source.contains("import net.egork"))
            assertFalse(source, source.contains("package "))
        }
        // What matters in the end: every submission compiles on its own and solves its sample.
        val failures = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val threads = sources.map { (name, source) ->
            Thread {
                try {
                    val input = File("src/test/testData/tasks/$name.in").readText()
                    val expected = File("src/test/testData/tasks/$name.ans").readText()
                    val actual = Programs.kotlin(source, input)
                    if (actual.trim().lines().map { it.trimEnd() } != expected.trim().lines().map { it.trimEnd() }) {
                        failures.add("$name printed\n$actual\ninstead of\n$expected")
                    }
                } catch (e: Throwable) {
                    failures.add("$name: $e")
                }
            }.also { it.start() }
        }
        threads.forEach { it.join() }
        assertTrue(failures.joinToString("\n\n"), failures.isEmpty())
    }

    /**
     * The path a new Kotlin task takes in the IDE, minus the dialogs: source file from the template, run
     * configuration with its json, then the submission file written to the output directory.
     */
    fun testCreateTaskAndBuildSubmission() {
        myFixture.addFileToProject(
            "lib/io/In.kt",
            "package lib.io\n\nimport java.io.InputStream\n\nclass In(private val stream: InputStream) {\n" +
                    "    fun next(): String = \"1\"\n    fun readInt(): Int = next().toInt()\n    fun unused(): Int = 0\n}\n"
        )
        myFixture.addFileToProject(
            "lib/io/Out.kt",
            "package lib.io\n\nimport java.io.OutputStream\nimport java.io.PrintWriter\nimport java.io.Writer\n\n" +
                    "open class BaseOut(protected val writer: PrintWriter) {\n    fun close() { writer.close() }\n" +
                    "    fun neverUsed() { }\n}\n\n" +
                    "class Out : BaseOut {\n" +
                    "    constructor(stream: OutputStream) : super(PrintWriter(stream))\n" +
                    "    fun printLine(x: Int) { writer.println(x) }\n    fun flush() { writer.flush() }\n}\n"
        )
        val data = ProjectData(
            "lib.io.In", "lib.io.Out", arrayOf("java.", "javax.", "com.sun."), "output", "", "archive", "tasks",
            "test", false, false, ProjectData.CURRENT_LIBRARY_VERSION, false, true, "kotlin"
        )
        Utilities.addProjectData(project, data)
        var task = Task(
            "Task X", TestType.MULTI_NUMBER, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD,
            arrayOf(Test("1\n5\n", "5\n", 0)), "tasks", "-Xmx256m", "Main", "TaskX", TokenChecker::class.java.canonicalName, "",
            arrayOfNulls<String>(0), "2026.12.05", "Test", true, "lib.io.In", "lib.io.Out", false, false
        ).setUrl("https://codeforces.com/contest/1/problem/A")
        com.intellij.testFramework.runInEdtAndWait {
            val fqn = net.egork.chelper.util.FileUtilities.createTaskClass(task, project, "tasks", "TaskX")
            assertEquals("tasks.TaskX", fqn)
            task = task.setTaskClass(fqn)
            Utilities.createConfiguration(task, true, project)
        }
        val taskFile = net.egork.chelper.util.TaskUtilities.findTaskFile(project, task)
        assertNotNull(taskFile)
        assertEquals("TaskX.kt", taskFile!!.name)
        val text = String(taskFile.contentsToByteArray())
        assertTrue(text, text.contains("fun solve(testNumber: Int, inp: In, out: Out)"))
        assertTrue(text, text.contains("package tasks"))
        val selected = com.intellij.execution.RunManager.getInstance(project).selectedConfiguration
        assertTrue(selected?.configuration is net.egork.chelper.configurations.TaskConfiguration)
        var generator = ""
        com.intellij.testFramework.runInEdtAndWait {
            generator = net.egork.chelper.codegeneration.CodeGenerationUtilities.createGeneratorStub("tasks", "TaskXGenerator", project)
        }
        assertTrue(generator, generator.contains("package tasks"))
        assertTrue(generator, generator.contains("class TaskXGenerator : TestGenerator"))
        assertTrue(generator, generator.contains("override fun generate(iteration: Int): Test"))

        net.egork.chelper.util.TaskUtilities.createSourceFile(task, project)
        val main = net.egork.chelper.util.FileUtilities.getFile(project, "output/Main.kt")
        assertNotNull("generated submission", main)
        val source = String(main!!.contentsToByteArray())
        assertTrue(source, source.contains("fun main()"))
        assertTrue(source, source.contains("class TaskX"))
        assertTrue(source, source.contains("val testCount = inp.next().toInt()"))
        // the task class from the default template makes its input and output itself in a run method,
        // and the generated main gives it the streams
        assertTrue(source, source.contains("TaskX().run(inputStream, outputStream)"))
        assertTrue(source, source.contains("val inp = In(input)") && source.contains("val out = Out(output)"))
        assertTrue(source, source.contains("for (i in 1..testCount)"))
        // close() is inherited: the run method calls it although the solution never mentions it
        assertTrue(source, source.contains("open class BaseOut") && source.contains("fun close()"))
        assertFalse(source, source.contains("neverUsed"))
        assertEquals("", Programs.kotlin(source, "1\n5\n").trim())
        assertTrue(source, source.contains("fun next()"))
        assertFalse(source, source.contains("fun unused()"))
        assertFalse(source, source.contains("import lib."))
        assertTrue(source, source.contains(" * Built using CHelper plug-in\n * Actual solution is at the top\n */\nclass TaskX"))
        assertTrue(source, source.contains("fun main() {\n    val inputStream: java.io.InputStream = System.`in`\n" +
            "    val outputStream: java.io.OutputStream = System.out\n    TaskX().run(inputStream, outputStream)\n}\n"))

        // the templates of the project are what the submission is made from: its main, and the pieces it
        // has; a piece it does not have is the plugin's
        myFixture.addFileToProject("templates/MainKotlin.template",
            "%IMPORTS%\n// my main\n%TASK_SOURCE%\n\nfun main() {\n    %Locale%\n    %Input%\n    %Output%\n    %Solve%\n}\n\n%INLINED_SOURCE%\n")
        myFixture.addFileToProject("templates/SnippetsKotlin.template",
            "// mine\n//=== main/file_in\nval inputStream = java.io.File(\"%InputFile%\")\n    .inputStream()\n\n//=== main/run\n%TaskClass%().run(inputStream, outputStream) // mine\n")
        val fromFile = Task(
            task.name, task.testType, StreamConfiguration(StreamConfiguration.StreamType.CUSTOM, "in\$put.txt"),
            task.output, task.tests, task.location, task.vmArgs, task.mainClass, task.taskClass, task.checkerClass,
            task.checkerParameters, task.testClasses, task.date, task.contestName, task.truncate, task.inputClass,
            task.outputClass, task.includeLocale, task.failOnOverflow
        )
        net.egork.chelper.util.TaskUtilities.createSourceFile(fromFile, project)
        val custom = String(net.egork.chelper.util.FileUtilities.getFile(project, "output/Main.kt")!!.contentsToByteArray())
        assertTrue(custom, custom.contains("// my main\nclass TaskX"))
        assertFalse(custom, custom.contains("Built using"))
        assertTrue(custom, custom.contains("fun main() {\n    val inputStream = java.io.File(\"in\\\$put.txt\")\n        .inputStream()\n" +
            "    val outputStream: java.io.OutputStream = System.out\n    TaskX().run(inputStream, outputStream) // mine\n}\n"))
    }
}
