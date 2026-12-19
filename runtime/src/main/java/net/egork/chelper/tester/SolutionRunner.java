package net.egork.chelper.tester;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.StringTokenizer;

/**
 * Runs the solution for an {@link Interactor}. Each {@link #run()} starts the solution in its own thread
 * and returns the two ends the interactor talks through; the dialogue is echoed to the console, lines
 * going to the solution marked with "&lt; " and lines coming from it with "&gt; ".
 *
 * <p>Besides the plain {@link #run()} there are complete interactions: {@link #stdin()},
 * {@link #runTwice} and {@link #externalInteractor} for a program of the problem setters, which is what
 * {@link ExternalInteractor} runs. {@link #external} and {@link #externalTool} are the older calls for such
 * programs, kept for the interactors written with them.
 */
public final class SolutionRunner {
    /** How the tester starts the solution on a pair of streams. */
    public interface Solution {
        void run(InputStream input, OutputStream output) throws Throwable;
    }

    /** The checker of the task. */
    public interface OutputChecker {
        Verdict check(String input, String expected, String output) throws Exception;
    }

    /**
     * What {@link #run()} throws when the run before the one asked for was given the end of its input and
     * did not end: the test is over, and the tester says so, "run N of the solution did not end".
     */
    public static final class RunDidNotEnd extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        /** The run that did not end, counted from 1. */
        public final int run;

