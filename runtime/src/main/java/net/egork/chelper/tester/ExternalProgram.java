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
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A program of the problem setters run against the solution: what {@link SolutionRunner#externalInteractor}
 * does. It follows the contract the testers of the other languages follow (e2e/INTERACTION.md of the
 * plugin); the differences come from the solution being a thread of this process and not a program:
 * <ul>
 * <li>the tester knows no time limit, so no run is stopped for taking too long while it is talked to, and
 * where the contract waits for a time limit {@link #TIME_LIMIT} stands for it;</li>
 * <li>a run that "ends with an error" is one that threw;</li>
 * <li>a run that was given the end of its input, the next one being asked for, and has not ended
 * {@link SolutionRunner#RUN_END_TIMEOUT} later never will: the test fails with "run N of the solution did
 * not end", a RunTime Error, there being no Time Limit among the verdicts here;</li>
 * <li>a testing tool is given a small python script as the solution, which passes everything on to this
 * process, and the dialogue it has with the solution is shown;</li>
 * <li>a testing tool may run for {@link #TOOL_LIMIT}, which is the contract's "ten times the time limit and
 * ten seconds more" with {@link #TIME_LIMIT} for the time limit; one that has not ended by then is stopped,
 * and that is a wrong answer;</li>
 * <li>a testing tool that ends with 0 without ever having started the solution is a wrong answer here,
 * "the testing tool ended without running the solution", where the other testers, which do not see whether
 * the solution was started, accept: this is meant, a solution that was not run has not passed a test.</li>
 * </ul>
 * The waits are constants of the classes; each can be set with a system property, which is read once, when
 * the class is loaded: chelper.tester.timeLimit, chelper.tester.toolLimit and chelper.tester.runEnd, all in
 * milliseconds.
 */
final class ExternalProgram {
    static final String NEXT = "##chelper next";
    static final String END = "##chelper end";
    /**
     * What stands for the time limit of the task, ms: how long an interactor has to ask for the next run
     * after a run that ended by itself. The system property chelper.tester.timeLimit sets another.
     */
    static final long TIME_LIMIT = Math.max(1, Long.getLong("chelper.tester.timeLimit", 2000));
    /** How long an interactor that was given the end of its input may go on, ms: two time limits. */
    static final long PATIENCE = 2 * TIME_LIMIT;
    /**
     * How long a testing tool may run, ms: ten times the time limit and ten seconds more. The system
     * property chelper.tester.toolLimit sets another.
     */
    static final long TOOL_LIMIT = Math.max(1, Long.getLong("chelper.tester.toolLimit", 10 * TIME_LIMIT + 10000));
    private static final int REASON_LIMIT = 2000;
    private static final String[] FILES = {"{input}", "{output}", "{answer}"};
    private static final String SOLUTION = "{solution}";

    private ExternalProgram() {
    }

    static Verdict run(SolutionRunner runner, String commandLine, String input, String expected) throws IOException,
            InterruptedException {
        if (commandLine == null || commandLine.trim().isEmpty()) {
            return new Verdict(Verdict.VerdictType.WA, "the task has no command of an external interactor");
        }
        List<String> arguments;
        try {
            arguments = split(commandLine);
        } catch (IllegalArgumentException e) {
            return new Verdict(Verdict.VerdictType.WA, "externalInteractor of task.json is not a command: "
                    + e.getMessage());
        }
        // the files of the test, for the time of the test: outside the task, which is not to be littered
        File scratch = Files.createTempDirectory("chelper-interactor").toFile();
        try {
            Map<String, String> files = new LinkedHashMap<String, String>();
            String[] contents = {input == null ? "" : input, null, expected == null ? "" : expected};
            for (int i = 0; i < FILES.length; i++) {
                File file = new File(scratch, FILES[i].substring(1, FILES[i].length() - 1) + ".txt");
                if (contents[i] != null) {
                    Files.write(file.toPath(), contents[i].getBytes(StandardCharsets.UTF_8));
                }
                files.put(FILES[i], file.getPath());
            }
            if (commandLine.contains(SOLUTION)) {
                return tool(runner, commandLine, arguments, files, scratch);
            }
            ProcessBuilder builder = new ProcessBuilder(command(arguments, commandLine, files, null,
                    runner.taskDirectory())).directory(runner.taskDirectory());
            builder.environment().put("PYTHONUNBUFFERED", "1");
            Process process;
            try {
                process = builder.start();
            } catch (IOException e) {
                return new Verdict(Verdict.VerdictType.WA, "the interactor could not be started: " + e.getMessage());
            }
            return new Dialogue(runner, process).see();
        } finally {
            delete(scratch);
        }
    }

    /** The arguments of a command line, split as {@link #split(String, boolean)} does it for this system. */
    static List<String> split(String line) {
        return split(line, File.separatorChar == '\\');
    }

    /**
     * The arguments of a command line, split the way a shell splits it: quotes keep an argument together.
     * What is in single quotes is taken as it is. A backslash makes the next character an ordinary one, in
     * double quotes only a " or a backslash; on Windows, where paths are written with it, only a " ever.
     */
    static List<String> split(String line, boolean windows) {
        List<String> arguments = new ArrayList<String>();
        StringBuilder current = null;
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            char next = i + 1 == line.length() ? 0 : line.charAt(i + 1);
            if (c == '\\' && quote != '\'' && next != 0
                    && (next == '"' || !windows && (quote == 0 || next == '\\'))) {
                if (current == null) {
                    current = new StringBuilder();
                }
                current.append(next);
                i++;
                continue;
            }
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    current.append(c);
                }
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (current != null) {
                    arguments.add(current.toString());
                }
                current = null;
                continue;
            }
            if (current == null) {
                current = new StringBuilder();
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else {
                current.append(c);
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("no closing quotation");
        }
        if (current != null) {
            arguments.add(current.toString());
        }
        if (arguments.isEmpty()) {
            throw new IllegalArgumentException("it is empty");
        }
        return arguments;
    }

    /**
     * The command for a test. A testing tool is given the command of the solution; an interactor that
     * names none of the files gets them as testlib has it.
     */
    static List<String> command(List<String> arguments, String commandLine, Map<String, String> files,
                                List<String> solution, File directory) {
        List<String> command = new ArrayList<String>();
        boolean named = false;
        for (String argument : arguments) {
            for (Map.Entry<String, String> file : files.entrySet()) {
                argument = argument.replace(file.getKey(), file.getValue());
                named |= commandLine.contains(file.getKey());
            }
            if (solution != null && SOLUTION.equals(argument)) {
                command.addAll(solution);
            } else if (solution != null && argument.contains(SOLUTION)) {
                // a part of an argument: the command as one string, as a shell would be given it
                StringBuilder joined = new StringBuilder();
                for (String part : solution) {
                    joined.append(joined.length() == 0 ? "" : " ").append(quoted(part));
                }
                command.add(argument.replace(SOLUTION, joined));
            } else {
                command.add(argument);
            }
        }
        if (solution == null && !named) {
            command.addAll(files.values());
        }
        // a program named with a path is looked for in the directory of the task, whatever the system makes
        // of a relative name; a bare name is looked for on the PATH
        String program = command.get(0);
        if ((program.indexOf('/') != -1 || program.indexOf(File.separatorChar) != -1) && !new File(program).isAbsolute()) {
            command.set(0, new File(directory, program).getPath());
        }
        return command;
    }

    private static String quoted(String argument) {
        return quoted(argument, File.separatorChar == '\\');
    }

    /** An argument as it is written in a command line that is one string. */
    static String quoted(String argument, boolean windows) {
        if (argument.matches("[\\w@%+=:,./\\\\-]+")) {
            return argument;
        }
        if (!windows) {
            return "'" + argument.replace("'", "'\\''") + "'";
        }
        // as the programs of Windows read it: a " is written with a backslash, and the backslashes that
        // come before one, or before the quote that closes the argument, twice
        StringBuilder result = new StringBuilder("\"");
        int backslashes = 0;
        for (int i = 0; i < argument.length(); i++) {
            char c = argument.charAt(i);
            if (c == '\\') {
                backslashes++;
                continue;
            }
            for (int j = 0; j < (c == '"' ? 2 * backslashes + 1 : backslashes); j++) {
                result.append('\\');
            }
            backslashes = 0;
            result.append(c);
        }
        for (int j = 0; j < 2 * backslashes; j++) {
            result.append('\\');
        }
        return result.append('"').toString();
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                delete(child);
            }
        }
        file.delete();
    }

    private static void stop(Process process) {
        if (process.isAlive()) {
            // with the programs it has started
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
    }

    private static long since(long moment) {
        return (System.nanoTime() - moment) / 1000000;
    }

    private static String exitCode(int status) {
        return "exit code " + status;
    }

    /** One run of the solution in an interaction. */
    private static final class Run {
        final int number;
        final SolutionRunner.Interaction interaction;
        Thread thread;
        volatile boolean ended;
        volatile long endedAt;
        /** Whether the solution threw. */
        volatile boolean failed;
        /** Whether the next run was asked for. */
        volatile boolean asked;
        /** Whether what it printed last is a line that has not ended. */
        volatile boolean inLine;

        Run(int number, SolutionRunner.Interaction interaction) {
            this.number = number;
            this.interaction = interaction;
        }
    }

    /** The solution and an interactor, with the tester between them. */
    private static final class Dialogue {
        private final SolutionRunner runner;
        private final Process process;
        private final PrintStream log;
        private final OutputStream toInteractor;
        private final Object lock = new Object();
        private volatile Verdict failure;
        /** Whether the interactor was given the end of its input, a run having ended long enough ago. */
        private boolean late;
        private volatile Run current;
        private final Thread talker;

        Dialogue(SolutionRunner runner, Process process) {
            this.runner = runner;
            this.process = process;
            this.log = runner.log;
            this.toInteractor = process.getOutputStream();
            talker = new Thread(new Runnable() {
                @Override
                public void run() {
                    talk();
                }
            }, "Interactor to solution");
            talker.setDaemon(true);
        }

        private String name(Run run, String message) {
            return run.number < 2 ? message : "run " + run.number + (message.isEmpty() ? "" : ": " + message);
        }

        /** The interaction is over, with this verdict unless it has one already. */
        private void fail(Verdict.VerdictType type, String message) {
            synchronized (lock) {
                if (failure == null) {
                    failure = new Verdict(type, message);
                }
            }
            Run run = current;
            if (run != null) {
                close(run.interaction.toSolution);
            }
            stop(process);
        }

        private void startRun() {
            Run previous = current;
            final Run run = new Run(previous == null ? 1 : previous.number + 1, runner.run());
            run.thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    hear(run);
                }
            }, "Solution to interactor");
            run.thread.setDaemon(true);
            current = run;
            run.thread.start();
        }

        /** What a run of the solution prints goes to the interactor. */
        private void hear(Run run) {
            byte[] buffer = new byte[8192];
            boolean listening = true;
            try {
                int read;
                while ((read = run.interaction.fromSolution.read(buffer)) != -1) {
                    if (read > 0) {
                        run.inLine = buffer[read - 1] != '\n';
                    }
                    // an interactor that has ended is not listening: the solution prints on all the same
                    listening = listening && send(buffer, read);
                }
            } catch (IOException ignored) {
            }
            // the solution has ended: the end of what it prints comes after it has thrown, if it has
            run.failed = runner.thrown() != null;
            run.endedAt = System.nanoTime();
            run.ended = true;
            if (run.failed) {
                // it will print no more, and there is no next run after this one
                close(toInteractor);
            }
        }

        private boolean send(byte[] data, int length) {
            try {
                synchronized (toInteractor) {
                    toInteractor.write(data, 0, length);
                    toInteractor.flush();
                }
                return true;
            } catch (IOException e) {
                return false;
            }
        }

        private void close(OutputStream stream) {
            try {
                synchronized (stream) {
                    stream.close();
                }
            } catch (IOException ignored) {
            }
        }

        private void forward(String data) {
            try {
                OutputStream stream = current.interaction.toSolution;
                stream.write(data.getBytes(StandardCharsets.ISO_8859_1));
                stream.flush();
            } catch (IOException ignored) {
                // the pipe to the solution takes whatever it is given
            }
        }

        /** What the interactor prints goes to the solution, but for the line that asks for the next run. */
        private void talk() {
            InputStream source = process.getInputStream();
            byte[] buffer = new byte[8192];
            // a byte is a character here, so that whatever the interactor prints is passed on as it is
            String pending = "";
            boolean lineStart = true;
            try {
                int read;
                while ((read = source.read(buffer)) != -1) {
                    pending += new String(buffer, 0, read, StandardCharsets.ISO_8859_1);
                    int end;
                    while ((end = pending.indexOf('\n')) != -1) {
                        String line = pending.substring(0, end);
                        pending = pending.substring(end + 1);
                        if (lineStart && NEXT.equals(stripEnd(line))) {
                            if (!nextRun()) {
                                return;
                            }
                        } else {
                            forward(line + "\n");
                        }
                        lineStart = true;
                    }
                    // a line that is not whole yet is sent on as it is, unless it may become the one that is not
                    if (!pending.isEmpty() && !(lineStart && (NEXT.startsWith(pending) || NEXT.equals(stripEnd(pending))))) {
                        forward(pending);
                        pending = "";
                        lineStart = false;
                    }
                }
            } catch (IOException ignored) {
                // the interactor was stopped
            }
            if (!pending.isEmpty()) {
                forward(pending);
            }
            // the interactor has no more to say
            close(current.interaction.toSolution);
        }

        private static String stripEnd(String line) {
            int end = line.length();
            while (end > 0 && Character.isWhitespace(line.charAt(end - 1))) {
                end--;
            }
            return line.substring(0, end);
        }

        /** Ends the run of the solution and starts the next one. Returns whether there is one. */
        private boolean nextRun() {
            Run run = current;
            synchronized (lock) {
                if (late) {
                    fail(Verdict.VerdictType.WA, NEXT + " came too late: run " + run.number + " had ended more than "
                            + TIME_LIMIT / 1000 + " s before, and the interactor was given the end of its input");
                    return false;
                }
                // from here on the input of the interactor stays open
                run.asked = true;
            }
            close(run.interaction.toSolution);
            long asked = System.nanoTime();
            while (run.thread.isAlive()) {
                try {
                    run.thread.join(50);
                } catch (InterruptedException e) {
                    return false;
                }
                // an interactor that did not wait to be told of the end of the run is not waited for either
                if (failure != null || !process.isAlive()) {
                    return false;
                }
                // and a run that makes nothing of the end of its input is not waited for for ever
                if (since(asked) > SolutionRunner.RUN_END_TIMEOUT) {
                    fail(Verdict.VerdictType.RTE, SolutionRunner.didNotEnd(run.number));
                    return false;
                }
            }
            if (run.failed) {
                fail(Verdict.VerdictType.RTE, name(run, "the solution failed"));
                return false;
            }
            // the line is a line of its own, also after a run that did not end its last one
            byte[] line = ((run.inLine ? "\n" : "") + END + "\n").getBytes(StandardCharsets.ISO_8859_1);
            send(line, line.length);
            synchronized (lock) {
                if (failure != null) {
                    return false;
                }
                try {
                    startRun();
                } catch (SolutionRunner.RunDidNotEnd e) {
                    fail(Verdict.VerdictType.RTE, e.getMessage());
                    return false;
                }
            }
            return true;
        }

        /**
         * Whether the interactor has had its time after the run. A run that has ended well with no next one
         * asked for leaves the interactor a time limit to ask, and then its input ends.
         */
        private boolean overdue(Run run) {
            if (!run.ended) {
                return false;
            }
            long passed = since(run.endedAt);
            if (run.failed) {
                return passed > PATIENCE;
            }
            if (passed <= TIME_LIMIT) {
                return false;
            }
            synchronized (lock) {
                if (!run.asked && !late) {
                    late = true;
                    close(toInteractor);
                }
            }
            return !run.asked && passed > TIME_LIMIT + PATIENCE;
        }

        private void outOfTime(Run run) {
            if (run.failed) {
                fail(Verdict.VerdictType.RTE, name(run, "the solution failed"));
            } else {
                fail(Verdict.VerdictType.WA, name(run, "the solution has ended and the interactor has not"));
            }
        }

        /** Sees the interaction through. Returns the verdict. */
        Verdict see() throws InterruptedException {
            SolutionRunner.Collector said = new SolutionRunner.Collector(process.getErrorStream());
            try {
                synchronized (lock) {
                    startRun();
                }
                talker.start();
                // the interactor decides: when it has ended the test is over, whatever the solution is doing
                while (process.isAlive() && failure == null) {
                    Run run = current;
                    if (overdue(run)) {
                        outOfTime(run);
                        break;
                    }
                    Thread.sleep(1);
                }
                // what the interactor printed last is passed on; something it started that still holds
                // what it printed to is not waited for
                talker.join(SolutionRunner.PUMP_TIMEOUT);
                if (talker.isAlive()) {
                    close(current.interaction.toSolution);
                }
                // what the solution makes of the end of its input, within reason
                current.thread.join(SolutionRunner.PUMP_TIMEOUT);
            } finally {
                stop(process);
            }
            int status = process.waitFor();
            close(toInteractor);
            String reason = said.text().trim();
            Verdict failed = failure;
            if (failed != null) {
                if (failed.type == Verdict.VerdictType.WA) {
                    settle();
                }
                return failed;
            }
            if (status != 0) {
                settle();
                if (reason.length() > REASON_LIMIT) {
                    reason = reason.substring(0, REASON_LIMIT) + "...";
                }
                return new Verdict(Verdict.VerdictType.WA, reason.isEmpty() ? "interactor: " + exitCode(status) : reason);
            }
            if (!reason.isEmpty()) {
                log.println("interactor: " + reason);
            }
            return Verdict.OK;
        }

        private void settle() {
            ExternalProgram.settle(runner);
        }
    }

    /** The program has rejected, and that is the verdict; what the solution threw is still shown. */
    private static void settle(SolutionRunner runner) {
        Throwable thrown = runner.thrown();
        runner.settle();
        if (thrown != null) {
            runner.log.println("The solution failed:");
            thrown.printStackTrace(runner.log);
        }
    }

    /**
     * Runs a testing tool, which starts the solution itself: in the place of the solution it is given a
     * script that connects back to this process, once for every time the tool starts it.
     */
    private static Verdict tool(SolutionRunner runner, String commandLine, List<String> arguments,
                                Map<String, String> files, File scratch) throws IOException, InterruptedException {
        final PrintStream log = runner.log;
        File bridge = new File(scratch, "solution.py");
        Files.write(bridge.toPath(), SolutionRunner.BRIDGE.getBytes(StandardCharsets.UTF_8));
        try (ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
            List<String> relay = Arrays.asList(windows ? "python" : "python3", bridge.getPath(),
                    Integer.toString(server.getLocalPort()));
            ProcessBuilder builder = new ProcessBuilder(command(arguments, commandLine, files, relay,
                    runner.taskDirectory())).directory(runner.taskDirectory()).redirectErrorStream(true)
                    .redirectInput(ProcessBuilder.Redirect.from(new File(files.get(FILES[0]))));
            builder.environment().put("PYTHONUNBUFFERED", "1");
            final Process process;
            try {
                process = builder.start();
            } catch (IOException e) {
                return new Verdict(Verdict.VerdictType.WA, "the testing tool could not be started: " + e.getMessage());
            }
            // what the tool prints is shown, and the end of it is the reason of its verdict: the last three
            // lines that are not empty, each no longer than a reason is
            final Deque<String> last = new ArrayDeque<String>();
            Thread shown = new Thread(new Runnable() {
                @Override
                public void run() {
                    ByteArrayOutputStream line = new ByteArrayOutputStream();
                    try {
                        InputStream source = process.getInputStream();
                        int c;
                        while ((c = source.read()) != -1) {
                            if (c != '\n') {
                                line.write(c);
                                continue;
                            }
                            show(line);
                        }
                    } catch (IOException ignored) {
                    }
                    if (line.size() != 0) {
                        show(line);
                    }
                }

                private void show(ByteArrayOutputStream line) {
                    String text = new String(line.toByteArray(), StandardCharsets.UTF_8).replace("\r", "");
                    line.reset();
                    log.println(text);
                    log.flush();
                    if (text.trim().isEmpty()) {
                        return;
                    }
                    synchronized (last) {
                        last.add(text.length() > REASON_LIMIT ? text.substring(0, REASON_LIMIT) + "..." : text);
                        if (last.size() > 3) {
                            last.remove();
                        }
                    }
                }
            }, "Testing tool");
            shown.setDaemon(true);
            shown.start();
            int runs = 0;
            Socket socket = null;
            SolutionRunner.Interaction interaction = null;
            Thread toSolution = null;
            Thread toTool = null;
            // why the tool was not waited for to the end, if it was not
            Verdict given = null;
            long started = System.nanoTime();
            try {
                server.setSoTimeout(20);
                while (process.isAlive()) {
                    if (Thread.interrupted()) {
                        throw new InterruptedException();
                    }
                    if (since(started) > TOOL_LIMIT) {
                        given = new Verdict(Verdict.VerdictType.WA, "the testing tool did not end in "
                                + String.format(Locale.US, "%.1f", TOOL_LIMIT / 1000.) + " s and was stopped");
                        break;
                    }
                    Socket next;
                    try {
                        next = server.accept();
                    } catch (SocketTimeoutException e) {
                        continue;
                    }
                    // the tool has started the solution, and not for the first time if there is one already:
                    // that one is given the end of its input and waited for
                    if (socket != null) {
                        socket.close();
                    }
                    socket = next;
                    runs++;
                    try {
                        interaction = runner.run();
                    } catch (SolutionRunner.RunDidNotEnd e) {
                        // the run before this one makes nothing of the end of its input
                        given = new Verdict(Verdict.VerdictType.RTE, e.getMessage());
                        interaction = null;
                        break;
                    }
                    toTool = SolutionRunner.pump(interaction.fromSolution, new SolutionRunner.SocketOutput(socket));
                    toSolution = SolutionRunner.pump(socket.getInputStream(), interaction.toSolution);
                }
                if (interaction != null && given == null) {
                    toSolution.join(SolutionRunner.PUMP_TIMEOUT);
                    interaction.toSolution.close();
                    toTool.join(SolutionRunner.PUMP_TIMEOUT);
                }
            } finally {
                // the script holds what the tool prints to open until its socket goes
                if (socket != null) {
                    try {
                        socket.close();
                    } catch (IOException ignored) {
                    }
                }
                stop(process);
            }
            int status = process.waitFor();
            shown.join(SolutionRunner.PUMP_TIMEOUT);
            if (given != null) {
                if (given.type == Verdict.VerdictType.WA) {
                    // the tool was stopped: what the solution makes of that is not what the test is about
                    settle(runner);
                }
                return given;
            }
            if (status != 0) {
                settle(runner);
                // the end is where tools say what was wrong
                String reason;
                synchronized (last) {
                    reason = String.join("\n", last);
                }
                return new Verdict(Verdict.VerdictType.WA, reason.isEmpty() ? "testing tool: " + exitCode(status) : reason);
            }
            if (runs == 0) {
                // meant so, see the comment of the class: the other testers cannot tell, and accept
                return new Verdict(Verdict.VerdictType.WA, "the testing tool ended without running the solution");
            }
            return Verdict.OK;
        }
    }
}
