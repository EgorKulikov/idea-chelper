package net.egork.chelper

import com.intellij.execution.configurations.ConfigurationTypeUtil
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ReadAction
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase
import net.egork.chelper.checkers.TokenChecker
import net.egork.chelper.codegeneration.MainFileTemplate
import net.egork.chelper.codegeneration.SolutionGenerator
import net.egork.chelper.configurations.TaskConfigurationType
import net.egork.chelper.task.StreamConfiguration
import net.egork.chelper.task.Task
import net.egork.chelper.task.Test
import net.egork.chelper.task.TestType
import net.egork.chelper.util.TaskUtilities
import net.egork.chelper.util.Utilities

class PluginTest : LightJavaCodeInsightFixtureTestCase() {
    fun testPluginIsRegistered() {
        val actions = ActionManager.getInstance()
        for (id in listOf(
            "newTaskCustom", "editTests", "archiveTask", "deleteTask", "newTask", "codeforces", "copySource",
            "submitTask", "stressTest", "editProjectProperties", "unarchiveTask", "editTask", "bulkAdd", "CHelper.Group",
        )) {
            assertNotNull("action $id", actions.getAction(id))
        }
        val type = ConfigurationTypeUtil.findConfigurationType(TaskConfigurationType::class.java)
        assertEquals("Task", type.id)
        assertEquals("Task", type.configurationFactories.single().id)
    }

    fun testTaskJsonKeepsUrl() {
        val task = sampleTask("TaskA", "main.TaskA").setUrl("https://codeforces.com/contest/1/problem/A")
            .setGenerator("main.TaskAGenerator")
        val json = TaskUtilities.mapper.writeValueAsString(task)
        val restored = TaskUtilities.mapper.readValue(json, Task::class.java)
        assertEquals(task.url, restored.url)
        assertEquals("main.TaskAGenerator", restored.generator)
        assertEquals("main.TaskAGenerator", restored.setTests(restored.tests).setUrl("x").generator)
        assertEquals("main.TaskA", restored.taskClass)
        // files written by older versions have no url
        val old = TaskUtilities.mapper.readValue(json.replace(Regex(",?\\s*\"url\"\\s*:\\s*\"[^\"]*\""), ""), Task::class.java)
        assertNull(old.url)
    }