        RunDidNotEnd(int run) {
            super(didNotEnd(run));
            this.run = run;
        }
    }

    static String didNotEnd(int run) {
        return "run " + run + " of the solution did not end";
    }

    /** A running solution, seen from the interactor. */
    public static final class Interaction {
        /** What the solution prints; ends when the solution finishes. */
        public final InputStream fromSolution;
        /** What the solution reads; close it to give the solution the end of input. */
        public final OutputStream toSolution;

        Interaction(InputStream fromSolution, OutputStream toSolution) {
            this.fromSolution = fromSolution;
            this.toSolution = toSolution;
        }
    }

    /** How long the copying threads get to finish once the external program has exited, ms. */
    static final long PUMP_TIMEOUT = 2000;
    /**
     * How long a run that was given the end of its input, the next one being asked for, has to end, ms. The
     * tester knows no time limit of the task, so this is long: it stands for "this run is never going to
     * end". The system property chelper.tester.runEnd sets another; it is read once.
     */
    static final long RUN_END_TIMEOUT = Math.max(1, Long.getLong("chelper.tester.runEnd", 30000));
    private static final String BRIDGE_FILE = ".tester_bridge.py";
    /** What a testing tool is given as the solution: a script that passes everything on to this process. */
    static final String BRIDGE = "import os, socket, sys, threading\n" +
            "s = socket.create_connection((\"127.0.0.1\", int(sys.argv[1])))\n" +
            "def up():\n" +
            "    try:\n" +
            "        while True:\n" +
            "            d = os.read(0, 65536)\n" +
            "            if not d:\n" +
            "                break\n" +
            "            s.sendall(d)\n" +
            "    except Exception:\n" +
            "        pass\n" +
            "    try:\n" +
            "        s.shutdown(socket.SHUT_WR)\n" +
            "    except Exception:\n" +
            "        pass\n" +
            "threading.Thread(target=up, daemon=True).start()\n" +
            "while True:\n" +
            "    d = s.recv(65536)\n" +
            "    if not d:\n" +
            "        break\n" +
            "    os.write(1, d)\n";

    private final Solution solution;
    private final OutputChecker checker;
    private final File taskDirectory;
    final PrintStream log;
    private final int[] echoLeft;

    private Thread thread;
    private Pipe toSolution;
    /** What the running solution prints to. */
    private Pipe fromSolution;
    private volatile Throwable failure;
    /** When the solution threw, as System.nanoTime has it. */
    private volatile long failedAt;
    private volatile int failedRun;
    private volatile int runs;
    /** The run that was given up on, having not ended: what it does from then on belongs to no test. */
    private volatile int abandoned;
    private volatile boolean interactorDone;
    /** Held where a failure of the solution is taken down, and where the interactor is said to be gone. */
    private final Object failing = new Object();
    /** In a thread that runs the solution: the number of its run. */
    private final ThreadLocal<Integer> running = new ThreadLocal<Integer>();
    private volatile boolean settled;
    private volatile String output;
    private volatile String externalCommand;

    /**
     * @param echoLimit how many characters of the dialogue to show; 0 shows nothing
     */
    public SolutionRunner(Solution solution, OutputChecker checker, File taskDirectory, PrintStream log,
                          int echoLimit) {
        this.solution = solution;
        this.checker = checker;
        this.taskDirectory = taskDirectory;
        this.log = log;
        this.echoLeft = new int[]{echoLimit};
    }

    /** Where the files of the task are; external interactors are looked for and run here. */
    public File taskDirectory() {
        return taskDirectory;
    }

    /**
     * Starts the solution. If it is running already, that run is given the end of input and waited for
     * first; the dialogue then shows a line "--- run 2 ---" where the next run starts.
     *
     * @throws RunDidNotEnd if the run before has not ended {@link #RUN_END_TIMEOUT} after the end of its
     *                      input: let it through, the tester makes the verdict of it
     */
    public synchronized Interaction run() {
        if (!join(RUN_END_TIMEOUT)) {
            // it is not waited for any more, and is told so as far as a thread can be told
            int stuck = runs;
            abandoned = stuck;
            thread.interrupt();
            // nobody reads what it prints from now on: it is dropped, not kept
            fromSolution.abandon();
            thread = null;
            toSolution = null;
            fromSolution = null;
            throw new RunDidNotEnd(stuck);
        }
        final int number = ++runs;
        if (number > 1) {
            synchronized (echoLeft) {
                if (echoLeft[0] > 0) {
                    log.println("--- run " + number + " ---");
                    log.flush();
                }
            }
        }
        final Pipe to = new Pipe("< ");
        final Pipe from = new Pipe("> ");
        toSolution = to;
        fromSolution = from;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                running.set(number);
                try {
                    solution.run(to.input, from.output);
                } catch (Throwable e) {
                    // an exception after the interactor gave its verdict is the solution being cut off, and
                    // so is one of a run that was given up on
                    synchronized (failing) {
                        if (!interactorDone && failure == null && number != abandoned) {
                            failedRun = number;
                            failedAt = System.nanoTime();
                            failure = e;
                        }
                        failing.notifyAll();
                    }
                } finally {
                    synchronized (failing) {
                        // (an interactor that waits for the last word of this run has it)
                        failing.notifyAll();
                    }
                    from.close();
                    to.abandon();
                }
            }
        }, "Solution");
        thread.setDaemon(true);
        thread.start();
        return new Interaction(from.input, to.output);
    }

    /** Gives the running solution the end of input and waits until it finishes, however long that takes. */
    public synchronized void join() {
        join(-1);
    }

    /**
     * Gives the running solution the end of input and waits for it to finish, for so many milliseconds or,
     * if that is negative, without end. Returns false if the time has passed and the solution is still
     * running; true also when the waiting was interrupted, which is left to whoever interrupted.
     */
    private synchronized boolean join(long timeout) {
        if (thread == null) {
            return true;
        }
        toSolution.close();
        long deadline = System.nanoTime() + Math.max(timeout, 0) * 1000000;
        while (thread.isAlive()) {
            long left = timeout < 0 ? 0 : (deadline - System.nanoTime()) / 1000000;
            if (timeout >= 0 && left <= 0) {
                return false;
            }
            try {
                // 0 is "for ever" to a thread
                thread.join(left);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return true;
            }
        }
        return true;
    }

    public synchronized boolean isFinished() {
        return thread == null || !thread.isAlive();
    }

    /**
     * Whether a run of the solution has thrown: there is no next run after it. An interactor that runs the
     * solution several times returns when it sees this, and the tester says what was thrown.
     */
    public boolean failed() {
        return failure != null;
    }

    /** What the checker of the task failed with, each time the interactor asked it and it did. */
    private final java.util.List<Throwable> checkerFailures = new java.util.concurrent.CopyOnWriteArrayList<Throwable>();

    /** The checker of the task applied to an output. What the checker throws is thrown as it is. */
    public Verdict check(String input, String expected, String output) throws Exception {
        this.output = output;
        try {
            return checker.check(input, expected, output);
        } catch (Throwable e) {
            // a checker that fails, with whatever, is not an interactor that makes nothing of the solution: the tester tells them apart
            checkerFailures.add(e);
            throw e;
        }
    }

    /**
     * What the checker of the task failed with, if what the interactor has thrown is that, or came of it;
     * null if the interactor failed by itself.
     */
    Throwable checkerFailure(Throwable thrown) {
        int depth = 0;
        for (Throwable cause = thrown; cause != null && depth < 100; cause = cause.getCause(), depth++) {
            for (Throwable failed : checkerFailures) {
                if (cause == failed) {
                    return failed;
                }
            }
        }
        return null;
    }

    /**
     * You are the interactor: lines typed in the console go to the solution, "@@@" ends the
     * interaction, as do the end of the solution and of the console input.
     */
    public Verdict stdin() throws IOException, InterruptedException {
        Interaction interaction = run();
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        while (!isFinished()) {
            if (System.in.available() == 0) {
                Thread.sleep(10);
                continue;
            }
            int c = System.in.read();
            if (c == -1) {
                break;
            }
            if (c != '\n') {
                line.write(c);
                continue;
            }
            String text = line.toString("UTF-8").replace("\r", "");
            line.reset();
            if ("@@@".equals(text.trim())) {
                break;
            }
            interaction.toSolution.write((text + "\n").getBytes(StandardCharsets.UTF_8));
            interaction.toSolution.flush();
        }
        return Verdict.UNDECIDED;
    }

    /**
     * A "run twice" task: the solution is run on "first" followed by the test, then on "second" followed
     * by what the first run printed, and the output of the second run goes to the checker of the task.
     * A first line "first" in the test, as statements show it, is not repeated.
     *
     * @param multiNumber the test starts with the number of test cases, which the second run needs too
     */
    public Verdict runTwice(String input, String expected, boolean multiNumber) throws Exception {
        String test = firstRunTest(input);
        String first = exchange("first\n" + test);
        if (failure != null) {
            return new Verdict(Verdict.VerdictType.RTE, "first run");
        }
        String header = "second\n";
        if (multiNumber) {
            // the first token of the test; a test with nothing in it has none, and none is sent
            StringTokenizer tokens = new StringTokenizer(test, " \t\n\r\f");
            if (tokens.hasMoreTokens()) {
                header += tokens.nextToken() + "\n";
            }
        }
        String second = exchange(header + first);
        if (failure != null) {
            return new Verdict(Verdict.VerdictType.RTE, "second run");
        }
        return check(test, expected, second);
    }

    /**
     * The test as the first run of a run twice task reads it, the way the templates of all the languages
     * take it: its lines, split at "\n" only, each without the "\r" it may end with and followed by "\n" (a
     * last line that has no line end gets one, and a test with nothing in it has no line); a first line
     * that is "first" once the spaces, tabs, "\r", form feeds and vertical tabs around it are removed is left out.
     */
    static String firstRunTest(String input) {
        StringBuilder test = new StringBuilder();
        String[] pieces = input.split("\n", -1);
        for (int i = 0; i < pieces.length; i++) {
            if (i + 1 == pieces.length && pieces[i].isEmpty()) {
                // what follows the last line end is no line
                break;
            }
            String line = pieces[i].endsWith("\r") ? pieces[i].substring(0, pieces[i].length() - 1) : pieces[i];
            if (i > 0 || !line.replaceAll("^[ \\t\\r\\f\\x0B]+|[ \\t\\r\\f\\x0B]+$", "").equals("first")) {
                test.append(line).append('\n');
            }
        }
        return test.toString();
    }

    /** Runs the solution on the given input and returns everything it prints. */
    public String exchange(String input) throws IOException {
        Interaction interaction = run();
        interaction.toSolution.write(input.getBytes(StandardCharsets.UTF_8));
        interaction.toSolution.close();
        return new String(readAll(interaction.fromSolution), StandardCharsets.UTF_8);
    }

    /**
     * The command line the task has for a program of the problem setters ("External" in the dialog of the
     * task), or null.
     */
    public String externalCommand() {
        return externalCommand;
    }

    /**
     * Runs the solution against a program of the problem setters, the way the testers of the other
     * languages do. The command line is split as a shell splits it and run in the directory of the task (a
     * program named with a path is looked for there, a bare name on the PATH) with PYTHONUNBUFFERED=1.
     * "{input}", "{output}" and "{answer}" in it become the test, a file the program may write to and the
     * answer of the test.
     *
     * <p>Without "{solution}" it is an interactor: its standard input is what the solution prints, its
     * standard output what the solution reads, and when the command names none of the three files they are
     * appended, as testlib has it. Exit code 0 accepts; anything else is a wrong answer with what it wrote
     * to the standard error as the reason. It has the solution ended and started anew by printing the line
     * "##chelper next": it is then sent the rest of what that run printed and the line "##chelper end".
     *
     * <p>With "{solution}" it is a testing tool that starts the solution itself (Kattis, Code Jam): that
     * becomes the command of a small python script which passes everything on to the solution, so python
     * has to be installed. The test is the standard input of the tool, what it prints is shown, and exit
     * code 0 accepts.
     */
    public Verdict externalInteractor(String commandLine, String input, String expected) throws IOException,
            InterruptedException {
        return ExternalProgram.run(this, commandLine, input, expected);
    }

    /**
     * Runs the solution against an interactor program of the problem setters. The test is written to
     * {@code inputFile}; the program is started in the task directory (a command such as "./interactor"
     * is looked for there, a bare name on the PATH) with its standard input and output connected to the
     * solution. Its exit status is the verdict, as testlib does it: 0 is accepted, anything else is a
     * wrong answer with its standard error as the message.
     */
    public Verdict external(List<String> command, String inputFile, String input) throws IOException,
            InterruptedException {
        if (command.isEmpty()) {
            return new Verdict(Verdict.VerdictType.RTE, "external interactor: empty command line");
        }
        writeTest(inputFile, input);
        final Process process;
        try {
            process = new ProcessBuilder(resolve(command)).directory(taskDirectory).start();
        } catch (IOException e) {
            return new Verdict(Verdict.VerdictType.RTE, "external interactor: cannot start " + command.get(0)
                    + ": " + e.getMessage());
        }
        try {
            Interaction interaction = run();
            Collector errors = new Collector(process.getErrorStream());
            Thread toInteractor = pump(interaction.fromSolution, process.getOutputStream());
            // when the interactor stops talking the solution gets the end of input
            Thread toSolution = pump(process.getInputStream(), interaction.toSolution);
            // The interactor decides: its exit is the verdict, whatever the solution is still doing.
            int status = process.waitFor();
            toSolution.join(PUMP_TIMEOUT);
            interaction.toSolution.close();
            toInteractor.join(PUMP_TIMEOUT);
            return verdict("interactor", status, "", errors.text());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    /**
     * Runs the solution under a testing tool of the Code Jam / Kattis kind, a script that starts the
     * solution itself ("python3 testing_tool.py -f input.txt program"). Put "{solution}" where the tool
     * expects the program (it is appended when absent). The test is written to {@code inputFile}, which
     * is also the standard input of the tool. In place of the program the tool gets a small python script
     * that relays everything to the real solution, so python has to be installed. The verdict is the
     * exit status of the tool; a python traceback also counts as a failure.
     */
    public Verdict externalTool(List<String> command, String inputFile, String input) throws IOException,
            InterruptedException {
        if (command.isEmpty()) {
            return new Verdict(Verdict.VerdictType.RTE, "testing tool: empty command line");
        }
        File test = writeTest(inputFile, input);
        File bridge = new File(taskDirectory, BRIDGE_FILE);
        Files.write(bridge.toPath(), BRIDGE.getBytes(StandardCharsets.UTF_8));
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
            List<String> relay = Arrays.asList(windows ? "python" : "python3", BRIDGE_FILE,
                    Integer.toString(server.getLocalPort()));
            List<String> arguments = new ArrayList<String>();
            boolean placed = false;
            for (String argument : resolve(command)) {
                if ("{solution}".equals(argument)) {
                    arguments.addAll(relay);
                    placed = true;
                } else {
                    arguments.add(argument);
                }
            }
            if (!placed) {
                arguments.addAll(relay);
            }
            final Process process;
            try {
                process = new ProcessBuilder(arguments).directory(taskDirectory)
                        .redirectInput(ProcessBuilder.Redirect.from(test)).start();
            } catch (IOException e) {
                return new Verdict(Verdict.VerdictType.RTE, "testing tool: cannot start " + command.get(0) + ": "
                        + e.getMessage());
            }
            Collector toolOutput = new Collector(process.getInputStream());
            Collector toolErrors = new Collector(process.getErrorStream());
            // wait for the relay to call back, unless the tool dies first
            Socket socket = null;
            try {
                server.setSoTimeout(20);
            } catch (IOException e) {
                process.destroyForcibly();
                throw e;
            }
            while (socket == null) {
                if (Thread.interrupted()) {
                    process.destroyForcibly();
                    throw new InterruptedException();
                }
                try {
                    socket = server.accept();
                } catch (IOException failed) {
                    if (!(failed instanceof SocketTimeoutException)) {
                        process.destroyForcibly();
                        throw failed;
                    }
                    if (!process.isAlive()) {
                        Verdict early = verdict("testing tool (before running the solution)", process.exitValue(),
                                toolOutput.text(), toolErrors.text());
                        return early.type != Verdict.VerdictType.OK ? early : new Verdict(Verdict.VerdictType.WA,
                                "testing tool exited without running the solution");
                    }
                }
            }
            try {
                Interaction interaction = run();
                Thread toTool = pump(interaction.fromSolution, new SocketOutput(socket));
                Thread toSolution = pump(socket.getInputStream(), interaction.toSolution);
                // The tool decides: it exits once its "solution", the relay, is done or it has seen enough.
                int status = process.waitFor();
                toSolution.join(PUMP_TIMEOUT);
                interaction.toSolution.close();
                toTool.join(PUMP_TIMEOUT);
                // the relay holds the tool's streams open until its socket goes
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
                return verdict("testing tool", status, toolOutput.text(), toolErrors.text());
            } finally {
                try {
                    socket.close();
                } catch (IOException ignored) {
                }
                if (process.isAlive()) {
                    process.destroyForcibly();
                }
            }
        } finally {
            bridge.delete();
        }
    }

    // ---- for the tester ----

    void setExternalCommand(String externalCommand) {
        this.externalCommand = externalCommand;
    }

    /** How many times the solution was started. */
    int runs() {
        return runs;
    }

    /** The run of the solution that threw, counted from 1. */
    int failedRun() {
        return failedRun;
    }

    /**
     * The verdict of the interactor stands, whatever the solution has done or does from now on: a program
     * of the setters that rejects knows best, and a solution it stopped talking to may well fail after.
     */
    void settle() {
        interactorDone = true;
        settled = true;
    }

    /**
     * The solution says that it has failed, before it hands on what it had still to print: an interactor
     * that makes nothing of that, and fails for it, comes after the failure of the solution then, which is
     * what the test is told. Said by the thread the solution runs in.
     */
    public void solutionFailed(Throwable e) {
        Integer number = running.get();
        if (number == null) {
            return;
        }
        synchronized (failing) {
            if (!interactorDone && failure == null && number != abandoned) {
                failedRun = number;
                failedAt = System.nanoTime();
                failure = e;
            }
            failing.notifyAll();
        }
    }

    /** For how long, in milliseconds, a solution that is still running is given to say that it has failed, once the interactor has. */
    private static final long LAST_WORD = 50;

    /**
     * The interactor has ended, with an error: what the solution fails with from now on is its being cut
     * off, and not a failure of its own. One it had failed with before stays, and is what this gives: the
     * two are one step, so that a solution that fails right now is either the one or the other.
     */
    Throwable interactorGone() {
        Thread solution;
        synchronized (this) {
            solution = thread;
        }
        synchronized (failing) {
            // A solution that printed its last words and is failing this very moment, in what it does as it
            // gives up, say, has failed first: it is given a moment to say so. One that waits for the
            // interactor says nothing in it, and one that has ended has said what it had to.
            long until = System.nanoTime() + LAST_WORD * 1000000;
            while (!interactorDone && failure == null && solution != null && solution.isAlive()) {
                long left = (until - System.nanoTime()) / 1000000;
                if (left <= 0) {
                    break;
                }
                try {
                    failing.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            interactorDone = true;
            return failure;
        }
    }

    /** Ends the test: the solution gets the end of input and a little time to finish. */
    void shutdown() {
        interactorDone = true;
        Thread running;
        Pipe printed;
        synchronized (this) {
            running = thread;
            printed = fromSolution;
            if (toSolution != null) {
                toSolution.close();
            }
        }
        if (running != null) {
            try {
                running.join(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (running.isAlive()) {
                running.interrupt();
                // it is given up on: what it goes on printing is dropped
                if (printed != null) {
                    printed.abandon();
                }
            }
        }
    }

    /** What the solution threw while the interactor was still at work, if anything. */
    Throwable failure() {
        return settled ? null : failure;
    }

    /** What the solution threw, whoever has the last word. */
    Throwable thrown() {
        return failure;
    }

    /** When it threw that, as System.nanoTime has it. */
    long thrownAt() {
        return failedAt;
    }

    /** The output that went to the checker, when the interaction ends with one. */
    String output() {
        return output;
    }

    // ---- plumbing ----

    private File writeTest(String inputFile, String input) throws IOException {
        File file = new File(taskDirectory, inputFile);
        Files.write(file.toPath(), input.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    /** "./interactor" and "bin/interactor" live in the task directory; a bare name is left to the PATH. */
    private List<String> resolve(List<String> command) {
        List<String> result = new ArrayList<String>(command);
        String program = result.get(0);
        if ((program.contains("/") || program.contains("\\")) && !new File(program).isAbsolute()) {
            result.set(0, new File(taskDirectory, program).getPath());
        }
        return result;
    }

    private Verdict verdict(String what, int status, String stdout, String stderr) {
        stderr = stderr.trim();
        stdout = stdout.trim();
        // some tools catch their own assertion failures, print the traceback and still exit with 0
        boolean crashed = stderr.contains("Traceback (most recent call last)");
        if (status == 0 && !crashed) {
            if (!stderr.isEmpty()) {
                log.println(what + ": " + stderr);
            }
            if (!stdout.isEmpty()) {
                log.println(what + ": " + stdout.substring(stdout.lastIndexOf('\n') + 1));
            }
            return Verdict.OK;
        }
        StringBuilder message = new StringBuilder(crashed ? what + " failed (python traceback), exit status " + status
                : what + " exited with status " + status);
        for (String text : new String[]{stderr, stdout}) {
            if (!text.isEmpty()) {
                // the tail is where tools print the verdict
                String[] lines = text.split("\n");
                message.append(":");
                for (int i = Math.max(0, lines.length - 12); i < lines.length; i++) {
                    message.append("\n").append(lines[i]);
                }
            }
        }
        return new Verdict(Verdict.VerdictType.WA, message.toString());
    }

    private static byte[] readAll(InputStream stream) throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = stream.read(buffer)) != -1) {
            result.write(buffer, 0, read);
        }
        return result.toByteArray();
    }

    /** Copies as the data arrives, flushing every time, until the source ends or the target is gone. */
    private static void copy(InputStream from, OutputStream to) throws IOException {
        byte[] buffer = new byte[8192];
        int read;
        while ((read = from.read(buffer)) != -1) {
            try {
                to.write(buffer, 0, read);
                to.flush();
            } catch (IOException e) {
                break;
            }
        }
    }

    /** Copies in the background and closes the target at the end. */
    static Thread pump(final InputStream from, final OutputStream to) {
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    copy(from, to);
                } catch (IOException ignored) {
                }
                try {
                    to.close();
                } catch (IOException ignored) {
                }
            }
        }, "Solution to interactor");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    /** The sending half of a socket: closing it ends the output but leaves the socket open for reading. */
    static final class SocketOutput extends OutputStream {
        private final Socket socket;
        private final OutputStream stream;

        SocketOutput(Socket socket) throws IOException {
            this.socket = socket;
            this.stream = socket.getOutputStream();
        }

        @Override
        public void write(int b) throws IOException {
            stream.write(b);
        }

        @Override
        public void write(byte[] buffer, int from, int length) throws IOException {
            stream.write(buffer, from, length);
        }

        @Override
        public void flush() throws IOException {
            stream.flush();
        }

        @Override
        public void close() throws IOException {
            // the relay exits on the end of input, which lets a tool waiting for it finish
            socket.shutdownOutput();
        }
    }

    static final class Collector {
        private final ByteArrayOutputStream data = new ByteArrayOutputStream();
        private final Thread thread;

        Collector(final InputStream source) {
            thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        byte[] buffer = new byte[8192];
                        int read;
                        while ((read = source.read(buffer)) != -1) {
                            synchronized (data) {
                                data.write(buffer, 0, read);
                            }
                        }
                    } catch (IOException ignored) {
                    }
                }
            }, "Collector");
            thread.setDaemon(true);
            thread.start();
        }

        /** What was collected; if whoever writes it never closes it, what there is after a short wait. */
        String text() throws InterruptedException {
            thread.join(PUMP_TIMEOUT);
            synchronized (data) {
                return new String(data.toByteArray(), StandardCharsets.UTF_8);
            }
        }
    }

    /**
     * An unbounded in-memory pipe. Whole lines passing through are echoed to the console with a prefix.
     */
    private final class Pipe {
        private final String prefix;
        private final ArrayDeque<byte[]> chunks = new ArrayDeque<byte[]>();
        private final ByteArrayOutputStream echo = new ByteArrayOutputStream();
        private int offset;
        private boolean closed;
        private boolean abandoned;

        Pipe(String prefix) {
            this.prefix = prefix;
        }

        /** No more data will come: readers get the end of the stream after what is there. */
        synchronized void close() {
            if (!closed) {
                closed = true;
                flushEcho(true);
                notifyAll();
            }
        }

        /** Nobody reads any more: what is written from now on is dropped. */
        synchronized void abandon() {
            abandoned = true;
            chunks.clear();
            close();
        }

        private void flushEcho(boolean all) {
            byte[] bytes = echo.toByteArray();
            int end = bytes.length;
            if (!all) {
                while (end > 0 && bytes[end - 1] != '\n') {
                    end--;
                }
            }
            if (end == 0) {
                return;
            }
            if (interactorDone) {
                // whatever a solution that is still running prints now belongs to no test
                echo.reset();
                return;
            }
            echo.reset();
            echo.write(bytes, end, bytes.length - end);
            String text = new String(bytes, 0, end, StandardCharsets.UTF_8);
            if (text.endsWith("\n")) {
                text = text.substring(0, text.length() - 1);
            }
            synchronized (echoLeft) {
                for (String line : text.split("\n", -1)) {
                    if (echoLeft[0] <= 0) {
                        return;
                    }
                    echoLeft[0] -= line.length() + 1;
                    log.println(prefix + line.replace("\r", ""));
                    if (echoLeft[0] <= 0) {
                        log.println("...");
                    }
                }
                log.flush();
            }
        }

        final InputStream input = new InputStream() {
            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) == -1 ? -1 : one[0] & 0xff;
            }

            @Override
            public int read(byte[] buffer, int from, int length) throws IOException {
                if (length == 0) {
                    return 0;
                }
                synchronized (Pipe.this) {
                    while (chunks.isEmpty()) {
                        if (closed) {
                            return -1;
                        }
                        try {
                            Pipe.this.wait();
                        } catch (InterruptedException e) {
                            throw new IOException("Interrupted while waiting for input");
                        }
                    }
                    byte[] chunk = chunks.peek();
                    int count = Math.min(length, chunk.length - offset);
                    System.arraycopy(chunk, offset, buffer, from, count);
                    offset += count;
                    if (offset == chunk.length) {
                        chunks.poll();
                        offset = 0;
                    }
                    return count;
                }
            }

            @Override
            public int available() {
                synchronized (Pipe.this) {
                    int total = -offset;
                    for (byte[] chunk : chunks) {
                        total += chunk.length;
                    }
                    return Math.max(total, 0);
                }
            }
        };

        final OutputStream output = new OutputStream() {
            @Override
            public void write(int b) {
                write(new byte[]{(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] buffer, int from, int length) {
                if (length == 0) {
                    return;
                }
                synchronized (Pipe.this) {
                    if (closed) {
                        return;
                    }
                    echo.write(buffer, from, length);
                    flushEcho(false);
                    if (!abandoned) {
                        chunks.add(Arrays.copyOfRange(buffer, from, from + length));
                        Pipe.this.notifyAll();
                    }
                }
            }

            @Override
            public void close() {
                Pipe.this.close();
            }
        };
    }
}
