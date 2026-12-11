#!/usr/bin/env python3
"""The tool of a project of competitive programming tasks in Python: it runs the solution of a task
on its tests, the way a judge does, and writes the single file to submit. The IDE starts it, and so
can you:

    python tools/chelper.py run <task>          write the submission of the task, run its tests
    python tools/chelper.py submission <task>   write the submission and try it, to see that it runs
    python tools/chelper.py tests               run the tasks that are kept as tests of the library
    python tools/chelper.py inline <file>       print a file with what it imports put in
    python tools/chelper.py debug <task> [test] run the solution in this process, reading that test:
                                                what the debugger of an IDE is started on

A task is a directory of the tasks directory with a main.py, the solution, and its optional parts
next to it, each a program of its own: checker.py, interactor.py, stress.py and extra_tests.py
(they print tests) and brute.py (a slow solution that is right). The tests are tests/<name>.in with
the answer in tests/<name>.ans if it is known; what the solution printed is left in
tests/<name>.out. The programs are run by the Python this tool is run by, with the project on
their path and CHELPER_LOCAL in their environment, which is how a solution knows it is not on the
judge.

The submission is the solution with the modules of the project it imports put into it, see "the
submission" below. Where things are is what chelper.properties of the project says.

What the IDE asks for comes through the environment:
    CHELPER_TEAMCITY    tests are also reported as TeamCity service messages (a test tree)
    CHELPER_TESTS       the names of the tests to run, comma separated; all without it
    CHELPER_SKIP_TESTS  the names of the tests that are switched off
    CHELPER_STRESS      generate tests until one fails, and keep that one as a test

It needs Python 3.8 or later, and nothing but the standard library. This file belongs to the
project: change it as you like.
"""
from __future__ import annotations

import ast
import builtins
import json
import os
import queue
import re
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
        text = path.read_text(encoding="utf-8")
    except OSError:
        return result
    for line in text.splitlines():
        line = line.strip()
        if not line or line[0] in "#!":
            continue
        match = re.match(r"([^=:]*?)\s*[=:]\s*(.*)", line)
        if match:
            # the file escapes a few characters with a backslash
            result[match.group(1)] = re.sub(r"\\(.)", r"\1", match.group(2)).strip()
    return result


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
    try:
        return Path(path).read_bytes().decode("utf-8", "replace")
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

    def __init__(self, kind=OK, message="", milliseconds=0):
        self.kind = kind
        self.message = message
        self.milliseconds = milliseconds

    def __str__(self):
        return self.kind + (" (" + self.message + ")" if self.message else "")


def description(code):
    """How a program ended, if not well."""
    if code == 0:
        return ""
    if code < 0:
        try:
            return "killed by " + signal.Signals(-code).name
        except ValueError:
            return "killed by signal %d" % -code
    return "exit code " + (hex(code) if code > 0xFFFF else str(code))


class Task:
    PARTS = ("checker", "interactor", "stress", "extra_tests", "brute")

    def __init__(self, settings, directory):
        self.settings = settings
        self.directory = Path(directory).resolve()
        self.name = self.directory.name
        self.tests = self.directory / "tests"
        self.main = self.directory / "main.py"
        self.time_limit = 2000
        self.interactive = False
        try:
            described = json.loads((self.directory / "task.json").read_text(encoding="utf-8"))
            self.time_limit = max(1, int(float(described.get("timeLimit", 2000))))
            self.interactive = described.get("interactive") is True
        except (OSError, ValueError, TypeError, AttributeError):
            pass
        for part in Task.PARTS:
            file = self.directory / (part + ".py")
            setattr(self, part, file if file.is_file() else None)
        self.scratch = Path(tempfile.mkdtemp(prefix="chelper_" + self.name + "_"))
        # what is not shown of what the solution says on the way: set while generated tests are run
        self.quiet = False
        self.environment = dict(os.environ)
        path = [str(settings.root)] + ([os.environ["PYTHONPATH"]] if os.environ.get("PYTHONPATH") else [])
        self.environment["PYTHONPATH"] = os.pathsep.join(path)
        self.environment["CHELPER_LOCAL"] = "1"

    def close(self):
        shutil.rmtree(self.scratch, ignore_errors=True)

    def kill_limit(self):
        """A solution that runs longer than this is stopped."""
        return max(2 * self.time_limit, self.time_limit + 2000)

    def input_file(self, test):
        return self.tests / (test + self.settings.input_extension)

    def answer_file(self, test):
        return self.tests / (test + self.settings.answer_extension)

    def output_file(self, test):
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
        return subprocess.Popen(command, stdin=stdin, stdout=stdout, stderr=stderr, env=self.environment, bufsize=0)

    def solution_errors(self):
        """Where what the solution says to you goes: to the console, or to a file while that is not shown."""
        return open(self.scratch / "solution.err", "wb") if self.quiet else None


