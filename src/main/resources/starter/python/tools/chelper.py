#!/usr/bin/env python3
"""The tool of a project of competitive programming tasks in Python: it runs the solution of a task
on its tests, the way a judge does, and writes the single file to submit. The IDE starts it, and so
can you:

    python tools/chelper.py run <task>          write the submission of the task, run its tests
    python tools/chelper.py submission <task>   write the submission and try it, to see that it runs
    python tools/chelper.py tests               run the tasks that are kept as tests of the library
    python tools/chelper.py check <directory>   run the tests of the task in a directory, wherever it is,
                                                with no submission written: what `tests` runs each task by
    python tools/chelper.py inline <file>       print a file with what it imports put in
    python tools/chelper.py debug <task> [test [file]] run the solution in this process, reading that test
                                                (or the file, in its place, by which it leaves
                                                <file>.ended once the solution has come to its end):
                                                what the debugger of an IDE is started on

A task is a directory of the tasks directory with a main.py, the solution, and its optional parts
next to it, each a program of its own: checker.py, interactor.py, run_twice.py, stress.py and
extra_tests.py (they print tests) and brute.py (a slow solution that is right). The tests are
tests/<name>.in with the answer in tests/<name>.ans if it is known; what the solution printed is
left in tests/<name>.out, where that is the output of the test: by a solution that reads the test,
and by the last run of one that is run twice if run_twice.py accepted. The one of an earlier run
is removed when the test starts. The programs are run by the Python this tool is run by, with the
project on their path and CHELPER_LOCAL in their environment, which is how a solution knows it is
not on the judge.

A run of the task you are working on is not stopped for taking longer than the time limit: it is let
run to its end and is a Time Limit then, and a solution that never ends runs until you stop the tool.
Only the runs nobody watches are stopped, at twice the time limit, or two seconds over it if that is
later: those of a task kept as a test (`tests`, `check`), of the generated tests of a stress run,
and of the trial of a submission. Every run is stopped once the solution holds more memory than
"memoryLimit" of chelper.properties lets one, megabytes: 16384 where that is not said, 0 for no
limit. It is of the project and not of a task: it keeps a solution that goes wrong from taking all
the memory of the machine.

How the solution is talked to is decided in this order:
  - "externalInteractor" of task.json, a command line of a program of the problem setters that is
    run in the directory of the task (a program named with a path is looked for there, a bare
    name on the PATH; it is run as it is written, a Python one is "python3 interactor.py"; a
    backslash makes the next character an ordinary one, on Windows only a "). With {solution}
    in it, it is a testing tool that starts the
    solution itself: {solution} becomes the command that runs the solution, the test is what the
    tool reads, what it prints is shown, and 0 accepts. Without, it is an interactor, used in the
    place of interactor.py. {input}, {output} and {answer} become the test, a file the program
    may write to and the answer of the test; an interactor that names none of them gets the three
    as its last arguments.
  - run_twice.py: the solution is run twice. The part is an interactor; when it accepts, what the
    last run of the solution printed is the output of the test, checked like any other.
  - interactor.py: it talks to the solution, and its verdict is the verdict.
  - "interactive": true of task.json: you talk to the solution, in the console. A task that is
    kept as a test is skipped then: there is nobody to type.
  - otherwise the solution reads the test and its output is checked.
An interactor has the solution ended and started anew by printing the line "##chelper next": it is
then sent the rest of what that run printed and the line "##chelper end", and what it prints from
there on goes to the next run. The time limit is for every run by itself, and the time of a run is
taken when the program of the solution ends. After a run that ended by itself and well the
interactor has one time limit more to ask for the next one, and then its input ends.

The submission is the solution with the modules of the project it imports put into it, see "the
submission" below. Where things are is what chelper.properties of the project says.

A run that is cancelled (SIGTERM, Ctrl+C) leaves nothing running: the tool stops what it has started,
the programs of the setters with what they have started in their turn, and ends with an error. It
does the same when the program that started it is no more (an IDE that crashed), where the system
tells who that is.

What the IDE asks for comes through the environment:
    CHELPER_TEAMCITY    tests are also reported as TeamCity service messages (a test tree)
    CHELPER_TESTS       the names of the tests to run, comma separated; all without it (and without
                        CHELPER_EXTRA_TESTS)
    CHELPER_EXTRA_TESTS the numbers of the generated tests to run, comma separated, and no others: the
                        stored tests are then only those CHELPER_TESTS names, and a number there is no
                        test of is a test that failed. A debugger is given a
                        generated test so: with CHELPER_RUN_INPUTS the test is left in that directory
                        as extra.in, with its answer, if it has one, as extra.ans
    CHELPER_SKIP_TESTS  the names of the tests that are switched off
    CHELPER_RUN_INPUTS  a directory, from where the tool is started: what an interactor sent every run
                        of the solution on a test is left there, as <test>.<run>.in. A debugger, which starts the solution by itself,
                        gives it that: Debug of a run twice task runs the test this way first, and then
                        debugs one run after the other. Such a run is stopped as one nobody watches is,
                        and what the solution printed is left there too, as <test>.out, and not by
                        the test; nothing is left of a stress run
    CHELPER_STRESS      generate tests until one fails, and keep that one as a test
    CHELPER_STRESS_WORKERS  how many generated tests are run at a time, 1 to 32; without it 10, or as
                            many as the machine has processors where those are fewer
    CHELPER_STRESS_SERVE    0 has every program started for every generated test
    CHELPER_SUBMISSION  a file `submission` writes the submission to as well as to the one of the
                        project; a path that is not absolute is from the root of the project
A task that is kept as a test (`tests`, `check`) is asked itself: the tests that "disabledTests" of
its task.json names are not run. (CHELPER_KEPT is what `tests` gives the runs it starts: what it has
said of a task.json that could not be read is not said again.)

A stress run does not start a Python for every program of every generated test, which takes far
longer than a small test does: where the system can fork (not on Windows) and the solution reads the
test and its output is checked, the programs of the task are each started once, by

    python tools/chelper.py serve stress|solution|brute|checker <the program>

and asked for one test after another, see "programs that are asked" below. Each test is still run by
a process of its own, a copy of the one that has read the program and what it imports: nothing is
kept from one test to the next. A test that fails so is run once more with every program started
for it alone, and that run is the one shown. Several tests are run at a time, each by a worker with
files of its own, whether the programs are asked or started for every test; the first test that
fails ends the run, and need not be the one with the smallest number. A solution that took too long
among the others is run once more with no other test beside it before that is believed, so that
the time it takes is its own: the other workers end the test they are at and wait. Only a task with
an interactor has its tests run one after another.

A copy ends without the end of a Python, which takes longer than a small test: it does itself what
of that end can be seen, see end_of_program. Where that is not all there is, the program is started
for every test instead, with nothing said: one that names `__del__`, and one that comes to its end
with something left that has more to do when it is let go of (an object of a class with `__del__`,
a generator that was left inside a `try` or a `with`, a file of a class that closes in a way of its
own, a thread that still runs). Not seen, and so not done by a copy: what an object says with
`__del__` that the collector does not know of (of a class with empty `__slots__`, in a module the
program imports), and what is called as an object that is weakly referred to goes.

It needs Python 3.8 or later, and nothing but the standard library. This file belongs to the
project: change it as you like.
"""
from __future__ import annotations

import ast
import builtins
import copy
import json
import os
import queue
import re
import shlex
import shutil
import signal
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

# -------------------------------------------------------------------------------------------------
# the settings


def read_properties(path):
    """What a .properties file says, as far as the IDE writes one."""
    result = {}
    try:
        text = path.read_bytes().decode("utf-8", "replace")
    except OSError:
        return result
    for line in text.split("\n"):
        line = line.strip(" \t\r\f")
        if not line or line[0] in "#!":
            continue
        match = re.match(r"([^=:]*?)[ \t\f]*[=:][ \t\f]*(.*)", line, re.DOTALL)
        if match:
            result[match.group(1)] = unescaped(match.group(2))
    return result


def unescaped(value):
    """A value of a .properties file as it is meant: the file is written the way Java writes one, with
    \\uXXXX for every character that is not ASCII (two of them for one beyond U+FFFF), \\t, \\n, \\r and
    \\f, and a backslash before any other character that is to be taken as it is. The white space at
    its end is not of it, unless it is escaped."""
    escapes = {"t": "\t", "n": "\n", "r": "\r", "f": "\f"}
    result = []
    kept = position = 0
    while position < len(value):
        character = value[position]
        position += 1
        if character != "\\":
            result.append(character)
            if character not in " \t\f":
                kept = len(result)
            continue
        if position == len(value):
            # a backslash with nothing after it
            break
        character = value[position]
        position += 1
        code = value[position:position + 4]
        if character == "u" and re.fullmatch(r"[0-9a-fA-F]{4}", code):
            result.append(chr(int(code, 16)))
            position += 4
        else:
            result.append(escapes.get(character, character))
        kept = len(result)
    # the two halves of a character beyond U+FFFF become that character
    return "".join(result[:kept]).encode("utf-16", "surrogatepass").decode("utf-16", "replace")


class Settings:
    def __init__(self, root=ROOT):
        properties = read_properties(root / "chelper.properties")

        def value(key, default):
            return properties.get(key) or default

        self.root = root
        self.tasks = root / value("defaultDirectory", "tasks")
        self.submission = root / value("outputFile", "output/main.py")
        kept = value("testDirectory", "")
        self.kept_tests = root / kept if kept and value("enableUnitTests", "false") == "true" else None
        self.input_extension = value("inputExtension", ".in")
        self.answer_extension = value("answerExtension", ".ans")
        # how much memory a solution may use here, in megabytes: one that uses more is stopped. No limit
        # of a task: it keeps a solution that goes wrong from taking all the memory there is. 0 is none.
        # Read by the one rule every reader of the file has: with the ASCII white space around it gone it
        # is one to eight ASCII digits, and anything else (a sign, an underscore, a digit of another script:
        # int() would take those) is no limit that was set, so the one of a project that says nothing
        written = value("memoryLimit", "").strip(" \t\n\r\x0b\x0c")
        self.memory_limit = int(written) if re.fullmatch(r"[0-9]{1,8}", written) else 16384
        # what a solution does not use of the modules it imports is left out of its submission
        self.remove_unused = value("removeUnused", "true") != "false"


# -------------------------------------------------------------------------------------------------
# printing

BLUE = "\x1B[36m"
RED = "\x1B[31m"
GREEN = "\x1B[32m"
DEF = "\x1B[0m"
LINE = "====================================================="

# at most this much of an input, an answer or an output is printed
PRINT_LIMIT = 2000

print_lock = threading.Lock()


def say(*parts):
    with print_lock:
        sys.stdout.write("".join(str(part) for part in parts) + "\n")
        sys.stdout.flush()


def ide():
    return "CHELPER_TEAMCITY" in os.environ


def ide_message(kind, **attributes):
    """Prints a TeamCity service message; does nothing outside the IDE."""
    if not ide():
        return
    line = "##teamcity[" + kind
    for key, value in attributes.items():
        for plain, escaped in (("|", "||"), ("'", "|'"), ("\n", "|n"), ("\r", "|r"), ("[", "|["), ("]", "|]")):
            value = value.replace(plain, escaped)
        line += " " + key + "='" + value + "'"
    say(line + "]")


def names_from(variable):
    return [name.strip() for name in os.environ.get(variable, "").split(",") if name.strip()]


def trimmed(text):
    return text if len(text) <= PRINT_LIMIT else text[:PRINT_LIMIT] + "..."


def seconds(milliseconds):
    return "%.3f" % (milliseconds / 1000.0)


def read_file(path):
    # a program on Windows ends its lines with a carriage return too: what is shown and compared has none
    try:
        return Path(path).read_bytes().decode("utf-8", "replace").replace("\r\n", "\n")
    except OSError:
        return None


def first_lines(text):
    return trimmed(text).rstrip("\r\n")


def test_order(name):
    """Numbered tests by number, then the rest by name with the numbers in them compared as numbers."""
    pieces = [(0, int(piece), "") if piece.isdigit() else (1, 0, piece) for piece in re.split(r"(\d+)", name) if piece]
    return (0 if name.isdigit() else 1, pieces)


# -------------------------------------------------------------------------------------------------
# the task


class Verdict:
    OK = "OK"
    WRONG_ANSWER = "Wrong Answer"
    TIME_LIMIT = "Time Limit"
    RUNTIME_ERROR = "Runtime Error"

    def __init__(self, kind=OK, message="", milliseconds=0, stopped=False):
        self.kind = kind
        self.message = message
        self.milliseconds = milliseconds
        # whether it is this tool that ended the run of the solution, for the time it took, the memory it
        # held or what it printed: such a run says nothing of what the solution would have done
        self.stopped = stopped

    def __str__(self):
        return self.kind + (" (" + self.message + ")" if self.message else "")


# what is said of the signals that are the usual ends of a program that crashed
SIGNALS = {11: " (segmentation fault)", 6: " (aborted)", 8: " (arithmetic error)", 9: " (killed)"}


def description(code):
    """How a program ended, if not well: in the words the testers of the other languages have, see "The
    words" of the contract."""
    if code == 0:
        return ""
    if code < 0:
        return "signal %d%s" % (-code, SIGNALS.get(-code, ""))
    # the way Windows says how a program crashed
    return "exit code 0x%08X" % code if code >= 0x80000000 else "exit code %d" % code


class Task:
    PARTS = ("checker", "interactor", "run_twice", "stress", "extra_tests", "brute")
    # how the solution is talked to
    TOOL, EXTERNAL, RUN_TWICE, INTERACTOR, CONSOLE, CLASSIC = \
        "testing tool", "external interactor", "run twice", "interactor", "console", "classic"

    def __init__(self, settings, directory):
        self.settings = settings
        self.directory = Path(directory).resolve()
        self.name = self.directory.name
        self.tests = self.directory / "tests"
        self.main = self.directory / "main.py"
        self.time_limit = 2000
        self.interactive = False
        # the command of the interactor or the testing tool of the problem setters, split into its
        # arguments, the placeholders still in them; or what is wrong with it, if it is no command
        self.external = []
        self.external_problem = None
        # the tests that are switched off, which is looked at when the task is run as one kept as a test
        self.disabled = []
        # why task.json, which is there, says nothing: it could not be read, or is not what it should be
        self.undescribed = None
        described = {}
        try:
            described = json.loads((self.directory / "task.json").read_bytes().decode("utf-8"))
            if not isinstance(described, dict):
                raise ValueError
        except FileNotFoundError:
            pass
        except OSError as error:
            self.undescribed = error.strerror or str(error)
        except (ValueError, RecursionError):
            described = {}
            self.undescribed = "it is not a JSON object"
        self.interactive = described.get("interactive") is True
        external = described.get("externalInteractor")
        if isinstance(external, str) and external.strip():
            try:
                self.external = split_command(external)
            except ValueError as error:
                self.external_problem = str(error)
        try:
            self.time_limit = max(1, int(float(described.get("timeLimit", 2000))))
        except (ValueError, TypeError, OverflowError):
            pass
        disabled = described.get("disabledTests")
        if isinstance(disabled, list):
            self.disabled = [name for name in disabled if isinstance(name, str)]
        for part in Task.PARTS:
            file = self.directory / (part + ".py")
            setattr(self, part, file if file.is_file() else None)
        if self.external or self.external_problem:
            # the placeholders are looked for in the arguments, not in the line they were split from
            tool = any("{solution}" in argument for argument in self.external)
            self.interaction = Task.TOOL if tool else Task.EXTERNAL
        elif self.run_twice:
            self.interaction = Task.RUN_TWICE
        elif self.interactor:
            self.interaction = Task.INTERACTOR
        else:
            self.interaction = Task.CONSOLE if self.interactive else Task.CLASSIC
        self.scratch = Path(tempfile.mkdtemp(prefix="chelper_" + self.name + "_"))
        scratches.add(self.scratch)
        # what ends the stress run this is a worker of, see Halt: it is told of the programs that are
        # waited for
        self.halt = None
        # what is not shown of what the solution says on the way: set while generated tests are run
        self.quiet = False
        # whether it is run as a task that is kept as a test: the tests its task.json switches off are not run
        self.kept = False
        # whether the runs are ones nobody watches although the task is not kept as a test: the generated
        # tests of a stress run, and the trial of a submission. They are stopped as those of a kept task are
        self.unwatched = False
        self.environment = dict(os.environ)
        path = [str(settings.root)] + ([os.environ["PYTHONPATH"]] if os.environ.get("PYTHONPATH") else [])
        self.environment["PYTHONPATH"] = os.pathsep.join(path)
        self.environment["CHELPER_LOCAL"] = "1"

    def close(self):
        shutil.rmtree(self.scratch, ignore_errors=True)
        scratches.discard(self.scratch)

    def kill_limit(self):
        """A solution that runs longer than this is stopped, where runs are stopped at all: those nobody
        watches, with nobody there to stop one that never ends. They are the runs of a task that is kept as
        a test (CHELPER_KEPT), of the generated tests of a stress run, and of the trial of a submission
        (`unwatched`). A run of a test of a task one is working on is let run to its end, and is a Time
        Limit then if it took too long."""
        if not self.kept and not self.unwatched and "CHELPER_KEPT" not in os.environ \
                and not os.environ.get("CHELPER_RUN_INPUTS"):
            # (a run that is to leave what it was sent is one before a debugger: it is to end)
            return 10 ** 12
        return self.trial_limit()

    def trial_limit(self):
        """How long a run that nobody watches may take: one of a task kept as a test, of a generated test of
        a stress run, and of the trial of a submission."""
        return max(2 * self.time_limit, self.time_limit + 2000)

    def input_file(self, test):
        return self.tests / (test + self.settings.input_extension)

    def answer_file(self, test):
        return self.tests / (test + self.settings.answer_extension)

    def output_file(self, test):
        # A run that is to leave what it was sent, one before a debugger, leaves what the solution printed
        # there as well, where it can: the file by the test is that of the run of the one who works on the
        # task, which may be going on.
        if os.environ.get("CHELPER_RUN_INPUTS") and "CHELPER_STRESS" not in os.environ:
            try:
                os.makedirs(os.environ["CHELPER_RUN_INPUTS"], exist_ok=True)
                return Path(os.environ["CHELPER_RUN_INPUTS"]) / (test + ".out")
            except OSError:
                # (nor where it cannot: with what the tool keeps for itself then)
                return self.scratch / (test + ".out")
        return self.tests / (test + ".out")

    def test_names(self):
        extension = self.settings.input_extension
        names = []
        if self.tests.is_dir():
            for file in self.tests.iterdir():
                name = file.name
                if file.is_file() and name.endswith(extension) and len(name) > len(extension) and name[0] != ".":
                    names.append(name[:-len(extension)])
        return sorted(names, key=test_order)

    def command(self, program, *arguments):
        return [sys.executable, str(program)] + [str(argument) for argument in arguments]

    def start(self, command, stdin=None, stdout=None, stderr=None):
        return self.waited(launch(command, stdin=stdin, stdout=stdout, stderr=stderr, env=self.environment,
                                  bufsize=0))

    def waited(self, process):
        """A program of a test of this task was started and is waited for now: a stress run that ends
        meanwhile stops it, see Halt. Returns the program."""
        if self.halt is not None:
            self.halt.add(process)
        return process

    def setters_environment(self):
        """What a program of the problem setters is started with: what a Python one prints comes in the
        order it was printed."""
        return dict(self.environment, PYTHONUNBUFFERED="1")

    def say_undescribed(self):
        """Says, if task.json is there and says nothing, that it is so and what the task is taken to be."""
        if self.undescribed:
            say(RED, "task.json of ", self.name, " could not be read (", self.undescribed, "): its defaults are "
                "assumed (a time limit of 2000 ms, no externalInteractor, not interactive, no test switched off)", DEF)

    def solution_errors(self):
        """Where what the solution says to you goes: to the console, or to a file while that is not shown."""
        return open(self.scratch / "solution.err", "wb") if self.quiet else None


# how often a solution that runs is looked at, milliseconds: how much memory it holds, how much it printed
POLL = 20


def finish(process, limit, stopped=None):
    """Waits for a program for so many milliseconds, and stops it then; it is also stopped once `stopped`,
    which is asked every POLL milliseconds, says so. Returns whether it ended itself."""
    try:
        if stopped is None:
            process.wait(None if limit is None else limit / 1000.0)
            return True
        started = time.monotonic()
        while True:
            try:
                process.wait(min(POLL / 1000.0, max(0.0, limit / 1000.0 - (time.monotonic() - started))))
                return True
            except subprocess.TimeoutExpired:
                if since(started) >= limit or stopped():
                    raise
    except subprocess.TimeoutExpired:
        stop(process)
        process.wait()
        return False


# what Windows is asked how much memory a program holds with: made when first needed, and once. (Two
# workers of a stress run that need it first at the same time make one each, and all use the first.)
windows_memory = []


def windows_memory_of(process):
    """How much memory a running program holds on Windows, bytes: the larger of what is in memory and what
    was committed, of the program and of the programs it has started itself. Those are looked for only
    where the Python that runs the solution is the one of a virtual environment: python.exe is there a
    small program that starts the real Python and waits for it, and the memory of the solution is in
    that one. (The solution is still run by the python.exe of the environment, which is what finds the
    packages of the environment. What the real Python starts in its turn is not counted, as what a
    solution starts is not counted anywhere.) None if Windows does not say."""
    import ctypes
    kernel, Counters, Entry = windows_kernel()

    def held(handle):
        counters = Counters()
        counters.cb = ctypes.sizeof(counters)
        if not kernel.K32GetProcessMemoryInfo(handle, ctypes.byref(counters), counters.cb):
            return None
        return max(counters.WorkingSetSize, counters.PagefileUsage)

    own = int(process._handle)
    memory = held(own)
    if memory is None or not in_environment():
        return memory
    # what it has started is looked for until it is found, four times a second and not more often: every
    # program there is is gone through for it, which takes its time. What was found is asked every time
    last = getattr(process, "_chelper_children", None)
    if last is None or not last[1] and time.monotonic() - last[0] >= 0.25:
        last = process._chelper_children = (time.monotonic(), windows_children(process))
    born = windows_created(own)
    for child in last[1]:
        # PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_VM_READ
        handle = kernel.OpenProcess(0x1010, False, child)
        if not handle:
            continue
        try:
            # the number of a program that is no more is given to another: what was started before this
            # program was is a child of the one that had its number then, and none of its own
            started = windows_created(handle)
            if born is not None and started is not None and started >= born:
                memory += held(handle) or 0
        finally:
            kernel.CloseHandle(handle)
    return memory


def in_environment():
    """Whether the Python that runs this tool, and the solution, is the one of a virtual environment."""
    return sys.prefix != getattr(sys, "base_prefix", sys.prefix)


