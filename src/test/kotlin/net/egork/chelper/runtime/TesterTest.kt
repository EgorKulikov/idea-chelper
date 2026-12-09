package net.egork.chelper.runtime

import junit.framework.TestCase
import net.egork.chelper.checkers.TokenChecker
import net.egork.chelper.task.StreamConfiguration
import net.egork.chelper.task.Task
import net.egork.chelper.task.TaskFiles
import net.egork.chelper.task.Test
import net.egork.chelper.task.TestType
import net.egork.chelper.tester.Interactor
import net.egork.chelper.tester.NewTester
import net.egork.chelper.tester.RunTwiceInteractor
import net.egork.chelper.tester.RunTwiceMultiInteractor
import net.egork.chelper.tester.SolutionRunner
import net.egork.chelper.tester.Verdict
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.PrintWriter
import java.io.Writer
import java.nio.file.Files
import java.util.StringTokenizer

class Reader(stream: InputStream) {
    private val reader = BufferedReader(InputStreamReader(stream))
    private var tokens = StringTokenizer("")

    fun next(): String {
        while (!tokens.hasMoreTokens()) {
            tokens = StringTokenizer(reader.readLine() ?: throw NoSuchElementException())
        }
        return tokens.nextToken()
    }

    fun int(): Int = next().toInt()
}

class Printer {
    private val writer: PrintWriter

    constructor(stream: OutputStream) {
        writer = PrintWriter(stream)
    }

    constructor(writer: Writer) {
        this.writer = PrintWriter(writer)
    }

    fun line(value: Any) {
        writer.println(value)
    }

    fun flush() = writer.flush()

    fun close() = writer.close()
}

/** Reads the number of test cases itself: the test type of the task says "single" and is not consulted. */
class SumTask {
    fun solve(testNumber: Int, inp: Reader, out: Printer) {
        out.line(inp.int() + inp.int())
    }

    fun run(inp: Reader, out: Printer) {
        for (i in 1..inp.int()) {
            solve(i, inp, out)
        }
    }
}

/** No run method: the tester falls back to the test type. */
class LegacySumTask {
    fun solve(testNumber: Int, inp: Reader, out: Printer) {
        out.line(inp.int() + inp.int())
    }
}

/** Finds a hidden number in [1, n] by binary search, asking "? x" and getting "<" or ">=". */
class GuessTask {
    fun solve(testNumber: Int, inp: Reader, out: Printer) {
        var low = 1
        var high = inp.int() + 1
        while (high - low > 1) {
            val middle = (low + high) / 2
            out.line("? $middle")
            out.flush()
            if (inp.next() == "<") high = middle else low = middle
        }
        out.line("! ${if (broken) low + 1 else low}")
        out.flush()
    }

    fun run(inp: Reader, out: Printer) = solve(1, inp, out)

    companion object {
        @Volatile
        var broken = false
    }
}

/**
 * Makes its input and output itself, of what the JDK has: the tester gives it the streams and knows
 * neither class.
 */
class StreamSumTask {
    fun solve(testNumber: Int, inp: java.util.Scanner, out: PrintWriter) {
        out.println(inp.nextInt() + inp.nextInt())
    }

    fun run(input: InputStream, output: OutputStream) {
        val inp = java.util.Scanner(input)
        val out = PrintWriter(output)
        try {
            for (i in 1..inp.nextInt()) {
                solve(i, inp, out)
            }
        } finally {
            out.flush()
        }
    }
}

class StreamGuessTask {
    fun run(input: InputStream, output: OutputStream) {
        val inp = java.util.Scanner(input)
        val out = PrintWriter(output)
        var low = 1
        var high = inp.nextInt() + 1
        while (high - low > 1) {
            val middle = (low + high) / 2
            out.println("? $middle")
            out.flush()
            if (inp.next() == "<") high = middle else low = middle
        }
        out.println("! $low")
        out.flush()
    }
}

class CrashTask {
    fun solve(testNumber: Int, inp: Reader, out: Printer) {
        inp.int()
        throw IllegalStateException("boom")
    }

    fun run(inp: Reader, out: Printer) = solve(1, inp, out)
}

