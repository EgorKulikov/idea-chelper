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
}
