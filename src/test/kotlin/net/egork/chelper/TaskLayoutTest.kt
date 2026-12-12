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
import net.egork.chelper.util.TaskUtilities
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
                "package lib;\npublic class Writer { public Writer(java.io.OutputStream s) {} public Writer(java.io.Writer w) {} public void close() {} }\n"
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

        // A task that comes from outside is given no command to run, even were its description to have
        // one: the program of an external interactor is only ever what the user typed in the dialog.
        NewTaskDefaultAction.createTaskInDefaultDirectory(project, parsed.setExternalInteractor("touch pwned"), true)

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
        assertNull(task.externalInteractor)
        assertFalse(File(directory, "task.json").readText().contains("externalInteractor"))
        assertEquals("AMinutesBeforeTheNewYear.java", FileEditorManager.getInstance(project).selectedFiles.single().name)

        // Stress Test marks the run it starts; a run marked so, and only such a run, starts the tester in
        // stress mode.
        val executor = com.intellij.execution.executors.DefaultRunExecutor.getRunExecutorInstance()
        val marked = com.intellij.execution.runners.ExecutionEnvironmentBuilder.createOrNull(executor, settings)!!.build()
        assertFalse(TaskConfiguration.isStressRun(marked))
        marked.putUserData(TaskConfiguration.STRESS, true)
        assertTrue(TaskConfiguration.isStressRun(marked))
        val taskFile = "src/tasks/a_minutes_before_the_new_year/task.json"
        assertEquals(listOf(taskFile, net.egork.chelper.tester.NewTester.STRESS),
            TaskConfiguration.testerArguments(task, intArrayOf(1), true))
        assertEquals(listOf(taskFile, "0", "2"), TaskConfiguration.testerArguments(task, intArrayOf(0, 2), false))
        assertEquals(listOf(taskFile), TaskConfiguration.testerArguments(task, null, false))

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
        NewTaskDefaultAction.createTaskInDefaultDirectory(project, parsed.setUrl("https://codeforces.com/contest/1/problem/B"), true)
        assertFalse(File(root, "src/tasks/a_minutes_before_the_new_year_2").exists())
        assertTrue(File(directory, "AMinutesBeforeTheNewYear.java").readText().endsWith("// my solution\n"))
        assertEquals("edited by hand\n", File(directory, "tests/1.in").readText())
        assertEquals("added by hand\n", File(directory, "tests/2.in").readText())
        assertEquals("https://codeforces.com/contest/1/problem/B", TaskFiles.load(File(directory, "task.json")).url)

        // Another problem that happens to get the same directory name (here: the same name, another
        // address) is another task: it gets a directory of its own and the first one is left alone.
        val namesake = parsed.setUrl("https://codeforces.com/contest/2/problem/A")
        NewTaskDefaultAction.createTaskInDefaultDirectory(project, namesake, true)
        val namesakeDirectory = File(root, "src/tasks/a_minutes_before_the_new_year_2")
        assertEquals("2\n23 55\n", File(namesakeDirectory, "tests/1.in").readText())
        assertEquals("edited by hand\n", File(directory, "tests/1.in").readText())
        val namesakeSettings = RunManager.getInstance(project).allSettings.single {
            (it.configuration as? TaskConfiguration)?.configuration?.location?.endsWith("_2") == true
        }
        assertTrue(net.egork.chelper.actions.DeleteTaskAction.delete(project, namesakeSettings))
        assertFalse(namesakeDirectory.exists())
        assertTrue("deleting the namesake leaves the first task alone", File(directory, "task.json").isFile)
        NewTaskDefaultAction.createTaskInDefaultDirectory(project, parsed.setUrl("https://codeforces.com/contest/1/problem/B"), true)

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
        // a checker of the task's own, which mentions its package in full, and a class in a sub-package
        File(secondDirectory, "BChecker.java").writeText(
            "package tasks.b_diverse_strings;\n\nimport net.egork.chelper.checkers.Checker;\nimport net.egork.chelper.tester.Verdict;\n\n" +
                "public class BChecker implements Checker {\n    public BChecker(String parameters) {}\n" +
                "    public Verdict check(String input, String expected, String actual) {\n" +
                "        return tasks.b_diverse_strings.Helper.one() + tasks.b_diverse_strings.deep.Deep.two() == 3 ? Verdict.OK : Verdict.WA;\n    }\n}\n")
        File(secondDirectory, "deep").mkdirs()
        File(secondDirectory, "deep/Deep.java").writeText(
            "package tasks.b_diverse_strings.deep;\n\npublic class Deep {\n    public static int two() { return 2; }\n}\n")
        // a source that already has the name the test class would get
        File(secondDirectory, "BDiverseStringsTest.java").writeText(
            "package tasks.b_diverse_strings;\n\npublic class BDiverseStringsTest {\n}\n")
        // a program of the problem setters the task has a command for (it is not interactive now, so the
        // program is not run): it is run in the directory of the task, and has to be there
        File(secondDirectory, "judge").mkdirs()
        File(secondDirectory, "judge/interactor.py").writeText("print('hello')\n")
        project.guessProjectDir()!!.refresh(false, true)
        val otherConfiguration = other.configuration as TaskConfiguration
        otherConfiguration.configuration = otherConfiguration.loadConfiguration()
            .setCheckerClass("tasks.b_diverse_strings.BChecker").setExternalInteractor("python3 judge/interactor.py")
        // through the same door as the dialog: 3 is "archive with tests"
        assertEquals(1, net.egork.chelper.actions.ArchiveAction.apply(project, listOf(kotlin.Pair(other, 3))))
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
        assertEquals("the checker of the task moves with it", "$testPackage.BChecker", asTest.checkerClass)
        assertEquals(2, asTest.tests.size)
        // the command and the program go where the task goes: to the test, and to the archive
        assertEquals("python3 judge/interactor.py", asTest.externalInteractor)
        assertEquals("print('hello')\n", File(testDirectory, "judge/interactor.py").readText())
        assertEquals(listOf("python3 judge/interactor.py", "python3 judge/interactor.py"),
            (File(root, "archive").walkTopDown().filter { it.name == "task.json" && it.parentFile.name == "b_diverse_strings" } +
                File(testDirectory, "task.json")).map { TaskFiles.load(it).externalInteractor }.toList())
        assertTrue(File(root, "archive").walkTopDown().any { it.name == "interactor.py" })
        assertTrue(File(testDirectory, "deep/Deep.java").readText().startsWith("package $testPackage.deep;"))
        assertFalse(File(testDirectory, "BChecker.java").readText().contains("tasks.b_diverse_strings"))
        // the test class gets a name no source of the task has
        assertEquals("package $testPackage;\n\npublic class BDiverseStringsTest {\n}\n",
            File(testDirectory, "BDiverseStringsTest.java").readText())
        val testClass = File(testDirectory, "BDiverseStringsTest2.java").readText()
        assertTrue(testClass, testClass.startsWith("package $testPackage;"))
        assertTrue(testClass, testClass.contains("public class BDiverseStringsTest2 {"))
        assertTrue(testClass, testClass.contains("NewTester.test(\"test/${testPackage.replace('.', '/')}/task.json\")"))
        // And it works: everything compiles, the test passes, and fails once the checker is one that minds
        // that the solution prints nothing.
        val sources = testDirectory.walkTopDown().filter { it.extension == "java" }.toList() +
            File(root, "src/lib").listFiles()!!.filter { it.extension == "java" }
        val passed = Programs.javaProject(sources, "org.junit.runner.JUnitCore", listOf("$testPackage.BDiverseStringsTest2"), root)
        assertTrue(passed, passed.contains("OK (1 test)"))
        val json = File(testDirectory, "task.json")
        json.writeText(json.readText().replace("$testPackage.BChecker", TokenChecker::class.java.canonicalName))
        val failed = Programs.javaProject(sources, "org.junit.runner.JUnitCore", listOf("$testPackage.BDiverseStringsTest2"), root)
        assertTrue(failed, failed.contains("FAILURES!!!"))
        assertTrue(manager.allSettings.none { it.configuration is TaskConfiguration })
    }

    private fun kotlinProject(root: File) {
        runWriteAction {
            val base = project.guessProjectDir()!!
            val source = VfsUtil.createDirectoryIfMissing(base, "src")
            PsiTestUtil.addSourceRoot(module, source)
            PsiTestUtil.addSourceRoot(module, VfsUtil.createDirectoryIfMissing(base, "test"), true)
            VfsUtil.createDirectoryIfMissing(base, "src/tasks")
            VfsUtil.createDirectoryIfMissing(base, "src/lib")
            VfsUtil.saveText(
                source.findChild("lib")!!.createChildData(this, "Reader.kt"),
                "package lib\n\nclass Reader(stream: java.io.InputStream) {\n" +
                    "    private val tokens = java.util.StringTokenizer(String(stream.readBytes()))\n" +
                    "    fun next(): String = tokens.nextToken()\n}\n"
            )
            VfsUtil.saveText(
                source.findChild("lib")!!.createChildData(this, "Writer.kt"),
                "package lib\n\nclass Writer {\n    private val out: java.io.PrintWriter\n" +
                    "    constructor(stream: java.io.OutputStream) { out = java.io.PrintWriter(stream) }\n" +
                    "    constructor(writer: java.io.Writer) { out = java.io.PrintWriter(writer) }\n" +
                    "    fun line(value: Any) { out.println(value) }\n    fun flush() { out.flush() }\n    fun close() { out.close() }\n}\n"
            )
        }
        Utilities.addProjectData(
            project,
            ProjectData(
                "lib.Reader", "lib.Writer", arrayOf("java.", "javax.", "com.sun."), "output", "", "archive",
                "src/tasks", "test", false, false, ProjectData.CURRENT_LIBRARY_VERSION, false, true, "kotlin"
            )
        )
    }

    private fun post(body: String): Int {
        val connection = java.net.URI("http://127.0.0.1:${TaskListener.PORT}/").toURL().openConnection() as java.net.HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.outputStream.use { it.write(body.toByteArray()) }
        return connection.responseCode
    }

    /**
     * The whole way of a Kotlin task: sent by the browser to the port, created without questions, solved,
     * then archived with its tests, which makes it a test of the library that really runs.
     */
    fun testKotlinTaskFromThePortToATestOfTheLibrary() {
        val root = File(project.guessProjectDir()!!.path)
        kotlinProject(root)
        val listener = TaskListener.of(project)
        listener.stop()
        listener.install { ChromeParser.receive(project, it) }
        assertTrue(listener.isListening)
        val payload = """json
{"name":"C. Doubling","group":"Codeforces - Kotlin Heroes","url":"https://codeforces.com/contest/3/problem/C",
"interactive":false,"memoryLimit":256,"timeLimit":1000,"tests":[{"input":"21\n","output":"42\n"},{"input":"5\n","output":"10\n"}],
"testType":"single","input":{"type":"stdin"},"output":{"type":"stdout"},
"languages":{"java":{"mainClass":"Main","taskClass":"CDoubling"}},"batch":{"id":"x","size":1}}"""
        try {
            assertEquals(200, post(payload))
            val directory = File(root, "src/tasks/c_doubling")
            val deadline = System.currentTimeMillis() + 30000
            while (!File(directory, "task.json").isFile && System.currentTimeMillis() < deadline) {
                com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
                Thread.sleep(20)
            }
            assertTrue("the task sent to the port was created", File(directory, "task.json").isFile)
            assertEquals("21\n", File(directory, "tests/1.in").readText())
            val source = File(directory, "CDoubling.kt")
            assertTrue(source.readText(), source.readText().contains("package tasks.c_doubling"))
            assertTrue(source.readText(), source.readText().contains("fun run(input: InputStream, output: OutputStream)"))
            assertEquals("CDoubling.kt", FileEditorManager.getInstance(project).selectedFiles.single().name)
            val settings = RunManager.getInstance(project).selectedConfiguration!!
            assertEquals("C. Doubling", (settings.configuration as TaskConfiguration).configuration.name)

            // solved
            source.writeText(source.readText().replace(
                "fun solve(testNumber: Int, inp: Reader, out: Writer) {\n",
                "fun solve(testNumber: Int, inp: Reader, out: Writer) {\n        out.line(inp.next().toInt() * 2)\n"))
            project.guessProjectDir()!!.refresh(false, true)

            // archived with tests
            assertEquals(1, net.egork.chelper.actions.ArchiveAction.apply(project, listOf(kotlin.Pair(settings, 3))))
            assertFalse(directory.exists())
            val testDirectory = File(root, "test").walkTopDown().single { it.name == "c_doubling" }
            val testPackage = testDirectory.relativeTo(File(root, "test")).invariantSeparatorsPath.replace('/', '.')
            assertTrue(File(testDirectory, "CDoubling.kt").readText().startsWith("package $testPackage\n"))
            val testClass = File(testDirectory, "CDoublingTest.kt").readText()
            assertTrue(testClass, testClass.startsWith("package $testPackage\n"))
            assertTrue(testClass, testClass.contains("import kotlin.test.Test"))
            assertTrue(testClass, testClass.contains("class CDoublingTest {"))
            val taskFile = "test/${testPackage.replace('.', '/')}/task.json"
            assertTrue(testClass, testClass.contains("assertTrue(NewTester.test(\"$taskFile\"))"))
            // the moved sources compile (the test class too, where kotlin.test is at hand) and the tester
            // passes on the moved tests, then fails when an answer is changed
            val sources = listOf(File(testDirectory, "CDoubling.kt")) +
                (if (Programs.hasKotlinTest()) listOf(File(testDirectory, "CDoublingTest.kt")) else emptyList()) +
                File(root, "src/lib").listFiles()!!.filter { it.extension == "kt" }
            val passed = Programs.kotlinProject(sources, "net.egork.chelper.tester.NewTester", listOf(taskFile), root)
            assertTrue(passed, passed.contains("All tests passed"))
            File(testDirectory, "tests/2.ans").writeText("11\n")
            val failed = Programs.kotlinProject(sources, "net.egork.chelper.tester.NewTester", listOf(taskFile), root)
            assertFalse(failed, failed.contains("All tests passed"))
            assertTrue(failed, failed.contains("Wrong Answer"))
        } finally {
            listener.stop()
        }
    }

    /** Edit Project Settings on a project that is not set up, saved as it comes, is enough for a task. */
    fun testProjectThatIsNotSetUp() {
        val base = project.guessProjectDir()!!
        val root = File(base.path)
        runWriteAction {
            PsiTestUtil.addSourceRoot(module, VfsUtil.createDirectoryIfMissing(base, "src/main/java"))
            PsiTestUtil.addSourceRoot(module, VfsUtil.createDirectoryIfMissing(base, "src/test/java"), true)
        }
        assertNull(ProjectData.load(project))
        val data = ProjectData.defaultsFor(project)
        assertEquals("java", data.language)
        assertEquals("src/main/java/tasks", data.defaultDirectory)
        assertEquals("src/test/java", data.testDirectory)
        assertEquals("java.util.Scanner", data.inputClass)

        // what OK in the dialog does
        data.save(project)
        Utilities.activate(project, data)
        assertTrue(File(root, "chelper.properties").isFile)
        assertTrue(File(root, "templates/TaskClass.template").isFile)
        for (template in listOf("Main.template", "Snippets.template", "UnitTest.template", "CheckerClass.template")) {
            assertTrue(template, File(root, "templates/$template").isFile)
        }

        val parsed = Task(
            "A. Sum", TestType.SINGLE, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD,
            arrayOf(Test("1 2\n", "3\n")), null, "-Xmx256M", "Main", "ASum", TokenChecker::class.java.canonicalName, "",
            arrayOfNulls<String>(0), null, "Codeforces - Probe", true, null, null, false, false
        ).setUrl("https://codeforces.com/contest/1/problem/A")
        NewTaskDefaultAction.createTaskInDefaultDirectory(project, parsed, true)
        com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

        val sources = File(root, "src/main/java/tasks").walkTopDown().filter { it.name == "ASum.java" }.toList()
        assertEquals(1, sources.size)
        val source = sources[0].readText()
        assertTrue(source, source.contains("import java.util.Scanner;"))
        assertTrue(source, source.contains("public void solve(int testNumber, Scanner in, PrintWriter out)"))
        assertNotNull(RunManager.getInstance(project).selectedConfiguration)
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

    fun testTestsAreNamedAfterTheirFiles() {
        val directory = java.nio.file.Files.createTempDirectory("chelper-names").toFile()
        try {
            val file = File(directory, "task.json")
            val task = Task(
                "Names", TestType.SINGLE, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD,
                arrayOf(Test("one\n", "1\n"), Test("two\n", "2\n"), Test("three\n", null, 2, false), Test("four\n", "4\n")),
                "src/names", "", "Main", "names.Names", TokenChecker::class.java.canonicalName, "",
                arrayOfNulls<String>(0), null, "", true, null, null, false, false
            )
            // tests without files get numbers
            TaskFiles.save(file, task)
            assertEquals(listOf("1", "2", "3", "4"), TaskFiles.load(file).tests.map { it.name })
            File(directory, "tests/2.out").writeText("output of two\n")
            File(directory, "tests/4.out").writeText("output of four\n")
            // by hand: the second test deleted, one added under a name, two as stress testing leaves them
            File(directory, "tests/2.in").delete()
            File(directory, "tests/2.ans").delete()
            File(directory, "tests/big.in").writeText("big\n")
            File(directory, "tests/_10.in").writeText("stress ten\n")
            File(directory, "tests/_2.in").writeText("stress two\n")
            File(directory, "tests/_2.ans").writeText("answer two\n")
            val loaded = TaskFiles.load(file)
            // numbered tests first, then the rest with numbers inside names in their order; nothing is renamed
            assertEquals(listOf("1", "3", "4", "_2", "_10", "big"), loaded.tests.map { it.name })
            assertEquals(listOf("one\n", "three\n", "four\n", "stress two\n", "stress ten\n", "big\n"), loaded.tests.map { it.input })
            assertEquals(listOf(true, false, true, true, true, true), loaded.tests.map { it.active })
            assertEquals("answer two\n", loaded.tests[3].output)
            assertTrue(File(directory, "tests/4.in").exists())
            assertEquals("output of four\n", File(directory, "tests/4.out").readText())

            // saving keeps every name: a test switched off, one removed, one added without a name
            val edited = loaded.tests.toMutableList()
            edited[3] = edited[3].setActive(false)
            edited.removeAt(2)
            edited.add(Test("new\n", "5\n"))
            TaskFiles.save(file, loaded.setTests(edited.toTypedArray()))
            val again = TaskFiles.load(file)
            // the new test takes the number after those in use, which the removed one has just freed
            assertEquals(listOf("1", "3", "4", "_2", "_10", "big"), again.tests.map { it.name })
            assertEquals(listOf(true, false, true, false, true, true), again.tests.map { it.active })
            assertEquals("new\n", File(directory, "tests/4.in").readText())
            assertEquals("5\n", File(directory, "tests/4.ans").readText())
            assertFalse("the output of the removed test is gone", File(directory, "tests/4.out").exists())
            assertEquals("_11", TaskFiles.freeName(again.tests.map { it.name }, "_"))
            assertEquals("5", TaskFiles.freeName(again.tests.map { it.name }, ""))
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

    /**
     * Restoring a task that was archived as a json file with its classes next to it: where it goes is what
     * the file says, which is checked before anything is written, and no task that is there is written over.
     */
    fun testRestoringAnArchivedTaskWritesOverNoTask() {
        val base = project.guessProjectDir()!!
        val root = File(base.path)
        runWriteAction {
            PsiTestUtil.addSourceRoot(module, VfsUtil.createDirectoryIfMissing(base, "src"))
            VfsUtil.createDirectoryIfMissing(base, "src/tasks")
            VfsUtil.createDirectoryIfMissing(base, "archive/contest")
        }
        Utilities.addProjectData(
            project,
            ProjectData(
                "lib.Reader", "lib.Writer", arrayOf("java.", "javax.", "com.sun."), "output", "", "archive",
                "src/tasks", "test", false, false, ProjectData.CURRENT_LIBRARY_VERSION, false, true, "java"
            )
        )
        val archived = Task(
            "A. Sum", TestType.SINGLE, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD, arrayOf(Test("1\n", "1\n")),
            "src/tasks", "-Xmx256M", "Main", "elsewhere.ASum", TokenChecker::class.java.canonicalName, "",
            arrayOfNulls<String>(0), null, "Contest", true, null, null, false, false
        )
        File(root, "archive/contest/ASum.java").writeText("package elsewhere;\n\npublic class ASum {\n}\n")
        File(root, "archive/contest/A. Sum.json").writeText("{}")
        base.refresh(false, true)
        val file = base.findFileByRelativePath("archive/contest/A. Sum.json")!!
        fun restore(task: Task): Boolean = runWriteAction { net.egork.chelper.actions.UnarchiveTaskAction.unarchiveTask(file, task, project) }
        fun there() = File(root, "src/tasks").list()!!.sorted()

        // a place that is not in the project: nothing is written, there or anywhere
        val outside = File(root.parentFile, root.name + "-outside")
        outside.mkdirs()
        try {
            for (location in listOf("../" + outside.name, "src/tasks/../../../" + outside.name, outside.path, "", "src//tasks", "src\\tasks")) {
                assertTrue(location, restore(archived.setLocation(location)))
                assertEquals(location, emptyList<String>(), outside.list()!!.toList())
                assertEquals(location, emptyList<String>(), there())
            }
        } finally {
            outside.deleteRecursively()
        }
        assertTrue("no place at all", restore(archived.setLocation(null)))
        assertTrue("a place that is not there", restore(archived.setLocation("src/no_such")))
        assertEquals(emptyList<String>(), there())

        // a task of that name is there: its configuration is not written over, and neither are its classes
        File(root, "src/tasks/A. Sum.json").writeText("mine")
        base.refresh(false, true)
        assertTrue(restore(archived))
        assertEquals("mine", File(root, "src/tasks/A. Sum.json").readText())
        assertEquals(listOf("A. Sum.json"), there())

        // with nothing in the way the task is back, its class in the package of the place
        runWriteAction { base.findFileByRelativePath("src/tasks/A. Sum.json")!!.delete(this) }
        // the command of a program it runs comes from the archive: the user is told of it, in the words
        // the other languages have
        val said = ArrayList<String>()
        com.intellij.openapi.application.ApplicationManager.getApplication().messageBus.connect(testRootDisposable)
            .subscribe(com.intellij.notification.Notifications.TOPIC, object : com.intellij.notification.Notifications {
                override fun notify(notification: com.intellij.notification.Notification) {
                    said.add(notification.content)
                }
            })
        assertFalse(restore(archived.setExternalInteractor(" python3 judge.py <{input}> ")))
        com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertEquals(listOf("A. Sum: the task runs a program of its own as its interactor: python3 judge.py &lt;{input}&gt;"),
            said.filter { it.contains("interactor") })
        base.refresh(false, true)
        assertEquals(listOf("A. Sum.json", "ASum.java"), there())
        assertTrue(File(root, "src/tasks/ASum.java").readText().startsWith("package tasks;"))
        val restored = TaskUtilities.mapper.readValue(File(root, "src/tasks/A. Sum.json"), Task::class.java)
        assertEquals("tasks.ASum", restored.taskClass)
        assertEquals("src/tasks", restored.location)
        assertEquals("python3 judge.py <{input}>", restored.externalInteractor)
        // A class of the place that has the name of a class of the archive is not written over, whoever
        // it is of: the task is not restored, and what is in the way is named
        said.clear()
        runWriteAction { base.findFileByRelativePath("src/tasks/A. Sum.json")!!.delete(this) }
        File(root, "src/tasks/ASum.java").writeText("package tasks;\n\n// of another task\npublic class ASum {\n}\n")
        File(root, "archive/contest/ASumChecker.java").writeText("package elsewhere;\n\npublic class ASumChecker {\n}\n")
        File(root, "archive/contest/ASumTest.java").writeText("package elsewhere;\n\npublic class ASumTest {\n}\n")
        base.refresh(false, true)
        val whole = archived.setCheckerClass("elsewhere.ASumChecker").setTestClasses(arrayOf("elsewhere.ASumTest"))
        assertTrue(restore(whole))
        com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertEquals(listOf("Task A. Sum is not restored: src/tasks has files that are in the way of its own: ASum.java"),
            said.filter { it.contains("not restored") })
        assertEquals("nothing of it is written", listOf("ASum.java"), there())
        assertTrue(File(root, "src/tasks/ASum.java").readText().contains("// of another task"))

        // with nothing in the way all of its classes are back in the package of the place, the test class too,
        // and nothing is said of a task that runs no program
        said.clear()
        runWriteAction { base.findFileByRelativePath("src/tasks/ASum.java")!!.delete(this) }
        assertFalse(restore(whole))
        com.intellij.testFramework.PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertEquals(emptyList<String>(), said.filter { it.contains("interactor") || it.contains("restored") })
        base.refresh(false, true)
        assertEquals(listOf("A. Sum.json", "ASum.java", "ASumChecker.java", "ASumTest.java"), there())
        val back = TaskUtilities.mapper.readValue(File(root, "src/tasks/A. Sum.json"), Task::class.java)
        assertEquals("tasks.ASum", back.taskClass)
        assertEquals("tasks.ASumChecker", back.checkerClass)
        assertEquals(listOf("tasks.ASumTest"), back.testClasses.toList())
        assertTrue(File(root, "src/tasks/ASumTest.java").readText().startsWith("package tasks;"))

        // a file that is chosen to be restored and is no task is said to be none
        assertEquals("broken.json cannot be read as an archived task, nothing is restored: Unexpected &lt;character&gt;",
            net.egork.chelper.actions.UnarchiveTaskAction.unreadable("broken.json", java.io.IOException("Unexpected <character>\n at line 1")))
    }

    /** The rules of the other languages for what the browser sends: how many tests, how long a name, which names. */
    fun testATaskFromTheBrowserIsCutToSize() {
        assertEquals("a".repeat(64), TaskUtilities.directoryName("A".repeat(80)))
        assertEquals("a_minutes_before_the_new_year", TaskUtilities.directoryName("A. Minutes Before the New Year"))
        for (device in listOf("con", "PRN", "Aux", "nul", "COM1", "lpt9")) {
            assertEquals("task_" + device.lowercase(), TaskUtilities.directoryName(device))
        }
        assertEquals("com10", TaskUtilities.directoryName("COM10"))
        assertEquals("a_con", TaskUtilities.directoryName("A. Con"))
        // a directory is the task's own under the name it has now, and under the one it had before names were cut
        assertTrue(TaskUtilities.hasOwnDirectory("src/tasks/" + "a".repeat(64), "A".repeat(80)))
        assertTrue(TaskUtilities.hasOwnDirectory("src/tasks/" + "a".repeat(64) + "_2", "A".repeat(80)))
        assertTrue(TaskUtilities.hasOwnDirectory("src/tasks/" + "a".repeat(80), "A".repeat(80)))
        assertTrue(TaskUtilities.hasOwnDirectory("src/tasks/task_con", "Con"))
        assertFalse(TaskUtilities.hasOwnDirectory("src/tasks/" + "a".repeat(70), "A".repeat(80)))

        fun payload(name: String, taskClass: String, tests: Int) = """{"name":"$name","group":"Codeforces - Round","url":" https://codeforces.com/contest/1/problem/C ",
            "interactive":false,"memoryLimit":256,"timeLimit":1000,"tests":[${(1..tests).joinToString(",") { "{\"input\":\"$it\\n\",\"output\":\"$it\\n\"}" }}],
            "testType":"single","input":{"type":"stdin"},"output":{"type":"stdout"},
            "languages":{"java":{"mainClass":"Main","taskClass":"$taskClass"}},"batch":{"id":"x","size":1}}"""
        val parser = net.egork.chelper.parser.JSONParser()
        val long = parser.parse(payload("C. Long", "C" + "x".repeat(99), 100)).single()
        assertEquals("C" + "x".repeat(63), long.taskClass)
        assertEquals(100, long.tests.size)
        assertEquals("the address without the white space around it", "https://codeforces.com/contest/1/problem/C", long.url)
        assertEquals("TaskCon", parser.parse(payload("Con", "Con", 1)).single().taskClass)
        assertEquals("Console", parser.parse(payload("Console", "Console", 1)).single().taskClass)
        try {
            parser.parse(payload("C. Many", "CMany", 101))
            fail()
        } catch (e: net.egork.chelper.parser.JSONParser.Refused) {
            assertEquals("it has 101 tests: more than 100 is not a task", e.message)
        }
    }

    fun testDirectoryNames() {
        assertEquals("a_minutes_before_the_new_year", TaskFiles.directoryName("A. Minutes Before the New Year"))
        assertEquals("g_cover_it", TaskFiles.directoryName("G. Cover it!"))
        assertEquals("_2048_game", TaskFiles.directoryName("2048 Game"))
        assertEquals("task", TaskFiles.directoryName("Задача"))
    }
}