/** The test is "n hidden". */
class GuessInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict {
        val inp = Reader(input.byteInputStream())
        val n = inp.int()
        val hidden = inp.int()
        val solution = runner.run()
        val sol = Reader(solution.fromSolution)
        val out = Printer(solution.toSolution)
        out.line(n)
        out.flush()
        repeat(25) {
            val kind = sol.next()
            val value = sol.int()
            if (kind == "!") {
                return if (value == hidden) Verdict.OK else Verdict(Verdict.VerdictType.WA, "expected $hidden, got $value")
            }
            out.line(if (hidden < value) "<" else ">=")
            out.flush()
        }
        return Verdict(Verdict.VerdictType.WA, "too many questions")
    }
}

/** First run: encodes a number as that many "x". Second run: decodes it and prints the double. */
class TwiceTask {
    fun solve(testNumber: Int, inp: Reader, out: Printer) {
        out.line("x".repeat(inp.int()))
    }

    fun solve2(testNumber: Int, inp: Reader, out: Printer) {
        out.line(inp.next().length * 2)
    }

    fun run(inp: Reader, out: Printer) {
        val first = inp.next() == "first"
        val count = if (multi) inp.int() else 1
        for (i in 1..count) {
            if (first) solve(i, inp, out) else solve2(i, inp, out)
        }
    }

    companion object {
        @Volatile
        var multi = false
    }
}

/** Reads n and answers 2n, or 2n + 1 when broken. */
class DoubleTask {
    fun solve(testNumber: Int, inp: Reader, out: Printer) {
        out.line(inp.int() * 2 + if (broken) 1 else 0)
        out.flush()
    }

    fun run(inp: Reader, out: Printer) = solve(1, inp, out)

    companion object {
        @Volatile
        var broken = false
    }
}

/** Answers wrongly and then keeps itself busy instead of finishing. */
class StubbornTask {
    fun solve(testNumber: Int, inp: Reader, out: Printer) {
        out.line(inp.int() * 2 + 1)
        out.flush()
        while (true) {
            Thread.sleep(20)
        }
    }

    fun run(inp: Reader, out: Printer) = solve(1, inp, out)
}

class ShellInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict = runner.external(
        listOf("sh", "-c", "read n < \"\$1\"; echo \"\$n\"; read ans; if [ \"\$ans\" = \"\$((n * 2))\" ]; then " +
            "echo \"ok \$ans\" >&2; exit 0; fi; echo \"wrong answer: expected \$((n * 2)), got \$ans\" >&2; exit 1",
            "sh", "input.txt"),
        "input.txt", input)
}

class ToolInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict {
        File(runner.taskDirectory(), "tool.py").writeText("""
import subprocess, sys
args = sys.argv[1:]
with open(args[1]) as f:
    n = int(f.read().split()[0])
p = subprocess.Popen(args[2:], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
p.stdin.write(f"{n}\n"); p.stdin.flush()
ans = p.stdout.readline().strip()
p.stdin.close(); p.wait()
if ans == str(2 * n):
    print("accepted"); sys.exit(0)
print(f"wrong answer: expected {2 * n}, got {ans}"); sys.exit(1)
""")
        return runner.externalTool(listOf("python3", "tool.py", "-f", "input.txt", "{solution}"), "input.txt", input)
    }
}

@Volatile
var lastMessage = ""

@Volatile
var bridgeLeft = false

class MissingProgramInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict =
        runner.external(listOf("./no_such_interactor", "input.txt"), "input.txt", input)
}

/** A testing tool that rejects the test before it ever starts the solution. */
class BrokenToolInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict {
        File(runner.taskDirectory(), "broken.py").writeText("import sys\nprint('ERROR: bad input')\nsys.exit(1)\n")
        val verdict = runner.externalTool(listOf("python3", "broken.py", "{solution}"), "input.txt", input)
        lastMessage = verdict.message
        bridgeLeft = File(runner.taskDirectory(), ".tester_bridge.py").exists()
        return verdict
    }
}

/** Sums of two numbers; the expected answer of the test of iteration 3 is wrong on purpose. */
class SumGenerator : net.egork.chelper.tester.TestGenerator {
    override fun generate(iteration: Int): Test {
        val a = iteration * 7 + 1
        val b = iteration + 2
        return Test("1\n$a $b\n", if (iteration == 3) "0\n" else "${a + b}\n")
    }
}