def windows_kernel():
    """What Windows is asked about the programs there are with: kernel32, and the two structures."""
    import ctypes
    from ctypes import wintypes
    if not windows_memory:
        class Counters(ctypes.Structure):
            _fields_ = [("cb", wintypes.DWORD), ("PageFaultCount", wintypes.DWORD)] + \
                [(name, ctypes.c_size_t) for name in (
                    "PeakWorkingSetSize", "WorkingSetSize", "QuotaPeakPagedPoolUsage", "QuotaPagedPoolUsage",
                    "QuotaPeakNonPagedPoolUsage", "QuotaNonPagedPoolUsage", "PagefileUsage", "PeakPagefileUsage")]

        class Entry(ctypes.Structure):
            _fields_ = [("dwSize", wintypes.DWORD), ("cntUsage", wintypes.DWORD), ("th32ProcessID", wintypes.DWORD),
                        ("th32DefaultHeapID", ctypes.c_size_t), ("th32ModuleID", wintypes.DWORD),
                        ("cntThreads", wintypes.DWORD), ("th32ParentProcessID", wintypes.DWORD),
                        ("pcPriClassBase", wintypes.LONG), ("dwFlags", wintypes.DWORD),
                        ("szExeFile", wintypes.WCHAR * 260)]

        kernel = ctypes.WinDLL("kernel32", use_last_error=True)
        kernel.K32GetProcessMemoryInfo.restype = wintypes.BOOL
        kernel.K32GetProcessMemoryInfo.argtypes = (wintypes.HANDLE, ctypes.POINTER(Counters), wintypes.DWORD)
        kernel.CreateToolhelp32Snapshot.restype = wintypes.HANDLE
        kernel.CreateToolhelp32Snapshot.argtypes = (wintypes.DWORD, wintypes.DWORD)
        kernel.Process32FirstW.restype = kernel.Process32NextW.restype = wintypes.BOOL
        kernel.Process32FirstW.argtypes = kernel.Process32NextW.argtypes = (wintypes.HANDLE, ctypes.POINTER(Entry))
        kernel.OpenProcess.restype = wintypes.HANDLE
        kernel.OpenProcess.argtypes = (wintypes.DWORD, wintypes.BOOL, wintypes.DWORD)
        kernel.GetProcessTimes.restype = wintypes.BOOL
        kernel.GetProcessTimes.argtypes = (wintypes.HANDLE,) + (ctypes.POINTER(ctypes.c_ulonglong),) * 4
        kernel.CloseHandle.restype = wintypes.BOOL
        kernel.CloseHandle.argtypes = (wintypes.HANDLE,)
        kernel.TerminateProcess.restype = wintypes.BOOL
        kernel.TerminateProcess.argtypes = (wintypes.HANDLE, wintypes.UINT)
        windows_memory.append((kernel, Counters, Entry))
    return windows_memory[0]


def windows_created(handle):
    """When the program of that handle was started, as Windows counts time; None if it does not say."""
    import ctypes
    kernel = windows_kernel()[0]
    times = [ctypes.c_ulonglong() for _ in range(4)]
    return times[0].value if kernel.GetProcessTimes(handle, *map(ctypes.byref, times)) else None


def windows_children(process):
    """The numbers of the programs whose parent has the number of that program: every program there is
    is gone through for them."""
    import ctypes
    from ctypes import wintypes
    kernel, _, Entry = windows_kernel()
    children = []
    # TH32CS_SNAPPROCESS
    snapshot = kernel.CreateToolhelp32Snapshot(0x2, 0)
    if snapshot and snapshot != wintypes.HANDLE(-1).value:
        try:
            entry = Entry()
            entry.dwSize = ctypes.sizeof(Entry)
            found = kernel.Process32FirstW(snapshot, ctypes.byref(entry))
            while found:
                if entry.th32ParentProcessID == process.pid and entry.th32ProcessID != process.pid:
                    children.append(entry.th32ProcessID)
                found = kernel.Process32NextW(snapshot, ctypes.byref(entry))
        finally:
            kernel.CloseHandle(snapshot)
    return children


def windows_stop_children(process):
    """Has what a running program has started itself stopped with it, on Windows: returns what does it,
    to be called once the program itself is stopped. The programs are taken hold of here, while their
    parent still runs: its number is its own until then, and theirs stay theirs while they are held."""
    kernel = windows_kernel()[0]
    born = windows_created(int(process._handle))
    held = []
    for child in windows_children(process):
        # PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_TERMINATE
        handle = kernel.OpenProcess(0x1001, False, child)
        if not handle:
            continue
        # what was started before the program was is no child of it, see windows_memory_of
        started = windows_created(handle)
        if born is not None and started is not None and started >= born:
            held.append(handle)
        else:
            kernel.CloseHandle(handle)

    def stop_them():
        for handle in held:
            kernel.TerminateProcess(handle, 1)
            kernel.CloseHandle(handle)

    return stop_them


def memory_of(process):
    """How much memory a running program holds, in bytes: what of it is in memory, and on Linux what of
    it was moved to the swap as well, so that a machine that swaps does not hide it. On Windows see
    windows_memory_of. None where that cannot be told, and for a program that has ended."""
    try:
        if process.poll() is not None:
            return None
        if sys.platform.startswith("linux"):
            memory = None
            with open("/proc/%d/status" % process.pid) as status:
                for line in status:
                    if line.startswith(("VmRSS:", "VmSwap:")):
                        memory = (memory or 0) + int(line.split()[1]) * 1024
            return memory
        if os.name == "nt":
            return windows_memory_of(process)
        # no /proc: ps is asked, which takes its time, so not more often than four times a second
        last = getattr(process, "_chelper_memory", None)
        if last is not None and time.monotonic() - last[0] < 0.25:
            return last[1]
        asked = subprocess.run(["ps", "-o", "rss=", "-p", str(process.pid)], stdin=subprocess.DEVNULL,
                               stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        text = asked.stdout.decode("ascii", "replace").strip()
        memory = int(text) * 1024 if text.isdigit() else None
        process._chelper_memory = (time.monotonic(), memory)
        return memory
    except (OSError, ValueError, AttributeError):
        return None


def too_much_memory(task, process):
    """Whether the program uses more memory than a solution may here, see Settings."""
    limit = task.settings.memory_limit
    if limit <= 0:
        return False
    memory = memory_of(process)
    return memory is not None and memory > limit * 1024 * 1024


def used_too_much(task):
    return "the solution used more than %d MB of memory and was stopped" % task.settings.memory_limit


def too_long(output):
    """Whether what the solution printed to a file is more than a solution may print."""
    try:
        return os.path.getsize(output) > OUTPUT_LIMIT
    except OSError:
        return False


def compare_tokens(answer, output):
    """Compares the output with the answer word by word; says where they differ, if they do."""
    expected, actual = answer.split(), output.split()
    for i, (one, other) in enumerate(zip(expected, actual)):
        if one != other:
            return "token #%d: expected '%s', found '%s'" % (i + 1, trimmed(one), trimmed(other))
    if len(expected) != len(actual):
        return "expected %d tokens, found %d" % (len(expected), len(actual))
    return None


def answer_given(task, answer):
    if answer.exists():
        return answer
    empty = task.scratch / "no.ans"
    empty.write_bytes(b"")
    return empty


def check(task, input, answer, output):
    """Has the output checked: by the checker of the task if it has one, otherwise against the answer."""
    if task.checker:
        # as testlib has it: the test, the output, the answer; the exit code is the verdict
        said = task.scratch / "checker.txt"
        with open(said, "wb") as stream:
            checker = task.start(task.command(task.checker, input, output, answer_given(task, answer)),
                                 stdout=stream, stderr=subprocess.STDOUT)
            if not finish(checker, 60000):
                return Verdict(Verdict.WRONG_ANSWER, "the checker did not finish in a minute")
        message = first_lines(read_file(said) or "")
        if checker.returncode != 0:
            return Verdict(Verdict.WRONG_ANSWER, message or "checker: " + description(checker.returncode))
        return Verdict(Verdict.OK, message)
    expected = read_file(answer)
    if expected is not None:
        difference = compare_tokens(expected, read_file(output) or "")
        if difference:
            return Verdict(Verdict.WRONG_ANSWER, difference)
    return Verdict()


def run_classic(task, input, answer, output, solution=None, checked=True):
    """Runs the solution on a test that is a file, its output going to a file. `solution` is how it is
    started where that is not the usual way (the command, the environment, the directory: the trial of
    a submission), and what such a run printed is not looked at where it is not `checked`."""
    command, environment, directory = solution or (task.command(task.main), task.environment, None)
    try:
        written = open(output, "wb")
    except OSError as error:
        return Verdict(Verdict.RUNTIME_ERROR, "%s could not be written: %s" % (output, error.strerror or error))
    errors = task.solution_errors()
    try:
        with open(input, "rb") as stdin, written as stdout:
            started = time.monotonic()
            solution = task.waited(launch(command, stdin=stdin, stdout=stdout, stderr=errors, env=environment,
                                          cwd=directory, bufsize=0))
            bloated = []

            def over():
                # looked at as often as what it printed: a solution that goes wrong does not get to take
                # all the memory there is
                if too_much_memory(task, solution):
                    bloated.append(True)
                return bool(bloated) or too_long(output)

            finished = finish(solution, task.kill_limit(), over)
            elapsed = int((time.monotonic() - started) * 1000)
    finally:
        if errors:
            errors.close()
    if bloated:
        return Verdict(Verdict.RUNTIME_ERROR, used_too_much(task), elapsed, stopped=True)
    if too_long(output):
        # stopped for it, or ended by itself: it is not checked, and not shown
        return Verdict(Verdict.RUNTIME_ERROR, TOO_MUCH, elapsed, stopped=True)
    if not finished:
        return Verdict(Verdict.TIME_LIMIT, "stopped after " + seconds(elapsed) + "s", elapsed, stopped=True)
    if solution.returncode != 0:
        return Verdict(Verdict.RUNTIME_ERROR, description(solution.returncode), elapsed)
    if elapsed > task.time_limit:
        return Verdict(Verdict.TIME_LIMIT, "", elapsed)
    if not checked:
        return Verdict(milliseconds=elapsed)
    verdict = check(task, input, answer, output)
    verdict.milliseconds = elapsed
    return verdict


# -------------------------------------------------------------------------------------------------
# interaction
#
# An interactor, the part of the task or a program of the problem setters, is started as
#
#     <program> <the test> <a file it may write to> <the answer of the test>
#
# and reads what the solution prints and prints what the solution reads; 0 accepts. This tool is
# between the two, and so an interactor can have the solution ended and started anew: it prints the
# line "##chelper next", the solution gets the end of its input and is waited for, the interactor is
# sent the rest of what that run printed and then the line "##chelper end", and what the interactor
# prints from then on goes to a new solution. A solution may end by itself before that is asked for:
# the input of the interactor is kept open for one time limit more after a run that ended well, and
# ends at once after one that did not.

NEXT = b"##chelper next"
# a solution may print this much, bytes: what the tool keeps of it at a time is no more than that
OUTPUT_LIMIT = 64 * 1024 * 1024
TOO_MUCH = "the solution printed more than 64 MiB"
END = b"##chelper end"


class Echo:
    """Prints what goes one way of an interaction, line by line, each line marked."""

    def __init__(self, mark, quiet):
        self.mark = mark
        self.quiet = quiet
        self.line = b""
        self.printed = 0

    def add(self, data):
        *lines, self.line = (self.line + data).split(b"\n")
        for line in lines:
            self.flush(line)

    def flush(self, line):
        if self.quiet or self.printed >= PRINT_LIMIT * 20:
            return
        text = line.decode("utf-8", "replace").rstrip("\r")
        say(self.mark, trimmed(text))
        self.printed += min(len(text), PRINT_LIMIT) + 1
        if self.printed >= PRINT_LIMIT * 20:
            say(self.mark, "... (the rest is not shown)")

    def finish(self):
        if self.line:
            self.flush(self.line)
            self.line = b""


def send(stream, data):
    """Writes to a program all of it; says whether the program took it."""
    try:
        while data:
            written = stream.write(data)
            data = data[len(data) if written is None else written:]
        return True
    except (OSError, ValueError):
        return False


def close(stream):
    try:
        stream.close()
    except OSError:
        pass


def stop(process):
    """Stops a program. On Windows, where the Python of this tool is the one of a virtual environment,
    what the program has started itself is stopped with it: python.exe is there a small program that
    starts the real Python, see windows_memory_of, and the memory the solution was stopped for is in
    that one. (The python.exe of CPython takes it along when it is stopped; nothing says every one does.)"""
    stop_children = None
    if os.name == "nt" and in_environment():
        try:
            if process.poll() is None:
                stop_children = windows_stop_children(process)
        except (OSError, ValueError, AttributeError):
            pass
    try:
        process.kill()
    except OSError:
        pass
    if stop_children:
        stop_children()


# how long what a program printed is waited for once the program is no more, seconds: something it
# started may have got away and still hold what it printed to
DRAIN = 1.0
# an interactor that was given the end of its input has this many milliseconds to end; and one that is
# to take what a run printed has them, and a time limit, after the program of the run ended
AFTER_END = 2000
# an interactor whose output has ended is given this many milliseconds to be seen to have ended, before
# the run is given the end of its input
LINGER = 100


def windows_job(process=None):
    """A job, with the program in it if one is given: what the program starts is in it too, and is still
    found there when the program itself has ended. What is in a job ends with this tool, however this
    tool is ended. An OSError if Windows does not give one, or does not put the program into it."""
    import ctypes
    from ctypes import wintypes
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel.CreateJobObjectW.restype = wintypes.HANDLE
    kernel.CreateJobObjectW.argtypes = (ctypes.c_void_p, wintypes.LPCWSTR)
    kernel.SetInformationJobObject.restype = wintypes.BOOL
    kernel.SetInformationJobObject.argtypes = (wintypes.HANDLE, ctypes.c_int, ctypes.c_void_p, wintypes.DWORD)
    kernel.AssignProcessToJobObject.restype = wintypes.BOOL
    kernel.AssignProcessToJobObject.argtypes = (wintypes.HANDLE, wintypes.HANDLE)
    kernel.TerminateJobObject.restype = wintypes.BOOL
    kernel.TerminateJobObject.argtypes = (wintypes.HANDLE, wintypes.UINT)
    kernel.CloseHandle.restype = wintypes.BOOL
    kernel.CloseHandle.argtypes = (wintypes.HANDLE,)

    class Basic(ctypes.Structure):
        _fields_ = [("PerProcessUserTimeLimit", ctypes.c_longlong), ("PerJobUserTimeLimit", ctypes.c_longlong),
                    ("LimitFlags", wintypes.DWORD), ("MinimumWorkingSetSize", ctypes.c_size_t),
                    ("MaximumWorkingSetSize", ctypes.c_size_t), ("ActiveProcessLimit", wintypes.DWORD),
                    ("Affinity", ctypes.c_size_t), ("PriorityClass", wintypes.DWORD),
                    ("SchedulingClass", wintypes.DWORD)]

    class Extended(ctypes.Structure):
        _fields_ = [("BasicLimitInformation", Basic), ("IoInfo", ctypes.c_ulonglong * 6),
                    ("ProcessMemoryLimit", ctypes.c_size_t), ("JobMemoryLimit", ctypes.c_size_t),
                    ("PeakProcessMemoryUsed", ctypes.c_size_t), ("PeakJobMemoryUsed", ctypes.c_size_t)]

    job = kernel.CreateJobObjectW(None, None)
    if not job:
        raise ctypes.WinError(ctypes.get_last_error())
    # what is in it is ended when the job is closed, which it is when this tool is no more
    limits = Extended()
    limits.BasicLimitInformation.LimitFlags = 0x2000
    kernel.SetInformationJobObject(job, 9, ctypes.byref(limits), ctypes.sizeof(limits))
    if process is not None and not kernel.AssignProcessToJobObject(job, int(process._handle)):
        error = ctypes.WinError(ctypes.get_last_error())
        kernel.CloseHandle(job)
        raise error
    return kernel, job


CREATE_SUSPENDED = 0x4


def windows_resume(process):
    """Lets a program that was started suspended run: its one thread is looked for among the threads there
    are, since nothing else is known of it. An OSError if that cannot be done."""
    import ctypes
    from ctypes import wintypes
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)

    class Entry(ctypes.Structure):
        _fields_ = [("dwSize", wintypes.DWORD), ("cntUsage", wintypes.DWORD), ("th32ThreadID", wintypes.DWORD),
                    ("th32OwnerProcessID", wintypes.DWORD), ("tpBasePri", wintypes.LONG),
                    ("tpDeltaPri", wintypes.LONG), ("dwFlags", wintypes.DWORD)]

    kernel.CreateToolhelp32Snapshot.restype = wintypes.HANDLE
    kernel.CreateToolhelp32Snapshot.argtypes = (wintypes.DWORD, wintypes.DWORD)
    kernel.Thread32First.restype = kernel.Thread32Next.restype = wintypes.BOOL
    kernel.Thread32First.argtypes = kernel.Thread32Next.argtypes = (wintypes.HANDLE, ctypes.POINTER(Entry))
    kernel.OpenThread.restype = wintypes.HANDLE
    kernel.OpenThread.argtypes = (wintypes.DWORD, wintypes.BOOL, wintypes.DWORD)
    kernel.ResumeThread.restype = wintypes.DWORD
    kernel.ResumeThread.argtypes = (wintypes.HANDLE,)
    kernel.CloseHandle.restype = wintypes.BOOL
    kernel.CloseHandle.argtypes = (wintypes.HANDLE,)
    # TH32CS_SNAPTHREAD: every thread of the system, there is no asking for those of one program
    snapshot = kernel.CreateToolhelp32Snapshot(0x4, 0)
    if not snapshot or snapshot == wintypes.HANDLE(-1).value:
        raise ctypes.WinError(ctypes.get_last_error())
    resumed = False
    try:
        entry = Entry()
        entry.dwSize = ctypes.sizeof(Entry)
        found = kernel.Thread32First(snapshot, ctypes.byref(entry))
        while found:
            if entry.th32OwnerProcessID == process.pid:
                # THREAD_SUSPEND_RESUME
                thread = kernel.OpenThread(0x2, False, entry.th32ThreadID)
                if not thread:
                    raise ctypes.WinError(ctypes.get_last_error())
                try:
                    if kernel.ResumeThread(thread) == 0xFFFFFFFF:
                        raise ctypes.WinError(ctypes.get_last_error())
                    resumed = True
                finally:
                    kernel.CloseHandle(thread)
            found = kernel.Thread32Next(snapshot, ctypes.byref(entry))
    finally:
        kernel.CloseHandle(snapshot)
    if not resumed:
        raise OSError("the program was started suspended, and its thread was not found")


# the programs this tool has started and has not seen the end of, the ones that were started apart
# until they were stopped with what they had started: what is ended when the tool itself is
running = set()
tree_lock = threading.RLock()
# held while a program is started and remembered, and by the thread that stops the tool, for good
spawn_lock = threading.RLock()
# the signals that told the tool to stop, and what wakes the thread that does it: see stop_when_told
stop_asked = []
stop_wake = threading.Lock()
# how long that thread waits for a lock another thread holds before it goes on without, seconds: the
# tool ends when it is told to, whatever the state it is in
STOP_PATIENCE = 2.0
# how often it is looked whether the program that started this tool is still there, seconds
PARENT_POLL = 0.2
# how long a program that is asked has to stop its copy and end once it is told to, seconds, before it
# is stopped itself: it does so at once, if it is not kept from running at all
ASKED_PATIENCE = 2.0
# on Windows, the job the programs that are not started apart are in
shared_job = []
# set once the tool is being stopped: no program is started from then on
stopping = threading.Event()
# the directories of the tasks that are open, see Task.scratch: a tool that is stopped removes them
scratches = set()


def told():
    """Whether the tool was told to stop, or is being stopped: what its programs do from then on is not
    what they would have done."""
    return bool(stop_asked) or stopping.is_set()


def launch(command, apart=False, **options):
    """Starts a program, and remembers it. One that is started apart can be stopped with everything it
    starts, whether it is still there itself or not: it is in a session of its own, on Windows in a job."""
    # Started and remembered in one piece: told to stop in between, the tool would end and leave a program
    # it does not know of, in a session of its own. stop_everything waits for this, see there; and once
    # it has begun nothing is started any more: this waits until the tool is gone
    with spawn_lock:
        process = None if stopping.is_set() else remembered(command, apart, options)
    while process is None:
        # the tool is being stopped: this thread has nothing more to do, and is gone with the tool
        time.sleep(1)
    return process


def remembered(command, apart, options):
    """What launch does, for the one who holds spawn_lock. None if the tool was told to stop meanwhile:
    the program is not there then."""
    if apart and os.name == "nt":
        # it does not run before it is in its job: nothing it starts gets away
        options["creationflags"] = options.get("creationflags", 0) | CREATE_SUSPENDED
    process = subprocess.Popen(command, start_new_session=apart and os.name != "nt", **options)
    process.apart = apart
    process.job = None
    if stopping.is_set():
        # The tool was told to stop while this was being started, and the one that stops it does not wait
        # for that for ever: it may have gone through what is remembered already, and may hold tree_lock
        # for good. Nobody else knows of this program, so it is stopped here, with what it has started
        kill_tree(process)
        return None
    if os.name == "nt":
        if apart:
            try:
                process.job = windows_job(process)
                windows_resume(process)
            except BaseException:
                # a program of the setters is not run uncontained: it could not be started
                if process.job:
                    process.job[0].TerminateJobObject(process.job[1], 1)
                    process.job[0].CloseHandle(process.job[1])
                    process.job = None
                stop(process)
                process.wait()
                for stream in (process.stdin, process.stdout, process.stderr):
                    if stream:
                        close(stream)
                raise
        else:
            with tree_lock:
                if not shared_job:
                    try:
                        shared_job.append(windows_job())
                    except OSError:
                        shared_job.append(None)
            if shared_job[0]:
                kernel, job = shared_job[0]
                kernel.AssignProcessToJobObject(job, int(process._handle))
    with tree_lock:
        for other in list(running):
            if other.returncode is not None and not other.apart:
                running.discard(other)
        running.add(process)
    return process


def start_apart(command, **options):
    """Starts a program of the problem setters, which may start programs of its own."""
    return launch(command, apart=True, bufsize=0, **options)