    fun testJavaInliner() {
        myFixture.addFileToProject(
            "lib/io/Reader.java", """
            package lib.io;
            import java.io.InputStream;
            public class Reader {
                private final InputStream stream;
                public Reader(InputStream stream) { this.stream = stream; }
                public int readInt() { return Helper.parse("1"); }
                public int unused() { return 2; }
                public String next() { return "x"; }
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "lib/io/Helper.java", """
            package lib.io;
            public class Helper {
                public static int parse(String s) { return Integer.parseInt(s); }
                public static int neverCalled() { return 0; }
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "lib/io/Writer.java", """
            package lib.io;
            import java.io.OutputStream;
            import java.io.PrintWriter;
            public class Writer {
                private final PrintWriter writer;
                public Writer(OutputStream stream) { writer = new PrintWriter(stream); }
                public Writer(java.io.Writer w) { writer = new PrintWriter(w); }
                public void printLine(int x) { writer.println(x); }
                public void close() { writer.close(); }
            }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "main/TaskA.java", """
            package main;
            import lib.io.Reader;
            import lib.io.Writer;
            public class TaskA {
                public void solve(int testNumber, Reader in, Writer out) {
                    out.printLine(in.readInt());
                }
            }
            """.trimIndent()
        )
        Utilities.addProjectData(
            project,
            ProjectData(
                "lib.io.Reader", "lib.io.Writer", arrayOf("java.", "javax.", "com.sun."), "output", "", "archive",
                "main", "test", false, false, ProjectData.CURRENT_LIBRARY_VERSION, false, true, "java"
            )
        )
        val task = sampleTask("TaskA", "main.TaskA")
        val source = ReadAction.compute<String, RuntimeException> {
            val generator = SolutionGenerator(
                setOf("java.", "javax.", "com.sun."), SolutionGenerator.createMainClassTemplate(task, project), true,
                MainFileTemplate.getMethod(project, task.taskClass, "solve", "void", "int", task.inputClass, task.outputClass)
            )
            generator.createInlinedSource()
        }
        assertTrue(source, source.contains("public class Main"))
        assertTrue(source, source.contains("static class TaskA"))
        assertTrue(source, source.contains("static class Helper"))
        assertTrue(source, source.contains("readInt"))
        assertTrue(source, source.contains("parse"))
        assertFalse(source, source.contains("unused"))
        assertFalse(source, source.contains("neverCalled"))
        assertFalse(source, source.contains("import lib."))

        // the full path used when a task is run: file written to the output directory and reformatted
        TaskUtilities.createSourceFile(task, project)
        val main = net.egork.chelper.util.FileUtilities.getFile(project, "output/Main.java")
        assertNotNull("generated submission", main)
        val written = String(main!!.contentsToByteArray())
        assertTrue(written, written.contains("public class Main"))
        assertTrue(written, written.contains("solver.solve(1, in, out);"))
    }

    fun testRunIsShownAsTests() {
        val file = myFixture.addFileToProject("main/TaskA.java", "package main;\npublic class TaskA {}\n")
        val factory = ConfigurationTypeUtil.findConfigurationType(TaskConfigurationType::class.java).configurationFactories.single()
        val configuration = net.egork.chelper.configurations.TaskConfiguration("TaskA", project, sampleTask("TaskA", "main.TaskA"), factory)
        val properties = net.egork.chelper.configurations.TaskTestConsoleProperties(
            configuration, com.intellij.execution.executors.DefaultRunExecutor.getRunExecutorInstance()
        )
        val handler = com.intellij.execution.process.NopProcessHandler()
        val console = com.intellij.execution.testframework.sm.SMTestRunnerConnectionUtil
            .createAndAttachConsole("CHelper", handler, properties) as com.intellij.execution.testframework.sm.runner.ui.SMTRunnerConsoleView
        handler.startNotify()
        val output = listOf(
            "Test - TaskA",
            "##teamcity[testStarted name='Test #0' captureStandardOutput='true' locationHint='chelper://0']",
            "Verdict: OK in 0.009 s.",
            "##teamcity[testFinished name='Test #0' duration='14']",
            "##teamcity[testStarted name='Test #1' captureStandardOutput='true' locationHint='chelper://1']",
            "##teamcity[testFailed name='Test #1' message='Wrong Answer (Difference in token #0)' type='comparisonFailure' expected='wrong' actual='6 6 30|n']",
            "##teamcity[testFinished name='Test #1' duration='1']",
            "##teamcity[testIgnored name='Test #2' message='Test is switched off']",
        )
        for (line in output) {
            handler.notifyTextAvailable(line + "\n", com.intellij.execution.process.ProcessOutputTypes.STDOUT)
        }
        handler.destroyProcess()
        com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        val root = console.resultsViewer.testsRootNode
        val tests = root.allTests.filter { it.isLeaf && it !== root }
        assertEquals(listOf("Test #0", "Test #1", "Test #2"), tests.map { it.name })
        assertTrue(tests[0].isPassed)
        assertTrue(tests[1].isDefect)
        val failed = tests.filter { it.isDefect && !it.isIgnored }
        assertEquals(listOf("Test #1"), failed.map { it.name })

        val location = tests[1].getLocation(project, com.intellij.psi.search.GlobalSearchScope.allScope(project))
        assertTrue(location is net.egork.chelper.configurations.TaskTestConsoleProperties.TestLocation)
        location as net.egork.chelper.configurations.TaskTestConsoleProperties.TestLocation
        assertEquals(1, location.index)
        assertEquals(file.virtualFile, location.psiElement.virtualFile)
        assertNotNull(properties.createRerunFailedTestsAction(console))
        com.intellij.openapi.util.Disposer.dispose(console)
    }

    private fun sampleTask(name: String, taskClass: String) = Task(
        name, TestType.SINGLE, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD, arrayOfNulls<Test>(0),
        "main", "", "Main", taskClass, TokenChecker::class.java.canonicalName, "", arrayOfNulls<String>(0),
        "2026.12.05", "Test", true, "lib.io.Reader", "lib.io.Writer", false, false
    )
}