/**
 * The tester that runs inside the user's JVM: tasks with a run method, interactive tasks, "run twice"
 * tasks and external interactors.
 */
class TesterTest : TestCase() {
    private fun run(taskClass: Class<*>, testType: TestType, interactor: Class<*>?, vararg tests: Test,
                    reader: String = Reader::class.java.name, writer: String = Printer::class.java.name): Boolean {
        val directory = Files.createTempDirectory("chelper-tester").toFile()
        val file = File(directory, "task.json")
        val task = Task(
            taskClass.simpleName, testType, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD, tests,
            "src/" + directory.name, "", "Main", taskClass.name, TokenChecker::class.java.name, "", arrayOf<String>(),
            null, "", true, reader, writer, false, false, null,
            interactor != null, interactor?.name
        )
        TaskFiles.save(file, task)
        try {
            return NewTester.test(file.path)
        } finally {
            directory.deleteRecursively()
        }
    }

    /** Runs the tester with arguments and gives it back together with what it printed and its directory. */
    private fun <T> withTask(tests: Array<Test>, generator: Class<*>?, vararg arguments: String,
                             check: (ok: Boolean, output: String, directory: File) -> T): T {
        val directory = Files.createTempDirectory("chelper-tester").toFile()
        val file = File(directory, "task.json")
        var task = Task(
            "Sum", TestType.SINGLE, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD, tests,
            "src/" + directory.name, "", "Main", SumTask::class.java.name, TokenChecker::class.java.name, "",
            arrayOf<String>(), null, "", true, Reader::class.java.name, Printer::class.java.name, false, false
        )
        if (generator != null) {
            task = task.setGenerator(generator.name)
        }
        TaskFiles.save(file, task)
        val printed = java.io.ByteArrayOutputStream()
        val console = System.out
        try {
            System.setOut(java.io.PrintStream(printed, true))
            val ok = NewTester.test(file.path, *arguments)
            System.setOut(console)
            return check(ok, printed.toString(), directory)
        } finally {
            System.setOut(console)
            directory.deleteRecursively()
        }
    }

    private fun messages(output: String) = output.lines().filter { it.startsWith("##teamcity[") }

    fun testWhatTheIdeIsTold() {
        val tests = arrayOf(Test("1\n1 2\n", "3\n"), Test("1\n5 5\n", "11\n"), Test("1\n2 2\n", "4\n", 2, false))
        withTask(tests, null) { ok, output, directory ->
            assertFalse(ok)
            val lines = messages(output)
            assertEquals(output, 6, lines.size)
            assertEquals("##teamcity[testStarted name='Test #1' captureStandardOutput='true' locationHint='chelper://0']", lines[0])
            assertTrue(lines[1], lines[1].startsWith("##teamcity[testFinished name='Test #1' duration='"))
            assertEquals("##teamcity[testStarted name='Test #2' captureStandardOutput='true' locationHint='chelper://1']", lines[2])
            assertTrue(lines[3], lines[3].startsWith("##teamcity[testFailed name='Test #2' message='Wrong Answer"))
            assertTrue(lines[3], lines[3].contains("type='comparisonFailure' expected='11|n' actual='10|n'"))
            assertTrue(lines[4], lines[4].startsWith("##teamcity[testFinished name='Test #2'"))
            assertEquals("##teamcity[testIgnored name='Test #3' message='Test is switched off']", lines[5])
            // what the solution printed is kept next to the tests that ran
            assertEquals("3", File(directory, "tests/1.out").readText().trim())
            assertEquals("10", File(directory, "tests/2.out").readText().trim())
            assertFalse(File(directory, "tests/3.out").exists())
        }
    }

    fun testOnlySelectedTestsRun() {
        val tests = arrayOf(Test("1\n1 2\n", "0\n"), Test("1\n5 5\n", "10\n"), Test("1\n2 2\n", "0\n"))
        // the arguments are indices: the second test alone passes although the others would fail
        withTask(tests, null, "1") { ok, output, directory ->
            assertTrue(output, ok)
            assertEquals(listOf("Test #2", "Test #2"), messages(output).map { it.substringAfter("name='").substringBefore("'") })
            assertTrue(File(directory, "tests/2.out").isFile)
            assertFalse(File(directory, "tests/1.out").exists())
        }
    }

