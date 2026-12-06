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
        configuration.setTests(arrayOf(Test("7\n", "8\n", 0, false)))
        assertEquals("7\n", File(directory, "tests/1.in").readText())
        assertFalse(File(directory, "tests/2.in").exists())
        assertFalse(File(directory, "tests/2.out").exists())
        val reloaded = TaskFiles.load(File(directory, "task.json"))
        assertEquals(1, reloaded.tests.size)
        assertFalse(reloaded.tests[0].active)

        // Tests are files: what is edited or added there by hand (or by stress testing) is not undone by
        // a configuration that read the task earlier, neither when it is copied nor when settings change.
        File(directory, "tests/1.in").writeText("edited by hand\n")
        File(directory, "tests/2.in").writeText("added by hand\n")
        configuration.clone()
        configuration.configuration = configuration.configuration.setUrl("https://codeforces.com/contest/1/problem/B")
        assertEquals("edited by hand\n", File(directory, "tests/1.in").readText())
        assertEquals("added by hand\n", File(directory, "tests/2.in").readText())
        val afterSettings = TaskFiles.load(File(directory, "task.json"))
        assertEquals("https://codeforces.com/contest/1/problem/B", afterSettings.url)
        assertEquals(2, afterSettings.tests.size)
        assertEquals("edited by hand\n", configuration.loadConfiguration().tests[0].input)

        // the same task sent again opens the one that is there and changes nothing
        File(directory, "AMinutesBeforeTheNewYear.java").writeText(
            File(directory, "AMinutesBeforeTheNewYear.java").readText() + "// my solution\n")
        NewTaskDefaultAction.createTaskInDefaultDirectory(project, parsed, true)
        assertTrue(File(directory, "AMinutesBeforeTheNewYear.java").readText().endsWith("// my solution\n"))
        assertEquals("edited by hand\n", File(directory, "tests/1.in").readText())
        assertEquals("added by hand\n", File(directory, "tests/2.in").readText())
        assertEquals("https://codeforces.com/contest/1/problem/B", TaskFiles.load(File(directory, "task.json")).url)

        // archiving: the directory of the task moves to the archive, its run configuration goes
        val second = Task(
            "B. Diverse Strings", TestType.SINGLE, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD,
            arrayOf(Test("1\n", "1\n")), null, "-Xmx256M", "Main", "BDiverseStrings",
            TokenChecker::class.java.canonicalName, "", arrayOfNulls<String>(0), null, "Codeforces - Kotlin Heroes",
            true, null, null, false, false
        )
        NewTaskDefaultAction.createTaskInDefaultDirectory(project, second, true)
        val manager = RunManager.getInstance(project)
        val first = manager.allSettings.single { (it.configuration as? TaskConfiguration)?.configuration?.name == parsed.name }
        val other = manager.allSettings.single { (it.configuration as? TaskConfiguration)?.configuration?.name == second.name }
        assertTrue(net.egork.chelper.actions.ArchiveAction.archive(project, first))
        assertFalse(directory.exists())
        val archived = File(root, "archive").walkTopDown().filter { it.name == "task.json" }.toList()
        assertEquals(1, archived.size)
        assertEquals("a_minutes_before_the_new_year", archived[0].parentFile.name)
        assertTrue(archived[0].parentFile.parentFile.name, archived[0].parentFile.parentFile.name.endsWith("Kotlin Heroes"))
        assertEquals("edited by hand\n", File(archived[0].parentFile, "tests/1.in").readText())
        assertFalse(manager.allSettings.contains(first))
        // Archiving with tests: besides going to the archive, the task becomes a test of the library in
        // the test directory, in a package of its own, with all its tests and a test class that runs them.
        runWriteAction {
            PsiTestUtil.addSourceRoot(module, VfsUtil.createDirectoryIfMissing(project.guessProjectDir()!!, "test"), true)
        }
        val secondDirectory = File(root, "src/tasks/b_diverse_strings")
        File(secondDirectory, "tests/2.in").writeText("2\n")
        File(secondDirectory, "tests/2.ans").writeText("2\n")
        File(secondDirectory, "tests/1.out").writeText("an output of some run\n")
        File(secondDirectory, "Helper.java").writeText(
            "package tasks.b_diverse_strings;\n\npublic class Helper {\n    static int one() { return 1; }\n}\n")
        project.guessProjectDir()!!.refresh(false, true)
        assertTrue(net.egork.chelper.actions.ArchiveAction.archive(project, other, true))
        assertFalse(secondDirectory.exists())
        assertEquals(2, File(root, "archive").walkTopDown().filter { it.name == "task.json" }.count())
        val testDirectory = File(root, "test").walkTopDown().single { it.name == "b_diverse_strings" }
        val testPackage = testDirectory.relativeTo(File(root, "test")).invariantSeparatorsPath.replace('/', '.')
        assertTrue(testPackage, testPackage.matches(Regex("on\\d+_\\d+\\.on[\\w]+_Codeforces___Kotlin_Heroes\\.b_diverse_strings")))
        assertEquals(listOf("1.ans", "1.in", "2.ans", "2.in"), File(testDirectory, "tests").list()!!.sorted())
        val solution = File(testDirectory, "BDiverseStrings.java").readText()
        assertTrue(solution, solution.startsWith("package $testPackage;"))
        assertTrue(File(testDirectory, "Helper.java").readText().startsWith("package $testPackage;"))
        val asTest = TaskFiles.load(File(testDirectory, "task.json"))
        assertEquals("$testPackage.BDiverseStrings", asTest.taskClass)
        assertEquals("the checker is not the task's own and stays", TokenChecker::class.java.canonicalName, asTest.checkerClass)
        assertEquals(2, asTest.tests.size)
        val testClass = File(testDirectory, "BDiverseStringsTest.java").readText()
        assertTrue(testClass, testClass.startsWith("package $testPackage;"))
        assertTrue(testClass, testClass.contains("public class BDiverseStringsTest {"))
        assertTrue(testClass, testClass.contains("NewTester.test(\"test/${testPackage.replace('.', '/')}/task.json\")"))
        assertTrue(manager.allSettings.none { it.configuration is TaskConfiguration })
    }

    fun testTemplatesLiveInTheirDirectory() {
        val root = File(project.guessProjectDir()!!.path)
        // a project from before: its own task template in the root
        File(root, "TaskClass.template").writeText("package %package%;\n// mine\npublic class %TaskClass% {}\n")
        File(root, "notes.template").writeText("not one of ours")
        project.guessProjectDir()!!.refresh(false, true)
        Utilities.addProjectData(
            project,
            ProjectData(
                "lib.Reader", "lib.Writer", arrayOf("java."), "output", "", "archive", "src/tasks", "test", false,
                false, ProjectData.CURRENT_LIBRARY_VERSION, false, true, "java"
            )
        )
        net.egork.chelper.codegeneration.CodeGenerationUtilities.moveTemplatesToTheirDirectory(project)
        assertFalse(File(root, "TaskClass.template").exists())
        assertTrue(File(root, "templates/TaskClass.template").readText().contains("// mine"))
        assertTrue("other files are left alone", File(root, "notes.template").exists())
        // it is the one that is used, and templates that are missing are created next to it
        val used = net.egork.chelper.codegeneration.CodeGenerationUtilities.createTaskClassTemplateIfNeeded(project, null)
        assertTrue(used, used.contains("// mine"))
        net.egork.chelper.codegeneration.CodeGenerationUtilities.createCheckerClassTemplateIfNeeded(project)
        com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().saveAllDocuments()
        assertTrue(File(root, "templates/CheckerClass.template").isFile)
        assertFalse(File(root, "CheckerClass.template").exists())
    }

    fun testGapsInTestNumbersAreClosed() {
        val directory = java.nio.file.Files.createTempDirectory("chelper-gaps").toFile()
        try {
            val file = File(directory, "task.json")
            val task = Task(
                "Gaps", TestType.SINGLE, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD,
                arrayOf(Test("one\n", "1\n"), Test("two\n", "2\n"), Test("three\n", null, 2, false), Test("four\n", "4\n")),
                "src/gaps", "", "Main", "gaps.Gaps", TokenChecker::class.java.canonicalName, "",
                arrayOfNulls<String>(0), null, "", true, null, null, false, false
            )
            TaskFiles.save(file, task)
            File(directory, "tests/2.out").writeText("output of two\n")
            File(directory, "tests/4.out").writeText("output of four\n")
            // the second test is deleted by hand
            File(directory, "tests/2.in").delete()
            File(directory, "tests/2.ans").delete()
            val loaded = TaskFiles.load(file)
            assertEquals(listOf("one\n", "three\n", "four\n"), loaded.tests.map { it.input })
            assertEquals(listOf(true, false, true), loaded.tests.map { it.active })
            assertEquals("4\n", loaded.tests[2].output)
            assertEquals("four\n", File(directory, "tests/3.in").readText())
            assertEquals("output of four\n", File(directory, "tests/3.out").readText())
            assertFalse("the output of the deleted test is gone", File(directory, "tests/2.out").exists())
            assertFalse(File(directory, "tests/4.in").exists())
            // and it stays that way
            val again = TaskFiles.load(file)
            assertEquals(listOf(true, false, true), again.tests.map { it.active })
            TaskFiles.save(file, again)
            assertEquals(3, TaskFiles.load(file).tests.size)
        } finally {
            directory.deleteRecursively()
        }
    }

    fun testOldTaskCalledTaskKeepsItsTests() {
        val directory = java.nio.file.Files.createTempDirectory("chelper-legacy").toFile()
        try {
            // a task from before tasks had directories, which happens to be named "task"
            val file = File(directory, "task.json")
            file.writeText("""{"name": "task", "testType": "SINGLE", "tests": [{"input": "1\n", "output": "2\n", "index": 0, "active": true}],
                "location": "src", "taskClass": "main.Task", "testClasses": [], "truncate": true}""")
            assertFalse(TaskFiles.hasOwnDirectory(file))
            val loaded = TaskFiles.load(file)
            assertEquals(1, loaded.tests.size)
            TaskFiles.save(file, loaded)
            assertEquals("1\n", TaskFiles.load(file).tests[0].input)
            assertFalse(File(directory, "tests").exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    fun testDirectoryNames() {
        assertEquals("a_minutes_before_the_new_year", TaskFiles.directoryName("A. Minutes Before the New Year"))
        assertEquals("g_cover_it", TaskFiles.directoryName("G. Cover it!"))
        assertEquals("_2048_game", TaskFiles.directoryName("2048 Game"))
        assertEquals("task", TaskFiles.directoryName("Задача"))
    }
}
