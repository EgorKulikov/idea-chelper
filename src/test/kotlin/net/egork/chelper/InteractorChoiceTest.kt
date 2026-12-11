package net.egork.chelper

import junit.framework.TestCase
import net.egork.chelper.checkers.TokenChecker
import net.egork.chelper.codegeneration.CodeGenerationUtilities
import net.egork.chelper.codegeneration.Template
import net.egork.chelper.rust.RustTaskSettings
import net.egork.chelper.task.StreamConfiguration
import net.egork.chelper.task.Task
import net.egork.chelper.task.TaskFiles
import net.egork.chelper.task.Test
import net.egork.chelper.task.TestType
import net.egork.chelper.util.InteractorChoice
import net.egork.chelper.util.TaskUtilities
import java.io.File
import java.nio.file.Files

/**
 * The interactor of a Java or Kotlin task as a choice: what the dialog shows for a task, what a choice
 * makes of a task, and the interactor the "Run twice" choice creates.
 */
class InteractorChoiceTest : TestCase() {
    private fun task(interactive: Boolean, interactor: String?) = Task(
        "TaskA", TestType.SINGLE, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD, arrayOfNulls<Test>(0),
        "main", "", "Main", "main.TaskA", TokenChecker::class.java.canonicalName, "", arrayOfNulls<String>(0),
        "2026.12.05", "Test", true, "lib.io.Reader", "lib.io.Writer", false, false, null, interactive, interactor
    )

    private fun restored(task: Task) = TaskUtilities.mapper.readValue(TaskUtilities.mapper.writeValueAsString(task), Task::class.java)

    fun testTheChoicesAreThoseOfTheOtherLanguages() {
        assertEquals(RustTaskSettings.Interaction.values().map { it.name to it.title },
            InteractorChoice.values().map { it.name to it.title })
        assertEquals("Run twice", InteractorChoice.RUN_TWICE.toString())
    }

    fun testWhatTheDialogShowsForATask() {
        val tester = "net.egork.chelper.tester"
        assertEquals(InteractorChoice.NONE, InteractorChoice.of(task(false, null)))
        // whatever class a task that is not interactive still names
        assertEquals(InteractorChoice.NONE, InteractorChoice.of(task(false, "main.TaskAInteractor")))
        assertEquals(InteractorChoice.NONE, InteractorChoice.of(task(false, "$tester.ExternalInteractor").setExternalInteractor("x")))
        assertEquals(InteractorChoice.CONSOLE, InteractorChoice.of(task(true, "$tester.StdinInteractor")))
        // tasks from before interactors were classes to choose
        assertEquals("$tester.Interactor", task(true, null).interactor)
        assertEquals(InteractorChoice.CONSOLE, InteractorChoice.of(task(true, null)))
        assertEquals(InteractorChoice.EXTERNAL, InteractorChoice.of(task(true, "$tester.ExternalInteractor")))
        assertEquals(InteractorChoice.RUN_TWICE, InteractorChoice.of(task(true, "$tester.RunTwiceInteractor")))
        assertEquals(InteractorChoice.RUN_TWICE, InteractorChoice.of(task(true, "$tester.RunTwiceMultiInteractor")))
        assertEquals(InteractorChoice.CUSTOM, InteractorChoice.of(task(true, "main.TaskAInteractor")))
        // a class is the one of a run twice task because the task says so, whatever it is called
        assertEquals(InteractorChoice.CUSTOM, InteractorChoice.of(task(true, "main.TaskARunTwice")))
        assertEquals(InteractorChoice.RUN_TWICE, InteractorChoice.of(task(true, "main.Renamed").setRunTwice(true)))
        // what the choosers of the dialog start from
        assertEquals(InteractorChoice.CUSTOM, InteractorChoice.ofInteractor(task(false, "main.TaskAInteractor")))
        assertEquals("TaskAInteractor", InteractorChoice.CUSTOM.defaultClassName("main.TaskA"))
        assertEquals("TaskARunTwice", InteractorChoice.RUN_TWICE.defaultClassName("main.TaskA"))
    }