    fun testStressAddsTheFailingTest() {
        withTask(arrayOf(Test("1\n1 2\n", "3\n")), SumGenerator::class.java, NewTester.STRESS) { ok, output, directory ->
            assertFalse(output, ok)
            // iterations 0..2 pass, iteration 3 fails and is kept as test _1, apart from the numbered tests
            assertEquals("1\n22 5\n", File(directory, "tests/_1.in").readText())
            assertEquals("0\n", File(directory, "tests/_1.ans").readText())
            assertFalse(File(directory, "tests/2.in").exists())
            val kept = TaskFiles.load(File(directory, "task.json")).tests
            assertEquals(listOf("1", "_1"), kept.map { it.name })
            assertTrue(output, output.contains("Added to the task as test #_1"))
            val lines = messages(output)
            assertEquals("##teamcity[testStarted name='Stress test' captureStandardOutput='true']", lines.first())
            assertTrue(output, lines.any { it.startsWith("##teamcity[testFailed name='Stress test' message='Wrong Answer") })
            assertTrue(output, output.contains("Failed on iteration 3"))
        }
        // the next one kept is _2, and both run with the tests of the task under their names
        val directory = Files.createTempDirectory("chelper-stress").toFile()
        try {
            val file = File(directory, "task.json")
            TaskFiles.save(file, Task(
                "Sum", TestType.SINGLE, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD,
                arrayOf(Test("1\n1 2\n", "3\n"), Test("1\n5 5\n", "0\n").setName("_1")),
                "src/" + directory.name, "", "Main", SumTask::class.java.name, TokenChecker::class.java.name, "",
                arrayOf<String>(), null, "", true, Reader::class.java.name, Printer::class.java.name, false, false
            ).setGenerator(SumGenerator::class.java.name))
            assertEquals(listOf("1.ans", "1.in", "_1.ans", "_1.in"), File(directory, "tests").list()!!.sorted())
            val printed = java.io.ByteArrayOutputStream()
            val console = System.out
            try {
                System.setOut(java.io.PrintStream(printed, true))
                assertFalse(NewTester.test(file.path, NewTester.STRESS))
                assertTrue(File(directory, "tests/_2.in").isFile)
                printed.reset()
                assertFalse(NewTester.test(file.path))
            } finally {
                System.setOut(console)
            }
            val names = messages(printed.toString()).filter { it.contains("testStarted") }.map { it.substringAfter("name='").substringBefore("'") }
            assertEquals(listOf("Test #1", "Test #_1", "Test #_2"), names)
            assertTrue(File(directory, "tests/_1.out").isFile)
        } finally {
            directory.deleteRecursively()
        }
        // without a generator there is nothing to stress
        withTask(arrayOf(Test("1\n1 2\n", "3\n")), null, NewTester.STRESS) { ok, _, _ -> assertFalse(ok) }
    }

    private val unix = File("/bin/sh").exists()

    private fun hasPython() = try {
        ProcessBuilder("python3", "--version").start().waitFor() == 0
    } catch (e: Exception) {
        false
    }

    fun testRunMethodDecidesHowTestsAreRead() {
        assertTrue(run(SumTask::class.java, TestType.SINGLE, null, Test("2\n1 2\n3 4\n", "3\n7\n")))
        assertFalse(run(SumTask::class.java, TestType.SINGLE, null, Test("2\n1 2\n3 4\n", "3\n8\n")))
    }

    fun testTaskThatMakesItsInputAndOutput() {
        // the classes the task file names are not even there
        assertTrue(run(StreamSumTask::class.java, TestType.SINGLE, null, Test("2\n1 2\n3 4\n", "3\n7\n"),
            reader = "no.such.Reader", writer = "no.such.Writer"))
        assertFalse(run(StreamSumTask::class.java, TestType.SINGLE, null, Test("2\n1 2\n3 4\n", "3\n8\n"),
            reader = "no.such.Reader", writer = "no.such.Writer"))
        // a crash is a failed test
        assertFalse(run(StreamSumTask::class.java, TestType.SINGLE, null, Test("2\n1 2\n", "3\n"),
            reader = "no.such.Reader", writer = "no.such.Writer"))
        assertTrue(run(StreamGuessTask::class.java, TestType.SINGLE, GuessInteractor::class.java,
            Test("100 37\n", null), reader = "no.such.Reader", writer = "no.such.Writer"))
    }

