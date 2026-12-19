package net.egork.chelper.runtime

import junit.framework.TestCase
import net.egork.chelper.Tools
import net.egork.chelper.checkers.TokenChecker
import net.egork.chelper.task.StreamConfiguration
import net.egork.chelper.task.Task
import net.egork.chelper.task.TaskFiles
import net.egork.chelper.task.Test
import net.egork.chelper.task.TestType
import net.egork.chelper.tester.ExternalInteractor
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

/** Prints what no interactor makes anything of, and fails: what it printed is handed on as it fails. */
class GarbageCrashTask {
    fun solve(testNumber: Int, inp: Reader, out: Printer) {
        inp.int()
        out.line("not a number")
        throw IllegalStateException("boom")
    }

    fun run(inp: Reader, out: Printer) = solve(1, inp, out)
}

/** Hands on what no interactor makes anything of by itself, and fails a moment later. */
class LateCrashTask {
    fun solve(testNumber: Int, inp: Reader, out: Printer) {
        inp.int()
        out.line("not a number")
        out.flush()
        // (once the interactor has made nothing of that, and is failing on it)
        LateCrashTask.heard.await(10, java.util.concurrent.TimeUnit.SECONDS)
        throw IllegalStateException("boom")
    }

    fun run(inp: Reader, out: Printer) = solve(1, inp, out)

    companion object {
        /** Down once the interactor has read what was handed on. */
        @Volatile
        var heard = java.util.concurrent.CountDownLatch(1)
    }
}

/** One that makes nothing of what is no number, and says that it has read it before it fails on it. */
class HeardInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict {
        val solution = runner.run()
        solution.toSolution.write(input.toByteArray())
        solution.toSolution.close()
        val line = BufferedReader(InputStreamReader(solution.fromSolution)).readLine()
        LateCrashTask.heard.countDown()
        line.trim().toInt()
        return Verdict.OK
    }
}

/** Hands on what no interactor makes anything of, and waits for an answer to it. */
class WaitingTask {
    fun run(input: InputStream, output: OutputStream) {
        val reader = BufferedReader(InputStreamReader(input))
        reader.readLine()
        val out = PrintWriter(output)
        out.println("not a number")
        out.flush()
        // (what it is cut off with, when the interactor is gone, is no failure of its own)
        reader.readLine()!!.toInt()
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

/** The first run does its part; the second one fails. */
class TwiceCrashTask {
    fun run(inp: Reader, out: Printer) {
        if (inp.next() != "first") {
            throw IllegalStateException("boom")
        }
        out.line("x".repeat(inp.int()))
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

/** Run twice, and the first run does not end the line it prints. */
class UnendedLineTask {
    fun run(input: InputStream, output: OutputStream) {
        val inp = java.util.Scanner(input)
        val out = PrintWriter(output)
        if (inp.next() == "first") out.print("x".repeat(inp.nextInt())) else out.println(inp.next().length * 2)
        out.flush()
    }
}

/** Answers, and then makes nothing of the end of its input: it goes on until it is interrupted. */
class DeafTask {
    fun solve(testNumber: Int, inp: Reader, out: Printer) {
        val first = inp.next()
        out.line(if (first == "first") "x".repeat(inp.int()) else first.toInt() * 2)
        out.flush()
        while (true) {
            Thread.sleep(20)
        }
    }

    fun run(inp: Reader, out: Printer) = solve(1, inp, out)
}

/**
 * Run twice, and the first run takes its time to end after it has printed: an interactor that does not
 * wait for it has ended by then. With `crash` the second run fails.
 */
class SlowEndTask {
    fun run(inp: Reader, out: Printer) {
        if (inp.next() == "first") {
            out.line("x".repeat(inp.int()))
            out.flush()
            Thread.sleep(1500)
        } else {
            if (crash) {
                throw IllegalStateException("boom")
            }
            out.line(inp.next().length * 2)
        }
    }

    companion object {
        @Volatile
        var crash = false
    }
}

/** Says back the line it reads, as it is. */
class LineTask {
    fun run(input: InputStream, output: OutputStream) {
        val line = BufferedReader(InputStreamReader(input)).readLine()
        val out = PrintWriter(output)
        out.println("[$line]")
        out.flush()
    }
}

/** What the run twice templates do: two runs, and none after a first one that failed. */
class TwoRunsInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict {
        var solution = runner.run()
        solution.toSolution.write("first\n$input".toByteArray())
        solution.toSolution.close()
        val first = solution.fromSolution.readBytes().toString(Charsets.UTF_8)
        if (runner.failed()) {
            return Verdict(Verdict.VerdictType.RTE, "first run")
        }
        solution = runner.run()
        solution.toSolution.write("second\n$first".toByteArray())
        solution.toSolution.close()
        return runner.check(input, expected, solution.fromSolution.readBytes().toString(Charsets.UTF_8))
    }
}

/** Reads a number from the solution, and throws on anything else. */
class NumberInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict {
        val solution = runner.run()
        solution.toSolution.write(input.toByteArray())
        solution.toSolution.close()
        BufferedReader(InputStreamReader(solution.fromSolution)).readLine().trim().toInt()
        return Verdict.OK
    }
}

/** One that makes nothing of what is no number, while the solution may still be told more. */
class OpenInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict {
        val solution = runner.run()
        solution.toSolution.write(input.toByteArray())
        solution.toSolution.flush()
        BufferedReader(InputStreamReader(solution.fromSolution)).readLine().trim().toInt()
        return Verdict.OK
    }
}

/** One on which the machine gives out, once it has heard the solution: that says nothing of the solution. */
class DeepInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict {
        val solution = runner.run()
        solution.toSolution.write(input.toByteArray())
        solution.toSolution.close()
        BufferedReader(InputStreamReader(solution.fromSolution)).readLine()
        throw StackOverflowError("as deep as it goes")
    }
}