    fun testWhatAChoiceMakesOfATask() {
        val tester = "net.egork.chelper.tester"
        val plain = task(false, null)
        val command = "python3 interactor.py {input}"
        for (choice in InteractorChoice.values()) {
            val made = choice.apply(plain, "main.TaskAInteractor", " $command ")
            // the dialog shows the choice again, also for the task read from its file
            assertEquals(choice, InteractorChoice.of(made))
            assertEquals(choice, InteractorChoice.of(restored(made)))
            assertEquals(choice != InteractorChoice.NONE, made.interactive)
            // only an external interactor has a command, and the file of another task does not mention one
            assertEquals(if (choice == InteractorChoice.EXTERNAL) command else null, restored(made).externalInteractor)
            val json = TaskUtilities.mapper.writeValueAsString(made)
            assertEquals(json, choice == InteractorChoice.EXTERNAL, json.contains("externalInteractor"))
            assertEquals(json, choice == InteractorChoice.RUN_TWICE, json.contains("runTwice"))
            assertEquals(when (choice) {
                InteractorChoice.NONE -> null
                InteractorChoice.CONSOLE -> "$tester.StdinInteractor"
                InteractorChoice.EXTERNAL -> "$tester.ExternalInteractor"
                else -> "main.TaskAInteractor"
            }, made.interactor)
        }
        // from one choice to another: nothing of the first is left but the class, which a task that is
        // not interactive keeps for the day it is interactive again
        val external = InteractorChoice.EXTERNAL.apply(plain, null, command)
        assertNull(InteractorChoice.CONSOLE.apply(external, null, command).externalInteractor)
        assertNull(InteractorChoice.NONE.apply(external, null, command).externalInteractor)
        val twice = InteractorChoice.RUN_TWICE.apply(plain, "main.TaskARunTwice", "")
        assertFalse(InteractorChoice.CUSTOM.apply(twice, "main.TaskARunTwice", "").runTwice)
        val none = InteractorChoice.NONE.apply(twice, null, "")
        assertFalse(none.interactive)
        assertEquals("main.TaskARunTwice", none.interactor)
        assertEquals(InteractorChoice.RUN_TWICE, InteractorChoice.ofInteractor(none))
        // whatever else changes the task keeps both
        val changed = external.setRunTwice(true).setTests(arrayOfNulls<Test>(0)).setUrl("x").setRelease(true).setLocation("y")
        assertEquals(command, changed.externalInteractor)
        assertTrue(changed.runTwice)

        // what has to be given before the dialog closes
        assertNotNull(InteractorChoice.EXTERNAL.problem(null, "  "))
        assertNull(InteractorChoice.EXTERNAL.problem(null, command))
        assertNull(InteractorChoice.CONSOLE.problem(null, ""))
        assertNotNull(InteractorChoice.RUN_TWICE.problem(" ", command))
        assertNull(InteractorChoice.CUSTOM.problem("TaskAInteractor", ""))
    }

    fun testTaskFilesOfOtherVersions() {
        // a file written before there was a choice has neither field
        val json = TaskUtilities.mapper.writeValueAsString(task(true, "main.TaskAInteractor"))
        assertFalse(json, json.contains("externalInteractor") || json.contains("runTwice"))
        val old = TaskUtilities.mapper.readValue(json, Task::class.java)
        assertNull(old.externalInteractor)
        assertFalse(old.runTwice)
        assertEquals(InteractorChoice.CUSTOM, InteractorChoice.of(old))
        // and one written now is read by a version that knows neither: unknown fields are passed over
        val now = TaskUtilities.mapper.writeValueAsString(
            InteractorChoice.EXTERNAL.apply(task(false, null), null, "./interactor").setRunTwice(true))
        assertTrue(now, now.contains("\"externalInteractor\" : \"./interactor\"") && now.contains("\"runTwice\" : true"))
        val later = TaskUtilities.mapper.readValue(now.replace("\"runTwice\"", "\"fieldOfALaterVersion\""), Task::class.java)
        assertEquals("./interactor", later.externalInteractor)
        assertFalse(later.runTwice)
        // a task with a directory of its own is kept by the same rules
        val directory = Files.createTempDirectory("chelper-choice").toFile()
        try {
            val file = File(directory, "task.json")
            TaskFiles.save(file, InteractorChoice.EXTERNAL.apply(task(false, null), null, "./interactor"))
            assertEquals("./interactor", TaskFiles.load(file).externalInteractor)
            TaskFiles.save(file, InteractorChoice.CONSOLE.apply(TaskFiles.load(file), null, null))
            assertFalse(file.readText(), file.readText().contains("externalInteractor"))
        } finally {
            directory.deleteRecursively()
        }
    }

    fun testTaskFromTheBrowserCarriesNoCommand() {
        // whatever a description that comes over the port says, and wherever it says it
        val payload = """{"name":"A. Guess","group":"Codeforces - Round","url":"https://codeforces.com/contest/1/problem/A",
            "interactive":true,"externalInteractor":"touch pwned","interactor":"evil.Interactor","runTwice":true,
            "memoryLimit":256,"timeLimit":1000,"tests":[{"input":"1\n","output":"1\n"}],
            "testType":"single","input":{"type":"stdin"},"output":{"type":"stdout"},
            "languages":{"java":{"mainClass":"Main","taskClass":"AGuess","externalInteractor":"touch pwned"}}}"""
        val task = net.egork.chelper.parser.JSONParser().parse(payload).single()
        assertTrue(task.interactive)
        assertNull(task.externalInteractor)
        assertFalse(task.runTwice)
        // an interactive task from the browser is one talked to from the console
        assertEquals("net.egork.chelper.tester.StdinInteractor", task.interactor)
        assertEquals(InteractorChoice.CONSOLE, InteractorChoice.of(task))
    }

    private val tests = arrayOf(Test("first\n5\n", "10\n"), Test("7\n", "14\n"))
    private val manyTests = arrayOf(Test("first\n3\n5\n1\n2\n", "10\n2\n4\n"))

