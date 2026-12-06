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
            assertTrue(source, source.contains("fun main()"))
            assertTrue(source, source.contains("class $name"))
            assertTrue(source, source.contains("class InputReader"))
            assertTrue(source, source.contains("fun readInt()"))
            assertFalse(source, source.contains("fun readBigInteger()"))
            assertFalse(source, source.contains("import net.egork"))
            assertFalse(source, source.contains("package "))
        }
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
                    "class Out {\n    private val writer: PrintWriter\n" +
                    "    constructor(stream: OutputStream) { writer = PrintWriter(stream) }\n" +
                    "    constructor(writer: Writer) { this.writer = PrintWriter(writer) }\n" +
                    "    fun printLine(x: Int) { writer.println(x) }\n    fun close() { writer.close() }\n    fun flush() { writer.flush() }\n}\n"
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
        com.intellij.testFramework.runInEdtAndWait { com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue() }
        val json = net.egork.chelper.util.FileUtilities.getFile(project, "tasks/Task X.json")
        assertNotNull("task json", json)
        val stored = net.egork.chelper.util.TaskUtilities.mapper.readValue(json!!.inputStream, Task::class.java)
        assertEquals(task.url, stored.url)
        assertEquals("tasks.TaskX", stored.taskClass)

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
        assertTrue(source, source.contains("fun next()"))
        assertFalse(source, source.contains("fun unused()"))
        assertFalse(source, source.contains("import lib."))
    }
}