    fun testTaskWithoutRunUsesTestType() {
        assertTrue(run(LegacySumTask::class.java, TestType.MULTI_NUMBER, null, Test("2\n1 2\n3 4\n", "3\n7\n")))
        assertTrue(run(LegacySumTask::class.java, TestType.SINGLE, null, Test("1 2\n", "3\n")))
    }

    fun testInteractor() {
        GuessTask.broken = false
        assertTrue(run(GuessTask::class.java, TestType.SINGLE, GuessInteractor::class.java,
            Test("100 37\n", null), Test("1 1\n", null), Test("1000000 1000000\n", null)))
        GuessTask.broken = true
        assertFalse(run(GuessTask::class.java, TestType.SINGLE, GuessInteractor::class.java, Test("100 37\n", null)))
        GuessTask.broken = false
    }

    fun testInteractorThatStopsEarly() {
        // the interactor gives up after 25 questions while the solution still waits for an answer
        assertFalse(run(GuessTask::class.java, TestType.SINGLE, GuessInteractor::class.java,
            Test("2000000000 5\n", null)))
    }

    fun testSolutionThatCrashes() {
        assertFalse(run(CrashTask::class.java, TestType.SINGLE, GuessInteractor::class.java, Test("100 37\n", null)))
        assertFalse(run(CrashTask::class.java, TestType.SINGLE, null, Test("100 37\n", null)))
    }

    fun testRunTwice() {
        TwiceTask.multi = false
        assertTrue(run(TwiceTask::class.java, TestType.SINGLE, RunTwiceInteractor::class.java,
            Test("first\n5\n", "10\n"), Test("7\n", "14\n")))
        assertFalse(run(TwiceTask::class.java, TestType.SINGLE, RunTwiceInteractor::class.java, Test("5\n", "11\n")))
        TwiceTask.multi = true
        assertTrue(run(TwiceTask::class.java, TestType.SINGLE, RunTwiceMultiInteractor::class.java,
            Test("first\n3\n5\n1\n2\n", "10\n2\n4\n")))
        TwiceTask.multi = false
    }

    fun testExternalInteractor() {
        if (!unix) {
            return
        }
        DoubleTask.broken = false
        assertTrue(run(DoubleTask::class.java, TestType.SINGLE, ShellInteractor::class.java, Test("21\n", null)))
        DoubleTask.broken = true
        assertFalse(run(DoubleTask::class.java, TestType.SINGLE, ShellInteractor::class.java, Test("21\n", null)))
        DoubleTask.broken = false
    }

    fun testExternalInteractorProblems() {
        assertFalse(run(DoubleTask::class.java, TestType.SINGLE, MissingProgramInteractor::class.java, Test("1\n", null)))
        if (unix && hasPython()) {
            lastMessage = ""
            bridgeLeft = true
            assertFalse(run(DoubleTask::class.java, TestType.SINGLE, BrokenToolInteractor::class.java, Test("1\n", null)))
            assertTrue(lastMessage, lastMessage.contains("bad input"))
            assertFalse("the relay script is removed", bridgeLeft)
        }
    }

    fun testExternalInteractorDoesNotWaitForAStuckSolution() {
        if (!unix) {
            return
        }
        // the interactor has rejected the answer and exited; the solution never finishes on its own
        // in a thread of its own: if the wait were unbounded again, this test fails instead of hanging
        val started = System.currentTimeMillis()
        var result: Boolean? = null
        val thread = Thread { result = run(StubbornTask::class.java, TestType.SINGLE, ShellInteractor::class.java, Test("21\n", null)) }
        thread.isDaemon = true
        thread.start()
        thread.join(30000)
        assertFalse("the tester is still waiting", thread.isAlive)
        assertEquals(false, result)
        // two seconds for the copying threads and two for the solution, plus slack
        assertTrue("took ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 8000)
    }

    fun testExternalTestingTool() {
        if (!unix || !hasPython()) {
            return
        }
        DoubleTask.broken = false
        assertTrue(run(DoubleTask::class.java, TestType.SINGLE, ToolInteractor::class.java, Test("21\n", null)))
        DoubleTask.broken = true
        assertFalse(run(DoubleTask::class.java, TestType.SINGLE, ToolInteractor::class.java, Test("21\n", null)))
        DoubleTask.broken = false
    }
}