def finish(process, limit):
    """Waits for a program for so many milliseconds, and stops it then. Returns whether it ended itself."""
    try:
        process.wait(None if limit is None else limit / 1000.0)
        return True
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait()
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


def run_classic(task, input, answer, output, program=None):
    """Runs the solution on a test that is a file, its output going to a file."""
    errors = task.solution_errors()
    try:
        with open(input, "rb") as stdin, open(output, "wb") as stdout:
            started = time.monotonic()
            solution = task.start(task.command(program or task.main), stdin=stdin, stdout=stdout, stderr=errors)
            finished = finish(solution, task.kill_limit())
            elapsed = int((time.monotonic() - started) * 1000)
    finally:
        if errors:
            errors.close()
    if not finished:
        return Verdict(Verdict.TIME_LIMIT, "stopped after " + seconds(elapsed) + "s", elapsed)
    if solution.returncode != 0:
        return Verdict(Verdict.RUNTIME_ERROR, description(solution.returncode), elapsed)
    if elapsed > task.time_limit:
        return Verdict(Verdict.TIME_LIMIT, "", elapsed)
    verdict = check(task, input, answer, output)
    verdict.milliseconds = elapsed
    return verdict


# -------------------------------------------------------------------------------------------------
# interaction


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


def pump(source, target, mark, quiet):
    """Copies what comes from one program to another, showing it; closes the other's input at the end."""
    echo = Echo(mark, quiet)
    while True:
        try:
            data = os.read(source.fileno(), 4096)
        except OSError:
            break
        if not data:
            break
        echo.add(data)
        if target is not None:
            try:
                target.write(data)
            except OSError:
                break
    echo.finish()
    if target is not None:
        try:
            target.close()
        except OSError:
            pass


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


def run_interactive(task, input, answer):
    """Runs the solution against the interactor of the task; with none, against what is typed in the console."""
    errors = task.solution_errors()
    started = time.monotonic()

    def elapsed():
        return int((time.monotonic() - started) * 1000)

    try:
        solution = task.start(task.command(task.main), stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=errors)
        if not task.interactor:
            say(BLUE, "The task has no interactor: type what the solution is to read; @@@ ends it", DEF)
            shown = threading.Thread(target=pump, args=(solution.stdout, None, "> ", task.quiet))
            shown.start()
            while solution.poll() is None:
                line = Console.line(0.02)
                if line is None:
                    break
                if not line:
                    continue
                line = line.rstrip("\r\n ")
                if line == "@@@":
                    break
                try:
                    solution.stdin.write((line + "\n").encode("utf-8"))
                except OSError:
                    break
            try:
                solution.stdin.close()
            except OSError:
                pass
            finish(solution, 2000)
            shown.join()
            return Verdict(milliseconds=elapsed())
        # as testlib has it: the test, a file for what the interactor wants to keep, the answer
        interactor_errors = open(task.scratch / "interactor.err", "wb") if task.quiet else None
        try:
            interactor = task.start(
                task.command(task.interactor, input, task.scratch / "interactor.out", answer_given(task, answer)),
                stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=interactor_errors)
        finally:
            if interactor_errors:
                interactor_errors.close()
        pumps = [threading.Thread(target=pump, args=(solution.stdout, interactor.stdin, "> ", task.quiet)),
                 threading.Thread(target=pump, args=(interactor.stdout, solution.stdin, "< ", task.quiet))]
        for thread in pumps:
            thread.start()
        in_time = True
        while solution.poll() is None or interactor.poll() is None:
            if elapsed() > task.kill_limit():
                in_time = False
                solution.kill()
                interactor.kill()
                break
            time.sleep(0.001)
        solution.wait()
        interactor.wait()
        for thread in pumps:
            thread.join()
    finally:
        if errors:
            errors.close()
    verdict = Verdict(milliseconds=elapsed())
    if not in_time:
        verdict.kind, verdict.message = Verdict.TIME_LIMIT, "stopped after " + seconds(verdict.milliseconds) + "s"
    elif interactor.returncode != 0:
        # the interactor knows best: a solution it has stopped talking to may well have crashed after
        verdict.kind, verdict.message = Verdict.WRONG_ANSWER, "interactor: " + description(interactor.returncode)
    elif solution.returncode != 0:
        verdict.kind, verdict.message = Verdict.RUNTIME_ERROR, description(solution.returncode)
    elif verdict.milliseconds > task.time_limit:
        verdict.kind = Verdict.TIME_LIMIT
    return verdict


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
    skipped = names_from("CHELPER_SKIP_TESTS")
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
        printed = None
        if task.interactive:
            say(BLUE, "Interacting", DEF)
            verdict = run_interactive(task, input, answer)
        else:
            verdict = run_classic(task, input, answer, output)
            printed = read_file(output)
        print_verdict(task, verdict, printed)
        max_time = max(max_time, verdict.milliseconds)
        failed += verdict.kind != Verdict.OK
        report(ide_name, verdict, expected, printed)
    print_total(total, failed, max_time)
    ide_message("testSuiteFinished", name=test_set)
    return failed == 0