/** One that knows what the checker of its task throws, and has an answer to it. */
class CatchingInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict {
        val solution = runner.run()
        solution.toSolution.write(input.toByteArray())
        solution.toSolution.close()
        val line = BufferedReader(InputStreamReader(solution.fromSolution)).readLine()
        return try {
            runner.check(input, expected ?: "", line)
        } catch (e: AssertionError) {
            Verdict(Verdict.VerdictType.WA, "caught")
        }
    }
}

/** One that has the failure of the checker of its task in a failure of its own: the first of two, the second being caught. */
class WrappingInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict {
        val solution = runner.run()
        solution.toSolution.write(input.toByteArray())
        solution.toSolution.close()
        val line = BufferedReader(InputStreamReader(solution.fromSolution)).readLine()
        try {
            return runner.check(input, expected ?: "", line)
        } catch (first: AssertionError) {
            try {
                runner.check(input, expected ?: "", line)
            } catch (second: AssertionError) {
                // (caught, and nothing made of it)
            }
            throw IllegalStateException("the checker made nothing of it", first)
        }
    }
}

/** One that the tester cannot create: it takes what the tester does not give. */
class NeedyInteractor(private val verdict: Verdict) : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict = verdict
}

/** One whose class cannot be initialized. */
class BrokenInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict = Verdict.OK

    companion object {
        init {
            // (an error, which comes out of the initializer as it is)
            if (System.getProperty("java.version") != null) {
                throw AssertionError("nothing to interact with")
            }
        }
    }
}

/** A checker that fails with an error, and no exception. */
class AssertingChecker(@Suppress("UNUSED_PARAMETER") parameters: String) : net.egork.chelper.checkers.Checker {
    override fun check(input: String?, expectedOutput: String?, actualOutput: String?): Verdict = throw AssertionError("nothing to check with")
}

class FirstOnlyInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict =
        runner.runTwice(input, expected, false)
}

/** Starts the solution, reads its answer and starts it again, as an interactor of one's own may. */
class RestartingInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict {
        for (run in 1..2) {
            val solution = runner.run()
            solution.toSolution.write(input.toByteArray())
            solution.toSolution.flush()
            Reader(solution.fromSolution).next()
        }
        return Verdict.OK
    }
}

/** A program of the setters that an interactor of one's own runs: it wants the number doubled. In Python, which every system has. */
class ProgramInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict {
        File(runner.taskDirectory(), "doubles.py").writeText("""
import sys
n = int(open(sys.argv[1]).read())
print(n, flush=True)
ans = sys.stdin.readline().strip()
if ans == str(n * 2):
    sys.stderr.write("ok %s\n" % ans)
    sys.exit(0)
sys.stderr.write("wrong answer: expected %d, got %s\n" % (n * 2, ans))
sys.exit(1)
""")
        return runner.external(listOf(Tools.python, "doubles.py", "input.txt"), "input.txt", input)
    }
}

/**
 * The solution of the interactions of e2e/scenario.json, as the tasks of the other languages have it: a
 * word and a number, the number doubled for `first` and one more otherwise; `first` and 77 never ends,
 * another word and 90 ends with an error.
 */
class WordTask {
    fun run(inp: Reader, out: Printer) {
        val mode = inp.next()
        val n = inp.int()
        if (mode == "first" && n == 77) {
            while (true) {
                Thread.sleep(20)
            }
        }
        if (mode != "first" && n == 90) {
            throw IllegalStateException("exit code 3")
        }
        out.line(if (mode == "first") n * 2 else n + 1)
        out.flush()
    }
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
        return runner.externalTool(listOf(Tools.python, "tool.py", "-f", "input.txt", "{solution}"), "input.txt", input)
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
        val verdict = runner.externalTool(listOf(Tools.python, "broken.py", "{solution}"), "input.txt", input)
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
    companion object {
        init {
            // The waits of the tester, which it reads once, when its classes are loaded, and that is after
            // this: wider where a test must fit into one (the time an interactor has to ask for the next
            // run), shorter where a test waits one out (a testing tool or a run that does not end). One that
            // is set from outside stays as it is.
            for ((name, value) in listOf("chelper.tester.timeLimit" to "4000", "chelper.tester.toolLimit" to "10000",
                "chelper.tester.runEnd" to "5000")) {
                if (System.getProperty(name) == null) {
                    System.setProperty(name, value)
                }
            }
        }

        /** What stands for the time limit in the tester, ms. */
        val timeLimit: Long get() = System.getProperty("chelper.tester.timeLimit").toLong()
    }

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

    /** The stand-ins for the programs of the setters are in Python, as the machine calls it: `python` on Windows. */
    private val pythonFound by lazy { Tools.available(Tools.python, "--version") }

    /** A command of a test, which calls Python python3, as it is run on this machine. */
    private fun local(command: String): String = if (command.startsWith("python3 ")) Tools.python + command.substring(7) else command

