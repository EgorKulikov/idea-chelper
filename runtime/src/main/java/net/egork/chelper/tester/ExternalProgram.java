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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A program of the problem setters run against the solution: what {@link SolutionRunner#externalInteractor}
 * does. It follows the contract the testers of the other languages follow (e2e/INTERACTION.md of the
 * plugin); the differences come from the solution being a thread of this process and not a program:
 * <ul>
 * <li>the tester knows no time limit, so no run is stopped for taking too long, and where the contract
 * waits for a time limit ({@link #TIME_LIMIT}) stands for it;</li>
 * <li>a run that "ends with an error" is one that threw;</li>
 * <li>a testing tool is given a small python script as the solution, which passes everything on to this
 * process, and the dialogue it has with the solution is shown.</li>
 * </ul>
 */
final class ExternalProgram {
    static final String NEXT = "##chelper next";
    static final String END = "##chelper end";
    /** What stands for the time limit of the task, ms. */
    static final long TIME_LIMIT = 2000;
    /** How long an interactor that was given the end of its input may go on, ms. */
    static final long PATIENCE = 4000;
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
            return new Verdict(Verdict.VerdictType.WA, "externalInteractor of the task is not a command: "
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

    /** The arguments of a command line, split the way a shell splits it: quotes keep an argument together. */
    static List<String> split(String line) {
        // where a backslash is what paths are written with, it is nothing else
        boolean escapes = File.separatorChar != '\\';
        List<String> arguments = new ArrayList<String>();
        StringBuilder current = null;
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            boolean last = i + 1 == line.length();
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else if (escapes && c == '\\' && quote == '"' && !last && "\"\\".indexOf(line.charAt(i + 1)) != -1) {
                    current.append(line.charAt(++i));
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
            } else if (escapes && c == '\\' && !last) {
                current.append(line.charAt(++i));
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
        if (argument.matches("[\\w@%+=:,./\\\\-]+")) {
            return argument;
        }
        return File.separatorChar == '\\' ? "\"" + argument + "\"" : "'" + argument.replace("'", "'\\''") + "'";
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
            }
            if (run.failed) {
                fail(Verdict.VerdictType.RTE, name(run, "the solution failed"));
                return false;
            }
            send((END + "\n").getBytes(StandardCharsets.ISO_8859_1), END.length() + 1);
            synchronized (lock) {
                if (failure != null) {
                    return false;
                }
                startRun();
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
                talker.join();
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
            // what the tool prints is shown, and the end of it is the reason of its verdict
            final StringBuilder printed = new StringBuilder();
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
                    synchronized (printed) {
                        printed.append(text).append('\n');
                        if (printed.length() > 2 * REASON_LIMIT) {
                            printed.delete(0, printed.length() - REASON_LIMIT);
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
            try {
                server.setSoTimeout(20);
                while (process.isAlive()) {
                    if (Thread.interrupted()) {
                        throw new InterruptedException();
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
                    interaction = runner.run();
                    toTool = SolutionRunner.pump(interaction.fromSolution, new SolutionRunner.SocketOutput(socket));
                    toSolution = SolutionRunner.pump(socket.getInputStream(), interaction.toSolution);
                }
                if (interaction != null) {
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
            if (status != 0) {
                settle(runner);
                List<String> lines = new ArrayList<String>();
                synchronized (printed) {
                    for (String line : printed.toString().split("\n")) {
                        if (!line.trim().isEmpty()) {
                            lines.add(line);
                        }
                    }
                }
                // the end is where tools say what was wrong
                String reason = String.join("\n", lines.subList(Math.max(0, lines.size() - 3), lines.size()));
                return new Verdict(Verdict.VerdictType.WA, reason.isEmpty() ? "testing tool: " + exitCode(status) : reason);
            }
            if (runs == 0) {
                return new Verdict(Verdict.VerdictType.WA, "the testing tool ended without running the solution");
            }
            return Verdict.OK;
        }
    }
}
