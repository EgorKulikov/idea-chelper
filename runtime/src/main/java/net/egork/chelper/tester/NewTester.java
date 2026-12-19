package net.egork.chelper.tester;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import net.egork.chelper.checkers.Checker;
import net.egork.chelper.task.Task;
import net.egork.chelper.task.TaskFiles;
import net.egork.chelper.task.Test;
import net.egork.chelper.task.TestType;
import net.egork.chelper.util.InputReader;
import net.egork.chelper.util.OutputWriter;

import java.io.*;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.*;

/**
 * @author Egor Kulikov (kulikov@devexperts.com)
 */
public class NewTester {
    /** What stands for the interactor of a task whose interactor class could not be loaded: nothing is made of it. */
    private static final class NoInteractor {
        private NoInteractor() {
        }
    }

    private static ObjectMapper mapper = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .enable(SerializationFeature.INDENT_OUTPUT);

    private static boolean ok;
    private static long maximalTime;
    private static String lastOutput;

    /**
     * The text with lines that end the way they do everywhere but on Windows, where a solution ends them
     * with a carriage return too: the output that is kept and the one the IDE compares are the same on
     * every system.
     */
    private static String unified(String text) {
        return text == null ? null : text.replace("\r\n", "\n");
    }

    /** Second argument that switches the tester to stress testing. */
    public static final String STRESS = "--stress";

    /** Second argument that runs the tests of the task and, if all pass, goes on to stress testing. */
    public static final String THEN_STRESS = "--then-stress";

    // same scheme as the tester of rust_algo: labels in cyan, good news in green, bad news in red
    private static final boolean COLORS = Boolean.getBoolean("chelper.colors");
    private static final String CYAN = "\u001B[36m";
    private static final String RED = "\u001B[31m";
    private static final String GREEN = "\u001B[32m";
    private static final String DEFAULT = "\u001B[0m";

    private static String paint(String color, String s) {
        return COLORS ? color + s + DEFAULT : s;
    }

    private static String label(String s) {
        return paint(CYAN, s);
    }

    private static String good(String s) {
        return paint(GREEN, s);
    }

    private static String bad(String s) {
        return paint(RED, s);
    }

    private static String colored(Verdict verdict) {
        boolean fine = verdict.type == Verdict.VerdictType.OK || verdict.type == Verdict.VerdictType.UNDECIDED
                || verdict.type == Verdict.VerdictType.SKIPPED;
        return fine ? good(verdict.toString()) : bad(verdict.toString());
    }

    /**
     * Reports progress in the TeamCity format, which the test runner window of the IDE understands. Outside
     * the IDE these are just lines in the output.
     */
    private static void serviceMessage(String name, String... attributes) {
        StringBuilder message = new StringBuilder("##teamcity[").append(name);
        for (int i = 0; i < attributes.length; i += 2) {
            message.append(' ').append(attributes[i]).append("='");
            String value = attributes[i + 1];
            for (int j = 0; j < value.length(); j++) {
                char c = value.charAt(j);
                switch (c) {
                    case '\n':
                        message.append("|n");
                        break;
                    case '\r':
                        message.append("|r");
                        break;
                    case '|':
                    case '\'':
                    case '[':
                    case ']':
                        message.append('|').append(c);
                        break;
                    default:
                        message.append(c);
                }
            }
            message.append('\'');
        }
        message.append(']');
        System.out.println();
        System.out.println(message);
        System.out.flush();
    }

    public static void main(String[] args) throws InterruptedException, InvocationTargetException,
            ClassNotFoundException, NoSuchMethodException, InstantiationException, IllegalAccessException, IOException {
        test(args);
    }