def produce(task, command, input, output, limit):
    """Runs a program of the task that prints to a file; says how it failed, if it did."""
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


def run_stress(task):
    """Generated tests, until one fails: that one is kept as a test of the task. Returns False then."""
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
    if task.interactive and not task.interactor:
        return fail("An interactive task needs an interactor to be stress tested")
    input, answer, output = task.scratch / "stress.in", task.scratch / "stress.ans", task.scratch / "stress.out"
    task.quiet = True
    started = reported = time.monotonic()
    number = 0
    while True:
        number += 1
        if answer.exists():
            answer.unlink()
        problem = produce(task, task.command(task.stress, number), None, input, 60000)
        if problem:
            return fail("The generator failed on test %d: %s" % (number, problem))
        if task.brute:
            problem = produce(task, task.command(task.brute), input, answer, 600000)
            if problem:
                return fail("brute.py failed on test %d: %s" % (number, problem))
        verdict = run_interactive(task, input, answer) if task.interactive else run_classic(task, input, answer, output)
        if verdict.kind != Verdict.OK:
            # kept as a test of the task: _1, _2, ...
            taken = task.test_names()
            free = 1
            while "_%d" % free in taken:
                free += 1
            kept = "_%d" % free
            task.tests.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(input, task.input_file(kept))
            if answer.exists():
                shutil.copyfile(answer, task.answer_file(kept))
            print_test(str(number), read_file(input), read_file(answer))
            print_verdict(task, verdict, None if task.interactive else read_file(output))
            return fail("Generated test %d failed and is now test %s: %s" % (number, kept, verdict))
        now = time.monotonic()
        if now - reported >= 1:
            reported = now
            say(number, " tests passed in ", int(now - started), " s.")


def run_extra(task):
    """The tests the extra_tests part of the task prints, each run once. Returns whether all passed."""
    test_set = "Extra tests"
    say(LINE, "\n", BLUE, "Test set: ", test_set, DEF)
    ide_message("testSuiteStarted", name=test_set)

    def broken(problem):
        # a test that cannot be made is a failed test, so that it is seen
        ide_message("testStarted", name=test_set)
        ide_message("testFailed", name=test_set, message=problem)
        ide_message("testFinished", name=test_set)
        say(RED, problem, DEF)
        ide_message("testSuiteFinished", name=test_set)
        return False

    if task.interactive and not task.interactor:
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
    for number in range(1, count + 1):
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
        ide_message("testStarted", name=ide_name)
        expected = read_file(answer)
        print_test("extra %d" % number, read_file(input), expected)
        printed = None
        if problem:
            verdict = Verdict(Verdict.RUNTIME_ERROR, problem)
        elif task.interactive:
            # what a generated test says on the way is not shown: there may be a lot of it
            was_quiet, task.quiet = task.quiet, True
            verdict = run_interactive(task, input, answer)
            task.quiet = was_quiet
        else:
            verdict = run_classic(task, input, answer, output)
            printed = read_file(output)
        print_verdict(task, verdict, printed)
        max_time = max(max_time, verdict.milliseconds)
        failed += verdict.kind != Verdict.OK
        report(ide_name, verdict, expected, printed, limit=True)
    print_total(total, failed, max_time)
    ide_message("testSuiteFinished", name=test_set)
    return failed == 0


def run_tests(task):
    """What a run of the task is: a stress run if that is asked for, otherwise its tests."""
    if "CHELPER_STRESS" in os.environ:
        return run_stress(task)
    passed = run_stored(task)
    # the generated tests are not among the ones that can be chosen: they are run with all of them
    if "CHELPER_TESTS" not in os.environ and task.extra_tests:
        passed = run_extra(task) and passed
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


def write_submission(settings, task):
    """Writes the submission of the task. Returns its text and how many modules were put into it."""
    text, modules = inlined(task.main, settings.root, settings.remove_unused)
    settings.submission.parent.mkdir(parents=True, exist_ok=True)
    if read_file(settings.submission) != text:
        settings.submission.write_bytes(text.encode("utf-8"))
    return text, modules