def stop_everything(number=None):
    """The tool is told to stop: a run was cancelled. Nothing it has started is left running, the
    programs of the setters that are in sessions of their own neither, and the tool ends. This is done
    by a thread of its own, see stop_when_told, so every lock it wants is one whose holder goes on and
    lets go of it; a lock that is not had in STOP_PATIENCE all the same is done without, and what is
    known is stopped as it is known."""
    # a program that is being started is remembered first, and none is started after: launch looks at
    # this once it has the lock, and again when its program is there
    stopping.set()
    spawn_lock.acquire(timeout=STOP_PATIENCE)
    # nothing is said any more: a run that was stopped here is no verdict
    quiet = print_lock.acquire(timeout=STOP_PATIENCE / 2)
    tree_lock.acquire(timeout=STOP_PATIENCE)
    stopped = []
    asked = []
    for process in list(running):
        if getattr(process, "passes_on", False) and process.poll() is None and os.name != "nt":
            # this tool again, with programs of its own to stop
            try:
                process.terminate()
            except OSError:
                pass
        elif getattr(process, "asked", False) and process.poll() is None and os.name != "nt":
            # a program that is asked: it stops the copy that runs a test, with what that has started,
            # which nobody else can find, and ends. All of them are told before any is waited for
            try:
                process.terminate()
                asked.append(process)
            except OSError:
                pass
        else:
            kill_tree(process)
            stopped.append(process)
    waited = time.monotonic()
    while time.monotonic() - waited < ASKED_PATIENCE and any(process.poll() is None for process in asked):
        time.sleep(0.005)
    for process in asked:
        # one that has not ended is stopped as every other program is, and its copy as well as can be
        kill_tree(process)
        stopped.append(process)
    if quiet:
        try:
            sys.stdout.flush()
        except (OSError, ValueError, RuntimeError):
            pass
    remove_scratches(stopped)
    os._exit(128 + number if number else 1)


def remove_scratches(stopped):
    """The directories of the tasks that are open are removed by a tool that is stopped too, as well as
    that can be done: the programs that were stopped, which print to files there, are given a second to
    be gone first, and a directory something still wrote to as it was removed is removed once more."""
    until = time.monotonic() + 1
    for process in stopped:
        try:
            process.wait(max(0.0, until - time.monotonic()))
        except (subprocess.TimeoutExpired, OSError, ValueError):
            pass
    for attempt in range(2):
        try:
            left = [directory for directory in list(scratches) if os.path.lexists(str(directory))]
        except RuntimeError:
            return
        if not left:
            return
        if attempt:
            time.sleep(0.05)
        for directory in left:
            shutil.rmtree(str(directory), ignore_errors=True)


def told_to_stop(number, frame):
    """What a signal that stops the tool does. Python runs this in the main thread, between two steps of
    whatever that thread is doing and with whatever locks that thread holds: so it stops nothing itself
    and waits for nothing, which could be a lock held by a thread that waits for one of this thread. It
    notes the signal and wakes the thread that stops the tool."""
    stop_asked.append(number)
    try:
        stop_wake.release()
    except RuntimeError:
        # it was woken already
        pass


def stopper(parent):
    """The thread that stops the tool: when a signal says so, and when the program that started the tool
    is no more, which is seen by this tool being given another parent. Nothing tells a tool whose IDE
    crashed to stop, and a solution that never ends would run for ever. `parent` is None where that is
    not looked at."""
    while not stop_asked:
        if parent is None:
            stop_wake.acquire()
        elif not stop_wake.acquire(timeout=PARENT_POLL) and os.getppid() != parent:
            # as if it had been told to end
            stop_asked.append(int(signal.SIGTERM))
    stop_everything(stop_asked[0])


def stop_when_told():
    """A run that is cancelled ends this tool with a signal: SIGTERM, Ctrl+C in a console, on Windows
    Ctrl+Break. (A tool that is ended there with no word leaves nothing either: the jobs see to that.)
    The signal is acted on by a thread that does nothing else, see told_to_stop. The same thread ends
    the tool when the one that started it has died without a word, where there is a way to see that
    (not on Windows) and there was such a program to begin with: a tool that was started by nobody
    (its parent is the first program of the system) has nobody to lose."""
    parent = None
    if os.name != "nt" and hasattr(os, "getppid"):
        parent = os.getppid()
        if parent <= 1:
            parent = None
    # held until a signal lets go of it
    stop_wake.acquire()
    threading.Thread(target=stopper, args=(parent,), daemon=True).start()
    for name in ("SIGTERM", "SIGINT", "SIGHUP", "SIGBREAK"):
        if hasattr(signal, name):
            try:
                signal.signal(getattr(signal, name), told_to_stop)
            except (OSError, ValueError):
                pass