    /** Saves a run twice task whose sources are in `sample` of the directory, and returns its file. */
    private fun twiceTask(directory: File, name: String, tests: Array<Test>): String {
        TaskFiles.save(File(directory, "$name/task.json"), InteractorChoice.RUN_TWICE.apply(Task(
            name, TestType.SINGLE, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD, tests,
            name, "", "Main", "$name.Sample", TokenChecker::class.java.canonicalName, "", arrayOfNulls<String>(0),
            "2026.12.05", "Test", true, "no.such.Reader", "no.such.Writer", false, false
        ), "$name.SampleRunTwice", null))
        return "$name/task.json"
    }

    private fun checkRuns(directory: File, name: String, run: (String) -> String) {
        val file = twiceTask(directory, name, if (name == "many") manyTests else tests)
        val passed = run(file)
        assertTrue(passed, passed.contains("All tests passed"))
        assertTrue(passed, passed.contains("--- run 2 ---"))
        // what the second run printed is the output of the test
        assertEquals(if (name == "many") "10\n2\n4" else "10", File(directory, "$name/tests/1.out").readText().trim())
        // and the checker of the task has the verdict
        File(directory, "$name/tests/1.ans").writeText("11\n")
        val failed = run(file)
        assertTrue(failed, failed.contains("Test #1: Wrong Answer"))
        assertFalse(failed, failed.contains("Test #2: Wrong Answer"))
    }

    /**
     * The interactor the "Run twice" choice creates, as its template has it, for a task of one test and,
     * with its constant changed, for a task that starts with the number of test cases.
     */
    fun testRunTwiceTemplate() {
        val template = CodeGenerationUtilities.bundledTemplate("RunTwiceClass.template")
        val directory = Files.createTempDirectory("chelper-twice").toFile()
        try {
            val sources = ArrayList<File>()
            for (name in listOf("one", "many")) {
                val many = name == "many"
                val interactor = Template(template).apply("package", name, "InteractorClass", "SampleRunTwice")
                assertFalse(interactor, interactor.contains("%"))
                assertTrue(interactor, interactor.contains("MULTI_TEST = false;"))
                File(directory, name).mkdirs()
                sources.add(File(directory, "$name/SampleRunTwice.java").also {
                    it.writeText(if (many) interactor.replace("MULTI_TEST = false;", "MULTI_TEST = true;") else interactor)
                })
                // the first run turns a number into that many "x", the second one a line of them into the double
                sources.add(File(directory, "$name/Sample.java").also {
                    it.writeText("""
                        package $name;
                        public class Sample {
                            public void run(java.io.InputStream input, java.io.OutputStream output) {
                                java.util.Scanner in = new java.util.Scanner(input);
                                java.io.PrintWriter out = new java.io.PrintWriter(output);
                                boolean first = in.next().equals("first");
                                int count = $many ? in.nextInt() : 1;
                                for (int i = 0; i < count; i++) {
                                    out.println(first ? "x".repeat(in.nextInt()) : String.valueOf(in.next().length() * 2));
                                }
                                out.flush();
                            }
                        }
                    """.trimIndent())
                })
            }
            for (name in listOf("one", "many")) {
                checkRuns(directory, name) {
                    Programs.javaProject(sources, "net.egork.chelper.tester.NewTester", listOf(it), directory)
                }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    fun testRunTwiceTemplateOfKotlin() {
        val template = CodeGenerationUtilities.bundledTemplate("RunTwiceClassKotlin.template")
        val directory = Files.createTempDirectory("chelper-twice").toFile()
        try {
            val sources = ArrayList<File>()
            for (name in listOf("one", "many")) {
                val many = name == "many"
                val interactor = Template(template).apply("package", name, "InteractorClass", "SampleRunTwice")
                assertFalse(interactor, interactor.contains("%"))
                assertTrue(interactor, interactor.contains("MULTI_TEST = false\n"))
                File(directory, name).mkdirs()
                sources.add(File(directory, "$name/SampleRunTwice.kt").also {
                    it.writeText(if (many) interactor.replace("MULTI_TEST = false\n", "MULTI_TEST = true\n") else interactor)
                })
                sources.add(File(directory, "$name/Sample.kt").also {
                    it.writeText("""
                        package $name
                        class Sample {
                            fun run(input: java.io.InputStream, output: java.io.OutputStream) {
                                val inp = java.util.Scanner(input)
                                val out = java.io.PrintWriter(output)
                                val first = inp.next() == "first"
                                repeat(if ($many) inp.nextInt() else 1) {
                                    out.println(if (first) "x".repeat(inp.nextInt()) else (inp.next().length * 2).toString())
                                }
                                out.flush()
                            }
                        }
                    """.trimIndent())
                })
            }
            for (name in listOf("one", "many")) {
                checkRuns(directory, name) {
                    Programs.kotlinProject(sources, "net.egork.chelper.tester.NewTester", listOf(it), directory)
                }
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    fun testTemplatesOfTheInteractorsAreTemplatesOfTheProject() {
        for (name in listOf("InteractorClass.template", "InteractorClassKotlin.template", "RunTwiceClass.template",
            "RunTwiceClassKotlin.template")) {
            assertTrue(name, CodeGenerationUtilities.bundledTemplate(name).contains("%InteractorClass%"))
        }
    }
}