    public static boolean test(String... args) throws InvocationTargetException, ClassNotFoundException,
            NoSuchMethodException, InstantiationException, IllegalAccessException, InterruptedException, IOException {
        Locale.setDefault(Locale.US);
        List<Verdict> verdicts = new ArrayList<Verdict>();
        maximalTime = 0;
        ok = true;
        String taskFileName = args[0];
        boolean stress = args.length > 1 && STRESS.equals(args[1]);
        boolean thenStress = args.length > 1 && THEN_STRESS.equals(args[1]);
        // otherwise the rest of the arguments, if any, are the indices of the tests to run
        Set<Integer> selected = null;
        if (args.length > 1 && !stress && !thenStress) {
            selected = new HashSet<Integer>();
            for (int i = 1; i < args.length; i++) {
                selected.add(Integer.parseInt(args[i]));
            }
        }
        Task task = TaskFiles.load(new File(taskFileName));
        String readerFQN = task.inputClass;
        String fqn = task.taskClass;
        List<Test> tests = new ArrayList<Test>(Arrays.asList(task.tests));
        for (String testClass : task.testClasses) {
            Class test = Class.forName(testClass);
            Object provider = test.getConstructor().newInstance();
            for (Method method : test.getMethods()) {
                if (method.getAnnotation(TestCase.class) != null) {
                    Collection<Test> providedTests = (Collection<Test>) method.invoke(provider);
                    for (Test testCase : providedTests)
                        tests.add(new Test(testCase.input, testCase.output, tests.size(), testCase.active));
                }
            }
            if (provider instanceof TestProvider) {
                for (Test testCase : ((TestProvider) provider).createTests())
                    tests.add(new Test(testCase.input, testCase.output, tests.size(), testCase.active));
            }
        }
        String writerFQN = task.outputClass;
        Class taskClass = Class.forName(fqn);
        // a task that makes its input and output itself needs neither class
        boolean ownStreams = streamRun(taskClass) != null;
        Class readerClass = ownStreams ? null : Class.forName(readerFQN);
        Class writerClass = ownStreams ? null : Class.forName(writerFQN);
        Class checkerClass = Class.forName(task.checkerClass);
        // (Not initialized here: an interactor that cannot be is one that cannot be created, which every
        // test says for itself. So is one that is not there, or lacks what it is made of.)
        Class interactorClass = null;
        if (task.interactor != null) {
            try {
                interactorClass = Class.forName(task.interactor, false, NewTester.class.getClassLoader());
            } catch (ClassNotFoundException | LinkageError e) {
                System.out.println(bad("The interactor " + task.interactor + " could not be loaded:"));
                e.printStackTrace(System.out);
                interactorClass = NoInteractor.class;
            }
        }
        TestType testType = task.testType;
        boolean truncate = task.truncate;
        if (task.contestName.isEmpty()) {
            System.out.println(label(task.name));
        } else {
            System.out.println(label(task.contestName + " - " + task.name));
        }
        System.out.println("------------------------------------------------------------------");
        if (stress) {
            return stress(task, new File(taskFileName), readerClass, writerClass, taskClass, checkerClass,
                    interactorClass);
        }
        for (Test test : tests) {
            if (selected != null && !selected.contains(test.index)) {
                verdicts.add(Verdict.SKIPPED);
                continue;
            }
            String testName = "Test #" + test.displayName();
            if (!test.active) {
                verdicts.add(Verdict.SKIPPED);
                serviceMessage("testIgnored", "name", testName, "message", "Test is switched off");
                continue;
            }
            serviceMessage("testStarted", "name", testName, "captureStandardOutput", "true",
                    "locationHint", "chelper://" + test.index);
            lastOutput = null;
            long start = System.currentTimeMillis();
            if (task.interactive) {
                runInteractiveTask(verdicts, task, readerClass, writerClass, taskClass, interactorClass,
                        checkerClass, new File(taskFileName), test, truncate);
            } else {
                runClassicTask(verdicts, task, readerClass, writerClass, taskClass, checkerClass, testType, truncate, test);
            }
            long duration = System.currentTimeMillis() - start;
            System.out.flush();
            if (lastOutput != null && test.name != null && TaskFiles.hasOwnDirectory(new File(taskFileName))) {
                try {
                    TaskFiles.write(TaskFiles.testFile(new File(taskFileName), test.name, TaskFiles.OUTPUT_EXTENSION),
                            lastOutput);
                } catch (IOException e) {
                    System.out.println(bad("Could not save the output: " + e.getMessage()));
                }
            }
            Verdict verdict = verdicts.get(verdicts.size() - 1);
            if (verdict.type != Verdict.VerdictType.OK && verdict.type != Verdict.VerdictType.UNDECIDED) {
                if (lastOutput != null && test.output != null) {
                    serviceMessage("testFailed", "name", testName, "message", verdict.toString(),
                            "type", "comparisonFailure", "expected", test.output, "actual", lastOutput);
                } else {
                    serviceMessage("testFailed", "name", testName, "message", verdict.toString());
                }
            }
            serviceMessage("testFinished", "name", testName, "duration", Long.toString(duration));
        }
        System.out.println("==================================================================");
        if (ok) {
            System.out.println(good(String.format("All tests passed in %.3f s.", maximalTime / 1000.)));
            if (thenStress && task.generator != null && !task.generator.isEmpty()) {
                return stress(task, new File(taskFileName), readerClass, writerClass, taskClass, checkerClass,
                        interactorClass);
            }
        } else {
            for (int i = 0; i < verdicts.size(); i++) {
                if (verdicts.get(i).type != Verdict.VerdictType.SKIPPED) {
                    System.out.println(label("Test #" + tests.get(i).displayName() + ": ") + colored(verdicts.get(i)));
                }
            }
        }
        return ok;
    }