def try_submission(task, text):
    """Runs the submission on the tests of the task, away from the project, the way a judge would. It is
    not about the answers: what is looked for is something the solution needs that the submission
    lacks. Returns what is wrong, if anything."""
    if task.interactive:
        return None
    directory = task.scratch / "submission"
    directory.mkdir(exist_ok=True)
    file = directory / "main.py"
    file.write_bytes(text.encode("utf-8"))
    environment = {key: value for key, value in os.environ.items() if key != "PYTHONPATH"}
    environment["CHELPER_LOCAL"] = "1"
    skipped = names_from("CHELPER_SKIP_TESTS")
    for test in task.test_names():
        if test in skipped:
            continue
        with open(task.input_file(test), "rb") as stdin:
            process = subprocess.Popen([sys.executable, str(file)], stdin=stdin, stdout=subprocess.DEVNULL,
                                       stderr=subprocess.PIPE, env=environment, cwd=str(directory))
            try:
                _, errors = process.communicate(timeout=task.kill_limit() / 1000.0)
            except subprocess.TimeoutExpired:
                process.kill()
                process.communicate()
                continue
        said = errors.decode("utf-8", "replace").strip().splitlines()
        if process.returncode == 0:
            continue
        # the solution itself may die the same way
        task.quiet = True
        verdict = run_classic(task, task.input_file(test), task.answer_file(test), task.scratch / "original.out")
        if verdict.kind != Verdict.RUNTIME_ERROR:
            return "on test %s it fails where the solution itself does not: %s" % (
                test, said[-1] if said else description(process.returncode))
    return None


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


def action_debug(settings, name, test):
    """The solution run as the program itself, in this process and not in one of its own, so that a
    debugger that was started on this tool is in it. It reads the test, if one is named."""
    task = find_task(settings, name)
    task.close()
    import runpy
    os.environ["CHELPER_LOCAL"] = "1"
    sys.path.insert(0, str(settings.root))
    sys.path.insert(0, str(task.directory))
    sys.argv = [str(task.main)]
    if test is not None:
        sys.stdin = open(task.tests / (test + settings.input_extension), "r", encoding="utf-8")
    runpy.run_path(str(task.main), run_name="__main__")
    return True


def action_check(settings, directory):
    """The tests of a task wherever it is, with no submission written: what a task kept as a test is run by."""
    task = Task(settings, directory)
    try:
        return run_tests(task)
    finally:
        task.close()


def action_submission(settings, name):
    task = find_task(settings, name)
    try:
        try:
            text, modules = write_submission(settings, task)
        except InlineError as error:
            say(RED, "The submission of ", task.name, " could not be written: ", error, DEF)
            return False
        problem = try_submission(task, text) if modules else None
        if problem:
            say(RED, "The submission of ", task.name, " does not work: ", problem, DEF)
            say("If something that was left out of it is needed after all, the module it is in takes the line "
                "# chelper: keep")
            return False
        say("The submission of ", task.name, " is in ", settings.submission)
        return True
    finally:
        task.close()


def action_tests(settings):
    if settings.kept_tests is None:
        sys.exit("The project keeps no tasks as tests: enableUnitTests and testDirectory of chelper.properties say where")
    tasks = sorted(directory for directory in settings.kept_tests.iterdir() if (directory / "main.py").is_file()) \
        if settings.kept_tests.is_dir() else []
    failed = []
    environment = {key: value for key, value in os.environ.items() if not key.startswith("CHELPER_")}
    for directory in tasks:
        started = time.monotonic()
        result = subprocess.run([sys.executable, str(Path(__file__).resolve()), "check", str(directory)],
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=environment)
        took = seconds(int((time.monotonic() - started) * 1000))
        if result.returncode == 0:
            say(GREEN, "passed", DEF, "  ", directory.name, "  ", took, "s")
        else:
            failed.append(directory.name)
            say(RED, "FAILED", DEF, "  ", directory.name, "  ", took, "s")
            say(result.stdout.decode("utf-8", "replace").rstrip("\n"))
    if failed:
        say(RED, len(failed), "/", len(tasks), DEF, " tasks failed: ", ", ".join(failed))
    else:
        say("All ", GREEN, len(tasks), DEF, " tasks passed")
    return not failed


def main(arguments):
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except (AttributeError, ValueError):
            pass
    settings = Settings()
    action = arguments[0] if arguments else ""
    if action == "run" and len(arguments) == 2:
        return action_run(settings, arguments[1])
    if action == "check" and len(arguments) == 2:
        return action_check(settings, arguments[1])
    if action == "submission" and len(arguments) == 2:
        return action_submission(settings, arguments[1])
    if action == "debug" and len(arguments) in (2, 3):
        return action_debug(settings, arguments[1], arguments[2] if len(arguments) == 3 else None)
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
    sys.exit(0 if main(sys.argv[1:]) else 1)
