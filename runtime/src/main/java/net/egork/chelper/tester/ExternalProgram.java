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
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A program of the problem setters run against the solution: what {@link SolutionRunner#externalInteractor}
 * does. It follows the contract the testers of the other languages follow (e2e/INTERACTION.md of the
 * plugin, whose part "Java and Kotlin" says the same as this comment); the differences come from the
 * solution being a thread of this process and not a program:
 * <ul>
 * <li>the tester knows no time limit and cannot stop a thread, so there is no deadline for the solution: one
 * that loops, never answering the interactor or never ending, makes the test wait until the user stops it,
 * as every test of a Java or Kotlin task does. No run is stopped for taking too long while it is talked to,
 * and where the contract waits for a time limit {@link #TIME_LIMIT} stands for it;</li>
 * <li>a run that "ends with an error" is one that threw;</li>
 * <li>a run that was given the end of its input, the next one being asked for, and has not ended
 * {@link SolutionRunner#RUN_END_TIMEOUT} later never will: the test fails with "run N of the solution did
 * not end", a RunTime Error, there being no Time Limit among the verdicts here;</li>
 * <li>once the interactor has ended without accepting, its wrong answer is the verdict: a run that still goes
 * on is waited for for {@link SolutionRunner#PUMP_TIMEOUT} and no longer, also one that was given the end of
 * its input because the next run was asked for, and what a run throws after that is no failure of its own.
 * A run that threw before the interactor ended is the other way round, a RunTime Error whatever the
 * interactor makes of the end of its input: what counts is which ended first, the moment the solution threw
 * against the moment the interactor was first seen to be gone (what it printed ended, or it exited);</li>
 * <li>an interactor that accepts while the run still goes on, {@link SolutionRunner#PUMP_TIMEOUT} after the
 * end of its input, does not have the test accepted: "the solution did not end after its input had", a
 * RunTime Error, and the thread, which cannot be stopped, is left behind;</li>
 * <li>what a run printed and the interactor has not taken may be {@link #BACKLOG_LIMIT} and no more: "the
 * solution printed more than 64 MiB", a RunTime Error, and what the run prints from then on is dropped;</li>
 * <li>an interactor that asks for the next run and ends while the run it ended is still finishing has that
 * run started all the same, within the same wait: it reads what the interactor printed after the line, and
 * is itself waited for that long;</li>
 * <li>there are no process groups here: the programs a program of the setters starts are looked for while
 * it runs, see {@link Family}, and all that were seen are killed with it, also the ones it left behind by
 * ending itself;</li>
 * <li>a testing tool is given a small python script as the solution, which passes everything on to this
 * process, and the dialogue it has with the solution is shown;</li>
 * <li>a testing tool may run for {@link #TOOL_LIMIT}, which is the contract's "ten times the time limit and
 * ten seconds more" with {@link #TIME_LIMIT} for the time limit; one that has not ended by then is stopped,
 * and that is a wrong answer, "the testing tool was stopped after Ss";</li>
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
    /** How much of what a run printed may wait for the interactor to take it, bytes: 64 MiB. */
    static final long BACKLOG_LIMIT = 64L << 20;
    /**
     * How long an interactor whose output had ended when a run threw is given to be seen to have exited,
     * ms: the system says that a program is gone a moment after what it printed has ended.
     */
    static final long EXIT_GRACE = 250;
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
            if (isTool(arguments)) {
                return tool(runner, arguments, files, scratch);
            }
            List<String> command = command(arguments, files, null, runner.taskDirectory());
            ProcessBuilder builder = new ProcessBuilder(command).directory(runner.taskDirectory());
            builder.environment().put("PYTHONUNBUFFERED", "1");
            Process process;
            try {
                process = builder.start();
            } catch (IOException e) {
                return new Verdict(Verdict.VerdictType.WA, "the interactor could not be started: "
                        + written(arguments, files, null).get(0) + " (" + e.getMessage() + ")");
            }
            return new Dialogue(runner, new Family(process)).see();
        } finally {
            delete(scratch);
        }
    }

    /** The arguments of a command line, split as {@link #split(String, boolean)} does it for this system. */
    static List<String> split(String line) {
        return split(line, File.separatorChar == '\\');
    }

    /**
     * The arguments of a command line, split the way a shell splits it, at the spaces and tabs: quotes keep
     * an argument together. What is in single quotes is taken as it is. A backslash makes the next character an ordinary one, in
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
            // at a space or a tab, and at nothing else: a line end is a character of an argument
            if (c == ' ' || c == '\t') {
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

    /** Whether the command is one of a testing tool: an argument of it has the solution in it. */
    static boolean isTool(List<String> arguments) {
        for (String argument : arguments) {
            if (argument.contains(SOLUTION)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The command for a test, made of the arguments the command line was split into: the placeholders are
     * looked for in them and not in the line. A testing tool is given the command of the solution; an
     * interactor that names none of the files gets them as testlib has it.
     */
    static List<String> command(List<String> arguments, Map<String, String> files, List<String> solution,
                                File directory) {
        List<String> command = written(arguments, files, solution);
        // a program named with a path is looked for in the directory of the task, whatever the system makes
        // of a relative name; a bare name is looked for on the PATH
        String program = command.get(0);
        if ((program.indexOf('/') != -1 || program.indexOf(File.separatorChar) != -1) && !new File(program).isAbsolute()) {
            command.set(0, new File(directory, program).getPath());
        }
        return command;
    }

    /**
     * The command as it is written, the placeholders replaced: its first argument is the program as the
     * command names it, which is what a message says of one that could not be started.
     */
    static List<String> written(List<String> arguments, Map<String, String> files, List<String> solution) {
        Map<String, String> values = new LinkedHashMap<String, String>(files);
        if (solution != null) {
            // as a part of an argument: the command as one string, as a shell would be given it
            StringBuilder joined = new StringBuilder();
            for (String part : solution) {
                joined.append(joined.length() == 0 ? "" : " ").append(quoted(part));
            }
            values.put(SOLUTION, joined.toString());
        }
        List<String> command = new ArrayList<String>();
        boolean named = false;
        for (String argument : arguments) {
            for (String file : files.keySet()) {
                named |= argument.contains(file);
            }
            if (solution != null && SOLUTION.equals(argument)) {
                command.addAll(solution);
            } else {
                command.add(filled(argument, values));
            }
        }
        if (solution == null && !named) {
            command.addAll(files.values());
        }
        return command;
    }

    /**
     * An argument with the placeholders replaced, in one pass from left to right: what was put in is not
     * looked into again, so a path that has "{answer}" in it stays as it is.
     */
    static String filled(String argument, Map<String, String> values) {
        StringBuilder result = new StringBuilder();
        int at = 0;
        next:
        while (at < argument.length()) {
            if (argument.charAt(at) == '{') {
                for (Map.Entry<String, String> value : values.entrySet()) {
                    if (argument.startsWith(value.getKey(), at)) {
                        result.append(value.getValue());
                        at += value.getKey().length();
                        continue next;
                    }
                }
            }
            result.append(argument.charAt(at++));
        }
        return result.toString();
    }

    /** A text no longer than a reason is: its first characters, none of them cut in two, and "..." */
    static String cut(String text) {
        if (text.codePointCount(0, text.length()) <= REASON_LIMIT) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, REASON_LIMIT)) + "...";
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

    /**
     * A program of the setters and the programs it starts, which are stopped with it. There are no process
     * groups here, and a program that was started by one that has ended is no descendant of it any more: so
     * the descendants are looked for from the moment the program is started and while it runs, often at
     * first and every now and then after, and all that were ever seen are killed by {@link #stop()},
     * whether the program itself is still there or not. (One that was started and left behind between two
     * looks is missed: that is as far as this goes without groups.) A handle knows when its program was
     * started, so a number that was given to another program since is not taken for it.
     */
    static final class Family {
        final Process process;
        private final java.util.Set<ProcessHandle> seen = java.util.concurrent.ConcurrentHashMap.newKeySet();

        Family(final Process process) {
            this.process = process;
            look();
            Thread watcher = new Thread(new Runnable() {
                @Override
                public void run() {
                    long started = System.nanoTime();
                    while (process.isAlive()) {
                        look();
                        try {
                            Thread.sleep(since(started) < 500 ? 2 : 50);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }
            }, "Descendants of the program");
            watcher.setDaemon(true);
            watcher.start();
        }

        private void look() {
            try {
                process.descendants().forEach(seen::add);
            } catch (RuntimeException ignored) {
                // the system does not tell
            }
        }

        /** Stops the program and everything it was seen to have started, and what those have started. */
        void stop() {
            if (process.isAlive()) {
                look();
            }
            for (ProcessHandle handle : new ArrayList<ProcessHandle>(seen)) {
                try {
                    if (handle.isAlive()) {
                        handle.descendants().forEach(seen::add);
                    }
                } catch (RuntimeException ignored) {
                }
            }
            for (ProcessHandle handle : seen) {
                handle.destroyForcibly();
            }
            // By its handle: Process.destroyForcibly also closes what the program reads, and waits to do so
            // for as long as a thread is writing there, which is for ever if something the program started
            // and that was not seen holds that pipe and does not read. The program itself is killed either way
            process.toHandle().destroyForcibly();
        }
    }

    private static long since(long moment) {
        return (System.nanoTime() - moment) / 1000000;
    }

    /**
     * How a program that did not accept ended, in the words the other testers have: the way Windows says
     * that a program crashed is an exit code of 0x80000000 or more, which is a negative number here.
     */
    private static String exitCode(int status) {
        return status < 0 ? String.format(Locale.ROOT, "exit code 0x%08X", status) : "exit code " + status;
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
        /** Whether the interactor had ended already when the run was started: it asked for it before. */
        volatile boolean queued;
        /** Whether all it printed is with the interactor, or with nobody: an interactor that has ended takes nothing. */
        volatile boolean delivered;
        /** Whether the line that ends it is, the next run having been asked for. */
        volatile boolean endSent;
        /** Whether the interactor had ended and not accepted when the run ended: how it ended is no failure then. */
        volatile boolean afterRejection;

        Run(int number, SolutionRunner.Interaction interaction) {
            this.number = number;
            this.interaction = interaction;
        }
    }

    /** What the thread that writes to the interactor is told, see {@link Dialogue#deliver()}. */
    private static final class Message {
        /** A run printed this. */
        static final int DATA = 0;
        /** That was all the run printed. */
        static final int READ = 1;
        /** The line that ends the run. */
        static final int END = 2;
        /** The end of the input of the interactor. */
        static final int CLOSE = 3;
        /** The same, and nothing comes after it. */
        static final int STOP = 4;
        final int kind;
        final Run run;
        final byte[] data;

        Message(int kind, Run run, byte[] data) {
            this.kind = kind;
            this.run = run;
            this.data = data;
        }
    }

    /**
     * The solution and an interactor, with the tester between them. What a run prints is read by a thread of
     * the run, which ends when the solution of the run has, and is written to the interactor by one thread
     * of its own, in order: an interactor that does not read holds up that thread only, and the watch that
     * is kept on it goes on. What the interactor prints is read by a thread that does nothing else, always,
     * and passed on by another, which is the one that waits when the next run is asked for.
     */
    private static final class Dialogue {
        /** The end of what the interactor printed. */
        private static final byte[] NOTHING_MORE = new byte[0];
        private final SolutionRunner runner;
        private final Family family;
        private final Process process;
        private final PrintStream log;
        private final OutputStream toInteractor;
        private final Object lock = new Object();
        private volatile Verdict failure;
        /** Whether the interactor was given the end of its input, a run having ended long enough ago. */
        private boolean late;
        private volatile Run current;
        /** Whether the next run was asked for and is not started yet: the run before it is waited for. */
        private volatile boolean restarting;
        /** What is to be written to the interactor, in the order it is. */
        private final BlockingQueue<Message> outbox = new LinkedBlockingQueue<Message>();
        /** What the interactor printed and nobody has looked at yet. */
        private final BlockingQueue<byte[]> inbox = new LinkedBlockingQueue<byte[]>();
        /** Whether the input of the interactor was ended, and when. */
        private volatile boolean closed;
        private volatile long closedAt;
        /** When the interactor was first seen to have ended without accepting; 0 if it was not. */
        private volatile long rejectedAt;
        /** Whether the interactor was seen to be gone, what it printed having ended or it having exited, and when first. */
        private volatile boolean gone;
        private volatile long goneAt;
        /** How much of what the runs printed is still on its way to the interactor, bytes. */
        private final AtomicLong backlog = new AtomicLong();
        private final Thread talker;
        private final Thread reader;
        private final Thread writer;

        Dialogue(SolutionRunner runner, Family family) {
            this.runner = runner;
            this.family = family;
            this.process = family.process;
            this.log = runner.log;
            this.toInteractor = process.getOutputStream();
            talker = new Thread(new Runnable() {
                @Override
                public void run() {
                    talk();
                }
            }, "Interactor to solution");
            talker.setDaemon(true);
            reader = new Thread(new Runnable() {
                @Override
                public void run() {
                    read();
                }
            }, "What the interactor prints");
            reader.setDaemon(true);
            writer = new Thread(new Runnable() {
                @Override
                public void run() {
                    deliver();
                }
            }, "Solution to interactor");
            writer.setDaemon(true);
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
            family.stop();
        }

        private void startRun() {
            Run previous = current;
            final Run run = new Run(previous == null ? 1 : previous.number + 1, runner.run());
            run.thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    hear(run);
                }
            }, "What the solution prints");
            run.thread.setDaemon(true);
            current = run;
            run.thread.start();
        }

        /**
         * What a run of the solution prints is read and handed on for the interactor. This ends when the
         * solution of the run has, whatever the interactor has taken by then: that is when the run has ended.
         */
        private void hear(Run run) {
            byte[] buffer = new byte[8192];
            // whether it printed more than is kept: the test is over, and the rest is read and dropped
            boolean flooded = false;
            try {
                int read;
                while ((read = run.interaction.fromSolution.read(buffer)) != -1) {
                    if (read > 0 && !flooded) {
                        if (backlog.addAndGet(read) > BACKLOG_LIMIT) {
                            flooded = true;
                            fail(Verdict.VerdictType.RTE, name(run, "the solution printed more than 64 MiB"));
                            continue;
                        }
                        run.inLine = buffer[read - 1] != '\n';
                        outbox.add(new Message(Message.DATA, run, Arrays.copyOf(buffer, read)));
                    }
                }
            } catch (IOException ignored) {
            }
            // the solution has ended: the end of what it prints comes after it has thrown, if it has. What
            // it does once the interactor has rejected is not its failure: that wrong answer is the verdict
            run.afterRejection = runner.thrown() == null ? rejected() : rejectedBefore(runner.thrownAt());
            run.failed = runner.thrown() != null && !run.afterRejection;
            run.endedAt = System.nanoTime();
            run.ended = true;
            outbox.add(new Message(Message.READ, run, null));
            if (run.failed) {
                // it will print no more, and there is no next run after this one
                outbox.add(new Message(Message.CLOSE, run, null));
            }
        }

        /**
         * Writes to the interactor what the runs printed, the lines that end them, and the end of it all, to
         * the end: nothing is left out because it took long. An interactor that does not read holds up this
         * thread only, and one that has ended takes nothing.
         */
        private void deliver() {
            boolean taking = true;
            while (true) {
                Message message;
                try {
                    message = outbox.take();
                } catch (InterruptedException e) {
                    return;
                }
                if (message.kind == Message.DATA) {
                    taking = taking && write(message.data);
                    backlog.addAndGet(-message.data.length);
                } else if (message.kind == Message.READ) {
                    message.run.delivered = true;
                } else if (message.kind == Message.END) {
                    // the line is a line of its own, also after a run that did not end its last one
                    String line = (message.run.inLine ? "\n" : "") + END + "\n";
                    taking = taking && write(line.getBytes(StandardCharsets.ISO_8859_1));
                    message.run.endSent = true;
                } else {
                    taking = false;
                    close(toInteractor);
                    if (!closed) {
                        closedAt = System.nanoTime();
                        closed = true;
                    }
                    if (message.kind == Message.STOP) {
                        return;
                    }
                }
            }
        }

        private boolean write(byte[] data) {
            try {
                toInteractor.write(data);
                toInteractor.flush();
                return true;
            } catch (IOException e) {
                return false;
            }
        }

        /** The interactor is given the end of its input, after what is still on its way to it. */
        private void endInput() {
            synchronized (lock) {
                if (!late) {
                    late = true;
                    outbox.add(new Message(Message.CLOSE, null, null));
                }
            }
        }

        /** Whether the interactor has ended and did not accept: that is the verdict, whatever comes after. */
        private boolean rejected() {
            return !process.isAlive() && process.exitValue() != 0;
        }

        /** The interactor is seen to be gone: what it printed has ended, or it has exited. */
        private void seenGone() {
            synchronized (lock) {
                if (!gone) {
                    goneAt = System.nanoTime();
                    gone = true;
                }
            }
        }

        /**
         * Whether the interactor had ended without accepting when the solution threw, at that moment: what
         * counts is which ended first. A solution that threw before the interactor was seen to be gone
         * failed by itself, whatever the interactor did then; one that threw after it, at the end of its
         * input as a rule, did not if the interactor rejected, and an interactor whose output has ended is
         * given {@link #EXIT_GRACE} to be seen to have exited.
         */
        private boolean rejectedBefore(long thrownAt) {
            if (!gone || goneAt - thrownAt > 0) {
                return false;
            }
            try {
                process.waitFor(EXIT_GRACE, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return rejected();
        }

        /**
         * Whether the interactor ended without accepting {@link SolutionRunner#PUMP_TIMEOUT} ago: a run that
         * was given the end of its input and still goes on then is not waited for any more, and nothing
         * is made of it.
         */
        private boolean cutShort() {
            if (!rejected()) {
                return false;
            }
            if (rejectedAt == 0) {
                rejectedAt = System.nanoTime();
            }
            return since(rejectedAt) > SolutionRunner.PUMP_TIMEOUT;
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

        /**
         * What the interactor prints is read as it comes, whatever is being done with what it printed before:
         * an interactor that prints for the next run before it has read the last of this one is never kept
         * waiting by a pipe that is full.
         */
        private void read() {
            InputStream source = process.getInputStream();
            byte[] buffer = new byte[8192];
            try {
                int read;
                while ((read = source.read(buffer)) != -1) {
                    if (read > 0) {
                        inbox.add(Arrays.copyOf(buffer, read));
                    }
                }
            } catch (IOException ignored) {
                // the interactor was stopped
            }
            seenGone();
            inbox.add(NOTHING_MORE);
        }

        /**
         * What the interactor printed goes to the solution, but for the line that asks for the next run:
         * what came after that line waits here for the run to be started.
         */
        private void talk() {
            // a byte is a character here, so that whatever the interactor prints is passed on as it is
            String pending = "";
            boolean lineStart = true;
            while (true) {
                byte[] data;
                try {
                    data = inbox.take();
                } catch (InterruptedException e) {
                    return;
                }
                if (data == NOTHING_MORE) {
                    break;
                }
                pending += new String(data, StandardCharsets.ISO_8859_1);
                int end;
                while ((end = pending.indexOf('\n')) != -1) {
                    String line = pending.substring(0, end);
                    pending = pending.substring(end + 1);
                    if (lineStart && isNext(line)) {
                        if (!nextRun()) {
                            return;
                        }
                    } else {
                        forward(line + "\n");
                    }
                    lineStart = true;
                }
                // a line that is not whole yet is sent on as it is, unless it may become the one that is not
                if (!pending.isEmpty() && !(lineStart && (NEXT.startsWith(pending) || isNext(pending)))) {
                    forward(pending);
                    pending = "";
                    lineStart = false;
                }
            }
            if (!pending.isEmpty()) {
                forward(pending);
            }
            // the interactor has no more to say
            close(current.interaction.toSolution);
        }

        /**
         * Whether the line is the one that asks for the next run: it is, with nothing around it but one
         * carriage return at its end. With a space after it, it is a line for the solution.
         */
        private static boolean isNext(String line) {
            return line.equals(NEXT) || line.length() == NEXT.length() + 1 && line.startsWith(NEXT) && line.endsWith("\r");
        }

        /** Ends the run of the solution and starts the next one. Returns whether there is one. */
        private boolean nextRun() {
            restarting = true;
            try {
                return restart();
            } finally {
                restarting = false;
            }
        }

        private boolean restart() {
            Run run = current;
            synchronized (lock) {
                if (late) {
                    fail(Verdict.VerdictType.WA, NEXT + " came too late: run " + run.number + " had ended more than "
                            + "a time limit before, and the interactor was given the end of its input");
                    return false;
                }
                // from here on the input of the interactor stays open
                run.asked = true;
            }
            close(run.interaction.toSolution);
            long asked = System.nanoTime();
            // The run is waited for also when the interactor has ended since it asked: the next run is
            // started all the same, and reads what the interactor printed after the line.
            while (run.thread.isAlive()) {
                try {
                    run.thread.join(50);
                } catch (InterruptedException e) {
                    return false;
                }
                if (failure != null) {
                    return false;
                }
                // the interactor has rejected meanwhile: that is the verdict, and the run has had its time
                if (cutShort()) {
                    return false;
                }
                // a run that makes nothing of the end of its input is not waited for for ever
                if (since(asked) > SolutionRunner.RUN_END_TIMEOUT) {
                    fail(Verdict.VerdictType.RTE, SolutionRunner.didNotEnd(run.number));
                    return false;
                }
            }
            if (run.failed) {
                fail(Verdict.VerdictType.RTE, name(run, "the solution failed"));
                return false;
            }
            if (run.afterRejection && runner.thrown() != null) {
                // it threw after the interactor had rejected: no failure of its own, and no next run
                return false;
            }
            // The line that ends the run, after all the run printed: written by the thread that writes to
            // the interactor, so that one that does not read it is seen not to, see overdue. An interactor
            // that has ended does not take it
            outbox.add(new Message(Message.END, run, null));
            boolean left = false;
            long leftAt = 0;
            while (!run.endSent) {
                if (failure != null) {
                    return false;
                }
                if (!process.isAlive()) {
                    // An interactor that has exited takes nothing. Something it started may hold its input
                    // and not read: that is stopped, and the line is not waited for any longer than this
                    if (!left) {
                        left = true;
                        leftAt = System.nanoTime();
                        family.stop();
                    } else if (since(leftAt) > SolutionRunner.PUMP_TIMEOUT) {
                        break;
                    }
                }
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    return false;
                }
            }
            synchronized (lock) {
                if (failure != null) {
                    return false;
                }
                try {
                    boolean gone = !process.isAlive();
                    startRun();
                    current.queued = gone;
                } catch (SolutionRunner.RunDidNotEnd e) {
                    fail(Verdict.VerdictType.RTE, e.getMessage());
                    return false;
                }
            }
            return true;
        }

        /**
         * Whether the interactor has had its time after the run. Once the solution of the run has ended,
         * the interactor has a time limit and {@link #PATIENCE} to take what the run printed, and the line
         * that ends it if the next run was asked for; with none asked for after a run that ended well, its
         * input ends a time limit after the run, and at once after a run that threw; and then it has
         * {@link #PATIENCE} to end.
         */
        private boolean overdue(Run run) {
            if (!run.ended) {
                return false;
            }
            long passed = since(run.endedAt);
            if (!(run.delivered && (run.endSent || !run.asked))) {
                return passed > TIME_LIMIT + PATIENCE;
            }
            if (closed) {
                return since(closedAt) > PATIENCE;
            }
            if (!run.asked && !run.failed && passed > TIME_LIMIT) {
                endInput();
            }
            return false;
        }

        private void outOfTime(Run run) {
            if (run.failed) {
                fail(Verdict.VerdictType.RTE, name(run, "the solution failed"));
            } else {
                fail(Verdict.VerdictType.WA, "the interactor did not end after the solution had");
            }
        }

        /** Sees the interaction through. Returns the verdict. */
        Verdict see() throws InterruptedException {
            SolutionRunner.Collector said = new SolutionRunner.Collector(process.getErrorStream());
            Run last;
            try {
                synchronized (lock) {
                    startRun();
                }
                process.onExit().thenRun(new Runnable() {
                    @Override
                    public void run() {
                        seenGone();
                    }
                });
                writer.start();
                reader.start();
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
                if (!process.isAlive()) {
                    // what it started goes with it, at once: nothing of it is left holding a pipe that a
                    // thread here writes to or reads from
                    seenGone();
                    family.stop();
                }
                // what the interactor printed last is passed on; something it started that still holds
                // what it printed to is not waited for. A next run that was asked for before the interactor
                // ended is: the wait for the run before it has a limit of its own
                long quiet = System.nanoTime();
                while (talker.isAlive()) {
                    if (restarting) {
                        quiet = System.nanoTime();
                    } else if (since(quiet) > SolutionRunner.PUMP_TIMEOUT) {
                        break;
                    }
                    talker.join(5);
                }
                if (talker.isAlive()) {
                    close(current.interaction.toSolution);
                }
                last = current;
                if (last.queued && failure == null && !rejected()) {
                    // it was started when the interactor had ended, and has what the interactor left it to
                    // read: it is given the time a run has to end
                    last.thread.join(SolutionRunner.RUN_END_TIMEOUT);
                    if (last.thread.isAlive()) {
                        fail(Verdict.VerdictType.RTE, SolutionRunner.didNotEnd(last.number));
                    }
                } else {
                    // what the solution makes of the end of its input, within reason
                    last.thread.join(SolutionRunner.PUMP_TIMEOUT);
                }
            } finally {
                family.stop();
            }
            int status = process.waitFor();
            // by the thread that writes there: nothing is closed under a write that waits
            outbox.add(new Message(Message.STOP, null, null));
            String reason = said.text().trim();
            Verdict failed = failure;
            if (failed != null) {
                if (failed.type == Verdict.VerdictType.WA) {
                    settle();
                }
                return failed;
            }
            if (last.failed) {
                // it threw before the interactor ended: what the interactor made of the end of its input,
                // a wrong answer as a rule, is not the verdict. The tester says what was thrown
                return new Verdict(Verdict.VerdictType.RTE, name(last, "the solution failed"));
            }
            if (status != 0) {
                settle();
                return new Verdict(Verdict.VerdictType.WA, reason.isEmpty() ? "interactor: " + exitCode(status) : cut(reason));
            }
            if (!reason.isEmpty()) {
                log.println("interactor: " + reason);
            }
            if (last.thread.isAlive()) {
                // the interactor accepted, and the solution goes on after the end of its input: it has not
                // passed, and a thread cannot be stopped
                return new Verdict(Verdict.VerdictType.RTE, name(last, "the solution did not end after its input had"));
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
    private static Verdict tool(SolutionRunner runner, List<String> arguments, Map<String, String> files,
                                File scratch) throws IOException, InterruptedException {
        final PrintStream log = runner.log;
        File bridge = new File(scratch, "solution.py");
        Files.write(bridge.toPath(), SolutionRunner.BRIDGE.getBytes(StandardCharsets.UTF_8));
        try (ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
            List<String> relay = Arrays.asList(windows ? "python" : "python3", bridge.getPath(),
                    Integer.toString(server.getLocalPort()));
            List<String> command = command(arguments, files, relay, runner.taskDirectory());
            ProcessBuilder builder = new ProcessBuilder(command).directory(runner.taskDirectory()).redirectErrorStream(true)
                    .redirectInput(ProcessBuilder.Redirect.from(new File(files.get(FILES[0]))));
            builder.environment().put("PYTHONUNBUFFERED", "1");
            final Process process;
            try {
                process = builder.start();
            } catch (IOException e) {
                return new Verdict(Verdict.VerdictType.WA, "the testing tool could not be started: "
                        + written(arguments, files, relay).get(0) + " (" + e.getMessage() + ")");
            }
            final Family family = new Family(process);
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
                        last.add(cut(text));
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
                        given = new Verdict(Verdict.VerdictType.WA, "the testing tool was stopped after "
                                + String.format(Locale.US, "%.3f", since(started) / 1000.) + "s");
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
                family.stop();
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