def kill_tree(process, reaped=False):
    """What stop_tree does, for the one who holds tree_lock (or, the tool being stopped, could not get it).
    That the program was started apart is forgotten only once its group is stopped, not before: one who
    looks in between without the lock still sees a group to stop."""
    apart = getattr(process, "apart", False)
    job = getattr(process, "job", None)
    known = process.returncode is not None
    its_copy = getattr(process, "copy", None)
    if its_copy and process.returncode != 0 and os.name != "nt":
        # A program that is asked, with a copy at a test, see Server: the copy is in a group of its own
        # and is stopped by the program when that is told to end, which it was if it could be. One that
        # has ended with 0 has done so, and has taken notice of the end of its copy: the number may be
        # another program's by now. Here it did not, or has ended some other way, by itself or stopped
        # by someone else: its copy is stopped by its number, which is the copy's for as long as the
        # program has not taken notice of its end, and a program that is no more never does. Once: the
        # copy is forgotten with that
        try:
            os.killpg(its_copy, signal.SIGKILL)
        except OSError:
            pass
        process.copy = None
    try:
        if not apart:
            pass
        elif os.name != "nt":
            if reaped or not known:
                os.killpg(process.pid, signal.SIGKILL)
        elif job:
            kernel, handle = job
            # forgotten first: a handle is not closed twice
            process.job = None
            kernel.TerminateJobObject(handle, 1)
            kernel.CloseHandle(handle)
        elif not known and process.poll() is None:
            subprocess.run(["taskkill", "/F", "/T", "/PID", str(process.pid)],
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    except OSError:
        pass
    process.apart = False
    process.job = None
    if known:
        running.discard(process)
    stop(process)


def stop_tree(process, reaped=False):
    """Stops a program with the programs it has started, the ones that have outlived it too, if it was
    started apart; a program that was not is stopped alone. Once is enough: nothing is left then. The
    group of a program is the number of the program, which is its own only until its end is taken
    notice of: the group is stopped before that (the program runs, or has ended and nobody has asked), or
    in the very moment it is done (`reaped`, see has_ended), and never after."""
    with tree_lock:
        kill_tree(process, reaped)


def has_ended(process):
    """Whether a program has ended. This is how the end of a program that was started apart is taken
    notice of: what it has started and left behind is stopped there and then, see stop_tree."""
    with tree_lock:
        if process.returncode is None and process.poll() is not None and getattr(process, "apart", False):
            stop_tree(process, reaped=True)
        return process.returncode is not None


def since(moment):
    return int((time.monotonic() - moment) * 1000)


def split_command(line, windows=os.name == "nt"):
    """The arguments of a command line, split the way a shell splits it, at the spaces and tabs and at
    nothing else (a line end, or a space that is not the ASCII one, is a character of an argument): quotes
    keep an argument together. What is in single quotes is taken as it is. A backslash makes the next character an ordinary one, in
    double quotes only a " or a backslash; on Windows, where paths are written with it, only a " ever."""
    arguments = []
    current = None
    quote = ""
    position = 0
    while position < len(line):
        character = line[position]
        following = line[position + 1:position + 2]
        position += 1
        if character == "\\" and quote != "'" and following and (
                following == '"' or not windows and (not quote or following == "\\")):
            current = (current or "") + following
            position += 1
        elif quote:
            if character == quote:
                quote = ""
            else:
                current += character
        elif character in "\"'":
            quote = character
            current = current or ""
        elif character in " \t":
            if current is not None:
                arguments.append(current)
            current = None
        else:
            current = (current or "") + character
    if quote:
        raise ValueError("no closing quotation")
    if current is not None:
        arguments.append(current)
    if not arguments:
        raise ValueError("it is empty")
    return arguments


PLACEHOLDER = re.compile(r"\{(?:input|output|answer|solution)\}")


def external_command(task, input, answer, solution=None):
    """The command of the externalInteractor of the task for a test, and its program as the command names
    it, which is what a message says. A testing tool is given the command of the solution; an interactor
    that names none of the files gets them as testlib has it."""
    if task.external_problem:
        raise ValueError(task.external_problem)
    files = {"{input}": str(input), "{output}": str(task.scratch / "interactor.out"),
             "{answer}": str(answer_given(task, answer))}
    values = dict(files)
    if solution:
        # as a part of an argument: the command as one string, as a shell would be given it
        values["{solution}"] = subprocess.list2cmdline(solution) if os.name == "nt" \
            else " ".join(map(shlex.quote, solution))
    command = []
    for argument in task.external:
        if solution and argument == "{solution}":
            command += solution
        else:
            # in one go: a file whose name has a placeholder in it is not looked into
            command.append(PLACEHOLDER.sub(lambda found: values.get(found.group(), found.group()), argument))
    if not solution and not any(name in argument for argument in task.external for name in files):
        command += list(files.values())
    # a program named with a path is looked for in the directory of the task, whatever the system makes of
    # a relative name; a bare name is looked for on the PATH. The command is run as it is written: a
    # Python program is "python3 interactor.py"
    written = command[0]
    if any(separator in command[0] for separator in ("/", os.sep)):
        command[0] = str(task.directory / command[0])
    return command, written


class Run:
    """One run of the solution in an interaction."""

    def __init__(self, number, solution, capture):
        self.number = number
        self.solution = solution
        # the file what it prints is kept in, until all of it is read
        self.capture = capture
        self.started = time.monotonic()
        # how much it printed, bytes
        self.printed = 0
        # when the program of the solution ended: that is the time of the run, whatever is still to be
        # read of what it printed and however long the interactor takes to read it
        self.ended = None
        # whether the next run was asked for
        self.asked = False
        # whether what it printed last is a line that has not ended
        self.in_line = False
        # nothing more is read of what it printed: all of it was, or it is not waited for any longer
        self.sealed = False
        # the interactor has taken all that was read, and the line that ends the run
        self.delivered = False
        self.end_sent = False
        self.thread = None
        # the run ended when the interactor had ended and not accepted: how it ended is nobody's failure
        self.after_rejection = False
        # the interactor has ended and not accepted, and the run, which goes on, has no more to read: since when
        self.cut_off = None

    def milliseconds(self):
        return int(((self.ended or time.monotonic()) - self.started) * 1000)


class Dialogue:
    """The solution and an interactor, with this tool between them. What a run prints is read by a thread
    of the run and written to the interactor by one thread, in order, so that neither a solution that
    prints a lot nor an interactor that does not read holds up the watch that is kept on both."""

    def __init__(self, task, interactor, capture, solution, named, record=None):
        self.task = task
        self.interactor = interactor
        # where what every run is sent is left, if it is: the file of a run is this, its number and ".in"
        self.record = record
        # the file of the run that is being sent something, if what it is sent is kept
        self.recording = None
        # the file what a run of the solution prints is kept in: the last run is what is left there
        self.capture = capture
        # how the solution is started: the command, the environment, the directory
        self.solution = solution
        # whether a verdict says which run it is about even if there was only one
        self.named = named
        self.errors = task.solution_errors()
        self.lock = threading.RLock()
        self.failure = None
        # whether that failure is a run this tool stopped: for its time, its memory, or what it printed
        self.stopped = False
        # when the interactor was first seen to have ended while a run was being ended for the next one,
        # and whether it is no longer written to: see unheard
        self.gone_at = None
        self.deaf = False
        # whether the interactor is given the end of its input, a run having ended long enough ago, and
        # when its input did end
        self.late = False
        self.closed_at = None
        self.runs = []
        self.said = bytearray()
        # what is to be written to the interactor, in the order it is
        self.outbox = queue.Queue()
        # how much of it there is, bytes: what the runs printed and the interactor has not taken yet
        self.waiting = 0
        # the interactor has ended and something still holds what it printed to: it is not listened to
        self.silent = False
        # the next run is being started: the interactor may well have ended meanwhile
        self.restarting = False
        # whether it is all over: what a program that would not end still says is nobody's business
        self.over = False
        # what the interactor printed and nobody has looked at yet: it is read as it comes, always
        self.inbox = queue.Queue()
        self.reader = threading.Thread(target=self.read, daemon=True)
        self.talker = threading.Thread(target=self.talk, daemon=True)
        self.listener = threading.Thread(target=self.listen, daemon=True)
        self.writer = threading.Thread(target=self.deliver, daemon=True)

    def name(self, run, message=""):
        # the runs are told apart once the solution was started again, in a task that is run twice always
        if not self.named and len(self.runs) < 2:
            return message
        return "run %d" % run.number + (": " + message if message else "")

    def fail(self, kind, message, stopped=False):
        """The interaction is over, with this verdict unless it has one already."""
        with self.lock:
            if self.failure is None:
                self.failure = (kind, message)
                self.stopped = stopped
            if self.runs:
                stop(self.runs[-1].solution)
            stop_tree(self.interactor)

    def problem(self, run):
        """What is wrong with a run that has ended, as the verdict and what there is to say; None if it
        ended well and in time. There is no next run after one that did not. Nothing is wrong with a run
        that ended after the interactor had rejected: that wrong answer is the verdict then."""
        if run.after_rejection:
            return None
        if run.solution.returncode != 0:
            return Verdict.RUNTIME_ERROR, description(run.solution.returncode)
        if run.milliseconds() > self.task.time_limit:
            return Verdict.TIME_LIMIT, ""
        return None

    def start_run(self):
        """Starts the next run of the solution; says whether there is one. A run that cannot be started (an
        interactor that asks for many may meet what the system has to give) is the verdict, and not the
        end of the thread that was to start it."""
        with self.lock:
            if self.failure:
                return False
            command, environment, directory = self.solution
            number = len(self.runs) + 1
            capture = None
            if self.recording:
                self.recording.close()
                self.recording = None
            if self.record:
                # A run that is sent nothing has a file too, and so has one that could not be started: the
                # run was there to be started. It is open for as long as the run is sent
                # anything, and what is written to it is there at once: nothing is kept back for later.
                try:
                    self.recording = open("%s%d.in" % (self.record, number), "wb", buffering=0)
                except OSError as error:
                    self.record = None
                    print("What run %d is sent could not be kept: %s" % (number, error.strerror or error), file=sys.stderr)
            try:
                if self.capture:
                    capture = open(self.capture, "wb")
                solution = launch(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.errors,
                                  env=environment, cwd=directory, bufsize=0)
            except OSError as error:
                if capture:
                    capture.close()
                message = "it could not be started: %s (%s)" % (command[0], error.strerror or error)
                self.fail(Verdict.RUNTIME_ERROR,
                          "run %d: %s" % (number, message) if self.named or number > 1 else message)
                return False
            run = Run(number, solution, capture)
            run.thread = threading.Thread(target=self.hear, args=(run,), daemon=True)
            self.runs.append(run)
            run.thread.start()
            return True

    def hear(self, run):
        """What a run of the solution prints is read, kept, and handed on for the interactor."""
        echo = Echo("> ", self.task.quiet)
        while True:
            try:
                data = os.read(run.solution.stdout.fileno(), 65536)
            except (OSError, ValueError):
                break
            if not data:
                break
            with self.lock:
                if run.sealed:
                    # it was not waited for: what comes now is of no run
                    break
                run.printed += len(data)
                self.waiting += len(data)
                if self.waiting > OUTPUT_LIMIT or run.capture and run.printed > OUTPUT_LIMIT:
                    # more than is kept: of what the interactor has still to take, or of what is the
                    # output of the test. No more is read; a run the interactor has rejected is its
                    # wrong answer all the same, and is stopped as such a run is
                    if self.interactor.returncode in (None, 0):
                        self.fail(Verdict.RUNTIME_ERROR, self.name(run, TOO_MUCH), stopped=True)
                    break
                run.in_line = not data.endswith(b"\n")
                if run.capture:
                    run.capture.write(data)
                self.outbox.put(("data", data))
            echo.add(data)
        echo.finish()
        # nothing more is read of it: an interactor that asks for many runs is not left with what every
        # one of them printed to. Closed here, by the one thread that reads it, and nowhere else: closed
        # under a thread that reads, its number could be that of what the next run prints to by the
        # time that thread looks
        close(run.solution.stdout)

    def seal(self, run):
        """Nothing more is read of what the run printed. Called with the lock."""
        if not run.sealed:
            run.sealed = True
            if run.capture:
                run.capture.close()
            self.outbox.put(("read", run))

    def watch(self, run):
        """Sees whether the program of the run has ended, which is when the run has, and whether what it
        printed is read: to its end, or for as long as that is waited for after the program is no more,
        since something it started may hold what it printed to. Returns whether the run has ended."""
        with self.lock:
            if run.ended is None:
                if run.solution.poll() is None:
                    return False
                run.ended = time.monotonic()
                run.after_rejection = self.interactor.returncode not in (None, 0)
            if not run.sealed and (not run.thread.is_alive() or since(run.ended) > DRAIN * 1000):
                self.seal(run)
                if self.problem(run) and not run.asked:
                    # it will print no more, and there is no next run after this one
                    self.end_input()
            return True

    def end_input(self):
        """The interactor is given the end of its input, after what is still on its way to it."""
        with self.lock:
            if not self.late:
                self.late = True
                self.outbox.put(("close", False))

    def deliver(self):
        """Writes to the interactor what the runs printed, the lines that end them, and the end of it all.
        An interactor that does not read holds up this thread only."""
        target = self.interactor.stdin
        while True:
            kind, what = self.outbox.get()
            if self.deaf:
                # it has ended and what it read from is still held open: nothing is written there any more
                target = None
            if kind == "data":
                # an interactor that has ended is not listening: the solution prints on all the same
                if target is not None and not send(target, what):
                    target = None
                with self.lock:
                    self.waiting -= len(what)
            elif kind == "read":
                what.delivered = True
            elif kind == "end":
                # the line is a line of its own, also after a run that did not end its last one
                if target is not None and not send(target, (b"\n" if what.in_line else b"") + END + b"\n"):
                    target = None
                what.end_sent = True
            else:
                target = None
                close(self.interactor.stdin)
                self.closed_at = self.closed_at or time.monotonic()
                if what:
                    return

    def listen(self):
        """What the interactor says to you is shown, and kept: it is the reason of its verdict."""
        while True:
            try:
                data = os.read(self.interactor.stderr.fileno(), 4096)
            except OSError:
                break
            if not data or self.over:
                break
            if len(self.said) < PRINT_LIMIT * 20:
                self.said += data
            if not self.task.quiet:
                with print_lock:
                    try:
                        sys.stderr.flush()
                        sys.stderr.buffer.write(data)
                        sys.stderr.flush()
                    except (OSError, AttributeError, ValueError):
                        pass

    def read(self):
        """What the interactor prints is read as it comes, whatever is being done with what it printed
        before: an interactor that prints for the next run before it has read the last of this one is never
        kept waiting by a pipe that is full."""
        while True:
            try:
                data = os.read(self.interactor.stdout.fileno(), 4096)
            except (OSError, ValueError):
                break
            if not data or self.over:
                break
            self.inbox.put(data)
        self.inbox.put(None)

    def talk(self):
        """What the interactor printed goes to the solution, but for the line that asks for the next run:
        what comes after that line waits here for the run to be started."""
        echo = Echo("< ", self.task.quiet)

        def forward(data):
            echo.add(data)
            if self.recording:
                try:
                    # (all of it: a file that is written to as it is may take less at a time)
                    left = memoryview(data)
                    while len(left) > 0:
                        left = left[self.recording.write(left) or 0:]
                except OSError as error:
                    # one that could not be written is not left half written: no run after it is kept either
                    kept = "%s%d.in" % (self.record, self.runs[-1].number)
                    self.record = None
                    self.recording.close()
                    self.recording = None
                    print("What run %d is sent could not be kept: %s" % (self.runs[-1].number, error.strerror or error),
                          file=sys.stderr)
                    try:
                        os.remove(kept)
                    except OSError:
                        pass
            send(self.runs[-1].solution.stdin, data)

        pending = b""
        line_start = True
        while True:
            try:
                data = self.inbox.get(timeout=0.05)
            except queue.Empty:
                if self.over or self.silent:
                    return
                continue
            if data is None:
                break
            if self.over or self.silent:
                return
            pending += data
            while b"\n" in pending:
                line, _, pending = pending.partition(b"\n")
                # the line and nothing else, but for the \r a program on Windows ends its lines with
                if line_start and line in (NEXT, NEXT + b"\r"):
                    echo.finish()
                    if not self.next_run():
                        return
                else:
                    forward(line + b"\n")
                line_start = True
            # a line that is not whole yet is sent on as it is, unless it may become the one that is not
            if pending and not (line_start and (NEXT.startswith(pending) or pending == NEXT + b"\r")):
                forward(pending)
                pending = b""
                line_start = False
        if pending:
            forward(pending)
        echo.finish()
        # the interactor has no more to say: the run is given the end of its input once the interactor is
        # seen to have ended, which it may do a moment after what it printed has (a run that fails on the
        # end of its input has then failed after the interactor rejected, not before), or LINGER later
        said_all = time.monotonic()
        while since(said_all) < LINGER and not self.over:
            # the run is looked at before the interactor here too: one that crashed before the interactor
            # ended has not ended after it
            self.ended_first(self.runs[-1])
            if self.interactor.returncode is not None:
                break
            time.sleep(0.001)
        close(self.runs[-1].solution.stdin)

    def unheard(self):
        """Whether the interactor, having asked for the next run, has ended and is no longer written to. One
        that has ended takes nothing; but something it started may hold what it read from, and then what
        is written there is not refused: it fills the pipe, and stays. So what an interactor that has ended
        has not taken DRAIN later is dropped, and the line that ends the run with it: the next run is
        started all the same, as it is when nothing holds on and the writing fails at once. (The limits
        of wait() are for an interactor that runs, see overdue.)"""
        if not self.deaf and has_ended(self.interactor):
            with self.lock:
                self.gone_at = self.gone_at or time.monotonic()
            if since(self.gone_at) > DRAIN * 1000:
                self.deaf = True
        return self.deaf

    def next_run(self):
        """Ends the run of the solution and starts the next one. Returns whether there is one. Nothing is
        waited for here without the watch of wait() being kept: it is what ends a test that takes too long;
        and what wait() does not bound, the writing to an interactor that has ended, is bounded here."""
        run = self.runs[-1]
        with self.lock:
            if self.watch(run) and self.problem(run):
                # there is no next run after one that failed, whatever the interactor was told since
                problem = self.problem(run)
                self.fail(problem[0], self.name(run, problem[1]))
                return False
            if self.late:
                self.fail(Verdict.WRONG_ANSWER, "##chelper next came too late: run %d had ended more than a time "
                                                "limit before, and the interactor was given the end of its input"
                          % run.number)
                return False
            # from here on the input of the interactor stays open
            run.asked = True
            self.restarting = True
        try:
            close(run.solution.stdin)
            # the run ends, and the interactor takes the rest of what it printed
            while not (run.delivered or run.sealed and self.unheard()):
                if self.failure:
                    return False
                if self.watch(run):
                    # a run that failed or took longer than the time limit is the last one, and the verdict
                    problem = self.problem(run)
                    if problem:
                        self.fail(problem[0], self.name(run, problem[1]))
                        return False
                time.sleep(0.001)
            problem = self.problem(run)
            if problem:
                self.fail(problem[0], self.name(run, problem[1]))
                return False
            self.outbox.put(("end", run))
            while not (run.end_sent or self.unheard()):
                if self.failure:
                    return False
                time.sleep(0.001)
            if not self.task.quiet:
                say("--- run %d ---" % (run.number + 1))
            return self.start_run()
        finally:
            self.restarting = False

    def wait(self):
        """Sees the interaction through. Returns the verdict of the interactor and the runs."""
        task = self.task
        limit = task.kill_limit()
        try:
            self.listener.start()
            self.writer.start()
            if self.start_run():
                self.reader.start()
                self.talker.start()
            gone = None
            # when it was last looked at how much memory the run holds: every POLL milliseconds
            weighed = time.monotonic()
            while not self.failure:
                run = self.runs[-1]
                if since(weighed) >= POLL:
                    weighed = time.monotonic()
                    if self.bloated(run):
                        break
                if self.overdue(run, limit):
                    self.out_of_time(run)
                    break
                ended = has_ended(self.interactor)
                if self.cut_short(run):
                    # the wrong answer of the interactor, in the words it has for it: see below
                    self.fail(Verdict.WRONG_ANSWER, None)
                    break
                if not self.talker.is_alive() or self.silent:
                    # the interactor has nothing more to say: the last run is given its time, and then the
                    # interactor is, if it is still there; no run is started any more
                    if ended and self.runs[-1].sealed:
                        break
                elif self.restarting:
                    # what it printed after asking is for the run that is being started
                    gone = None
                elif ended:
                    # it has ended, and what it printed has not: something it started holds on to that,
                    # and is not waited for long
                    gone = gone or time.monotonic()
                    if since(gone) > DRAIN * 1000:
                        self.silent = True
                        close(run.solution.stdin)
                time.sleep(0.001)
        except BaseException:
            # the tool itself is being stopped
            self.fail(Verdict.RUNTIME_ERROR, "interrupted")
            raise
        finally:
            # on every way out: the interactor has ended or is stopped, and what it started goes with it.
            # Nothing is waited for without end after that, whoever holds on to what
            stop_tree(self.interactor)
            for run in self.runs:
                if run.ended is None:
                    stop(run.solution)
                    run.solution.wait()
                    run.ended = time.monotonic()
                with self.lock:
                    self.seal(run)
            self.interactor.wait()
            self.outbox.put(("close", True))
            for thread in (self.writer, self.listener, self.talker):
                # one that was never started, the solution having not been, cannot be waited for
                if thread.ident is not None:
                    thread.join(DRAIN)
            self.over = True
            if self.errors:
                self.errors.close()
        verdict = Verdict(milliseconds=sum(run.milliseconds() for run in self.runs), stopped=self.stopped)
        if not self.runs:
            # the solution could not be started
            verdict.kind, verdict.message = self.failure
            return verdict
        last = self.runs[-1]
        slow = [run for run in self.runs if run.milliseconds() > task.time_limit]
        # what counts is which ended first: a run that had ended with an error, or later than the time
        # limit, when the interactor ended is that Runtime Error or Time Limit, whatever the interactor
        # made of the end of its input; one that was still going on when the interactor ended and did not
        # accept is no failure (see problem), and the wrong answer of the interactor is the verdict
        failed = None if self.failure else self.problem(last)
        if self.failure and self.failure[1] is not None:
            verdict.kind, verdict.message = self.failure
        elif failed:
            verdict.kind, verdict.message = failed[0], self.name(last, failed[1])
        elif self.failure or self.interactor.returncode != 0:
            # the interactor knows best: a solution it has stopped talking to may well have crashed after
            verdict.kind = Verdict.WRONG_ANSWER
            verdict.message = first_lines(self.said.decode("utf-8", "replace").strip()) or \
                "interactor: " + description(self.interactor.returncode)
        elif slow:
            verdict.kind, verdict.message = Verdict.TIME_LIMIT, self.name(slow[0])
        return verdict

    def bloated(self, run):
        """Whether the run holds more memory than a solution may here: it is stopped then, before it is all
        there is, and that is the verdict. A run is not asked once the interactor has rejected, or the run
        has ended or failed: the wrong answer of the interactor, or what the run did wrong, is the verdict
        then, whatever the solution does after. Looked at again with the lock, so that what was measured is
        not held against a run that the interactor has meanwhile had replaced by the next one."""
        # how the two have ended is looked at first: one that has just rejected is the verdict
        if self.ended_first(run) or self.interactor.returncode not in (None, 0):
            return False
        if not too_much_memory(self.task, run.solution):
            return False
        # asking how much it holds can take a while (ps, where there is no /proc): the run may have ended
        # by itself meanwhile, or the interactor rejected, and either comes before the memory
        with self.lock:
            if self.failure or run is not self.runs[-1] or self.ended_first(run) \
                    or self.interactor.returncode not in (None, 0):
                return False
            self.fail(Verdict.RUNTIME_ERROR, self.name(run, used_too_much(self.task)), stopped=True)
            return True

    def ended_first(self, run):
        """Looks whether the two have ended, the run first and then the interactor, and returns whether the
        run has. Whoever is about to look at the interactor looks here: a run that is seen to end in the
        same look as the interactor is taken to have ended first, see watch, and a solution that crashed
        is not taken to have done so after the rejection that followed it."""
        with self.lock:
            ended = self.watch(run)
            has_ended(self.interactor)
            return ended

    def overdue(self, run, limit):
        """Whether the run, or the interactor after it, has had its time. A run is stopped at the limit. Once
        its program has ended, the interactor has a time limit and AFTER_END to take what it printed, and
        the line that ends it if the next run was asked for; with none asked for after a run that ended
        well, the input of the interactor ends a time limit after the run, and at once after a run that
        did not; and then the interactor has AFTER_END to end."""
        if not self.watch(run):
            # a run that goes on after the interactor has rejected is not out of time: see cut_short
            return self.interactor.returncode in (None, 0) and since(run.started) > limit
        if has_ended(self.interactor):
            return False
        passed = since(run.ended)
        if not (run.delivered and (run.end_sent or not run.asked)):
            return passed > self.task.time_limit + AFTER_END
        if self.closed_at is not None:
            return since(self.closed_at) > AFTER_END
        with self.lock:
            if not run.asked and passed > self.task.time_limit:
                self.end_input()
        return False

    def cut_short(self, run):
        """Whether the run still goes on AFTER_END after the interactor had ended and not accepted and the
        run was given the end of its input: it is stopped then, and the verdict is the wrong answer of the
        interactor, as it is whatever the solution does once the interactor has rejected. (The usual
        solution that reads until nothing comes, and never looks whether anything did, is no Time Limit.)"""
        if self.interactor.returncode in (None, 0) or self.watch(run):
            return False
        if run.cut_off is None:
            if run.solution.stdin.closed:
                run.cut_off = time.monotonic()
            return False
        return since(run.cut_off) > AFTER_END

    def out_of_time(self, run):
        if run.ended is None:
            self.fail(Verdict.TIME_LIMIT, self.name(run, "stopped after " + seconds(since(run.started)) + "s"),
                      stopped=True)
        elif self.problem(run):
            # what the solution did wrong comes first: an interactor may well wait for ever for one that crashed
            kind, message = self.problem(run)
            self.fail(kind, self.name(run, message))
        else:
            self.fail(Verdict.WRONG_ANSWER, "the interactor did not end after the solution had")


def run_dialogue(task, input, answer, output, solution=None):
    """Runs the solution against the interactor of the task: the externalInteractor of task.json, or the
    run_twice part, or the interactor part. If the task is run twice and the part accepts, what the last
    run printed is written to the output and checked; the output is not written otherwise."""
    if task.interaction == Task.EXTERNAL:
        try:
            command, written = external_command(task, input, answer)
            directory = str(task.directory)
        except (ValueError, IndexError) as error:
            return Verdict(Verdict.WRONG_ANSWER, "externalInteractor of task.json is not a command: %s" % error)
        environment = task.setters_environment()
    else:
        environment = task.environment
        # as testlib has it: the test, a file for what the interactor wants to keep, the answer
        program = task.run_twice if task.interaction == Task.RUN_TWICE else task.interactor
        command = task.command(program, input, task.scratch / "interactor.out", answer_given(task, answer))
        written = command[0]
        directory = None
    twice = task.interaction == Task.RUN_TWICE
    pipes = dict(stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    try:
        if task.interaction == Task.EXTERNAL:
            # it may be a script that starts the program: stopped, it is stopped with what it started
            interactor = start_apart(command, env=environment, cwd=directory, **pipes)
        else:
            interactor = launch(command, env=environment, cwd=directory, bufsize=0, **pipes)
    except OSError as error:
        return Verdict(Verdict.WRONG_ANSWER, "the interactor could not be started: %s (%s)"
                       % (written, error.strerror or error))
    solution = solution or (task.command(task.main), task.environment, None)
    last_run = task.scratch / "last_run.out"
    record = None
    if os.environ.get("CHELPER_RUN_INPUTS") and "CHELPER_STRESS" not in os.environ:
        try:
            os.makedirs(os.environ["CHELPER_RUN_INPUTS"], exist_ok=True)
            # the test is named as its file is, less the extension of an input
            file, extension = Path(input).name, task.settings.input_extension
            test = file[:-len(extension)] if extension and file.endswith(extension) and len(file) > len(extension) \
                else Path(input).stem
            record = os.path.join(os.environ["CHELPER_RUN_INPUTS"], test + ".")
        except OSError as error:
            print("What the runs are sent could not be kept in %s: %s" % (os.environ["CHELPER_RUN_INPUTS"], error.strerror or error),
                  file=sys.stderr)
    verdict = Dialogue(task, interactor, last_run if twice else None, solution, twice, record).wait()
    if twice and verdict.kind == Verdict.OK:
        elapsed = verdict.milliseconds
        try:
            shutil.copyfile(last_run, output)
        except OSError as error:
            return Verdict(Verdict.RUNTIME_ERROR, "%s could not be written: %s" % (output, error.strerror or error),
                           elapsed)
        verdict = check(task, input, answer, output)
        verdict.milliseconds = elapsed
    return verdict


def run_tool(task, input, answer):
    """Runs the testing tool of the task, which starts the solution itself: this tool sees only what it prints."""
    try:
        command, written = external_command(task, input, answer, task.command(task.main))
    except (ValueError, IndexError) as error:
        return Verdict(Verdict.WRONG_ANSWER, "externalInteractor of task.json is not a command: %s" % error)
    limit = 10 * task.time_limit + 10000
    echo = Echo("", task.quiet)
    # the last three lines it printed that are not empty, each no longer than is shown, and the line
    # that is being printed
    last = []
    line = bytearray()

    def note():
        text = line.decode("utf-8", "replace").rstrip()
        del line[:]
        if text:
            last.append(trimmed(text))
            del last[:-3]

    def show(stream):
        while True:
            try:
                data = os.read(stream.fileno(), 4096)
            except OSError:
                break
            if not data:
                break
            echo.add(data)
            *whole, rest = data.split(b"\n")
            for piece in whole:
                line.extend(piece[:max(0, 4 * PRINT_LIMIT + 4 - len(line))])
                note()
            line.extend(rest[:max(0, 4 * PRINT_LIMIT + 4 - len(line))])
        echo.finish()
        note()

    started = time.monotonic()
    try:
        with open(input, "rb") as stdin:
            tool = start_apart(command, stdin=stdin, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                               env=task.setters_environment(), cwd=str(task.directory))
    except OSError as error:
        return Verdict(Verdict.WRONG_ANSWER, "the testing tool could not be started: %s (%s)"
                       % (written, error.strerror or error))
    shown = threading.Thread(target=show, args=(tool.stdout,), daemon=True)
    shown.start()
    try:
        # its end is taken notice of here, and what it left behind is stopped in that moment
        while not has_ended(tool) and since(started) <= limit:
            time.sleep(0.002)
        in_time = tool.returncode is not None
    finally:
        # on every way out, and before what it printed is waited for: a solution the tool has left
        # running goes with it, and does not hold on to what the tool printed to
        stop_tree(tool)
        tool.wait()
    elapsed = since(started)
    shown.join(DRAIN)
    if not in_time:
        return Verdict(Verdict.TIME_LIMIT, "the testing tool was stopped after " + seconds(elapsed) + "s", elapsed)
    if tool.returncode != 0:
        return Verdict(Verdict.WRONG_ANSWER, "\n".join(list(last)) or "testing tool: " + description(tool.returncode),
                       elapsed)
    return Verdict(milliseconds=elapsed)


class Console:
    """The lines typed in the console, read by a thread of their own so that waiting for one can end."""

    lines = None

    @classmethod
    def line(cls, timeout):
        """The next line; "" if there is none yet, None if there will never be one."""
        if cls.lines is None:
            cls.lines = queue.Queue()

            def read():
                for line in sys.stdin:
                    cls.lines.put(line)
                cls.lines.put(None)

            threading.Thread(target=read, daemon=True).start()
        try:
            line = cls.lines.get(timeout=timeout)
        except queue.Empty:
            return ""
        if line is None:
            cls.lines.put(None)
        return line


def show(source, mark, quiet):
    """Shows what a program prints."""
    echo = Echo(mark, quiet)
    while True:
        try:
            data = os.read(source.fileno(), 4096)
        except OSError:
            break
        if not data:
            break
        echo.add(data)
    echo.finish()


def run_console(task):
    """Runs the solution against what is typed in the console."""
    errors = task.solution_errors()
    started = time.monotonic()
    try:
        solution = task.start(task.command(task.main), stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=errors)
        say(BLUE, "The task has no interactor: type what the solution is to read; @@@ ends it", DEF)
        shown = threading.Thread(target=show, args=(solution.stdout, "> ", task.quiet), daemon=True)
        shown.start()
        # what was typed is written by a thread of its own: a solution that does not read holds up that
        # thread, and not the look that is kept on what is typed and on the solution
        typed_lines = queue.Queue()

        def write():
            for data in iter(typed_lines.get, None):
                if not send(solution.stdin, data):
                    break
            close(solution.stdin)

        writer = threading.Thread(target=write, daemon=True)
        writer.start()
        bloated = []

        def over():
            # looked at while it waits for what is typed too: a solution that goes wrong does not get to
            # take all the memory there is
            if too_much_memory(task, solution):
                bloated.append(True)
            return bool(bloated)

        while solution.poll() is None and writer.is_alive():
            if over():
                stop(solution)
                break
            line = Console.line(POLL / 1000.0)
            if line is None:
                break
            if not line:
                continue
            line = line.rstrip("\r\n ")
            if line == "@@@":
                break
            typed_lines.put((line + "\n").encode("utf-8"))
        # the end of its input comes after what was typed. The solution is then waited for however long it
        # takes, as every run is that somebody watches: one that never ends runs until the tool is stopped.
        # Only its memory is still looked at
        typed_lines.put(None)
        while solution.poll() is None:
            if over():
                stop(solution)
                solution.wait()
                break
            try:
                solution.wait(POLL / 1000.0)
            except subprocess.TimeoutExpired:
                pass
        verdict = Verdict(milliseconds=since(started), stopped=bool(bloated))
        # something the solution started may hold what it printed to: that is not waited for long
        shown.join(DRAIN)
        if bloated:
            verdict.kind, verdict.message = Verdict.RUNTIME_ERROR, used_too_much(task)
        elif solution.returncode != 0:
            verdict.kind, verdict.message = Verdict.RUNTIME_ERROR, description(solution.returncode)
        return verdict
    finally:
        if errors:
            errors.close()


def run_test(task, input, answer, output):
    """Runs the solution on a test, the way the task is interacted with. Returns the verdict and what the
    solution printed, where that is the output of the test: the output of an earlier run of the test is
    removed, and one is written by a classic task and by a task that is run twice whose part accepted."""
    try:
        Path(output).unlink()
    except OSError:
        pass
    if task.interaction == Task.CLASSIC:
        return run_classic(task, input, answer, output), read_file(output)
    if task.interaction == Task.TOOL:
        return run_tool(task, input, answer), None
    if task.interaction == Task.CONSOLE:
        return run_console(task), None
    verdict = run_dialogue(task, input, answer, output)
    return verdict, read_file(output) if task.interaction == Task.RUN_TWICE else None


# -------------------------------------------------------------------------------------------------
# test sets


def print_test(name, input, answer):
    lines = [LINE, BLUE + "Test " + name + DEF, BLUE + "Input:" + DEF, trimmed(input or "")]
    if answer is not None:
        lines += [BLUE + "Expected:" + DEF, trimmed(answer)]
    say("\n".join(lines))


def print_verdict(task, verdict, output):
    lines = []
    if output:
        lines += [BLUE + "Output:" + DEF, trimmed(output)]
    if task.quiet and verdict.kind == Verdict.RUNTIME_ERROR:
        # what the solution said as it died was not shown
        said = first_lines(read_file(task.scratch / "solution.err") or "")
        if said:
            lines += [BLUE + "Errors:" + DEF, said]
    lines.append(BLUE + "Time elapsed: " + seconds(verdict.milliseconds) + "s" + DEF)
    lines.append(BLUE + "Verdict: " + (GREEN if verdict.kind == Verdict.OK else RED) + str(verdict) + DEF)
    say("\n".join(lines))


def print_total(total, failed, max_time):
    if failed == 0:
        say(BLUE, "All ", GREEN, total, BLUE, " tests passed, max time elapsed: ", seconds(max_time), "s", DEF)
    else:
        say(RED, failed, "/", total, BLUE, " tests failed", DEF)


def report(name, verdict, expected, printed, limit=False):
    """Tells the IDE how a test ended."""
    if verdict.kind != Verdict.OK:
        if verdict.kind == Verdict.WRONG_ANSWER and expected is not None and printed is not None:
            ide_message("testFailed", name=name, message=str(verdict), type="comparisonFailure",
                        expected=trimmed(expected) if limit else expected, actual=trimmed(printed) if limit else printed)
        else:
            ide_message("testFailed", name=name, message=str(verdict))
    ide_message("testFinished", name=name, duration=str(verdict.milliseconds))


def run_stored(task):
    """The stored tests of the task. Returns whether all of them passed."""
    test_set = "Sample tests"
    selected = names_from("CHELPER_TESTS")
    everything = "CHELPER_TESTS" not in os.environ
    # a task that is kept as a test says itself which of its tests are switched off: nobody else is asked
    skipped = names_from("CHELPER_SKIP_TESTS") + (task.disabled if task.kept else [])
    say(LINE, "\n", BLUE, "Test set: ", test_set, DEF)
    ide_message("testSuiteStarted", name=test_set)
    total = failed = max_time = 0
    for test in task.test_names():
        if not everything and test not in selected:
            continue
        ide_name = "Test " + test
        if everything and test in skipped:
            ide_message("testIgnored", name=ide_name, message="Test is switched off")
            continue
        total += 1
        input, answer, output = task.input_file(test), task.answer_file(test), task.output_file(test)
        expected = read_file(answer)
        ide_message("testStarted", name=ide_name, locationHint="chelper-rust://" + task.name + "/" + test)
        print_test(test, read_file(input), expected)
        if task.interaction != Task.CLASSIC:
            say(BLUE, "Interacting", DEF)
        verdict, printed = run_test(task, input, answer, output)
        # the output of a task that is run twice has been shown, in the dialogue
        print_verdict(task, verdict, printed if task.interaction == Task.CLASSIC else None)
        max_time = max(max_time, verdict.milliseconds)
        failed += verdict.kind != Verdict.OK
        report(ide_name, verdict, expected, printed)
    print_total(total, failed, max_time)
    ide_message("testSuiteFinished", name=test_set)
    return failed == 0


def produce(task, command, input, output, limit):
    """Runs a program of the task that prints to a file; says how it failed, if it did. The file is a new
    one every time: something an earlier program that printed there has left behind, and that still
    holds the file, prints to the old one, which nobody reads. (Where a file that is held cannot be
    removed, on Windows, it is written over as it is.)"""
    try:
        os.unlink(str(output))
    except OSError:
        pass
    stdin = open(input, "rb") if input else None
    try:
        with open(output, "wb") as stdout:
            process = task.start(command, stdin=stdin, stdout=stdout)
            if not finish(process, limit):
                return "did not finish in " + seconds(limit) + "s"
    finally:
        if stdin:
            stdin.close()
    return description(process.returncode)


# -------------------------------------------------------------------------------------------------
# programs that are asked
#
# In a stress run a program of the task is started once and asked for one test after another:
#
#     python tools/chelper.py serve <stress|solution|brute|checker> <the program>
#
# with CHELPER_SERVE in its environment, which it takes out again: nothing the program starts is to
# think it is asked too. That is the PYTHONPATH of the program, and its own is the one of the tool:
# what it imports for itself is found where the tool finds it, with no file of the project on the way,
# and only then is the path made the one the program has when it is started. It reads the program,
# imports the modules of Python itself that the program imports before it imports any other and does
# anything else, prints the line "##chelper ready" and then reads its requests from its standard
# input, a line each, the fields of a line separated by tabs:
#
#     stress            <the number of the test> <the file to print the test to>
#     solution, brute   <the file of the test> <the file to print to>
#     checker           <the test> <what the solution printed> <the answer of the test>
#
# For every request it makes a copy of itself (fork) that runs the program as the program is run
# otherwise: the number or the files are its arguments where the program is given arguments, the test
# is its standard input and the file its standard output where it reads and prints. It prints
# "##chelper pid <the number of the copy>", waits for the copy, and prints "##chelper ok" if that
# ended with 0 and "##chelper failed <what it ended with>" if not: the exit code, or the number of
# the signal with a minus. Where no copy could be made, or the files of the test could not be opened
# for it, the answer is "##chelper lost <why>" in the place of all that: nothing of the program was
# run. And where the copy came to the end of the program and could not end as a Python does, see
# end_of_program, the answer is "##chelper unfit": the program is not asked any more, and the test is
# run by one that is started for it. So nothing a test does is there for the next one. A copy is a
# group of processes of its own, with what it starts: what is left of the group when the copy has
# ended is stopped before the answer is given. Only modules of Python itself are imported
# once, ahead of the copies: a module of the project or one that was installed is run by every copy,
# as the program has it run, with the arguments and the output of the program, and whatever it makes
# up as it is imported (a seed, a thread) is the copy's own. A program after whose imports more than
# one thread runs cannot be copied and is not asked this way: it ends with 3 before it is ready, as
# does one whose imports read the standard input, one that names `__del__`, and one that has a file
# on its path with the name of a module of Python that is imported already, by this tool for itself
# or with the imports of the program (a bisect.py next to the solution): a copy would have the module
# of Python, where the program started alone has its own.
#
# A program that is asked and loses the one who asks (the end of its standard input), or is told to
# end (SIGTERM), stops the group of the copy that runs, waits for the copy and ends: nobody else
# knows that group for sure, and where the system does not end it with the tool, nothing would. So
# that is how the tool stops one: it is told, and stopped itself only if it does not end.
#
# A program has START_LIMIT to be ready, which is no part of the time of its first test. One that
# does not answer in time, or whose copy holds too much memory or prints too much, is stopped, and
# started anew for the next test. Whatever went wrong with a test, the test is run once more the way
# every other test is, with files of its own, and it is that run that tells; a solution whose time
# is in question is run with no other test beside it. Only what a copy itself did wrong and the
# program started alone does right is told of as such, see ONLY_ONCE: a program that could not be
# started to be asked, or was lost on the way, or took too long among the others, has done nothing
# wrong if the test passes alone.

MARK = b"##chelper "
# how many generated tests are run at a time where nothing says, on a machine that has as many
# processors: more workers than processors only take the time of each other's tests
STRESS_WORKERS = 10
# how long a program that is started to be asked has to say it is ready, milliseconds: the time of no
# test, and long enough for a machine that is busy with the others
START_LIMIT = 60000
# said of a test that failed among the others and passed when it was run again
ONLY_ONCE = ("in the stress run only: with every program started anew for this test alone it passed. "
             "Something does not do the same every time it is run")
# said of a brute whose answer, asked, was not the one it gives when it is started for the test
ANOTHER_ANSWER = "its answer there was not the one it gives when it is started for the test"
# what a program that cannot be asked ends with, see serve
UNREADY = 3
# a program that could not be started to be asked this many times in a row, by one worker, is not asked
# by that worker any more
UNSTARTED = 3
# what a worker says of a test that was cut short because the run is over
STOPPED = object()
# why a program that is asked did not answer, where that is nothing the program did wrong, see Gone
BLAMELESS = ("time", "memory", "lost")


class Gone(Exception):
    """A program that is asked did not answer well: `why` is "time", "memory", "printed", "failed" (its
    copy ended and not with 0: with `code`, as a program that was started is said to have ended),
    "lost" (it could not be started, or ended, or does not take what it is sent, or no copy could be made
    and given its files: nothing is known of what the program would have done), "unready" (it cannot be
    asked at all, or a copy of it could not end as the program does, see above) or "stopped" (the run is
    over: another worker has found its test)."""

    def __init__(self, why, code=None):
        Exception.__init__(self, why)
        self.why = why
        self.code = code


class Halt:
    """What ends a stress run once a test of it has failed: the workers look at it, and the programs they
    are waiting for meanwhile are stopped, so that no worker sees a brute that runs for ten minutes to
    its end. A program that is started after that is stopped at once. The worker whose test it is
    sets this only when it has run the test again, alone: nothing of the test that is told of is cut
    short."""

    def __init__(self):
        self.lock = threading.Lock()
        self.over = threading.Event()
        self.programs = set()

    def is_set(self):
        return self.over.is_set()

    def add(self, process):
        with self.lock:
            self.programs = {other for other in self.programs if other.returncode is None}
            if self.over.is_set():
                stop(process)
            else:
                self.programs.add(process)

    def set(self):
        with self.lock:
            self.over.set()
            for process in self.programs:
                # one whose end was seen is not stopped: its number may be another program's by now
                stop(process)
            self.programs = set()


class Turns:
    """Who runs when in a stress run: the workers run their tests at the same time, and a worker that
    runs a solution once more to see whether it takes too long by itself runs it with no other test
    beside it. On a machine with fewer processors than workers a solution takes too long among the
    others, and would again if the others went on. The one who wants to be alone comes first: the
    others end the test they are at and start no new one until it is done, so it is never kept
    waiting by tests that keep coming. Only the time is asked about this way: a failure of another
    kind is the same beside the others, and is not kept back by them. Nobody waits here once the run
    is over, see Halt."""

    def __init__(self, halt, workers):
        self.halt = halt
        # whether there is more than one worker, and so anybody to be alone from
        self.several = workers > 1
        self.changed = threading.Condition()
        # how many workers are at a test among the others, how many wait to be alone, and whether one is
        self.together = 0
        self.waiting = 0
        self.alone = False

    def over(self):
        return self.halt.is_set() or told()

    def begin(self):
        """A worker is about to run a test. Returns whether it may: not once the run is over."""
        with self.changed:
            while not self.over():
                if not self.alone and not self.waiting:
                    self.together += 1
                    return True
                self.changed.wait(0.2)
            return False

    def begin_alone(self):
        """A worker that is at a test wants to go on with nobody beside it. Returns whether it does: not
        once the run is over, and it is among the others still then."""
        with self.changed:
            self.together -= 1
            self.waiting += 1
            try:
                while self.alone or self.together:
                    if self.over():
                        self.together += 1
                        return False
                    self.changed.wait(0.2)
                self.alone = True
                return True
            finally:
                self.waiting -= 1
                self.changed.notify_all()

    def end(self, alone):
        """A worker is done with its test, which it ran alone at the end or not."""
        with self.changed:
            if alone:
                self.alone = False
            else:
                self.together -= 1
            self.changed.notify_all()


class Server:
    """A program of the task that was started to be asked, see above."""

    def __init__(self, task, role, program):
        # it is given the path of the program apart, and has the one of the tool until it has imported
        # what it needs itself, see serve
        environment = dict(task.environment, CHELPER_SERVE=task.environment.get("PYTHONPATH", ""))
        environment.pop("PYTHONPATH", None)
        if os.environ.get("PYTHONPATH"):
            environment["PYTHONPATH"] = os.environ["PYTHONPATH"]
        # What it and its copies say to the standard error is kept, of the last test: written at the end
        # of the file, wherever that is, so that the file is emptied here before a test
        self.said_file = task.scratch / ("asked_" + role + ".err")
        self.errors = open(self.said_file, "ab")
        try:
            # apart: it is stopped with the copy of itself that runs a test
            self.process = launch([sys.executable, str(Path(__file__).resolve()), "serve", role, str(program)],
                                  apart=True, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=self.errors,
                                  env=environment, bufsize=0)
        except BaseException:
            self.errors.close()
            raise
        # told to stop, the tool tells it to end; and the copy that runs a test, while one does: see
        # stop_everything and kill_tree
        self.process.copy = None
        self.process.asked = True
        # a request is written as far as the program takes it, and never waited with: see tell
        os.set_blocking(self.process.stdin.fileno(), False)
        self.said = b""
        self.ready = False
        # how long the last test that was answered took, milliseconds: from its request to its answer
        self.took = 0
        # how much memory a copy was last seen to hold: the copy, when, and how much
        self.memory = (None, 0.0, None)

    def close(self):
        process = self.process
        # It is told to end, which has it stop the copy that runs a test with everything the copy has
        # started: they are a group of their own, which the program knows and waits for. One that does
        # not end for that is stopped, before its end is taken notice of: its group is its own until then
        if not has_ended(process):
            try:
                process.terminate()
            except OSError:
                pass
            waited = time.monotonic()
            while not has_ended(process) and time.monotonic() - waited < ASKED_PATIENCE:
                time.sleep(0.002)
        stop_tree(process)
        for stream in (process.stdin, process.stdout, self.errors):
            close(stream)
        process.wait()
        with tree_lock:
            running.discard(process)

    def held(self, pid):
        """How much memory the copy that runs the test holds, bytes; None where that cannot be told."""
        try:
            if sys.platform.startswith("linux"):
                memory = None
                with open("/proc/%d/status" % pid) as status:
                    for line in status:
                        if line.startswith(("VmRSS:", "VmSwap:")):
                            memory = (memory or 0) + int(line.split()[1]) * 1024
                return memory
            # no /proc: ps is asked, which takes its time, so not more often than four times a second
            # of one copy
            if self.memory[0] != pid or time.monotonic() - self.memory[1] >= 0.25:
                asked = subprocess.run(["ps", "-o", "rss=", "-p", str(pid)], stdin=subprocess.DEVNULL,
                                       stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
                text = asked.stdout.decode("ascii", "replace").strip()
                self.memory = (pid, time.monotonic(), int(text) * 1024 if text.isdigit() else None)
            return self.memory[2]
        except (OSError, ValueError):
            return None

    def lost(self):
        """Why a program that says no more, or takes no more, is gone: it cannot be asked if that is what
        it ended with, see serve, and was lost otherwise."""
        waited = time.monotonic()
        while not has_ended(self.process) and time.monotonic() - waited < 1:
            time.sleep(0.005)
        return Gone("unready" if self.process.returncode == UNREADY and not self.ready else "lost")

    def ask(self, fields, limit, halt, memory_limit=0, output=None):
        """Sends a request and waits for its answer, `limit` milliseconds at most from when the program was
        ready for it. Raises Gone if there is none; the program is to be closed then."""
        import select
        try:
            line = b"\t".join(os.fsencode(str(field)) for field in fields) + b"\n"
            if os.fstat(self.errors.fileno()).st_size:
                os.ftruncate(self.errors.fileno(), 0)
        except (UnicodeError, ValueError, OSError):
            raise Gone("lost")
        # The program is waited for first, and that is not the time of the test: started among nine
        # others it may take longer to be ready than a test may take, and would be taken for a program
        # that cannot be started, three times and then for the rest of the run
        waited = time.monotonic()
        while not self.ready:
            if b"end" in self.listen(select, POLL / 1000.0):
                raise self.lost()
            if halt.is_set():
                raise Gone("stopped")
            if since(waited) >= START_LIMIT:
                raise Gone("lost")
        started = time.monotonic()
        self.process.copy = None
        self.tell(select, line, started, limit, halt)
        pid = None
        while True:
            for said in self.listen(select, POLL / 1000.0):
                if said in (b"ok", b"unfit") or said.startswith((b"failed", b"lost")):
                    # the copy is no more, and its number is not its own from here on
                    self.process.copy = None
                if said == b"unfit":
                    # the copy could not end the way the program does: the program is not asked
                    raise Gone("unready")
                if said == b"ok" or said.startswith(b"failed"):
                    self.took = since(started)
                    # before how it ended is looked at: a copy that printed too much just before its
                    # end, between two looks, has printed too much whatever it ended with
                    if output is not None and too_long(output):
                        raise Gone("printed")
                    if said == b"ok":
                        return
                    try:
                        raise Gone("failed", int(said[6:]))
                    except ValueError:
                        raise Gone("failed")
                if said.startswith(b"lost"):
                    # no copy was made, or it had no files to give it: the program has run nothing
                    raise Gone("lost")
                if said.startswith(b"pid "):
                    try:
                        pid = self.process.copy = int(said[4:])
                    except ValueError:
                        pass
                if said == b"end":
                    raise self.lost()
            # looked at when the answer was not there at once: every POLL milliseconds
            if halt.is_set():
                raise Gone("stopped")
            # and before the time, for the same reason
            if output is not None and too_long(output):
                raise Gone("printed")
            if since(started) >= limit:
                raise Gone("time")
            if memory_limit > 0 and pid is not None:
                memory = self.held(pid)
                if memory is not None and memory > memory_limit * 1024 * 1024:
                    raise Gone("memory")

    def tell(self, select, line, started, limit, halt):
        """Writes a request to the program, for as long as the request may take and the run goes on: a
        program that does not read does not keep its worker for ever. Raises Gone if not all of it was
        taken."""
        try:
            target = self.process.stdin.fileno()
            while line:
                if halt.is_set():
                    raise Gone("stopped")
                if since(started) >= limit:
                    raise Gone("lost")
                if select.select([], [target], [], POLL / 1000.0)[1]:
                    try:
                        line = line[os.write(target, line):]
                    except BlockingIOError:
                        pass
        except (OSError, ValueError):
            # it is gone: what it said before that is still read
            waited = time.monotonic()
            while b"end" not in self.listen(select, 0.1) and time.monotonic() - waited < 1:
                pass
            raise self.lost()

    def listen(self, select, timeout):
        """What the program has said since it was last listened to, the lines of it that are for the
        tool, without the mark; b"end" is the last of them once it will say no more. Waits for something to
        be said, that many seconds at most."""
        lines = []
        stream = self.process.stdout
        try:
            if not select.select([stream], [], [], timeout)[0]:
                return lines
            data = os.read(stream.fileno(), 65536)
        except (OSError, ValueError):
            data = b""
        if not data:
            return [b"end"]
        self.said += data
        *whole, self.said = self.said.split(b"\n")
        for line in whole:
            if line.startswith(MARK):
                line = line[len(MARK):].strip()
                if line == b"ready":
                    self.ready = True
                else:
                    lines.append(line)
        return lines


def sendable(path):
    """Whether the name of a file can be a field of a request: a line of it, its fields between tabs."""
    return not any(character in str(path) for character in "\t\n\r")


def ended_with(code):
    """What is said, in a message, of how a copy that failed ended, if that is known."""
    return " (%s)" % description(code) if code else ""


class Worker:
    """One of the workers of a stress run: the task with files of its own, and the programs it asks."""

    def __init__(self, task, index, serve, unready, halt, turns):
        self.task = copy.copy(task)
        self.task.scratch = task.scratch / ("worker%d" % index)
        self.task.scratch.mkdir(parents=True, exist_ok=True)
        self.task.halt = halt
        # The files of a test that is made and run by the programs that are asked, or by programs started
        # for it where none is asked; and the files of a test that is run again alone, which are others:
        # a copy that was stopped for the time it took may not be gone yet, and has the first ones
        self.asked = tuple(self.task.scratch / ("stress" + extension) for extension in (".in", ".ans", ".out"))
        self.again_alone = tuple(self.task.scratch / ("alone" + extension) for extension in (".in", ".ans", ".out"))
        # the files of the test that is being run, and of the one that failed once it has: see again
        self.input, self.answer, self.output = self.asked
        self.serve = serve and all(sendable(file) for file in self.asked)
        # the programs that cannot be asked, see Gone: found by one worker, known to all
        self.unready = unready
        # how many times in a row a program could not be started to be asked, by this worker
        self.unstarted = {}
        self.halt = halt
        # whose turn it is, and whether this worker is running its test with no other beside it
        self.turns = turns
        self.exclusive = False
        self.servers = {}
        # what the copy that failed last ended with, and how long the test that was answered last took
        self.code = None
        self.took = 0
        # whether the answer of the test that is being run is one brute.py gave when it was asked
        self.answer_asked = False

    def close(self):
        for server in self.servers.values():
            server.close()
        self.servers = {}

    def ask(self, role, program, fields, limit, memory_limit=0, output=None):
        """Asks the program of that role, which is started if it is not there. Returns why it did not
        answer, see Gone; None if it did, and the test went well. A program is one that cannot be asked
        ("unready") when it says so itself, for every worker, and when this worker could not start it
        UNSTARTED times in a row: once is nothing, the system may have had no room for a moment."""
        if role in self.unready or self.unstarted.get(role, 0) >= UNSTARTED:
            return "unready"
        server = self.servers.get(role)
        try:
            if server is None:
                server = self.servers[role] = Server(self.task, role, program)
            server.ask(fields, limit, self.halt, memory_limit, output)
            self.unstarted[role] = 0
            self.took = server.took
            return None
        except Gone as gone:
            why = gone.why
            self.code = gone.code
        except OSError:
            why = "lost"
        # stopped, whatever it is doing: the next test has a new one
        self.servers.pop(role, None)
        if server:
            server.close()
        if why == "unready":
            self.unready.add(role)
        elif why != "stopped" and not (server and server.ready):
            self.unstarted[role] = self.unstarted.get(role, 0) + 1
        return why

    def test(self, number):
        """Makes the generated test of that number and runs the solution on it. Returns None if it passed
        and STOPPED if it was cut short, the run being over; otherwise the message of a test that could
        not be made, or the verdict and what was printed."""
        task = self.task
        self.input, self.answer, self.output = self.asked
        self.answer_asked = False
        if not self.serve:
            return self.alone(number)
        made = self.ask("stress", task.stress, (number, self.input), 60000)
        if made == "unready":
            made = self.make(number)
            if made:
                return "The generator failed on test %d: %s" % (number, made)
        elif made:
            return self.again(number, "stress", made)
        if task.brute:
            answered = self.ask("brute", task.brute, (self.input, self.answer), 600000)
            if answered == "unready":
                answered = self.answer_it()
                if answered:
                    return "brute.py failed on test %d: %s" % (number, answered)
            elif answered:
                return self.again(number, "brute", answered)
            else:
                self.answer_asked = True
        ran = self.ask("solution", task.main, (self.input, self.output), task.kill_limit(),
                       task.settings.memory_limit, self.output)
        if ran == "unready":
            return self.judged(number)
        # the time of the test, without what the program took to be ready for its first one
        if ran is None and self.took > task.time_limit:
            ran = "time"
        if ran:
            return self.again(number, "solution", ran)
        if task.checker:
            checked = self.ask("checker", task.checker, (self.input, self.output, answer_given(task, self.answer)), 60000)
            if checked == "unready":
                checked = None
                if check(task, self.input, self.answer, self.output).kind != Verdict.OK:
                    return self.again(number, "solution", "wrong")
            if checked:
                return self.again(number, "checker", checked)
        else:
            expected = read_file(self.answer)
            difference = None if expected is None else compare_tokens(expected, read_file(self.output) or "")
            if difference:
                return self.again(number, "solution", "wrong", difference)
        return None

    def make(self, number):
        return produce(self.task, self.task.command(self.task.stress, number), None, self.input, 60000)

    def answer_it(self):
        return produce(self.task, self.task.command(self.task.brute), self.input, self.answer, 600000)

    def again(self, number, role, why, difference=None):
        """A test did not go well among the programs that are asked, with the program of `role`, for the
        reason `why` (see Gone; "wrong" is an output that was not accepted): it is run once more, each
        program started for it alone, and that is what is told of it. The test is the one that was made,
        and its answer the one that was given: they are made again only where it is their making that
        failed, and the answer also where the test fails alone, see confirmed. What is made again is put
        in files of its own, see Worker. If the test passes alone it has passed where the reason is
        nothing a program did (BLAMELESS), and has failed in the stress run only where a copy did what
        the program started alone does not."""
        task = self.task
        if why == "stopped":
            # the run is over: nothing was wrong with this test
            return STOPPED
        code = self.code if why == "failed" else None
        # what the copy said as it failed, see Server: the run alone, if it passes, says nothing of it
        kept = task.scratch / ("asked_" + role + ".err")
        said = first_lines(read_file(kept) or "").strip() if why == "failed" else ""
        said_there = ".\nWhat it said there:\n" + said if said else ""
        if role == "stress":
            self.input, self.answer = self.again_alone[:2]
            if self.answer.exists():
                self.answer.unlink()
            problem = self.make(number)
            if problem:
                return "The generator failed on test %d: %s" % (number, problem)
        if role in ("stress", "brute") and task.brute:
            self.answer = self.again_alone[1]
            self.answer_asked = False
            problem = self.answer_it()
            if problem:
                return "brute.py failed on test %d: %s" % (number, problem)
        self.output = self.again_alone[2]
        if role in ("stress", "brute"):
            # the program whose making failed has now made it; the test is still to be run
            if why in BLAMELESS:
                return self.alone(number, made=True)
            part = "The generator" if role == "stress" else "brute.py"
            return "%s failed on test %d%s %s%s" % (part, number, ended_with(code), ONLY_ONCE, said_there)
        # Beside the others, at once: a failure that is known is not kept back by a test of another
        # worker that takes minutes. Only where it is the time that is in question does it wait for
        # them, see solved
        ran = self.solved(why == "time")
        if ran is STOPPED:
            return STOPPED
        verdict, printed = ran
        if verdict.kind != Verdict.OK:
            return self.confirmed(number, verdict, printed)
        if why in BLAMELESS:
            return None
        if role == "checker":
            # what a checker ends with, if not with 0, is its verdict
            kind, wrong = Verdict.WRONG_ANSWER, "checker.py did not accept the output" + ended_with(code)
        elif why == "wrong":
            kind, wrong, said_there = Verdict.WRONG_ANSWER, "the output was not accepted", ""
            if difference:
                wrong += " (%s)" % difference
        elif why == "printed":
            kind, wrong, said_there = Verdict.RUNTIME_ERROR, TOO_MUCH, ""
        else:
            kind, wrong, said_there = Verdict.RUNTIME_ERROR, "the solution failed" + ended_with(code), ""
            # what it said as it died is shown with the verdict, as it is of a solution started alone
            try:
                shutil.copyfile(kept, task.scratch / "solution.err")
            except OSError:
                pass
        return Verdict(kind, "%s %s%s" % (wrong, ONLY_ONCE, said_there), verdict.milliseconds), printed

    def confirmed(self, number, verdict, printed):
        """A test has failed with the solution started for it alone: what is told of it. Its answer may
        still be one brute.py gave when it was asked, and a brute that goes wrong as a copy only would
        have a solution that is right fail, and its wrong answer kept with the test. So the answer is
        given anew, by a brute that is started for the test, and that one is the answer of the test.
        Where it is another one, what the solution printed alone is looked at once more, against it:
        accepted now, it is the brute that failed, in the stress run only."""
        task = self.task
        if not (task.brute and self.answer_asked):
            return verdict, printed
        asked = self.answer
        self.answer = self.again_alone[1]
        self.answer_asked = False
        problem = self.answer_it()
        if problem:
            return "brute.py failed on test %d: %s" % (number, problem)
        try:
            if asked.read_bytes() == self.answer.read_bytes():
                return verdict, printed
        except OSError:
            pass
        if verdict.kind != Verdict.WRONG_ANSWER:
            # nothing the answer has a say in
            return verdict, printed
        judged = check(task, self.input, self.answer, self.output)
        if judged.kind == Verdict.OK:
            return "brute.py failed on test %d (%s) %s" % (number, ANOTHER_ANSWER, ONLY_ONCE)
        judged.milliseconds = verdict.milliseconds
        return judged, printed

    def alone(self, number, made=False):
        """The test of that number with every program started for it alone."""
        task = self.task
        if not made:
            if self.answer.exists():
                self.answer.unlink()
            problem = self.make(number)
            if problem:
                return "The generator failed on test %d: %s" % (number, problem)
            if task.brute:
                problem = self.answer_it()
                if problem:
                    return "brute.py failed on test %d: %s" % (number, problem)
        return self.judged(number)

    def alone_now(self):
        """From here on this worker runs its test with no other test beside it, see Turns. Returns whether
        it does: not once the run is over."""
        if not self.exclusive:
            self.exclusive = self.turns.begin_alone()
        return self.exclusive

    def solved(self, timed=False):
        """Runs the solution, started for it, on the test that is in the files: the verdict and what was
        printed, or STOPPED. A solution that took too long while other tests were run beside it may
        have been kept waiting by them: it is run once more on the same test with nothing beside it,
        and that run tells. Where the time is what is in question already (`timed`) it is run so at
        once. Nothing else waits for the others: not a failure of another kind, and not the making
        of a test or of its answer."""
        task = self.task
        if timed and not self.alone_now():
            return STOPPED
        verdict, printed = run_test(task, self.input, self.answer, self.output)
        if verdict.kind == Verdict.TIME_LIMIT and self.turns.several and not self.exclusive:
            if not self.alone_now():
                return STOPPED
            verdict, printed = run_test(task, self.input, self.answer, self.output)
        return verdict, printed

    def judged(self, number):
        """What `test` returns of the solution started for the test that is in the files."""
        ran = self.solved()
        if ran is STOPPED:
            return STOPPED
        return None if ran[0].kind == Verdict.OK else self.confirmed(number, *ran)


def run_stress(task):
    """Generated tests, until one fails: that one is kept as a test of the task. Returns False then. Nobody
    watches the run of one generated test among many, so a solution that does not end is stopped as
    that of a task kept as a test is, see kill_limit: that test has failed, and is kept like any other.

    Where the solution reads the test and its output is checked, several tests are run at a time, each
    by a worker with files of its own: worker k of n runs the tests k, k + n, k + 2n and so on. The
    programs are asked for one test after another where they can be, see "programs that are asked", and
    started for every test where not. The first failure any of the workers comes to ends the run; it
    need not be the one with the smallest number. The others stop then, and what they wait for is
    stopped, see Halt. Against an interactor the tests are run one after another."""
    test_set = "Stress"
    say(LINE, "\n", BLUE, "Test set: ", test_set, DEF)
    ide_message("testStarted", name=test_set)

    def fail(message):
        say(RED, message, DEF)
        ide_message("testFailed", name=test_set, message=message)
        ide_message("testFinished", name=test_set)
        return False

    if not task.stress:
        return fail("The task has no stress.py, the program that prints a test")
    if task.interaction == Task.CONSOLE:
        return fail("An interactive task needs an interactor to be stress tested")
    task.quiet = True
    task.unwatched = True
    classic = task.interaction == Task.CLASSIC
    serve = classic and hasattr(os, "fork") and os.name != "nt" and os.environ.get("CHELPER_STRESS_SERVE", "") != "0"
    count = 1
    if classic:
        usual = min(STRESS_WORKERS, os.cpu_count() or 1)
        written = os.environ.get("CHELPER_STRESS_WORKERS", "")
        try:
            count = int(written)
        except ValueError:
            count = 0
        if not 1 <= count <= 32:
            count = usual
            if written.strip():
                # not taken with nothing said: one would wait for the workers one has asked for
                say(BLUE, "CHELPER_STRESS_WORKERS is ", written, ", which is no number from 1 to 32: ", count,
                    " tests are run at a time, as they are without it" if count > 1 else
                    " test is run at a time, as it is without it", DEF)
    halt = Halt()
    turns = Turns(halt, count)
    unready = set()
    workers = [Worker(task, index, serve, unready, halt, turns) for index in range(count)]
    lock = threading.Lock()
    # the first failure, with the worker it is of and the number of its test; the rest stop for it
    found = []
    # how many tests passed, and the second of the run that was last told of
    progress = [0, 0]
    started = time.monotonic()

    def work(index):
        worker = workers[index]
        number = index + 1
        try:
            while turns.begin():
                try:
                    try:
                        failed = worker.test(number)
                    except Exception as error:
                        failed = "Test %d could not be run: %s" % (number, error)
                    with lock:
                        if failed is STOPPED or told():
                            # cut short: it has neither passed nor failed. So has every test whose end
                            # is seen once the tool is being stopped: its programs are stopped with the
                            # tool, and a solution that was is not one that failed
                            return
                        if failed is not None:
                            # The first one is the test of the run. It was run again alone before it came
                            # here, so nothing of it is cut short by the others being stopped now; a test
                            # that fails after that may well have failed by being stopped, and is not told
                            # of. The others are stopped before they are let run again, see Turns
                            if not found:
                                found.append((worker, number, failed))
                            halt.set()
                            return
                        progress[0] += 1
                        second = int(time.monotonic() - started)
                        if second > progress[1]:
                            progress[1] = second
                            say(progress[0], " tests passed in ", second, " s.")
                finally:
                    turns.end(worker.exclusive)
                    worker.exclusive = False
                number += count
        finally:
            worker.close()

    if count == 1:
        work(0)
    else:
        threads = [threading.Thread(target=work, args=(index,), daemon=True) for index in range(count)]
        for thread in threads:
            thread.start()
        for thread in threads:
            # not for ever at a time: a signal that stops the tool is taken in between
            while thread.is_alive():
                thread.join(0.2)
    if told():
        # The tool is being stopped: what a test that was cut short by that looks like is no failure,
        # and no test is kept. There is nothing more to do here, and this thread is gone with the tool
        while True:
            time.sleep(1)
    if not found:
        return True
    worker, number, failed = found[0]
    if isinstance(failed, str):
        return fail(failed)
    verdict, printed = failed
    # kept as a test of the task: _1, _2, ...
    taken = task.test_names()
    free = 1
    while "_%d" % free in taken:
        free += 1
    kept = "_%d" % free
    task.tests.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(worker.input, task.input_file(kept))
    if worker.answer.exists():
        shutil.copyfile(worker.answer, task.answer_file(kept))
    print_test(str(number), read_file(worker.input), read_file(worker.answer))
    print_verdict(worker.task, verdict, printed)
    return fail("Generated test %d failed and is now test %s: %s" % (number, kept, verdict))


def leading_imports(tree):
    """The modules a program imports before it does anything else: what its import statements name that
    come before every other statement, the comment at its top and the imports from __future__ aside.
    Each with the names that are taken from it, if it is imported for them; None in the place of a
    module that is named by where the program is and not by its name."""
    found = []
    for index, node in enumerate(tree.body):
        if index == 0 and is_docstring(node) or is_future(node):
            continue
        if isinstance(node, ast.Import):
            found += [(alias.name, ()) for alias in node.names]
        elif isinstance(node, ast.ImportFrom):
            found.append((None if node.level else node.module, tuple(alias.name for alias in node.names)))
        else:
            break
    return found


def names_its_end(tree):
    """Whether a program names `__del__`, in any way: what an object does as it is let go of. A Python
    that ends lets go of everything there is, and a copy does not, see end_of_program."""
    for node in ast.walk(tree):
        for field in ("name", "attr", "id", "arg", "value"):
            value = getattr(node, field, None)
            if isinstance(value, str) and value == "__del__":
                return True
    return False


def path_of(directory, theirs):
    """The path a program that is started finds its modules on, made of the one of this tool: its own
    directory first, then what PYTHONPATH names (`theirs`), then what the tool has after its own
    directory. Each directory once, the first time it is named, as Python has it."""
    entries = [os.path.abspath(entry) for entry in theirs.split(os.pathsep)] if theirs else []
    result = []
    seen = set()
    for entry in entries + sys.path[1:]:
        key = os.path.normcase(os.path.abspath(entry))
        if key not in seen:
            seen.add(key)
            result.append(entry)
    return [directory] + result


# The modules of Python itself, for a Python that does not say which they are (before 3.10): the ones
# a solution usually imports, and none that does anything but define what it has when it is imported
OF_PYTHON = frozenset((
    "abc", "array", "bisect", "cmath", "collections", "contextlib", "copy", "dataclasses", "datetime",
    "decimal", "enum", "fractions", "functools", "heapq", "io", "itertools", "json", "math", "numbers",
    "operator", "os", "queue", "random", "re", "statistics", "string", "struct", "sys", "threading", "time",
    "types", "typing"))
# and the ones of them that do something when they are imported: they print, or open a browser
NOT_AHEAD = frozenset(("antigravity", "this", "__hello__", "__phello__", "idlelib", "turtledemo"))


def of_python(name, find):
    """Whether a module is one of Python itself, and is found where those are: a file of the project, or
    of a package that was installed, that has the name of one is not."""
    top = name.split(".")[0]
    if top in NOT_AHEAD or top not in getattr(sys, "stdlib_module_names", OF_PYTHON):
        return False
    try:
        found = find(top)
        origin = found.origin if found else None
        if origin in ("built-in", "frozen"):
            return True
        if not origin:
            return False
        return at_home(origin)
    except BaseException:
        pass
    return False


def at_home(origin):
    """Whether a file is where the modules of Python itself are, and is not one that was installed."""
    origin = os.path.realpath(origin)
    homes = [os.path.dirname(os.path.realpath(os.__file__))]
    homes += [os.path.realpath(entry) for entry in sys.path if os.path.basename(entry) == "lib-dynload"]
    for home in homes:
        if origin.startswith(home + os.sep):
            inside = origin[len(home) + 1:].split(os.sep)
            return "site-packages" not in inside and "dist-packages" not in inside
    return False


def not_its_own(before):
    """Whether a module that is imported here is not the one the program has when it is started alone.
    This tool has imported modules of Python for itself (copy, json, queue, tempfile and what they
    import: random, bisect), and a module that is there is not looked for again: a copy would be given
    it where the program has a file of the project that has its name, a bisect.py next to the solution
    or in the library, and would be another program than the one that is tested. So every module that
    is there is looked for the way the program would find it, on the path of the program, and has to be
    the one that is found. The ones that are part of the Python itself, and not files, are found before
    any file by every program. `before` are the modules that were there before the ones the program
    names were imported: what came with those has to be of Python too, and not a file of the project
    that one of them imports under the name of another, which is left to the copies like every module
    of the project."""
    for name, module in list(sys.modules.items()):
        origin = getattr(getattr(module, "__spec__", None), "origin", None)
        if "." in name or not origin or origin in ("built-in", "frozen"):
            continue
        try:
            found = None
            for finder in sys.meta_path:
                find = getattr(finder, "find_spec", None)
                found = find(name, None) if find else None
                if found is not None:
                    break
            theirs = found.origin if found else None
            if not theirs or theirs != origin and os.path.realpath(theirs) != os.path.realpath(origin):
                return True
            if name not in before and not at_home(origin):
                return True
        except BaseException:
            return True
    return False


def serve(role, program):
    """What a program of the task is started as to be asked for one test after another, see "programs that
    are asked". This is the one that is asked; `served` is the copy of it that runs a test. Neither
    returns from here."""
    # nothing the program starts is one that is asked: a program of the project in another language
    # would take this for itself. What it says is the PYTHONPATH of the program
    theirs = os.environ.pop("CHELPER_SERVE", "")
    path = os.path.abspath(program)
    with open(path, "rb") as file:
        source = file.read()
    # the program is not given what this file asks of its own compiler
    code = compile(source, path, "exec", dont_inherit=True)
    try:
        tree = ast.parse(source, path)
    except (SyntaxError, ValueError, RecursionError):
        tree = ast.parse("")
    if names_its_end(tree):
        # it has something to do as an object is let go of, which a copy does not do at its end
        os._exit(UNREADY)
    # What this one and a copy need themselves is imported first, while the path is the one of the tool:
    # a file of the project that has one of these names is not run here in the place of the module, and
    # no copy has to look for any of them. (A program that has such a file is not asked, see not_its_own.)
    import atexit
    import gc
    import importlib
    import importlib.util
    import io
    import linecache
    import opcode
    import select
    import tokenize
    import traceback
    import types
    import weakref
    import _io
    import _thread
    try:
        # the signals as the system has them, numbers and no names: finding the names is the larger part
        # of what a copy does before it runs the program
        import _signal
    except ImportError:
        _signal = signal
    death = None
    if sys.platform.startswith("linux"):
        # what tells the system to end a program with the one that started it, see below
        try:
            import ctypes
            death = ctypes.CDLL(None, use_errno=True).prctl
        except (ImportError, OSError, AttributeError):
            death = None
    # Only now is the path the one of the program, as when the program is started itself: what is next
    # to it is found first, then the project
    sys.path[:] = path_of(os.path.dirname(path), theirs)
    if theirs:
        os.environ["PYTHONPATH"] = theirs
    else:
        os.environ.pop("PYTHONPATH", None)
    requests = os.dup(0)
    # What the program imports first of Python itself is imported here, once, and is there in every
    # copy: only what it imports before it does anything of its own, so that no module is run before
    # something the program sets up for it. A module of the project, or one that was installed, is left
    # to the copies: imported here it would be run with arguments and an output that are not the
    # program's, what it makes up as it is imported (the seed of its random numbers) would be the same
    # in every copy, and a thread it starts would be in none of them, with a lock it held locked for
    # ever. Nothing that comes after such a one is imported here either, a module of Python no more than
    # another: the one before it may have changed where modules are found, and the program would have
    # another module by that name than the one that is found now. A module may still read the standard
    # input as it is imported, which is then not the test: it is given one character to read, and if
    # that was read the program is not one that can be asked.
    probe, probed = tempfile.mkstemp(prefix="chelper_serve_")
    os.unlink(probed)
    os.write(probe, b"\n")
    os.lseek(probe, 0, os.SEEK_SET)
    os.dup2(probe, 0)
    sys.argv = [path]
    before = set(sys.modules)
    for name, taken in leading_imports(tree):
        if not name or not of_python(name, importlib.util.find_spec):
            break
        try:
            module = importlib.import_module(name)
            for part in taken:
                # a name that is not in the package is a module of it
                if part != "*" and not hasattr(module, part):
                    importlib.import_module(name + "." + part)
        except BaseException:
            # the program will say so itself, where it matters; and it imports nothing after this
            break
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.flush()
        except (OSError, ValueError):
            pass
    if os.lseek(probe, 0, os.SEEK_CUR) != 0:
        os._exit(UNREADY)
    if not_its_own(before):
        # a file of the project has the name of a module that is here already: the program is started
        # for every test, and finds its own
        os._exit(UNREADY)
    # sys.stdin and sys.stdout are the ones of this program, made over its pipes, and go on saying what
    # is true of a pipe: that there is no going back in it, where a copy has the files of a test. They
    # are made anew here, once, as a Python that is started makes them, over a file at its beginning,
    # which is what a copy has
    answers = os.dup(1)
    os.dup2(probe, 1)
    try:
        streams = standard_stream(sys.__stdin__, 0, "r"), standard_stream(sys.__stdout__, 1, "w")
        sys.stdin = sys.__stdin__ = streams[0]
        sys.stdout = sys.__stdout__ = streams[1]
    except (AttributeError, OSError, ValueError, LookupError):
        # a Python that has them some other way: they are left as they are
        pass
    os.dup2(answers, 1)
    os.close(answers)
    os.dup2(requests, 0)
    os.close(requests)
    os.close(probe)
    # What a copy has to write at its end of what was printed, see end_of_program: the files that are
    # open now to be written to, which a module that was imported may have opened to print through, are
    # remembered, but for the standard ones, and the ones a copy opens are found by it among what it
    # made itself.
    standard = []
    for stream in (sys.stdout, sys.stderr, sys.__stdout__, sys.__stderr__):
        buffer = getattr(stream, "buffer", None)
        standard += [stream, buffer, getattr(buffer, "raw", None)]
    opened = []
    for thing in gc.get_objects():
        if issubclass(type(thing), _io._IOBase) and not any(thing is stream for stream in standard):
            try:
                if not thing.closed and thing.writable():
                    opened.append(weakref.ref(thing))
            except BaseException:
                pass
    del standard
    # What a Python does as it lets go of an object is known by the class of the object, see lets_go,
    # and is found out here for the classes there are objects of: a copy looks at its own only
    kinds = {}
    for thing in gc.get_objects():
        if type(thing) not in kinds:
            kinds[type(thing)] = lets_go(type(thing))
    # What there is now is set apart: a copy that looks for what it has made itself, at its end or
    # whenever it looks for what it does not need any more, then has little to go through, and does
    # not get a copy of all there is by going through it.
    gc.collect()
    if hasattr(gc, "freeze"):
        gc.freeze()
    # The end of a copy is waited for together with the end of the requests: the system says that a
    # copy has ended by a signal, which is made to write to a pipe that can be waited for
    woken, wake = os.pipe()
    os.set_blocking(woken, False)
    os.set_blocking(wake, False)
    signal.signal(signal.SIGCHLD, lambda number, frame: None)
    signal.set_wakeup_fd(wake, warn_on_full_buffer=False)
    child, term, default = int(signal.SIGCHLD), int(signal.SIGTERM), int(signal.SIG_DFL)
    block, restore = int(signal.SIG_BLOCK), int(signal.SIG_SETMASK)
    nowhere = os.open(os.devnull, os.O_RDWR)
    # what a copy that cannot end as the program does says so through, see end_of_program
    unfit, unfits = os.pipe()
    os.set_blocking(unfit, False)
    # the copy that runs a test, while one does
    copies = []

    def end(number=None, frame=None):
        """Nobody waits for an answer any more: the tool has told this program to end, or is gone, ended
        in a way that let it stop nothing. A copy that never ends would be left for ever, and what it
        has started with it: they are stopped, the copy is waited for, and this program ends. With
        nothing done that a program does at its end: what the modules that were imported here have to
        do then is done by every copy, where the program has it done."""
        for pid in copies:
            for kill in (os.killpg, os.kill):
                try:
                    kill(pid, signal.SIGKILL)
                except OSError:
                    pass
            try:
                os.waitpid(pid, 0)
            except OSError:
                pass
        os._exit(0)

    def noticed(pid):
        """Takes notice of the end of a copy, if it has ended: returns how, None if it still runs. What
        the copy has started and left behind is stopped first, while the number of the copy, which
        is the one of their group, is still the copy's: it is until its end is taken notice of. (Where
        the system cannot be asked without that, they are stopped in the moment after.)"""
        if hasattr(os, "waitid"):
            if os.waitid(os.P_PID, pid, os.WEXITED | os.WNOHANG | os.WNOWAIT) is None:
                return None
            status = None
        else:
            ended, status = os.waitpid(pid, os.WNOHANG)
            if not ended:
                return None
        try:
            os.killpg(pid, signal.SIGKILL)
        except OSError:
            pass
        del copies[:]
        return os.waitpid(pid, 0)[1] if status is None else status

    # as the program has it when it is started: a copy is given that back
    as_started = _signal.signal(term, end)
    if death is not None:
        # A tool that was killed outright tells nobody: the system is asked to tell this program to end
        # then, as the tool would have. (Not to kill it: its copy would be left, or, killed with it
        # in its turn, what the copy has started.)
        death(1, int(signal.SIGTERM))
    if _thread._count() or threading.active_count() > 1:
        # a copy is a copy of this one thread: what another one was doing is cut off in it, mid-way.
        # Looked at when everything is set up, so that nothing of it has started one unseen
        os._exit(UNREADY)
    os.write(1, MARK + b"ready\n")
    try:
        pending = b""
        while True:
            while b"\n" not in pending:
                data = os.read(0, 65536)
                if not data:
                    end()
                pending += data
            line, pending = pending.split(b"\n", 1)
            fields = [os.fsdecode(field) for field in line.split(b"\t")]
            if len(fields) != (3 if role == "checker" else 2):
                os.write(1, MARK + b"lost a request of %d fields\n" % len(fields))
                continue
            # The files of the test are opened here, before there is a copy: one that cannot be opened is
            # nothing the program did, and the one who asks is told that the test was lost, not that
            # it failed
            reads = prints = held = None
            what = "the test could not be read"
            try:
                if role in ("solution", "brute"):
                    reads = os.open(fields[0], os.O_RDONLY)
                if role != "checker":
                    # A new file, and not the one of the test before written over: something a copy has
                    # left behind that still holds that one prints to a file nobody reads
                    what = "the file to print to could not be written"
                    try:
                        os.unlink(fields[1])
                    except OSError:
                        pass
                    prints = os.open(fields[1], os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o644)
                what = "no copy could be made"
                me = os.getpid()
                # told to end between the making of the copy and the noting of it, this program would
                # leave the copy: it is not told until then
                held = _signal.pthread_sigmask(block, (term,))
                pid = os.fork()
            except OSError as error:
                if held is not None:
                    _signal.pthread_sigmask(restore, held)
                for file in (reads, prints):
                    if file is not None:
                        os.close(file)
                os.write(1, MARK + b"lost " + said_of(error, what))
                continue
            if pid == 0:
                # the copy: whatever happens in it, it ends here, and never reads a request
                status = 1
                try:
                    # A group of its own, with what it starts: that is what is stopped when the test is,
                    # and when the copy has ended, see noticed. Before anything else: until then there
                    # is the copy alone to stop, which is stopped by its number as well, see end
                    try:
                        os.setpgid(0, 0)
                    except OSError:
                        pass
                    signal.set_wakeup_fd(-1)
                    _signal.signal(child, default)
                    _signal.signal(term, default if as_started is None else as_started)
                    _signal.pthread_sigmask(restore, held)
                    os.close(woken)
                    os.close(wake)
                    os.close(unfit)
                    if death is not None:
                        # a copy that never ends is not left behind by a program that was killed outright
                        death(1, int(signal.SIGKILL))
                        if os.getppid() != me:
                            os._exit(1)
                    ended = served(role, path, code, fields, opened, kinds, nowhere if reads is None else reads,
                                   prints)
                    if ended is None:
                        os.write(unfits, b"\n")
                        ended = 0
                    status = ended
                except BaseException:
                    # nothing of the program: something of this tool
                    traceback.print_exc()
                finally:
                    os._exit(status)
            copies.append(pid)
            _signal.pthread_sigmask(restore, held)
            for file in (reads, prints):
                if file is not None:
                    os.close(file)
            os.write(1, MARK + b"pid %d\n" % pid)
            status = None
            while status is None:
                ready = select.select([0, woken], [], [])[0]
                if woken in ready:
                    try:
                        os.read(woken, 4096)
                    except BlockingIOError:
                        pass
                    status = noticed(pid)
                if status is None and 0 in ready:
                    data = os.read(0, 65536)
                    if not data:
                        end()
                    pending += data
            try:
                fit = not os.read(unfit, 4096)
            except BlockingIOError:
                fit = True
            ended = -os.WTERMSIG(status) if os.WIFSIGNALED(status) else os.WEXITSTATUS(status)
            os.write(1, MARK + (b"unfit\n" if not fit else b"ok\n" if status == 0 else b"failed %d\n" % ended))
    except BaseException:
        # something of this tool, and nothing the program did: it is told where what the program says
        # is kept, and the one who asks sees the program gone
        traceback.print_exc()
        if copies:
            end()
        os._exit(1)


def said_of(error, what):
    """Why a copy could not be made or given its files, as the line of an answer says it."""
    text = "%s: %s" % (what, getattr(error, "strerror", None) or error)
    return os.fsencode(" ".join(text.split())) + b"\n"


def standard_stream(old, descriptor, mode):
    """sys.stdin or sys.stdout as a Python that is started makes it, over what the descriptor is now: in
    the place of `old`, with what Python was told of how they are to be."""
    io = sys.modules["io"]
    # a Python that was told not to keep what is printed has no buffer between
    plain = not hasattr(old.buffer, "raw")
    buffer = io.open(descriptor, mode + "b", 0 if plain and mode == "w" else -1, closefd=False)
    raw = getattr(buffer, "raw", buffer)
    raw.name = old.name
    stream = io.TextIOWrapper(buffer, encoding=old.encoding, errors=old.errors, newline="\n",
                              line_buffering=old.line_buffering or raw.isatty(), write_through=old.write_through)
    stream.mode = mode
    return stream


def served(role, path, code, fields, opened, kinds, reads, prints):
    """The copy that runs one test: the program is run as if it had been started for it, reading and
    printing to the files that were opened for it. Returns what it ends with, None where it cannot end
    as the program does, see end_of_program."""
    if role == "stress":
        sys.argv = [path, fields[0]]
    elif role == "checker":
        sys.argv = [path] + fields
    else:
        sys.argv = [path]
    os.dup2(reads, 0)
    # what a checker prints is kept with what it says to the standard error, as it is when it is
    # started for a test: it is the reason of its verdict
    os.dup2(2 if prints is None else prints, 1)
    module = sys.modules["types"].ModuleType("__main__")
    module.__file__ = path
    module.__builtins__ = builtins
    sys.modules["__main__"] = module
    status = 0
    try:
        exec(code, module.__dict__)
    except SystemExit as ended:
        if ended.code is None:
            status = 0
        elif isinstance(ended.code, int):
            status = ended.code & 0xFF
        else:
            sys.stderr.write(str(ended.code) + "\n")
            status = 1
    except BaseException as error:
        # told as the Python that is started for the program tells it: from the program on, without what
        # runs it here
        trace = error.__traceback__
        sys.modules["traceback"].print_exception(type(error), error, trace.tb_next if trace else None)
        status = 1
    return end_of_program(status, opened, kinds)


def end_of_program(status, opened, kinds):
    """What the end of a program does that matters here, done by a copy, which ends without it (the real
    end of a Python takes ten times as long as a small test in a copy, which has to get its own copy of
    everything the Python lets go of), in the order Python has: the threads the program started are told
    that it is ending, by what was asked to be done before they are waited for, and are waited for;
    then what the program has to do at its end is done, and what it printed is written. (Waited for
    without being told, the threads of an executor that have nothing to do would wait for ever.)
    Returns what the copy ends with: what the program ended with, or what a Python ends with that could
    not write what was printed.

    Or None: the copy cannot end as the program does, and the program is not asked any more. A Python
    that ends also lets go of everything there is, and here that is more than the writing of files: a
    thread still runs, which a Python stops where this would wait for a file the thread holds, for
    ever; or something is left that has more to do when it is let go of, see lets_go. Nothing is
    written then: the test is run again by a program that is started for it."""
    try:
        # what Python calls at its end for this, where it has it: it is not one of the names a module
        # promises, but there is no other way to have done what was registered with it
        shutdown = getattr(threading, "_shutdown", None)
        if callable(shutdown):
            shutdown()
        else:
            for thread in threading.enumerate():
                if thread is not threading.current_thread() and not thread.daemon:
                    thread.join()
    except BaseException:
        status = status or 1
    try:
        sys.modules["atexit"]._run_exitfuncs()
    except BaseException:
        status = status or 1
    # The threads that are not waited for: one that is at its very end is given a moment to be gone
    running = sys.modules["_thread"]._count
    waited = time.monotonic()
    while running() and time.monotonic() - waited < 0.01:
        time.sleep(0.001)
    if running():
        return None
    # The files the program printed to that are not the standard ones: a Python writes what is left in
    # them as it lets go of them at its end. They are the ones that were open when the copy was made,
    # and of what the copy has made itself the ones that are files. Everything else it has made is
    # looked at for what it does when it is let go of, by its class: `kinds` says what is known of those
    files = [thing() for thing in opened]
    try:
        for thing in sys.modules["gc"].get_objects():
            kind = type(thing)
            how = kinds.get(kind, kinds)
            if how is kinds:
                how = kinds[kind] = lets_go(kind)
            if how is None:
                continue
            if how == "file":
                files.append(thing)
            elif how != "generator" or not left_alone(thing):
                return None
    except BaseException:
        return None
    for name in ("stdout", "stderr"):
        # one the program has closed itself, or has put nothing in the place of, is left alone
        stream = getattr(sys, name, None)
        try:
            if stream is not None and not getattr(stream, "closed", False):
                stream.flush()
        except BaseException:
            status = 120
    for file in files:
        try:
            if file is not None and not file.closed:
                file.flush()
        except BaseException:
            pass
    return status


def lets_go(kind):
    """What a Python that ends does as it lets go of an object of that class, as far as a copy can do
    the same: None is nothing, "file" is the writing of what was printed to it, "generator" depends
    on where the generator is, see left_alone, and anything else is something a copy does not do: the
    class says itself what is done (`__del__`), or is a file that is closed in a way of its own (one
    that writes something at its end, as a file that packs what is written to it does)."""
    if issubclass(kind, sys.modules["_io"]._IOBase):
        for one in kind.__mro__:
            if one.__module__ not in ("_io", "io", "builtins") and ("close" in vars(one) or "__del__" in vars(one)):
                return "other"
        return "file"
    if not hasattr(kind, "__del__"):
        return None
    return "generator" if kind is sys.modules["types"].GeneratorType else "other"


def left_alone(generator):
    """Whether a generator that is let go of has nothing more to do: it has come to its end, or was not
    started, or is not inside anything that is to be left in order (a `try`, a `with`). A Python that
    ends has the others leave those, and what they do on the way out can be seen."""
    try:
        frame = generator.gi_frame
        if frame is None or frame.f_lasti < 0:
            return True
        if generator.gi_yieldfrom is not None:
            return False
        code = generator.gi_code
        table = getattr(code, "co_exceptiontable", None)
        if table is None:
            # before Python 3.11: what is to be left is set up by instructions of its own
            setups = [number for name, number in sys.modules["opcode"].opmap.items() if name.startswith("SETUP_")]
            return not any(code.co_code[index] in setups for index in range(0, len(code.co_code), 2))
        # From 3.11 on a table says which instructions are inside what: its entries are four numbers
        # each, six bits to a byte and one more bit that says whether the number goes on. The first
        # three are where it starts, how long it is and where it goes on when left, counted in
        # instructions of two bytes. Since 3.12 every generator is inside one that is of Python and
        # does nothing to be seen: the one that goes on at the last two instructions
        numbers = []
        number = 0
        for byte in table:
            number = number << 6 | byte & 63
            if not byte & 64:
                numbers.append(number)
                number = 0
        for index in range(0, len(numbers) - 3, 4):
            start, length, target = (2 * number for number in numbers[index:index + 3])
            if start <= frame.f_lasti < start + length:
                return sys.version_info >= (3, 12) and target == len(code.co_code) - 4
        return True
    except BaseException:
        return False


def run_extra(task):
    """The tests the extra_tests part of the task prints, each run once. Returns whether all passed."""
    test_set = "Extra tests"
    say(LINE, "\n", BLUE, "Test set: ", test_set, DEF)
    ide_message("testSuiteStarted", name=test_set)
    recording = Path(os.environ["CHELPER_RUN_INPUTS"]) if os.environ.get("CHELPER_RUN_INPUTS") and "CHELPER_STRESS" not in os.environ \
        else None

    # (The tests that were asked for by their numbers are the ones that failed then, each where a test of its
    # number would be: they are run again as the ones that failed.)
    asked = []
    for entry in names_from("CHELPER_EXTRA_TESTS"):
        # (also what was written for a number and is none: it is no test, said without a place)
        plain = (entry.lstrip("0") or "0") if entry.isascii() and entry.isdigit() else entry
        if plain not in asked:
            asked.append(plain)

    def broken(problem):
        # a test that cannot be made is a failed test, so that it is seen
        if not asked:
            ide_message("testStarted", name=test_set)
            ide_message("testFailed", name=test_set, message=problem)
            ide_message("testFinished", name=test_set)
        for number in asked:
            if number.isascii() and number.isdigit():
                ide_message("testStarted", name="Extra test " + number, locationHint="chelper-extra://%s/%s" % (task.name, number))
            else:
                ide_message("testStarted", name="Extra test " + number)
            ide_message("testFailed", name="Extra test " + number, message=problem)
            ide_message("testFinished", name="Extra test " + number)
        say(RED, problem, DEF)
        ide_message("testSuiteFinished", name=test_set)
        return False

    if not task.extra_tests:
        return broken("The task has no extra_tests.py")
    if task.interaction == Task.CONSOLE:
        return broken("An interactive task needs an interactor for its generated tests")
    input, answer, output = task.scratch / "extra.in", task.scratch / "extra.ans", task.scratch / "extra.out"
    count_file = task.scratch / "extra.count"
    problem = produce(task, task.command(task.extra_tests), None, count_file, 60000)
    count = 0
    if not problem:
        try:
            count = int((read_file(count_file) or "").strip())
        except ValueError:
            problem = "it did not print a number"
    if problem:
        return broken("extra_tests.py, asked how many tests it has: " + problem)
    total = failed = max_time = 0
    # (the numbers of the ones to run, if it is said which: all without that)
    # The numbers of the ones that are run: all, or the ones that are chosen, each once, in their order. One
    # that is asked for and is not there is a test that failed: it was there when it was chosen. A number is
    # written as it is counted, in digits; what is not one is no test either.
    if "CHELPER_EXTRA_TESTS" in os.environ:
        numbers, missing = [], []
        for entry in names_from("CHELPER_EXTRA_TESTS"):
            digits = entry.isascii() and entry.isdigit()
            plain = entry.lstrip("0") if digits else entry
            if digits and plain and len(plain) <= 18 and 1 <= int(plain) <= count:
                numbers.append(int(plain))
            elif ((plain or "0") if digits else entry) not in missing:
                missing.append((plain or "0") if digits else entry)
        numbers = sorted(set(numbers))
        for entry in missing:
            absent = "there is no generated test %s: extra_tests.py has %d" % (entry, count)
            # (said to be where a test of that number would be, so that it is run again as the one that failed)
            if entry.isascii() and entry.isdigit():
                ide_message("testStarted", name="Extra test " + entry, locationHint="chelper-extra://%s/%s" % (task.name, entry))
            else:
                ide_message("testStarted", name="Extra test " + entry)
            ide_message("testFailed", name="Extra test " + entry, message=absent)
            ide_message("testFinished", name="Extra test " + entry)
            say(RED, absent, DEF)
            total += 1
            failed += 1
    else:
        # (not a list of them: there may be a great many)
        numbers = range(1, count + 1)
    for number in numbers:
        ide_name = "Extra test %d" % number
        if answer.exists():
            answer.unlink()
        problem = produce(task, task.command(task.extra_tests, number), None, input, 60000)
        if problem:
            problem = "extra_tests.py failed: " + problem
        elif task.brute:
            problem = produce(task, task.command(task.brute), input, answer, 600000)
            if problem:
                problem = "brute.py failed: " + problem
        total += 1
        # (told apart from a stored test by where it is said to be: there is no file of it)
        ide_message("testStarted", name=ide_name, locationHint="chelper-extra://%s/%d" % (task.name, number))
        expected = read_file(answer)
        if recording:
            # A run that is to leave what it was sent, one before a debugger, leaves the test itself there
            # as well, and its answer if there is one: a generated test is no file otherwise. What a test
            # before this one left there is gone first, and a file is there whole or not at all. (The test
            # is left where it was made, whatever became of its answer.)
            made = not problem or not problem.startswith("extra_tests.py failed")
            for source, name, there in ((input, "extra.in", made), (answer, "extra.ans", not problem and answer.exists())):
                part = recording / (name + ".part")
                try:
                    os.makedirs(recording, exist_ok=True)
                    if (recording / name).exists():
                        (recording / name).unlink()
                    if there:
                        shutil.copyfile(source, part)
                        os.replace(part, recording / name)
                except OSError as error:
                    print("The generated test could not be kept in %s: %s" % (recording, error.strerror or error), file=sys.stderr)
                    try:
                        part.unlink()
                    except OSError:
                        pass
        print_test("extra %d" % number, read_file(input), expected)
        printed = None
        if problem:
            verdict = Verdict(Verdict.RUNTIME_ERROR, problem)
        elif task.interaction != Task.CLASSIC:
            # what a generated test says on the way is not shown: there may be a lot of it
            was_quiet, task.quiet = task.quiet, True
            verdict, printed = run_test(task, input, answer, output)
            task.quiet = was_quiet
        else:
            verdict, printed = run_test(task, input, answer, output)
        print_verdict(task, verdict, printed)
        max_time = max(max_time, verdict.milliseconds)
        failed += verdict.kind != Verdict.OK
        report(ide_name, verdict, expected, printed, limit=True)
    print_total(total, failed, max_time)
    ide_message("testSuiteFinished", name=test_set)
    return failed == 0


def run_tests(task):
    """What a run of the task is: a stress run if that is asked for, otherwise its tests."""
    if "CHELPER_KEPT" not in os.environ:
        # with it, the `tests` action has said so already
        task.say_undescribed()
    if task.interaction == Task.RUN_TWICE and task.interactor:
        say(BLUE, "The task has run_twice.py, which is what the solution is run against: interactor.py is not used", DEF)
    if "CHELPER_STRESS" in os.environ:
        return run_stress(task)
    # The generated tests are run with all the stored ones, and not with chosen ones; or it is they that
    # are chosen, by their numbers, and then the stored ones are only those that are named.
    # (none of them where none is chosen; ones that are chosen of a task that has none are tests that failed)
    extra = names_from("CHELPER_EXTRA_TESTS") if "CHELPER_EXTRA_TESTS" in os.environ else None
    # (An empty list of names with them is no stored test, and not all of them.)
    passed = (extra is not None and not names_from("CHELPER_TESTS")) or run_stored(task)
    if extra is not None and os.environ.get("CHELPER_RUN_INPUTS") and "CHELPER_STRESS" not in os.environ:
        # (what a run before this one left there of a generated test is not this run's, whatever comes of it)
        for name in ("extra.in", "extra.ans"):
            try:
                (Path(os.environ["CHELPER_RUN_INPUTS"]) / name).unlink()
            except OSError:
                pass
    if extra if extra is not None else ("CHELPER_TESTS" not in os.environ and task.extra_tests):
        passed = run_extra(task) and passed
    elif extra is not None and not names_from("CHELPER_TESTS"):
        say(BLUE, "No test is chosen: none is run", DEF)
    return passed


# -------------------------------------------------------------------------------------------------
# the submission
#
# The submission of a task is its main.py with the modules of the project it imports put in: a judge
# takes one file. A module of the project is one found, as Python itself would find it, in the
# directory of the solution or in the project: `from library.dsu import DSU` is library/dsu.py. What
# is imported from elsewhere, the standard library or a package the judge has, stays an import.
#
# A module that is imported as `from module import names` is written out in the place of its first
# import, once, with what it imports itself before it, and the import is dropped: the submission then
# reads as one program. Of such a module the functions, classes, plain variables and imports that
# nothing names are left out. A statement that does something (a call, a loop, an `if`) always
# stays, and so does a variable whose value is made by a call, with everything they name. A module
# with the line `# chelper: keep` is put in whole, and `removeUnused=false` in chelper.properties
# switches the leaving out off. An `if __name__ == "__main__":` of a module is dropped: there it is
# never true.
#
# That only works while the module and the solution do not get in each other's way: once in one file
# they share their global names. A module is therefore put in as a module instead, its source kept in
# a string that Python imports it from, exactly as it is, when
#   - it is imported as `import module`, or is a part of a package imported as one,
#   - a global name of it means something else in the solution or in another module,
#   - it redefines a builtin (input, print) that somebody else uses without importing it from there,
#   - it looks at its own __name__,
# and so are the modules such a module imports. Imports of those stay as they are written.


class InlineError(Exception):
    pass


KEEP = re.compile(r"^\s*#\s*chelper:\s*keep\b", re.MULTILINE)
BUILTINS = frozenset(dir(builtins))
SCOPES = (ast.FunctionDef, ast.AsyncFunctionDef, ast.Lambda, ast.ClassDef)


def names_in(node):
    return {found.id for found in ast.walk(node) if isinstance(found, ast.Name)}


def is_pure(node):
    """Whether working the expression out does nothing else: there is no call in it."""
    return node is None or not any(isinstance(found, (ast.Call, ast.Await, ast.Yield, ast.YieldFrom, ast.NamedExpr))
                                   for found in ast.walk(node))


def target_names(target):
    """The names an assignment gives a value to, or None if it assigns to something else too."""
    if isinstance(target, ast.Name):
        return [target.id]
    if isinstance(target, (ast.Tuple, ast.List)):
        result = []
        for element in target.elts:
            names = target_names(element)
            if names is None:
                return None
            result += names
        return result
    return None


def is_docstring(node):
    return isinstance(node, ast.Expr) and isinstance(node.value, ast.Constant)


def is_future(node):
    return isinstance(node, ast.ImportFrom) and node.module == "__future__" and node.level == 0


def is_main_guard(node):
    """`if __name__ == "__main__":` with nothing else to it."""
    if not isinstance(node, ast.If) or node.orelse or not isinstance(node.test, ast.Compare):
        return False
    test = node.test
    sides = [test.left] + test.comparators
    return (len(sides) == 2 and isinstance(test.ops[0], ast.Eq) and
            any(isinstance(side, ast.Name) and side.id == "__name__" for side in sides) and
            any(isinstance(side, ast.Constant) and side.value == "__main__" for side in sides))


class Use:
    """An import statement that is about modules of the project."""

    def __init__(self, node, top):
        self.node = node
        # whether it is a statement of the file itself, and not inside another one
        self.top = top
        # the module names are taken from, `from module import names`, with those names
        self.base = None
        self.names = []
        # the packages of that module that have code of their own, outermost first
        self.before = []
        # the modules that are imported as modules
        self.modules = []


class Source:
    """A file of the submission: the solution, or a module of the project it imports."""

    def __init__(self, bundle, name, path, package):
        self.name = name
        self.path = path
        self.package = package
        self.text = "" if path is None else path.read_text(encoding="utf-8")
        self.lines = self.text.splitlines()
        try:
            self.tree = ast.parse(self.text, str(path))
        except SyntaxError as error:
            raise InlineError("%s, line %s: %s" % (bundle.shown(path), error.lineno, error.msg))
        self.keep = KEEP.search(self.text) is not None
        self.uses = {}
        self.names = names_in(self.tree)
        guards = [node for node in self.tree.body if is_main_guard(node)]
        # a module that looks at its own name cannot share one with the solution
        self.own_name = len([node for node in ast.walk(self.tree)
                             if isinstance(node, ast.Name) and node.id == "__name__"]) > len(guards)

    def has_code(self):
        return any(not is_docstring(node) for node in self.tree.body)


class Bundle:
    def __init__(self, main, root, remove_unused=True):
        self.root = Path(root).resolve()
        main = Path(main).resolve()
        self.roots = [main.parent, self.root]
        self.remove_unused = remove_unused
        self.sources = {}
        self.main = Source(self, "__main__", main, False)
        self.sources["__main__"] = self.main
        self.found = {}
        # the modules that are put in as modules, and the ones that are written out
        self.modules = set()
        self.flat = []
        self.warnings = []
        self.scan(self.main)
        self.decide()

    def shown(self, path):
        try:
            return Path(path).resolve().relative_to(self.root).as_posix()
        except ValueError:
            return str(path)

    # ---- which modules there are ----

    def find(self, name):
        """The file of a module of the project, as (path, whether it is a package); None if it is not one."""
        if name in self.found:
            return self.found[name]
        result = None
        parts = name.split(".")
        if parts[0] not in sys.builtin_module_names and all(part.isidentifier() for part in parts):
            for root in self.roots:
                base = root.joinpath(*parts)
                if (base / "__init__.py").is_file():
                    result = (base / "__init__.py", True)
                elif base.with_suffix(".py").is_file():
                    result = (base.with_suffix(".py"), False)
                elif base.is_dir() and base != self.root and any(base.rglob("*.py")):
                    # a package with no code of its own
                    result = (None, True)
                else:
                    continue
                break
        self.found[name] = result
        return result

    def source(self, name):
        if name not in self.sources:
            path, package = self.find(name)
            if path is not None and path == self.main.path:
                raise InlineError("the solution cannot be imported")
            self.sources[name] = Source(self, name, path, package)
            self.scan(self.sources[name])
        return self.sources[name]

    def absolute(self, source, node):
        """The full name of the module a `from ... import` names."""
        if node.level == 0:
            return node.module
        if source is self.main:
            return None
        package = source.name.split(".") if source.package else source.name.split(".")[:-1]
        if node.level - 1 > len(package):
            return None
        package = package[:len(package) - (node.level - 1)]
        return ".".join(package + ([node.module] if node.module else []))

    def parents(self, name):
        parts = name.split(".")
        return [".".join(parts[:count]) for count in range(1, len(parts))]

    def use_of(self, source, node, top):
        use = Use(node, top)
        if isinstance(node, ast.Import):
            for alias in node.names:
                if self.find(alias.name.split(".")[0]) is None:
                    continue
                if self.find(alias.name) is None:
                    raise InlineError("%s, line %d: there is no module %s in the project"
                                      % (self.shown(source.path), node.lineno, alias.name))
                use.modules += self.parents(alias.name) + [alias.name]
        elif not is_future(node):
            base = self.absolute(source, node)
            if base is None or self.find(base) is None:
                if node.level > 0:
                    raise InlineError("%s, line %d: a relative import that leads nowhere"
                                      % (self.shown(source.path), node.lineno))
                return None
            path, package = self.find(base)
            # what the package itself calls so, other than by importing its own module of that name
            defined = set()
            if path is not None:
                for name, signatures in self.bound(self.source(base), with_imports=True).items():
                    if any(not (signature[0] == "from" and signature[1:3] in ((None, 1), (base, 0)))
                           for signature in signatures):
                        defined.add(name)
            for alias in node.names:
                if package and alias.name != "*" and alias.name not in defined and self.find(base + "." + alias.name):
                    use.modules.append(base + "." + alias.name)
                else:
                    use.names.append((alias.name, alias.asname or alias.name))
            if use.modules or path is None:
                # the statement stays as it is, and so its package is a module too
                use.modules = self.parents(base) + [base] + use.modules
                use.names = []
            else:
                use.base = base
                use.before = [parent for parent in self.parents(base)
                              if self.find(parent)[0] is not None and self.source(parent).has_code()]
        return use if use.base or use.modules else None

    def scan(self, source):
        """Finds what a file imports of the project, and reads that too."""
        for node in ast.walk(source.tree):
            if isinstance(node, (ast.Import, ast.ImportFrom)):
                use = self.use_of(source, node, node in source.tree.body)
                if use:
                    source.uses[node] = use
                    for name in use.modules + use.before + ([use.base] if use.base else []):
                        self.source(name)

    # ---- which of them are put in as modules ----

    def bound(self, source, with_imports=False):
        """The global names of a file, each with what says what it is there."""
        result = {}

        def bind(name, signature):
            result.setdefault(name, set()).add(signature)

        def unique(node):
            return (source.name, getattr(node, "lineno", 0), getattr(node, "col_offset", 0))

        def visit(node):
            if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
                bind(node.name, ("def", ast.dump(node)))
                return
            if isinstance(node, ast.Lambda):
                return
            if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name) \
                    and is_pure(node.value):
                bind(node.targets[0].id, ("value", ast.dump(node.value)))
                return
            if isinstance(node, ast.Import):
                for alias in node.names:
                    bind(alias.asname or alias.name.split(".")[0], ("import", alias.name, alias.asname is None))
                return
            if isinstance(node, ast.ImportFrom):
                use = source.uses.get(node)
                for alias in node.names:
                    if alias.name == "*":
                        continue
                    if use is not None and use.base and use.base not in self.modules and not with_imports:
                        # the name itself, written out: nothing new unless it is called something else
                        if alias.asname and alias.asname != alias.name:
                            bind(alias.asname, ("alias", use.base, alias.name))
                    else:
                        bind(alias.asname or alias.name, ("from", node.module, node.level, alias.name))
                return
            if isinstance(node, ast.Name) and isinstance(node.ctx, (ast.Store, ast.Del)):
                bind(node.id, unique(node))
            if isinstance(node, ast.ExceptHandler) and node.name:
                bind(node.name, unique(node))
            for child in ast.iter_child_nodes(node):
                visit(child)

        for node in source.tree.body:
            visit(node)
        for node in ast.walk(source.tree):
            if isinstance(node, ast.Global):
                for name in node.names:
                    bind(name, unique(node))
        return result

    def imported_from(self, source, module):
        """The names a file takes from a module with `from module import`; "*" for all of them."""
        result = set()
        for use in source.uses.values():
            if use.base == module:
                result.update(name for name, _ in use.names)
        return result

    def written_out(self):
        """The modules that are written out as things stand, in no order: reached without becoming a module."""
        result = []
        pending = [self.main]
        while pending:
            source = pending.pop()
            for use in source.uses.values():
                for name in use.before + ([use.base] if use.base else []):
                    if name not in self.modules and name not in result:
                        result.append(name)
                        pending.append(self.sources[name])
        return result

    def decide(self):
        for source in self.sources.values():
            for use in source.uses.values():
                self.modules.update(use.modules)
            if source.own_name and source is not self.main:
                self.modules.add(source.name)
        while True:
            before = len(self.modules)
            # what a module imports is a module, and so are the packages it is in
            for name in list(self.modules):
                self.modules.update(self.parents(name))
                for use in self.source(name).uses.values():
                    self.modules.update(use.before + ([use.base] if use.base else []))
            if len(self.modules) == before:
                flat = self.written_out()
                files = [self.main] + [self.sources[name] for name in flat]
                bound = {source.name: self.bound(source) for source in files}
                for module in flat:
                    for other in files:
                        if other.name == module:
                            continue
                        for name, signatures in bound[module].items():
                            # the same name for another thing
                            theirs = bound[other.name].get(name)
                            if theirs is not None and theirs != signatures:
                                self.modules.add(module)
                            # a builtin that is something else from here on
                            if name in BUILTINS and theirs is None and name in other.names:
                                taken = self.imported_from(other, module)
                                if name not in taken and "*" not in taken:
                                    self.modules.add(module)
                if len(self.modules) == before:
                    self.flat = flat
                    return

    # ---- what is left out ----

    def groups(self, source):
        """The statements of a file with the lines of each; statements that share a line are one group."""
        result = []
        for node in source.tree.body:
            first = min([node.lineno] + [decorator.lineno for decorator in getattr(node, "decorator_list", [])])
            if result and first <= result[-1][2]:
                result[-1] = (result[-1][0] + [node], result[-1][1], max(result[-1][2], node.end_lineno))
            else:
                result.append(([node], first, node.end_lineno))
        return result

    def entity(self, source, nodes):
        """What a statement of a written out module defines, and what it names: (names, uses); names is
        None for a statement that always stays."""
        uses = set()
        for node in nodes:
            uses |= names_in(node)
            for found in ast.walk(node):
                use = source.uses.get(found)
                if use is not None and use.base and found is not node:
                    uses.update(name for name, _ in use.names)
        if len(nodes) != 1:
            return None, uses
        node = nodes[0]
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            return [node.name], uses
        if isinstance(node, ast.Assign) and is_pure(node.value):
            names = []
            for target in node.targets:
                found = target_names(target)
                if found is None:
                    return None, uses
                names += found
            return names, names_in(node.value)
        if isinstance(node, ast.AnnAssign) and isinstance(node.target, ast.Name) and is_pure(node.value):
            return [node.target.id], uses - {node.target.id}
        if isinstance(node, (ast.Import, ast.ImportFrom)) and node not in source.uses:
            if any(alias.name == "*" for alias in node.names):
                return None, uses
            return [alias.asname or alias.name.split(".")[0] for alias in node.names], set()
        return None, uses

    def reach(self):
        """The names that are needed: the ones the solution names, and what those name in their turn."""
        defined = {}
        needed = set()
        pending = list(self.main.names)
        for use in self.main.uses.values():
            pending += [name for name, _ in use.names]
        for module in self.flat:
            source = self.sources[module]
            for nodes, _, _ in self.groups(source):
                if any(is_docstring(node) or is_main_guard(node) or is_future(node) for node in nodes):
                    continue
                use = source.uses.get(nodes[0]) if len(nodes) == 1 else None
                if use is not None and use.base and use.base not in self.modules:
                    if source.keep or not self.remove_unused:
                        # the module is put in whole, with everything it imports
                        pending += [name for name, _ in use.names]
                    # another name for something of another module: needed if that name is
                    for name, alias in use.names:
                        if alias != name:
                            defined.setdefault(alias, []).append({name})
                    continue
                names, uses = self.entity(source, nodes)
                if names is None or source.keep or not self.remove_unused:
                    pending += uses
                else:
                    for name in names:
                        defined.setdefault(name, []).append(uses)
        while pending:
            name = pending.pop()
            if name not in needed:
                needed.add(name)
                for uses in defined.get(name, []):
                    pending += uses
        return needed

    # ---- writing it ----

    def replaced(self, source, use, needed):
        """The lines that take the place of an import of a written out module."""
        node = use.node
        first, last = source.lines[node.lineno - 1], source.lines[node.end_lineno - 1]
        indent = first[:node.col_offset]
        if indent.strip() or last[node.end_col_offset:].strip()[:1] not in ("", "#"):
            raise InlineError("%s, line %d: an import of a module of the project has to be on lines of its own"
                              % (self.shown(source.path), node.lineno))
        lines = [indent + alias + " = " + name for name, alias in use.names
                 if alias != name and name != "*" and (needed is None or alias in needed)]
        return lines or ([] if use.top else [indent + "pass"])

    def written(self, source, needed, done):
        """The lines of a file with the modules it imports written out before the statements that import them."""
        result = []
        main = source is self.main
        prune = not main and not source.keep and self.remove_unused
        previous = 0
        for nodes, first, last in self.groups(source):
            leading = source.lines[previous:first - 1]
            previous = last
            if not main and any(is_docstring(node) or is_main_guard(node) or is_future(node) for node in nodes):
                continue
            uses = [source.uses[found] for node in nodes for found in ast.walk(node)
                    if found in source.uses and source.uses[found].base and source.uses[found].base not in self.modules]
            if prune and not (len(nodes) == 1 and uses and uses[0].node is nodes[0]):
                names, _ = self.entity(source, nodes)
                if names is not None and not any(name in needed for name in names):
                    continue
            for use in uses:
                for module in use.before + [use.base]:
                    if module not in done and module not in self.modules:
                        done.add(module)
                        result += ["", "# " + self.shown(self.sources[module].path)]
                        result += self.written(self.sources[module], needed, done)
                        result.append("")
            lines = source.lines[first - 1:last]
            # from the last import to the first, so that the lines before one stay where they are
            for use in sorted(uses, key=lambda use: -use.node.lineno):
                start, end = use.node.lineno - first, use.node.end_lineno - first + 1
                lines[start:end] = self.replaced(source, use, needed if prune else None)
            if lines:
                result += leading + lines
        if main:
            result += source.lines[previous:]
        return result

    def loader(self):
        """The lines that make the modules which are put in as modules importable."""
        if not self.modules:
            return []
        lines = LOADER.splitlines() + ["", "", "_chelper_modules({"]
        for name in sorted(self.modules):
            source = self.source(name)
            text = source.text if source.text.endswith("\n") or not source.text else source.text + "\n"
            for quote in ("'''", '"""'):
                if not text:
                    literal = '""'
                    break
                if quote not in text:
                    literal = "r" + quote + "\n" + text + quote
                    break
            else:
                literal = repr(text)
            lines += ("    %r: (%r, %s)," % (name, source.package, literal)).split("\n")
        return lines + ["})", ""]

    def text(self):
        needed = self.reach()
        main = self.main
        # what has to stay first: the comment at the top and the __future__ imports
        head = 0
        for node in main.tree.body:
            if is_docstring(node) and node is main.tree.body[0] or is_future(node):
                head = node.end_lineno
            else:
                break
        body = self.written(main, needed, set())
        futures = {alias.name for node in main.tree.body if is_future(node) for alias in node.names}
        wanted = []
        for module in self.flat:
            for node in self.sources[module].tree.body:
                if is_future(node):
                    wanted += [alias.name for alias in node.names if alias.name not in futures and alias.name not in wanted]
        lines = body[:head]
        if wanted:
            lines.append("from __future__ import " + ", ".join(wanted))
        lines += self.loader() + body[head:]
        # no more than two empty lines in a row, and none at the end
        result = []
        for line in lines:
            if line.strip() or not (len(result) >= 2 and not result[-1].strip() and not result[-2].strip()):
                result.append(line)
        return "\n".join(result).rstrip("\n") + "\n"


LOADER = '''\
def _chelper_modules(sources):
    """The modules of the project this file imports as modules: each is its source, imported from here."""
    import sys
    from importlib.abc import Loader, MetaPathFinder
    from importlib.util import spec_from_loader

    class Modules(MetaPathFinder, Loader):
        def find_spec(self, name, path=None, target=None):
            if name in sources:
                return spec_from_loader(name, self, is_package=sources[name][0])
            return None

        def create_module(self, spec):
            return None

        def exec_module(self, module):
            exec(compile(sources[module.__name__][1], "<" + module.__name__ + ">", "exec"), module.__dict__)

    sys.meta_path.insert(0, Modules())'''


def inlined(main, root=ROOT, remove_unused=True):
    """The file with the modules of the project it imports put in, and how many of them there are."""
    bundle = Bundle(main, root, remove_unused)
    text = bundle.text()
    try:
        compile(text, "the submission", "exec")
    except SyntaxError as error:
        raise InlineError("the submission is not Python any more, line %s: %s. This is a mistake of tools/chelper.py; "
                          "a module with the line '# chelper: keep' is put in as it is" % (error.lineno, error.msg))
    return text, len(bundle.flat) + len(bundle.modules)


# -------------------------------------------------------------------------------------------------
# what can be asked for


def write_submission(settings, task, where=None):
    """Writes the submission of the task, to the file of the project for it or to the one given. Returns
    its text and how many modules were put into it."""
    text, modules = inlined(task.main, settings.root, settings.remove_unused)
    where = where or settings.submission
    where.parent.mkdir(parents=True, exist_ok=True)
    if read_file(where) != text:
        where.write_bytes(text.encode("utf-8"))
    return text, modules


def try_submission(task, text):
    """Runs the submission on the tests of the task, away from the project, the way a judge would. It is
    not about the answers: what is looked for is something the solution needs that the submission
    lacks. A task with an interactor, be it one that runs the solution twice, has its submission run
    against it. Returns what is wrong, if anything."""
    if task.interaction in (Task.CONSOLE, Task.TOOL):
        say("The submission of ", task.name, " is not tried: ", "you are the one who talks to the solution"
            if task.interaction == Task.CONSOLE else "the testing tool of the task is what starts the solution")
        return None
    directory = task.scratch / "submission"
    directory.mkdir(exist_ok=True)
    file = directory / "main.py"
    file.write_bytes(text.encode("utf-8"))
    environment = {key: value for key, value in os.environ.items() if key != "PYTHONPATH"}
    environment["CHELPER_LOCAL"] = "1"
    skipped = names_from("CHELPER_SKIP_TESTS")
    solution = ([sys.executable, str(file)], environment, str(directory))
    # what the submission says as it dies is kept in a file, and so is what it prints: nothing of it is
    # held here, and nothing is waited for once the program has ended, whoever holds on to what
    task.quiet = True

    def last_said():
        """The last line of what the run said to the standard error: of a traceback, what went wrong."""
        try:
            with open(task.scratch / "solution.err", "rb") as errors:
                errors.seek(max(0, os.path.getsize(errors.name) - 65536))
                said = errors.read().decode("utf-8", "replace").strip().splitlines()
        except OSError:
            return ""
        return said[-1] if said else ""

    # nobody watches a trial: every run of it is stopped as that of a task kept as a test is, the ones
    # against an interactor and the ones of the solution itself too, see kill_limit. A solution that never
    # ends would otherwise leave the one who asked for the submission waiting for ever
    watched, task.unwatched = task.unwatched, True
    try:
        for test in task.test_names():
            if test in skipped:
                continue
            input, answer = task.input_file(test), task.answer_file(test)
            # run as every run of a test is: its memory is looked at, and it is stopped with what it is
            # stopped with there
            if task.interaction != Task.CLASSIC:
                verdict = run_dialogue(task, input, answer, task.scratch / "submission.out", solution)
            else:
                verdict = run_classic(task, input, answer, task.scratch / "submission.out", solution, checked=False)
            if verdict.stopped:
                # for the time it took, the memory it held or what it printed: nothing is known of what
                # it would have done, which is said, and is not held against the submission. A solution
                # that is slow here is slow, not short of something
                say(RED, "The submission of ", task.name, " was not tried to the end on test ", test, ": ", verdict,
                    DEF)
                continue
            if verdict.kind != Verdict.RUNTIME_ERROR:
                continue
            said = last_said()
            # the solution itself may die the same way
            if task.interaction != Task.CLASSIC:
                original = run_dialogue(task, input, answer, task.scratch / "original.out")
            else:
                original = run_classic(task, input, answer, task.scratch / "original.out", checked=False)
            if original.kind != Verdict.RUNTIME_ERROR or original.stopped:
                if task.interaction != Task.CLASSIC:
                    return "on test %s it fails where the solution itself does not: %s" % (
                        test, verdict.message + (", " + said if said else ""))
                return "on test %s it fails where the solution itself does not: %s" % (test, said or verdict.message)
        return None
    finally:
        task.unwatched = watched


def find_task(settings, name):
    directory = Path(name) if os.sep in name or "/" in name else settings.tasks / name
    if not (directory / "main.py").is_file():
        sys.exit("There is no task %s: no %s" % (name, directory / "main.py"))
    return Task(settings, directory)


def action_run(settings, name):
    task = find_task(settings, name)
    try:
        made = True
        try:
            write_submission(settings, task)
        except InlineError as error:
            made = False
            say(RED, "The submission could not be written: ", error, DEF)
        return run_tests(task) and made
    finally:
        task.close()


# What the name of the file a debugged run leaves at its end has after the name of the file it read.
ENDED = ".ended"


def action_debug(settings, name, test, given=None):
    """The solution run as the program itself, in this process and not in one of its own, so that a
    debugger that was started on this tool is in it. It reads the test, if one is named; or the file
    that is given in its place: what a run of the solution was sent, see CHELPER_RUN_INPUTS."""
    task = find_task(settings, name)
    task.close()
    import runpy
    os.environ["CHELPER_LOCAL"] = "1"
    sys.path.insert(0, str(settings.root))
    sys.path.insert(0, str(task.directory))
    sys.argv = [str(task.main)]
    # (read as the input of a run is: in the encoding the standard input has here)
    # and with the ends of lines left as they are, where the standard input leaves them
    reading = {"encoding": getattr(sys.stdin, "encoding", None) or "utf-8", "errors": getattr(sys.stdin, "errors", None) or "strict",
               "newline": None if os.name == "nt" else "\n"}
    if given is not None:
        sys.stdin = open(given, "r", **reading)
    elif test is not None:
        sys.stdin = open(task.tests / (test + settings.input_extension), "r", **reading)
    if given is not None or test is not None:
        # a solution that reads the input by its number, and not through sys.stdin, reads the same
        try:
            os.dup2(sys.stdin.fileno(), 0)
        except (OSError, ValueError):
            pass
    # A run that was given what it reads says that it came to its end, with a file by that one: a debugger
    # that is told to stop it may end this process with 0 as well, and the run after it is not for it then.
    # (named from here: the solution may go to another directory)
    ended = None if given is None else os.path.abspath(str(given)) + ENDED

    # The solution has come to its end when all of it has: the threads it started, which the interpreter
    # waits for as it ends, and what it left to be done at the end. The file is written after all that,
    # by what was asked for first of all that is done at the end, and so is done last. (A run that ends
    # without the interpreter ending as it does, by os._exit, is taken for one that was stopped.)
    came = []

    def mark():
        if came:
            try:
                open(ended, "w").close()
            except OSError:
                pass

    if ended:
        try:
            os.remove(ended)
        except OSError:
            pass
        import atexit
        atexit.register(mark)
    try:
        runpy.run_path(str(task.main), run_name="__main__")
    except SystemExit as exit:
        if exit.code in (None, 0):
            came.append(True)
        raise
    came.append(True)
    return True


def typed(settings, directory):
    """Whether the solution of the task in the directory is talked to from the console. A task.json that
    says nothing is said to here, once, for the `tests` action."""
    task = Task(settings, directory)
    task.close()
    task.say_undescribed()
    return task.interaction == Task.CONSOLE


SKIPPED = "the solution is talked to in the console, and nobody types here"


def action_check(settings, directory):
    """The tests of a task wherever it is, with no submission written: what a task kept as a test is run by.
    Nothing is typed to such a task: one that is talked to from the console is skipped, and that is said."""
    task = Task(settings, directory)
    task.kept = True
    try:
        if task.interaction == Task.CONSOLE:
            say(BLUE, "skipped", DEF, " ", task.name, ": ", SKIPPED)
            return True
        return run_tests(task)
    finally:
        task.close()


def action_submission(settings, name):
    task = find_task(settings, name)
    try:
        try:
            # CHELPER_SUBMISSION: a file to write this submission to as well as to the one of the project,
            # which every task writes and so may be another task's by the time it is read; a path that is
            # not absolute is from the root of the project
            where = settings.root / os.environ["CHELPER_SUBMISSION"] if os.environ.get("CHELPER_SUBMISSION") else None
            # the file of the project is written as ever: it is what one looks at
            text, modules = write_submission(settings, task)
            if where is not None:
                where.parent.mkdir(parents=True, exist_ok=True)
                where.write_bytes(text.encode("utf-8"))
        except InlineError as error:
            say(RED, "The submission of ", task.name, " could not be written: ", error, DEF)
            return False
        problem = try_submission(task, text) if modules else None
        if problem:
            say(RED, "The submission of ", task.name, " does not work: ", problem, DEF)
            say("If something that was left out of it is needed after all, the module it is in takes the line "
                "# chelper: keep")
            return False
        say("The submission of ", task.name, " is in ", where or settings.submission)
        return True
    finally:
        task.close()


def action_tests(settings):
    if settings.kept_tests is None:
        sys.exit("The project keeps no tasks as tests: enableUnitTests and testDirectory of chelper.properties say where")
    # a kept task is a directory with a task.json, and nothing else is: one whose solution is gone is said
    # to be skipped, and a directory with a main.py and no task.json is not a task
    tasks = sorted(directory for directory in settings.kept_tests.iterdir()
                   if (directory / "task.json").is_file()) \
        if settings.kept_tests.is_dir() else []
    failed = []
    skipped = []
    environment = {key: value for key, value in os.environ.items() if not key.startswith("CHELPER_")}
    # what was said here of a task.json is not said again by the run of the task
    environment["CHELPER_KEPT"] = "1"
    for directory in tasks:
        why = None
        if not (directory / "main.py").is_file():
            why = "it has a task.json, but there is no main.py"
        elif typed(settings, directory):
            why = SKIPPED
        if why:
            # not run, and not counted as one that passed
            skipped.append(directory.name)
            say(BLUE, "skipped", DEF, " ", directory.name, ": ", why)
            continue
        started = time.monotonic()
        result = launch([sys.executable, str(Path(__file__).resolve()), "check", str(directory)],
                        stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=environment)
        # told to stop, this tool tells it to: it has programs of its own to stop
        result.passes_on = True
        printed = result.communicate()[0]
        took = seconds(int((time.monotonic() - started) * 1000))
        if result.returncode == 0:
            say(GREEN, "passed", DEF, "  ", directory.name, "  ", took, "s")
        else:
            failed.append(directory.name)
            say(RED, "FAILED", DEF, "  ", directory.name, "  ", took, "s")
            say(printed.decode("utf-8", "replace").rstrip("\n"))
    ran = len(tasks) - len(skipped)
    left_out = (", %d skipped: %s" % (len(skipped), ", ".join(skipped))) if skipped else ""
    if failed:
        say(RED, len(failed), "/", ran, DEF, " tasks failed: ", ", ".join(failed), left_out)
    else:
        say("All ", GREEN, ran, DEF, " tasks passed", left_out)
    return not failed


def main(arguments):
    if len(arguments) == 3 and arguments[0] == "serve" and arguments[1] in ("stress", "solution", "brute", "checker"):
        # before anything else: the program it runs finds everything as its own Python would have it
        serve(arguments[1], arguments[2])
    for stream in (sys.stdout, sys.stderr):
        try:
            # and lines that end the same way on every system
            stream.reconfigure(encoding="utf-8", errors="replace", newline="\n")
        except (AttributeError, ValueError):
            pass
    settings = Settings()
    action = arguments[0] if arguments else ""
    if action != "debug":
        # there the solution is this process, and a debugger has it
        stop_when_told()
    if action == "run" and len(arguments) == 2:
        return action_run(settings, arguments[1])
    if action == "check" and len(arguments) == 2:
        return action_check(settings, arguments[1])
    if action == "submission" and len(arguments) == 2:
        return action_submission(settings, arguments[1])
    if action == "debug" and len(arguments) in (2, 3, 4):
        return action_debug(settings, arguments[1], arguments[2] if len(arguments) >= 3 else None,
                            arguments[3] if len(arguments) == 4 else None)
    if action == "tests" and len(arguments) == 1:
        return action_tests(settings)
    if action == "inline" and len(arguments) == 2:
        try:
            sys.stdout.write(inlined(arguments[1], settings.root, settings.remove_unused)[0])
        except InlineError as error:
            sys.exit(str(error))
        return True
    sys.exit("usage:\n" + __doc__.split("\n\n")[1])


if __name__ == "__main__":
    passed = main(sys.argv[1:])
    if Console.lines is not None:
        # A thread is still reading what is typed, and holds the standard input while it waits: an
        # interpreter that ends the usual way wants that input closed first, and some versions of Python
        # give up with a fatal error when they cannot have it. So this ends without that.
        sys.stdout.flush()
        sys.stderr.flush()
        os._exit(0 if passed else 1)
    sys.exit(0 if passed else 1)