    private static void runInteractiveTask(List<Verdict> verdicts, final Task task, final Class readerClass,
                                           final Class writerClass, final Class taskClass, Class interactorClass,
                                           final Class checkerClass, File taskFile, Test test, boolean truncate) {
        System.out.println(label("Input:"));
        print(test.input, truncate);
        System.out.println(label("Expected output:"));
        print(test.output, truncate);
        System.out.println(label("Interaction:"));
        final SolutionRunner[] holder = new SolutionRunner[1];
        SolutionRunner.Solution solution = new SolutionRunner.Solution() {
            @Override
            public void run(InputStream input, OutputStream output) throws Throwable {
                Method streams = streamRun(taskClass);
                if (streams != null) {
                    try {
                        streams.invoke(taskClass.getConstructor().newInstance(), input, output);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                    return;
                }
                Object in = readerClass.getConstructor(InputStream.class).newInstance(input);
                Object out = writerClass.getConstructor(OutputStream.class).newInstance(output);
                Throwable failed = null;
                try {
                    NewTester.run(in, out, taskClass, readerClass, writerClass, task.testType);
                } catch (InvocationTargetException e) {
                    failed = e.getCause() == null ? e : e.getCause();
                } catch (Throwable e) {
                    failed = e;
                }
                if (failed != null) {
                    // said before what the solution had still to print is handed on: an interactor that
                    // fails on that has failed after the solution
                    holder[0].solutionFailed(failed);
                }
                try {
                    flush(out);
                } finally {
                    if (failed != null) {
                        throw failed;
                    }
                }
            }
        };
        SolutionRunner.OutputChecker checker = new SolutionRunner.OutputChecker() {
            @Override
            public Verdict check(String input, String expected, String output) throws Exception {
                return NewTester.check(checkerClass, input, expected, output, task.checkerParameters);
            }
        };
        File directory = taskFile.getAbsoluteFile().getParentFile();
        SolutionRunner runner = new SolutionRunner(solution, checker, directory, System.out,
                truncate ? 2000 : Integer.MAX_VALUE);
        holder[0] = runner;
        runner.setExternalCommand(task.externalInteractor);
        long time = System.currentTimeMillis();
        Verdict verdict;
        Interactor interactor = null;
        try {
            // tasks from before interactors became an interface name the old default class
            // (one that could not be loaded was said when the task was)
            interactor = interactorClass == NoInteractor.class ? null : interactorClass == null || interactorClass == Interactor.class
                    ? new StdinInteractor() : (Interactor) interactorClass.getConstructor().newInstance();
        } catch (Throwable e) {
            // Nothing the solution did: there is no interactor to say what it did. (Whatever it is that
            // failed: what an initializer of the class throws comes as it is, if it is an error.)
            System.out.println(bad("The interactor could not be created:"));
            e.printStackTrace(System.out);
        }
        try {
            if (interactor == null) {
                verdict = new Verdict(Verdict.VerdictType.RTE, "no interactor");
            } else {
                verdict = interactor.interact(test.input, test.output, runner);
                if (verdict == null) {
                    verdict = Verdict.UNDECIDED;
                }
            }
        } catch (SolutionRunner.RunDidNotEnd e) {
            // the next run was asked for, and the one before it makes nothing of the end of its input
            verdict = new Verdict(Verdict.VerdictType.RTE, e.getMessage());
        } catch (Throwable e) {
            Throwable asked = runner.checkerFailure(e);
            if (asked != null) {
                // the checker of the task, asked by the interactor, failed: as where it is asked by the tester
                runner.interactorGone();
                System.out.println(bad("The checker failed:"));
                asked.printStackTrace(System.out);
                verdict = new Verdict(Verdict.VerdictType.RTE, "checker: " + asked.getClass().getSimpleName());
            } else {
                // Usually the consequence of the solution having crashed, which is then what gets reported:
                // a solution that had failed by now is a runtime error, and one that fails from here on was
                // cut off by an interactor that is gone, which decides it at this point and not while the
                // stack trace is printed.
                Throwable failed = runner.interactorGone();
                if (failed == null) {
                    System.out.println(bad("The interactor failed:"));
                    e.printStackTrace(System.out);
                }
                // An interactor that could not make sense of what the solution printed, as a rule: it is the
                // solution that is wrong, as with an interactor that is a program and ends with an error. Not
                // where it is the machine that gave out, or the test that was interrupted: that says nothing
                // of the solution.
                boolean itself = true;
                int depth = 0;
                for (Throwable cause = e; cause != null && depth < 100; cause = cause.getCause(), depth++) {
                    // (also where the interactor has it in a failure of its own)
                    // (nor where it could not read or write what it needs: the files of a program of the setters, say)
                    itself &= !(cause instanceof VirtualMachineError) && !(cause instanceof InterruptedException)
                            && !(cause instanceof java.io.IOException) && !(cause instanceof java.io.UncheckedIOException);
                }
                verdict = new Verdict(itself ? Verdict.VerdictType.WA : Verdict.VerdictType.RTE, "interactor: " + e.getClass().getSimpleName());
            }
        }
        runner.shutdown();
        time = System.currentTimeMillis() - time;
        Throwable failure = runner.failure();
        if (failure != null) {
            System.out.println(bad("Exception thrown:"));
            failure.printStackTrace(System.out);
            // once the solution was started again, which run it was
            verdict = new Verdict(Verdict.VerdictType.RTE, (runner.runs() > 1 ? "run " + runner.failedRun() + ": " : "")
                    + failure.getClass().getSimpleName());
        }
        lastOutput = unified(runner.output());
        verdicts.add(verdict);
        maximalTime = Math.max(time, maximalTime);
        System.out.print(label("Verdict: "));
        System.out.print(colored(verdict));
        System.out.printf(" in %.3f s.\n", time / 1000.);
        if (verdict.type != Verdict.VerdictType.OK && verdict.type != Verdict.VerdictType.UNDECIDED) {
            ok = false;
        }
    }

    private static void runClassicTask(List<Verdict> verdicts, Task task, Class readerClass, Class writerClass, Class taskClass, Class checkerClass, TestType testType, boolean truncate, Test test) throws InstantiationException, IllegalAccessException, InvocationTargetException, NoSuchMethodException {
        Method streams = streamRun(taskClass);
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        StringWriter writer = new StringWriter(test.output == null ? 16 : test.output.length());
        Object in = streams != null ? null
                : readerClass.getConstructor(InputStream.class).newInstance(new StringInputStream(test.input));
        Object out = streams != null ? null : writerClass.getConstructor(Writer.class).newInstance(writer);
        System.out.println(label("Input:"));
        print(test.input, truncate);
        System.out.println(label("Expected output:"));
        print(test.output, truncate);
        System.out.println(label("Execution result:"));
        long time = System.currentTimeMillis();
        try {
            if (streams != null) {
                streams.invoke(taskClass.getConstructor().newInstance(),
                        new java.io.ByteArrayInputStream(test.input.getBytes(java.nio.charset.StandardCharsets.UTF_8)), bytes);
            } else {
                run(in, out, taskClass, readerClass, writerClass, testType);
                flush(out);
            }
            time = System.currentTimeMillis() - time;
            maximalTime = Math.max(time, maximalTime);
            String result = streams != null ? new String(bytes.toByteArray(), java.nio.charset.StandardCharsets.UTF_8)
                    : writer.getBuffer().toString();
            lastOutput = unified(result);
            print(result, truncate);
            System.out.print(label("Verdict: "));
            Verdict checkResult = check(checkerClass, test.input, test.output, result, task.checkerParameters);
            verdicts.add(checkResult);
            System.out.print(colored(checkResult));
            System.out.printf(" in %.3f s.\n", time / 1000.);
            if (checkResult.type != Verdict.VerdictType.OK && checkResult.type != Verdict.VerdictType.UNDECIDED) {
                ok = false;
            }
        } catch (Throwable e) {
            if (e instanceof InvocationTargetException) {
                e = e.getCause();
            }
            System.out.println(bad("Exception thrown:"));
            e.printStackTrace(System.out);
            verdicts.add(new Verdict(Verdict.VerdictType.RTE, e.getClass().getSimpleName()));
            ok = false;
        }
    }

    /**
     * Runs the solution on tests from the task's generator until one fails, then stores that test in the
     * task file so that it is run with the other tests from now on.
     */
    private static boolean stress(Task task, File taskFile, Class readerClass, Class writerClass, Class taskClass,
                                  Class checkerClass, Class interactorClass) throws IOException,
            ClassNotFoundException, NoSuchMethodException, InstantiationException, IllegalAccessException,
            InvocationTargetException {
        if (task.generator == null || task.generator.isEmpty()) {
            System.out.println(bad("The task has no test generator"));
            return false;
        }
        Class generatorClass = Class.forName(task.generator);
        Object generator = generatorClass.getConstructor().newInstance();
        Method generate = generator instanceof TestGenerator ? null : generatorClass.getMethod("generate", int.class);
        String name = "Stress test";
        serviceMessage("testStarted", "name", name, "captureStandardOutput", "true");
        PrintStream console = System.out;
        long start = System.currentTimeMillis();
        long lastReport = start;
        for (int iteration = 0; ; iteration++) {
            Test generated;
            try {
                generated = generate == null ? ((TestGenerator) generator).generate(iteration)
                        : (Test) generate.invoke(generator, iteration);
            } catch (Throwable e) {
                if (e instanceof InvocationTargetException) {
                    e = e.getCause();
                }
                console.println(bad("The generator failed on iteration " + iteration + ":"));
                e.printStackTrace(console);
                serviceMessage("testFailed", "name", name, "message", "The generator failed");
                serviceMessage("testFinished", "name", name);
                return false;
            }
            // a test kept by stress testing is named _1, _2, ...: apart from the numbered tests of the task
            List<String> taken = new ArrayList<String>();
            for (Test existing : task.tests) {
                if (existing.name != null) {
                    taken.add(existing.name);
                }
            }
            Test test = new Test(generated.input, generated.output, task.tests.length, true,
                    TaskFiles.hasOwnDirectory(taskFile) ? TaskFiles.freeName(taken, "_") : null);
            List<Verdict> verdicts = new ArrayList<Verdict>();
            ByteArrayOutputStream details = new ByteArrayOutputStream();
            PrintStream captured = new PrintStream(details, true);
            lastOutput = null;
            System.setOut(captured);
            try {
                if (task.interactive) {
                    runInteractiveTask(verdicts, task, readerClass, writerClass, taskClass, interactorClass,
                            checkerClass, taskFile, test, false);
                } else {
                    runClassicTask(verdicts, task, readerClass, writerClass, taskClass, checkerClass, task.testType,
                            false, test);
                }
            } finally {
                captured.flush();
                System.setOut(console);
            }
            Verdict verdict = verdicts.get(verdicts.size() - 1);
            if (verdict.type != Verdict.VerdictType.OK && verdict.type != Verdict.VerdictType.UNDECIDED) {
                console.println(label("Failed on iteration " + iteration + ":"));
                console.write(details.toByteArray());
                console.flush();
                Test[] tests = Arrays.copyOf(task.tests, task.tests.length + 1);
                tests[task.tests.length] = test;
                TaskFiles.save(taskFile, task.setTests(tests));
                console.println(label("Added to the task as test #" + test.displayName()));
                if (lastOutput != null && test.output != null) {
                    serviceMessage("testFailed", "name", name, "message", verdict.toString(),
                            "type", "comparisonFailure", "expected", test.output, "actual", lastOutput);
                } else {
                    serviceMessage("testFailed", "name", name, "message", verdict.toString());
                }
                serviceMessage("testFinished", "name", name);
                return false;
            }
            long now = System.currentTimeMillis();
            if (now - lastReport >= 1000) {
                lastReport = now;
                console.println((iteration + 1) + " tests passed in " + (now - start) / 1000 + " s.");
            }
        }
    }

    /**
     * The run method of a task that makes its input and output itself, run(InputStream, OutputStream):
     * such a task is given the streams, and what it reads with and prints with is its own business.
     */
    private static Method streamRun(Class taskClass) {
        try {
            return taskClass.getMethod("run", InputStream.class, OutputStream.class);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private static void flush(Object out) {
        try {
            out.getClass().getMethod("flush").invoke(out);
        } catch (ReflectiveOperationException ignored) {
            // a writer without flush() is expected not to buffer
        }
    }

    private static void print(String s, boolean truncate) {
        if (s == null) {
            s = "Not provided";
        }
        if (truncate && s.length() > 2000) {
            s = s.substring(0, 1500) + "..." + s.substring(s.length() - 100);
        }
        System.out.println(s);
    }

    private static Verdict check(Class checkerClass, String input, String expectedOutput,
                                 String actualOutput, String checkerParameters)
            throws NoSuchMethodException, InvocationTargetException, IllegalAccessException, InstantiationException {
        Method check = checkerClass.getMethod("check", String.class, String.class, String.class);
        Checker checker = (Checker) checkerClass.getConstructor(String.class).newInstance(checkerParameters);
        return checker.check(input, expectedOutput, actualOutput);
    }

    private static void run(Object in, Object out, Class taskClass, Class readerClass, Class writerClass,
                            TestType testType)
            throws NoSuchMethodException, InvocationTargetException, IllegalAccessException, InstantiationException {
        Object solver = taskClass.getConstructor().newInstance();
        // a task with a run method decides itself how the input is split into test cases; the test type
        // of the task matters only for tasks from before that
        try {
            taskClass.getMethod("run", readerClass, writerClass).invoke(solver, in, out);
            return;
        } catch (NoSuchMethodException ignored) {
        }
        Method solve = taskClass.getMethod("solve", int.class, readerClass, writerClass);
        if (testType == TestType.SINGLE) {
            solve.invoke(solver, 1, in, out);
            return;
        }
        if (testType == TestType.MULTI_EOF) {
            try {
                int testIndex = 1;
                //noinspection InfiniteLoopStatement
                while (true)
                    solve.invoke(solver, testIndex++, in, out);
            } catch (InvocationTargetException e) {
                // readers signal the end of input in different ways
                if (e.getCause() instanceof UnknownError || e.getCause() instanceof NoSuchElementException) {
                    return;
                }
                throw e;
            }
        }
        if (testType == TestType.MULTI_NUMBER) {
            Method read = readerClass.getMethod("next");
            String testCount = (String) read.invoke(in);
            int count = Integer.parseInt(testCount);
            for (int i = 0; i < count; i++)
                solve.invoke(solver, i + 1, in, out);
        }
    }
}