    /**
     * Whether something a test needs is there: the test, or the part of it that needs the thing, is left
     * out if it is not, and a line "skipped: <test> needs <what>" says so, so that a run in which it was
     * not tested does not read as one in which it passed. Where every test has to run, in CI, the
     * environment variable CHELPER_REQUIRE_TOOLS is set, and the test fails instead of being left out.
     * Not so for what is `optional` on this platform, which is what no installation can supply (a POSIX
     * shell on Windows): that is left out, with its line, also when CHELPER_REQUIRE_TOOLS is set.
     */
    private fun needs(what: String, found: Boolean, optional: Boolean = false): Boolean {
        if (found) {
            return true
        }
        if (!optional && !System.getenv("CHELPER_REQUIRE_TOOLS").isNullOrEmpty()) {
            fail("$what is needed by this test and is not there; CHELPER_REQUIRE_TOOLS is set, so it is not skipped")
        }
        // to the console itself: a test may have what is printed going elsewhere
        java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.out), true)
            .println("skipped: $name needs $what" + if (optional) " (not on this platform)" else "")
        return false
    }

    private fun hasPython() = needs(Tools.python, pythonFound)

    /**
     * For what is about a POSIX system itself: how its shell has a backslash, a script that is a program,
     * a command that is one argument of `sh -c`. Everything else is written in Python and runs on Windows too.
     */
    private fun posix() = needs("a POSIX shell, /bin/sh", unix, optional = true)

    /**
     * Runs what would wait for ever if the tester were wrong, in a thread of its own: the test then fails
     * instead of hanging.
     */
    private fun bounded(seconds: Long, block: () -> Unit) {
        var error: Throwable? = null
        val thread = Thread {
            try {
                block()
            } catch (e: Throwable) {
                error = e
            }
        }
        thread.isDaemon = true
        thread.start()
        thread.join(seconds * 1000)
        assertFalse("the tester is still waiting after $seconds s", thread.isAlive)
        error?.let { throw it }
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
        if (!hasPython()) {
            return
        }
        DoubleTask.broken = false
        assertTrue(run(DoubleTask::class.java, TestType.SINGLE, ProgramInteractor::class.java, Test("21\n", null)))
        DoubleTask.broken = true
        assertFalse(run(DoubleTask::class.java, TestType.SINGLE, ProgramInteractor::class.java, Test("21\n", null)))
        DoubleTask.broken = false
    }

    /**
     * Runs a task whose interactor is a program of the problem setters: the command line of the task, and
     * the files the program is made of, which are put in the directory of the task.
     */
    private fun <T> external(taskClass: Class<*>, command: String?, files: Map<String, String>, vararg tests: Test,
                             check: (ok: Boolean, output: String, directory: File) -> T): T =
        interacted(taskClass, ExternalInteractor::class.java, command, files, *tests, check = check)

    /** The same with any interactor: the tester is run, and what it printed is given with its verdict. */
    private fun <T> interacted(taskClass: Class<*>, interactor: Class<*>, command: String?, files: Map<String, String>,
                               vararg tests: Test, checker: String = TokenChecker::class.java.name,
                               interactorName: String = interactor.name,
                               check: (ok: Boolean, output: String, directory: File) -> T): T {
        val directory = Files.createTempDirectory("chelper-tester").toFile()
        val file = File(directory, "task.json")
        TaskFiles.save(file, Task(
            taskClass.simpleName, TestType.SINGLE, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD, tests,
            "src/" + directory.name, "", "Main", taskClass.name, checker, "", arrayOf<String>(),
            null, "", true, Reader::class.java.name, Printer::class.java.name, false, false, null,
            true, interactorName
        ).setExternalInteractor(command?.let { local(it) }))
        for ((name, text) in files) {
            File(directory, name).writeText(text)
            File(directory, name).setExecutable(true)
        }
        val printed = java.io.ByteArrayOutputStream()
        val console = System.out
        try {
            System.setOut(java.io.PrintStream(printed, true))
            val ok = NewTester.test(file.path)
            System.setOut(console)
            return check(ok, printed.toString(), directory)
        } finally {
            System.setOut(console)
            directory.deleteRecursively()
        }
    }

    /**
     * Doubling, judged as testlib has it: the test, a file to write to, the answer. It does not flush what
     * it prints: the tester starts it so that it need not.
     */
    private val doubling = """
import sys
assert len(sys.argv) == 4, sys.argv
n = int(open(sys.argv[1]).read())
answer = open(sys.argv[3]).read().strip()
open(sys.argv[2], "w").write("seen")
print(n)
got = sys.stdin.readline().strip()
if got != str(2 * n):
    sys.exit("expected %d, got %s" % (2 * n, got))
if answer and answer != got:
    sys.exit("the answer of the test is " + answer)
"""

    fun testExternalInteractorOfTheTask() {
        if (!hasPython()) {
            return
        }
        DoubleTask.broken = false
        // no placeholders: the three files are the last arguments
        external(DoubleTask::class.java, "python3 interactor.py", mapOf("interactor.py" to doubling),
            Test("21\n", null), Test("4\n", "8\n")) { ok, output, directory ->
            assertTrue(output, ok)
            assertTrue(output, output.contains("< 21") && output.contains("> 42"))
            // the files of a test are not left with the task, and the old relay script is not used
            assertEquals(listOf("interactor.py", "task.json", "tests"), directory.list()!!.sorted())
        }
        external(DoubleTask::class.java, "python3 interactor.py", mapOf("interactor.py" to doubling), Test("4\n", "9\n")) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("Wrong Answer (the answer of the test is 9)"))
        }
        DoubleTask.broken = true
        external(DoubleTask::class.java, "python3 interactor.py", mapOf("interactor.py" to doubling), Test("21\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("Wrong Answer (expected 42, got 43)"))
        }
        DoubleTask.broken = false
        // placeholders, also inside an argument, and quotes: nothing is appended then
        val named = """
import sys
assert len(sys.argv) == 3 and sys.argv[1].startswith("--answer=") and sys.argv[1].endswith("answer.txt"), sys.argv
print(int(open(sys.argv[2]).read()))
sys.exit(0 if sys.stdin.readline().strip() == open(sys.argv[1][9:]).read().strip() else 7)
"""
        external(DoubleTask::class.java, "python3 \"by name.py\"  --answer={answer} '{input}'", mapOf("by name.py" to named),
            Test("21\n", "42\n")) { ok, output, _ -> assertTrue(output, ok) }
        // one that says nothing is quoted by its exit code
        external(DoubleTask::class.java, "python3 \"by name.py\" --answer={answer} {input}", mapOf("by name.py" to named),
            Test("21\n", "43\n")) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("Wrong Answer (interactor: exit code 7)"))
        }
        // a solution that fails, and an interactor that then rejects for having been told nothing: the
        // solution ended first, and its failure is the verdict (e2e/INTERACTION.md)
        external(CrashTask::class.java, "python3 interactor.py", mapOf("interactor.py" to doubling), Test("21\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("RunTime Error (IllegalStateException)"))
            assertFalse(output, output.contains("Wrong Answer"))
            assertTrue(output, output.contains("IllegalStateException: boom"))
        }
        // what cannot be run is a failed test that says so
        external(DoubleTask::class.java, null, mapOf(), Test("21\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("the task has no command of an external interactor"))
        }
        external(DoubleTask::class.java, "./no_such_interactor {input}", mapOf(), Test("21\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("Wrong Answer (the interactor could not be started: "))
            assertTrue(output, output.contains("no_such_interactor ("))
        }
        external(DoubleTask::class.java, "python3 'interactor.py", mapOf(), Test("21\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("Wrong Answer (externalInteractor of task.json is not a command: no closing quotation)"))
        }
        if (posix()) {
            // a backslash makes the next character an ordinary one, a space here; in double quotes only a "
            // or a backslash, and not at all in single ones
            val escaped = """
import sys
assert sys.argv[1:4] == ['a b', 'say "hi" c:\\d', '\\"'], sys.argv
print(int(open(sys.argv[4]).read()))
sys.stdin.readline()
"""
            external(DoubleTask::class.java, "python3 by\\ name.py a\\ b \"say \\\"hi\\\" c:\\\\d\" '\\\"' {input}",
                mapOf("by name.py" to escaped), Test("21\n", null)) { ok, output, _ -> assertTrue(output, ok) }
        }
        if (posix()) {
            // a program named with a path is the one in the directory of the task
            val script = "#!/bin/sh\nread n < \"\$1\"\necho \"\$n\"\nread got\n[ \"\$got\" = \"\$((n * 2))\" ]\n"
            external(DoubleTask::class.java, "./interactor.sh", mapOf("interactor.sh" to script), Test("21\n", null)) { ok, output, _ ->
                assertTrue(output, ok)
            }
        }
    }

    /**
     * Runs the solution twice, the way a program does it: `first` and the test, the line that asks for the
     * next run, `second` and what the first run printed. The first argument says when it asks: "early" at
     * once, otherwise after the first run has said its line and so many seconds more.
     */
    private val twice = """
import sys, time
n = open(sys.argv[2]).read().split()[0]
print("first")
print(n)
line = ""
if sys.argv[1] != "early":
    line = sys.stdin.readline()
    time.sleep(float(sys.argv[1]))
print("##chelper next")
rest = []
for more in sys.stdin:
    if more.strip() == "##chelper end":
        break
    rest.append(more)
print("second")
print(line + "".join(rest), end="")
got = sys.stdin.readline().strip()
if got != str(2 * int(n)):
    sys.exit("expected %s doubled, got %s" % (n, got))
"""

    fun testExternalInteractorStartsTheSolutionAgain() {
        if (!hasPython()) {
            return
        }
        TwiceTask.multi = false
        for (moment in listOf("early", "0")) {
            external(TwiceTask::class.java, "python3 twice.py $moment {input}", mapOf("twice.py" to twice), Test("5\n", null)) { ok, output, _ ->
                assertTrue(output, ok)
                // neither line of the protocol is a part of the dialogue; the line of the run is
                assertFalse(output, output.contains("##chelper"))
                val dialogue = output.lines().filter { it.startsWith("< ") || it.startsWith("> ") || it.startsWith("--- ") }
                assertEquals(output, listOf("< first", "< 5", "> xxxxx", "--- run 2 ---", "< second", "< xxxxx", "> 10"), dialogue)
            }
        }
        // a solution that fails in the second run, and an interactor that makes nothing of it
        external(TwiceCrashTask::class.java, "python3 twice.py early {input}", mapOf("twice.py" to twice), Test("5\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("RunTime Error (run 2: IllegalStateException)"))
            assertFalse(output, output.contains("Wrong Answer"))
            assertTrue(output, output.contains("IllegalStateException: boom"))
        }
    }

    fun testExternalInteractorHasATimeLimitToAskForTheNextRun() {
        if (!hasPython()) {
            return
        }
        TwiceTask.multi = false
        // The time it has is 4 s here, see the top of the class, and it is stopped two such times after
        // its input was ended. The one that asks in time does so after a fortieth of the time it has; the
        // one that is late in the middle of what is left to it then, 4 s from either end: a machine with
        // much else to do does not change either verdict.
        val late = timeLimit * 2 / 1000.0
        // The first run has ended by itself, and well: the interactor is still listened to for a while
        external(TwiceTask::class.java, "python3 twice.py 0.1 {input}", mapOf("twice.py" to twice), Test("5\n", null)) { ok, output, _ ->
            assertTrue(output, ok)
            assertTrue(output, output.contains("--- run 2 ---"))
        }
        // and then it is not: its input has ended, and asking after that is too late
        external(TwiceTask::class.java, "python3 twice.py $late {input}", mapOf("twice.py" to twice), Test("5\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("Wrong Answer (##chelper next came too late: run 1 had ended more than " +
                "a time limit before, and the interactor was given the end of its input)"))
            assertFalse(output, output.contains("--- run 2 ---"))
        }
        // one that neither asks nor ends is not waited for for ever
        val deaf = "import sys, time\nprint('first')\nprint(open(sys.argv[1]).read())\ntime.sleep(60)\n"
        val started = System.currentTimeMillis()
        external(TwiceTask::class.java, "python3 deaf.py", mapOf("deaf.py" to deaf), Test("5\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("Wrong Answer (the interactor did not end after the solution had)"))
            // the time it has to ask and twice that more: 12 s
            assertTrue("took ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 60000)
        }
    }

    /** Sends the first run its input, asks for the next run, sends that one its input, and ends: it waits for nothing. */
    private val hasty = """
import sys
n = open(sys.argv[1]).read().split()[0]
print("first")
print(n)
print("##chelper next")
print("second")
print("x" * int(n))
"""

    fun testNextRunAskedForByAnInteractorThatEndsIsStarted() {
        if (!hasPython()) {
            return
        }
        // the first run is still finishing when the interactor has ended with 0: the second one is started
        // all the same, and reads what the interactor printed for it
        SlowEndTask.crash = false
        bounded(120) {
            external(SlowEndTask::class.java, "python3 hasty.py {input}", mapOf("hasty.py" to hasty), Test("5\n", null)) { ok, output, _ ->
                assertTrue(output, ok)
                val dialogue = output.lines().filter { it.startsWith("< ") || it.startsWith("> ") || it.startsWith("--- ") }
                assertEquals(output, listOf("< first", "< 5", "> xxxxx", "--- run 2 ---", "< second", "< xxxxx", "> 10"), dialogue)
            }
        }
        // and what it does is the verdict: one that fails is a failed test, the run named
        SlowEndTask.crash = true
        try {
            bounded(120) {
                external(SlowEndTask::class.java, "python3 hasty.py {input}", mapOf("hasty.py" to hasty), Test("5\n", null)) { ok, output, _ ->
                    assertFalse(output, ok)
                    assertTrue(output, output.contains("--- run 2 ---"))
                    assertTrue(output, output.contains("RunTime Error (run 2: IllegalStateException)"))
                }
            }
        } finally {
            SlowEndTask.crash = false
        }
    }

    fun testWhatAProgramOfTheSettersLeftBehindIsStopped() {
        if (!hasPython()) {
            return
        }
        // the interactor starts a program, which also holds what the interactor prints to, and ends by
        // itself with that program still there
        val script = """
import subprocess, sys, time
left = subprocess.Popen([sys.executable, "-c", "import time; time.sleep(300)"])
with open("left.pid", "w") as file:
    file.write(str(left.pid))
n = int(open(sys.argv[1]).read())
print(n, flush=True)
got = sys.stdin.readline().strip()
time.sleep(0.5)
sys.exit(0 if got == str(2 * n) else 1)
"""
        DoubleTask.broken = false
        bounded(60) {
            external(DoubleTask::class.java, "python3 interactor.py", mapOf("interactor.py" to script), Test("21\n", null)) { ok, output, directory ->
                assertTrue(output, ok)
                val left = ProcessHandle.of(File(directory, "left.pid").readText().trim().toLong())
                val until = System.currentTimeMillis() + 5000
                while (left.isPresent && left.get().isAlive && System.currentTimeMillis() < until) {
                    Thread.sleep(20)
                }
                assertFalse("the program the interactor left behind is still running", left.isPresent && left.get().isAlive)
            }
        }
    }

    fun testOnlyTheLineItselfAsksForTheNextRun() {
        if (!hasPython()) {
            return
        }
        // with a space at its end it is a line like any other, and the solution reads it
        val spaced = "import sys\nprint('##chelper next ', flush=True)\ngot = sys.stdin.readline()\n" +
            "sys.exit(0 if got.rstrip('\\r\\n') == '[##chelper next ]' else 'got ' + got)\n"
        external(LineTask::class.java, "python3 spaced.py", mapOf("spaced.py" to spaced), Test("5\n", null)) { ok, output, _ ->
            assertTrue(output, ok)
            assertTrue(output, output.lines().contains("< ##chelper next "))
            assertFalse(output, output.contains("--- run 2 ---"))
        }
        // with a carriage return, as a program on Windows ends its lines, it is the line
        TwiceTask.multi = false
        // (there Python writes the return itself, and one written here would be a second one)
        val returned = if (File.separatorChar == '\\') twice else
            twice.replace("print(\"##chelper next\")", "sys.stdout.write(\"##chelper next\\r\\n\")")
        assertTrue(File.separatorChar == '\\' || returned != twice)
        external(TwiceTask::class.java, "python3 twice.py early {input}", mapOf("twice.py" to returned), Test("5\n", null)) { ok, output, _ ->
            assertTrue(output, ok)
            assertTrue(output, output.contains("--- run 2 ---"))
            assertFalse(output, output.contains("##chelper"))
        }
    }

    fun testPlaceholdersAreLookedForInTheArguments() {
        // each argument in one pass: what was put in is not looked into again
        val program = Class.forName("net.egork.chelper.tester.ExternalProgram")
        val command = program.getDeclaredMethod("command", List::class.java, Map::class.java, List::class.java, File::class.java)
        command.isAccessible = true
        val files = linkedMapOf("{input}" to "/t/{answer}/{solution}/in", "{output}" to "/t/out", "{answer}" to "/t/ans")
        assertEquals(listOf("prog", "/t/{answer}/{solution}/in/t/ans", "py", "s.py", "x=py s.py", "{inputs", "/t/out"),
            command.invoke(null, listOf("prog", "{input}{answer}", "{solution}", "x={solution}", "{inputs", "{output}"), files,
                listOf("py", "s.py"), File(".")))
        // an interactor that names none of the files gets the three, one that names any gets none
        assertEquals(listOf("prog", "a", "/t/{answer}/{solution}/in", "/t/out", "/t/ans"),
            command.invoke(null, listOf("prog", "a"), files, null, File(".")))
        assertEquals(listOf("prog", "-a/t/ans"), command.invoke(null, listOf("prog", "-a{answer}"), files, null, File(".")))
        val isTool = program.getDeclaredMethod("isTool", List::class.java)
        isTool.isAccessible = true
        assertEquals(true, isTool.invoke(null, listOf("tool", "--run={solution}")))
        assertEquals(false, isTool.invoke(null, listOf("tool", "{input}")))
        if (!hasPython()) {
            return
        }
        // quotes inside a placeholder are gone when it is looked for: {in""put} is the test, and
        // {sol""ution} makes the command one of a testing tool
        DoubleTask.broken = false
        val named = """
import sys
assert len(sys.argv) == 3 and sys.argv[1].startswith("--answer=") and sys.argv[1].endswith("answer.txt"), sys.argv
print(int(open(sys.argv[2]).read()))
sys.exit(0 if sys.stdin.readline().strip() == open(sys.argv[1][9:]).read().strip() else 7)
"""
        external(DoubleTask::class.java, "python3 named.py --answer={ans\"\"wer} {in''put}", mapOf("named.py" to named),
            Test("21\n", "42\n")) { ok, output, _ -> assertTrue(output, ok) }
        external(DoubleTask::class.java, "python3 tool.py {input} {sol\"\"ution}", mapOf("tool.py" to tool), Test("21\n", null)) { ok, output, _ ->
            assertTrue(output, ok)
            assertTrue(output, output.lines().contains("accepted"))
        }
    }

    fun testInteractorThatThrowsIsAWrongAnswer() {
        // the solution printed what the interactor makes nothing of
        interacted(LineTask::class.java, NumberInteractor::class.java, null, mapOf(), Test("5\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("The interactor failed:"))
            assertTrue(output, output.contains("Wrong Answer (interactor: NumberFormatException)"))
        }
        // a solution that threw is a runtime error, whatever the interactor then made of it
        interacted(CrashTask::class.java, NumberInteractor::class.java, null, mapOf(), Test("5\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertFalse(output, output.contains("The interactor failed:"))
            assertTrue(output, output.contains("RunTime Error (IllegalStateException)"))
        }
        // and so is one whose last words, handed on as it failed, the interactor then failed on: the solution failed first
        repeat(5) {
            interacted(GarbageCrashTask::class.java, NumberInteractor::class.java, null, mapOf(), Test("5\n", null)) { ok, output, _ ->
                assertFalse(output, ok)
                assertTrue(output, output.contains("RunTime Error (IllegalStateException)"))
            }
        }
        // and one that had handed them on by itself, and fails a moment after the interactor has failed on them
        repeat(5) {
            LateCrashTask.heard = java.util.concurrent.CountDownLatch(1)
            interacted(LateCrashTask::class.java, HeardInteractor::class.java, null, mapOf(), Test("5\n", null)) { ok, output, _ ->
                assertFalse(output, ok)
                assertTrue(output, output.contains("RunTime Error (IllegalStateException)"))
            }
        }
        // a solution that goes on, waiting for the interactor that failed on what it said, is wrong and has not failed
        interacted(WaitingTask::class.java, OpenInteractor::class.java, null, mapOf(), Test("5\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("Wrong Answer (interactor: NumberFormatException)"))
        }
        // an interactor that there is none of says nothing of the solution: not a wrong answer
        interacted(LineTask::class.java, NeedyInteractor::class.java, null, mapOf(), Test("5\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("The interactor could not be created:"))
            assertTrue(output, output.contains("RunTime Error (no interactor)"))
        }
        interacted(LineTask::class.java, BrokenInteractor::class.java, null, mapOf(), Test("5\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("The interactor could not be created:"))
            assertTrue(output, output.contains("RunTime Error (no interactor)"))
        }
        // nor does one whose class is not there, which is said once, where the task is read
        interacted(LineTask::class.java, NumberInteractor::class.java, null, mapOf(), Test("5\n", null), Test("6\n", null),
            interactorName = "net.egork.chelper.runtime.NoSuchInteractor") { ok, output, _ ->
            assertFalse(output, ok)
            assertEquals(output, 1, output.split("could not be loaded:").size - 1)
            assertFalse(output, output.contains("The interactor could not be created:"))
            assertEquals(output, 2, output.split("Verdict: RunTime Error (no interactor)").size - 1)
        }
        // a checker that fails where the interactor asks it is a failure of the checker, and no answer of the solution
        interacted(TwiceTask::class.java, RunTwiceInteractor::class.java, null, mapOf(), Test("5\n", "10\n"),
            checker = NumberInteractor::class.java.name) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("The checker failed:"))
            assertTrue(output, output.contains("RunTime Error (checker: NoSuchMethodException)"))
        }
        interacted(TwiceTask::class.java, RunTwiceInteractor::class.java, null, mapOf(), Test("5\n", "10\n"),
            checker = AssertingChecker::class.java.name) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("RunTime Error (checker: AssertionError)"))
        }
        // (what the checker threw comes to the interactor as it is: one that catches it decides by itself)
        interacted(LineTask::class.java, CatchingInteractor::class.java, null, mapOf(), Test("5\n", "10\n"),
            checker = AssertingChecker::class.java.name) { ok, output, _ ->
            assertFalse(output, ok)
            assertFalse(output, output.contains("The checker failed:"))
            assertTrue(output, output.contains("Wrong Answer (caught)"))
        }
        // (and one that hands it on in a failure of its own has not failed by itself, whichever time the checker failed)
        interacted(LineTask::class.java, WrappingInteractor::class.java, null, mapOf(), Test("5\n", "10\n"),
            checker = AssertingChecker::class.java.name) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("RunTime Error (checker: AssertionError)"))
        }
        // an interactor on which the machine gave out says nothing of the solution: not a wrong answer
        interacted(LineTask::class.java, DeepInteractor::class.java, null, mapOf(), Test("5\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("The interactor failed:"))
            assertTrue(output, output.contains("RunTime Error (interactor: StackOverflowError)"))
        }
    }

    fun testFirstRunThatFailsIsTheLast() {
        // what the run twice templates do with a first run that threw: there is no second one
        interacted(CrashTask::class.java, TwoRunsInteractor::class.java, null, mapOf(), Test("5\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertFalse(output, output.contains("--- run 2 ---"))
            assertTrue(output, output.contains("RunTime Error (NumberFormatException)"))
        }
        // a test that is the line "first" and nothing else, with no line end: the line is dropped, not sent twice
        interacted(LineTask::class.java, FirstOnlyInteractor::class.java, null, mapOf(), Test("first", null)) { ok, output, _ ->
            assertEquals(output, listOf("< first", "> [first]", "--- run 2 ---", "< second", "< [first]", "> [second]"),
                output.lines().filter { it.startsWith("< ") || it.startsWith("> ") || it.startsWith("--- ") })
        }
    }

    fun testEndOfARunIsALineOfItsOwn() {
        if (!hasPython()) {
            return
        }
        // the first run does not end its line: "##chelper end" comes on the next one all the same, and
        // an interactor that waits for that line is not left waiting
        bounded(120) {
            external(UnendedLineTask::class.java, "python3 twice.py early {input}", mapOf("twice.py" to twice), Test("5\n", null)) { ok, output, _ ->
                assertTrue(output, ok)
                val dialogue = output.lines().filter { it.startsWith("< ") || it.startsWith("> ") || it.startsWith("--- ") }
                assertEquals(output, listOf("< first", "< 5", "> xxxxx", "--- run 2 ---", "< second", "< xxxxx", "> 10"), dialogue)
            }
        }
    }

    fun testRunThatDoesNotEndIsNotWaitedForForEver() {
        // an interactor of one's own starts the solution again, and the run before makes nothing of the end
        // of its input: 5 s here, 30 s if the tester did not take the wait from the test
        bounded(180) {
            interacted(DeafTask::class.java, RestartingInteractor::class.java, null, mapOf(), Test("21\n", null)) { ok, output, _ ->
                assertFalse(output, ok)
                assertTrue(output, output.contains("RunTime Error (run 1 of the solution did not end)"))
                assertFalse(output, output.contains("--- run 2 ---"))
            }
        }
        if (!hasPython()) {
            return
        }
        // a program of the setters asks for the next run with "##chelper next"
        bounded(180) {
            external(DeafTask::class.java, "python3 twice.py early {input}", mapOf("twice.py" to twice), Test("5\n", null)) { ok, output, _ ->
                assertFalse(output, ok)
                assertTrue(output, output.contains("RunTime Error (run 1 of the solution did not end)"))
                assertFalse(output, output.contains("--- run 2 ---"))
            }
        }
        // a testing tool starts the solution a second time while the first is still there
        val again = """
import subprocess, sys
n = sys.stdin.read().split()[0]
runs = []
for number in range(2):
    run = subprocess.Popen(sys.argv[1:], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
    run.stdin.write(n + "\n")
    run.stdin.flush()
    run.stdout.readline()
    runs.append(run)
for run in runs:
    run.stdin.close()
    run.wait()
"""
        bounded(180) {
            external(DeafTask::class.java, "python3 again.py {solution}", mapOf("again.py" to again), Test("21\n", null)) { ok, output, _ ->
                assertFalse(output, ok)
                assertTrue(output, output.contains("RunTime Error (run 1 of the solution did not end)"))
            }
        }
    }

    fun testTestingToolThatDoesNotEndIsStopped() {
        if (!hasPython()) {
            return
        }
        // it may run for 10 s here, for 30 s if the tester did not take the wait from the test
        val forever = "import time\nprint('started', flush=True)\ntime.sleep(600)\n"
        bounded(180) {
            external(DoubleTask::class.java, "python3 forever.py {solution}", mapOf("forever.py" to forever), Test("21\n", null)) { ok, output, _ ->
                assertFalse(output, ok)
                assertTrue(output, output.lines().contains("started"))
                assertTrue(output, Regex("Wrong Answer \\(the testing tool was stopped after \\d+\\.\\d{3}s\\)").containsMatchIn(output))
            }
        }
    }

    /** A testing tool: it starts the solution itself, with the test for its own standard input. */
    private val tool = """
import subprocess, sys
n = int(open(sys.argv[1]).read())
assert int(sys.stdin.read()) == n
p = subprocess.Popen(sys.argv[2:], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
p.stdin.write("%d\n" % n)
p.stdin.flush()
got = p.stdout.readline().strip()
p.stdin.close()
p.wait()
if got == str(2 * n):
    print("accepted")
    sys.exit(0)
print("the tool")
print("")
print("goes on")
print("and on")
print("wrong answer: expected %d, got %s" % (2 * n, got))
sys.exit(1)
"""

    fun testTestingToolOfTheTask() {
        if (!hasPython()) {
            return
        }
        DoubleTask.broken = false
        external(DoubleTask::class.java, "python3 tool.py {input} {solution}", mapOf("tool.py" to tool), Test("21\n", null)) { ok, output, directory ->
            assertTrue(output, ok)
            // what the tool prints is shown, and here the dialogue is too
            assertTrue(output, output.lines().contains("accepted"))
            assertTrue(output, output.contains("< 21") && output.contains("> 42"))
            assertEquals(listOf("task.json", "tests", "tool.py"), directory.list()!!.sorted())
        }
        DoubleTask.broken = true
        external(DoubleTask::class.java, "python3 tool.py {input} {solution}", mapOf("tool.py" to tool), Test("21\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            // the reason is the end of what it printed, the lines that are not empty
            assertTrue(output, output.contains("Wrong Answer (goes on\nand on\nwrong answer: expected 42, got 43)"))
        }
        DoubleTask.broken = false
        if (posix()) {
            // as a part of an argument the solution is its command in one string
            external(DoubleTask::class.java, "sh -c 'exec python3 tool.py {input} {solution}'", mapOf("tool.py" to tool), Test("21\n", null)) { ok, output, _ ->
                assertTrue(output, ok)
            }
        }
        // a tool may start the solution more than once
        val twoRuns = """
import subprocess, sys
n = sys.stdin.read().split()[0]
first = subprocess.run(sys.argv[1:], input="first\n%s\n" % n, stdout=subprocess.PIPE, text=True).stdout
second = subprocess.run(sys.argv[1:], input="second\n" + first, stdout=subprocess.PIPE, text=True).stdout
sys.exit(0 if second.strip() == str(2 * int(n)) else "the second run printed " + second)
"""
        TwiceTask.multi = false
        external(TwiceTask::class.java, "python3 two_runs.py {solution}", mapOf("two_runs.py" to twoRuns), Test("5\n", null)) { ok, output, _ ->
            assertTrue(output, ok)
            assertTrue(output, output.contains("--- run 2 ---") && output.contains("> 10"))
        }
        // one that ends without ever starting the solution has not tested it
        external(DoubleTask::class.java, "python3 -c pass {solution}", mapOf(), Test("21\n", null)) { ok, output, _ ->
            assertFalse(output, ok)
            assertTrue(output, output.contains("the testing tool ended without running the solution"))
        }
    }

    fun testRunsAreNamedOnceThereAreTwo() {
        val directory = Files.createTempDirectory("chelper-tester").toFile()
        val printed = java.io.ByteArrayOutputStream()
        val console = System.out
        try {
            val file = File(directory, "task.json")
            TaskFiles.save(file, Task(
                "Twice", TestType.SINGLE, StreamConfiguration.STANDARD, StreamConfiguration.STANDARD,
                arrayOf(Test("5\n", "10\n")), "src/" + directory.name, "", "Main", TwiceCrashTask::class.java.name,
                TokenChecker::class.java.name, "", arrayOf<String>(), null, "", true, Reader::class.java.name,
                Printer::class.java.name, false, false, null, true, RunTwiceInteractor::class.java.name
            ))
            System.setOut(java.io.PrintStream(printed, true))
            assertFalse(NewTester.test(file.path))
        } finally {
            System.setOut(console)
            directory.deleteRecursively()
        }
        val output = printed.toString()
        assertTrue(output, output.contains("--- run 2 ---"))
        assertTrue(output, output.contains("RunTime Error (run 2: IllegalStateException)"))
    }

    fun testExternalInteractorProblems() {
        assertFalse(run(DoubleTask::class.java, TestType.SINGLE, MissingProgramInteractor::class.java, Test("1\n", null)))
        if (hasPython()) {
            lastMessage = ""
            bridgeLeft = true
            assertFalse(run(DoubleTask::class.java, TestType.SINGLE, BrokenToolInteractor::class.java, Test("1\n", null)))
            assertTrue(lastMessage, lastMessage.contains("bad input"))
            assertFalse("the relay script is removed", bridgeLeft)
        }
    }

    fun testExternalInteractorDoesNotWaitForAStuckSolution() {
        if (!hasPython()) {
            return
        }
        // the interactor has rejected the answer and exited; the solution never finishes on its own
        // in a thread of its own: if the wait were unbounded again, this test fails instead of hanging
        val started = System.currentTimeMillis()
        var result: Boolean? = null
        val thread = Thread { result = run(StubbornTask::class.java, TestType.SINGLE, ProgramInteractor::class.java, Test("21\n", null)) }
        thread.isDaemon = true
        thread.start()
        thread.join(30000)
        assertFalse("the tester is still waiting", thread.isAlive)
        assertEquals(false, result)
        // two seconds for the copying threads and two for the solution: the thread above is given seven
        // times that, and what is measured here six
        assertTrue("took ${System.currentTimeMillis() - started} ms", System.currentTimeMillis() - started < 25000)
    }

    fun testExternalTestingTool() {
        if (!hasPython()) {
            return
        }
        DoubleTask.broken = false
        assertTrue(run(DoubleTask::class.java, TestType.SINGLE, ToolInteractor::class.java, Test("21\n", null)))
        DoubleTask.broken = true
        assertFalse(run(DoubleTask::class.java, TestType.SINGLE, ToolInteractor::class.java, Test("21\n", null)))
        DoubleTask.broken = false
    }

    /**
     * The cases of e2e/scenario.json about a program of the setters that the JVM tester takes too (`"jvm"`
     * of a case), run by it with the solution the other languages have there, [WordTask]: what the three
     * testers of the projects say, this one says, in the same words. A case may have `jvmHas` for what
     * this tester says in the place of `has`, see "Java and Kotlin" of e2e/INTERACTION.md.
     */
    fun testTheCasesAllTestersShare() {
        if (!hasPython()) {
            return
        }
        val file = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "e2e/scenario.json") }.first { it.isFile }
        val section = com.google.gson.JsonParser.parseString(file.readText()).asJsonObject.getAsJsonObject("interactions")
        val first = section.getAsJsonObject("task").getAsJsonArray("tests")[0].asJsonObject.get("input").asString
        // what the walk of the cases has by the time it comes to one: the test and the files of its task
        var input = first
        val files = LinkedHashMap<String, String>()
        var taken = 0
        for (element in section.getAsJsonArray("cases")) {
            val case = element.asJsonObject
            val what = case.get("name").asString
            // a key that is not known is something this walk would not do or not look at
            assertEquals("$what: keys of the case that are not known", emptySet<String>(),
                case.keySet() - net.egork.chelper.ScenarioTest.CASE_KEYS)
            if (case.has("create")) {
                input = first
                files.clear()
            }
            case.get("input")?.let { input = it.asString }
            for (written in case.getAsJsonArray("files") ?: com.google.gson.JsonArray()) {
                files[written.asJsonObject.get("file").asString] = written.asJsonObject.get("text").asString
            }
            if (case.get("jvm")?.asBoolean != true) {
                continue
            }
            taken++
            fun strings(key: String) = case.getAsJsonArray(key)?.map { it.asString }
            bounded(180) {
                external(WordTask::class.java, case.get("command").asString, files, Test(input, null)) { ok, output, directory ->
                    assertEquals("$what\n$output", case.get("passes").asBoolean, ok)
                    for (has in strings("jvmHas") ?: strings("has") ?: emptyList()) {
                        assertTrue("$what says $has:\n$output", output.contains(has))
                    }
                    for (lacks in strings("lacks") ?: emptyList()) {
                        assertFalse("$what does not say $lacks:\n$output", output.contains(lacks))
                    }
                    case.get("gone")?.let {
                        val left = ProcessHandle.of(File(directory, it.asString).readText().trim().toLong())
                        val until = System.currentTimeMillis() + 5000
                        while (left.isPresent && left.get().isAlive && System.currentTimeMillis() < until) {
                            Thread.sleep(20)
                        }
                        val there = left.isPresent && left.get().isAlive
                        if (there) {
                            left.get().destroyForcibly()
                        }
                        assertFalse("$what: the program that was left behind is still running", there)
                    }
                }
            }
        }
        assertTrue("the cases the JVM tester takes: $taken", taken >= 10)
    }
}
