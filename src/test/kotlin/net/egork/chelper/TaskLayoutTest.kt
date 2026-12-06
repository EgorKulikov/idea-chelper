package net.egork.chelper

import com.intellij.execution.RunManager
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.JavaCodeInsightFixtureTestCase
import net.egork.chelper.actions.NewTaskDefaultAction
import net.egork.chelper.checkers.TokenChecker
import net.egork.chelper.configurations.TaskConfiguration
import net.egork.chelper.task.StreamConfiguration
import net.egork.chelper.task.Task
import net.egork.chelper.task.TaskFiles
import net.egork.chelper.task.Test
import net.egork.chelper.task.TestType
import net.egork.chelper.util.FileUtilities
import net.egork.chelper.util.Utilities
import java.io.File

/**
 * A task arriving from the browser on a project that lives on disk: no dialog, a directory per task,
 * tests in files.
 */
class TaskLayoutTest : JavaCodeInsightFixtureTestCase() {
    fun testTaskFromBrowserGetsItsOwnDirectory() {
        val base = project.guessProjectDir()!!
        val root = File(base.path)
        runWriteAction {
            val source = VfsUtil.createDirectoryIfMissing(base, "src")
            PsiTestUtil.addSourceRoot(module, source)
            VfsUtil.createDirectoryIfMissing(base, "src/tasks")
            VfsUtil.createDirectoryIfMissing(base, "src/lib")
            VfsUtil.saveText(
                source.findChild("lib")!!.createChildData(this, "Reader.java"),
                "package lib;\npublic class Reader { public Reader(java.io.InputStream s) {} }\n"
            )
            VfsUtil.saveText(
                source.findChild("lib")!!.createChildData(this, "Writer.java"),
                "package lib;\npublic class Writer { public Writer(java.io.OutputStream s) {} public void close() {} }\n"
            )
        }
        Utilities.addProjectData(
            project,
            ProjectData(
                "lib.Reader", "lib.Writer", arrayOf("java.", "javax.", "com.sun."), "output", "", "archive",
                "src/tasks", "test", false, false, ProjectData.CURRENT_LIBRARY_VERSION, false, true, "java"
            )
        )
        val parsed = Task(
            "A. Minutes Before the New Year", TestType.MULTI_NUMBER, StreamConfiguration.STANDARD,
            StreamConfiguration.STANDARD,
            arrayOf(Test("2\n23 55\n", "5\n"), Test("1\n0 1\n", null)),
            null, "-Xmx256M", "Main", "AMinutesBeforeTheNewYear", TokenChecker::class.java.canonicalName, "",
            arrayOfNulls<String>(0), null, "Codeforces - Kotlin Heroes", true, null, null, false, false
        ).setUrl("https://codeforces.com/contest/1/problem/A")

        NewTaskDefaultAction.createTaskInDefaultDirectory(project, parsed, true)

        val directory = File(root, "src/tasks/a_minutes_before_the_new_year")
        assertTrue(File(directory, "AMinutesBeforeTheNewYear.java").isFile)
        val source = File(directory, "AMinutesBeforeTheNewYear.java").readText()
        assertTrue(source, source.contains("package tasks.a_minutes_before_the_new_year;"))
        assertTrue(File(directory, "task.json").isFile)
        assertFalse(File(directory, "task.json").readText().contains("23 55"))
        assertEquals("2\n23 55\n", File(directory, "tests/1.in").readText())
        assertEquals("5\n", File(directory, "tests/1.ans").readText())
        assertEquals("1\n0 1\n", File(directory, "tests/2.in").readText())
        assertFalse(File(directory, "tests/2.ans").exists())

        val settings = RunManager.getInstance(project).selectedConfiguration
        val configuration = settings!!.configuration as TaskConfiguration
        val task = configuration.configuration
        assertEquals("src/tasks/a_minutes_before_the_new_year", task.location)
        assertEquals("tasks.a_minutes_before_the_new_year.AMinutesBeforeTheNewYear", task.taskClass)
        assertEquals(TestType.MULTI_NUMBER, task.testType)
        assertEquals("https://codeforces.com/contest/1/problem/A", task.url)
        assertEquals("AMinutesBeforeTheNewYear.java", FileEditorManager.getInstance(project).selectedFiles.single().name)

        // what the tester and a reopened project see
        val loaded = FileUtilities.readTask("src/tasks/a_minutes_before_the_new_year/task.json", project)
        assertEquals(2, loaded.tests.size)
        assertEquals("5\n", loaded.tests[0].output)
        assertNull(loaded.tests[1].output)
        assertEquals(task.taskClass, loaded.taskClass)

        // editing tests: one switched off, one removed, stale files go away
        File(directory, "tests/2.out").writeText("old output")
        configuration.configuration = task.setTests(arrayOf(Test("7\n", "8\n", 0, false)))
        assertEquals("7\n", File(directory, "tests/1.in").readText())
        assertFalse(File(directory, "tests/2.in").exists())
        assertFalse(File(directory, "tests/2.out").exists())
        val reloaded = TaskFiles.load(File(directory, "task.json"))
        assertEquals(1, reloaded.tests.size)
        assertFalse(reloaded.tests[0].active)
    }

    fun testDirectoryNames() {
        assertEquals("a_minutes_before_the_new_year", TaskFiles.directoryName("A. Minutes Before the New Year"))
        assertEquals("g_cover_it", TaskFiles.directoryName("G. Cover it!"))
        assertEquals("_2048_game", TaskFiles.directoryName("2048 Game"))
        assertEquals("task", TaskFiles.directoryName("Задача"))
    }
}
