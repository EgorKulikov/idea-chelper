# End-to-end scenario

`scenario.json` describes one walk through the life of a task, once, for every language of a
"tools in the project" workspace (Rust, C++, Python). Every front-end runs the same walk with its own
code, so that the plugin and the Visual Studio Code extension cannot drift apart:

1. **set up** an empty directory as a project of the language: the files of `setup` are there;
2. **create** the task from `task`, as it comes from Competitive Companion: `main` is there, with no `$` left;
3. write the files of `library`, add the texts of `append`, apply `edits` to `main` (each `find` is there once);
4. **run**: every test passes, and `tests`/`1.out` is `output`;
5. **submission**: the file `submission` has every text of `submissionHas` and none of `submissionLacks`;
   built and run by itself (`standalone`, `{source}` and `{exe}` filled in) on the first test it prints `output`
   (to the standard output; the standard error is not looked at);
6. **wrong answer**: with `wrong.answer` as `1.ans` the run fails, on test `wrong.test`; it ends with an error
   (an exit status that is not 0) if `failedRunEndsWithError` says so, as it does for every language now,
   and with 0 if not. The answer is put back;
7. **stress**: with `stressFiles` written, the stress run fails: it says `stress.says`, ends as a failed run
   does, and keeps the test as `_1.in` / `_1.ans` of `stress`; those and the stress files are removed again;
8. **archive** the task with its solution: `taskDirectory` is gone and a file named `archived` is in the archive
   (the solution; what else the task has is in the directory `<task>/` next to it, under its path in the task);
9. **restore** it from that file: the task is back, and a run passes.

## Interactions

`interactions` of the same file is a second walk, in a project of its own: tasks that are interacted with in
every way there is (see `INTERACTION.md` for what the testers do), each set up the way New Task and Edit Task
set it up and run by the tester of the language. The tasks are made from `interactions.task`, and every one
gets the same solution, `languages.<language>.edits` applied to its `main`: it reads a word and a number, and
prints the number doubled if the word is `first`, and the number plus one otherwise. Some inputs make it
do something else, for the cases that are about that: given `first` and 77 it never ends; given `first` and
66 it crashes (`abort()` in C++, `os.abort()` in Python, a panic in Rust); given another word and 90 (what a
first run prints of 45) it ends with the exit code 3; given another word and 1 it reads one number more and
prints that plus 100 (a second run that was given the number of test cases, 1, before what the first run
printed); given `echo` and a number it reads that many numbers and answers each, at once, with the number
plus one. In the paths of this section `{task}` is the directory of the task the case is about.

The `cases` are walked in order. For each:

1. with `create`, a task is created from `task` with that `name` and `interactive`, together with the
   `interaction` (`NONE`, `CONSOLE`, `RUN_TWICE`, `CUSTOM`, `EXTERNAL`) and its `command`, as New Task does: it is the
   directory `create.directory`, nothing could not be done, and the solution is written. Without `create` the
   case is about the task of the case before it, and an `interaction` it names is set on that task, as Edit
   Task does: nothing could not be done either;
2. the task then says that it is interacted with that way, with that command;
3. `timeLimit` is made the time limit of the task, in milliseconds, and every part of `parts` is created from
   its template, both as Edit Task does it; with `is`, the task then says that it is interacted with that way
   (a part that was added changes it);
4. `input` is written as test 1 and `answer` as its answer; the text of `part.<language>` is written over the
   file of the part, which is there by then; with `partEdits.<language>` (`file`, `find`, `replace`) the part is
   kept as its template gave it but for the one place where `find` is, which is there once and becomes
   `replace`; the `files` are written into the directory of the task; `stale`
   is written as `1.out` of the tests of the task, the output an earlier run left. Nothing else is done about
   `1.out` before the run: taking it away is the tester's. With `outDirectory`, `1.out` is made a directory
   with a file in it, which can be neither written nor taken away, and is removed again after the run;
5. the task is run, with `typed` (nothing, if there is none) as its standard input, which then ends: with
   `passes` the run ends with 0 and test 1 is finished and not failed, without it test 1 is failed and the
   run ends as a failed run of the language does (`failedRunEndsWithError` of the first walk); either way
   what is printed has every text of `has` and none of `lacks` (the reasons are the ones `INTERACTION.md`
   lists under "The words"), and every text of `hasOn.<language>`, for what the languages or the systems say
   differently: a list, or `{"posix": [...], "windows": [...]}` with the list of the system the walk runs on;
6. with `out`, that is `1.out` of the tests of the task; with an `out` that is `null`, there is no `1.out`;
7. with `gone`, the file of that name in the directory of the task has the id of a process, which is not
   running any more (it is looked for for five seconds); with `seconds`, the run, the build of the task
   included, took no longer than that;
8. with `runs`, a debug run of the task is what the runs of its solution read: the tester, asked to leave
   what every run was sent (`CHELPER_RUN_INPUTS`), leaves these texts, one for a run; the walk of the
   extension also debugs the task where it has the debugger of the language: a first run that is stopped
   where it starts is followed by no second one, nor is one of a Debug that another Debug of the task took
   the place of while it was held, which debugs both of its own runs meanwhile, and one that is let go is, every session having been
   given the file of its own run for its input and ending with 0; what an earlier Debug left is gone.

What a case sets stays for the cases after it that are about the same task: its test, its time limit, its
files. `kept` makes the run one of a task that is kept as a test (`CHELPER_KEPT`), which with stress runs is the
kind of run that is stopped for its time: the walk of the extension leaves such a case out. `memoryLimit` is the memory a solution may use in the project while the case is walked, megabytes (the
cases without it have what a new project has), and `stress` makes the run a stress run. `slow` marks a case that waits a limit out, for a walk that wants to leave such out (the walks of
the plugin leave none out); `jvm` marks a case that the tester of Java and Kotlin tasks takes too, see below.

The keys of a case are the ones named here: `name`, `create`, `interaction`, `command`, `timeLimit`, `parts`,
`is`, `input`, `answer`, `part`, `partEdits`, `files`, `stale`, `outDirectory`, `typed`, `passes`, `has`,
`hasOn`, `jvmHas`, `lacks`, `out`, `gone`, `seconds`, `needs`, `slow`, `jvm`, `kept`, `memoryLimit`, `stress`, `runs` (what Debug has every run of the solution
read, in the order of the runs). A walk fails on a case with any
other key: a key it does not know is a step it would not take or a text it would not look for.

A case that `needs` a program that is not there (`<program> --version` does not run) is passed over, and
so are the cases after it that are about the task it was to create. `python3`, as a need and as the first
word of a command, stands for the Python of the machine: `python` on Windows.

What the cases are: a solution that is run twice with the part as its template gives it, the same with a
wrong answer stored, with a second run that ends with an error (a Runtime Error that names run 2), with a first
run that takes three seconds against a time limit of 100 ms (a Time Limit that names run 1 and is not
"stopped after": a run somebody watches is let run to its end), with one that never ends in a run as of a
task kept as a test (`kept`: there it is stopped, half a second being the limit), and with one that takes
300 MB where the project lets a solution have 100 (`memoryLimit`: a Runtime Error that says so), none of
which leaves an output; an interactor part that has the solution started again with `##chelper next`, and the same
task given the part of two runs as well, which is then the one that is used (a line that starts "The task
has" says that the other is not: the testers word the rest of it differently); an interactor that asks for the
next run when its input was ended already; an external interactor whose command has a quote that is not
closed, one that cannot be started, and one that rejects with a reason; a testing tool that runs the solution
itself and one that fails, neither of which leaves an output. Then the rest of "The words": an external
interactor that accepts, also with its test named as `{in""put}`; one that rejects and says nothing, with 7
and with 127, which is not "could not be started"; one whose reason is cut to 2000 characters; a line
`##chelper next ` with a space at its end, which is data; an interactor that does not end after the solution
has (half a second and two seconds more); one that rejects a solution that then never ends, whose Wrong
Answer is the verdict; one that leaves a program behind that holds what it printed to, which is gone when
the test has its verdict (not a case of the JVM tester: it has no process groups and stops what it has seen
the program start, which a program that is left behind at once may not be; `TesterTest` has a case of its
own with one that is seen); a testing tool that rejects and prints nothing, and one that does not end and is
stopped (the time limit is 100 ms, so after about eleven seconds); a testing tool that cannot be started; a
solution that crashes while an external interactor talks to it, which then rejects for having been told
nothing: the Runtime Error of the solution is the verdict, in the words the language and the system have
for the crash. A classic task whose `1.out` cannot be written, and then can; and a task that is talked to
in the console, run with what is `typed` and then the end of its input: a solution that ends well, one
that ends with the exit code 3, one that takes 300 MB where 100 are let, and one that takes three seconds after its input
ended, which is waited for. Then a classic task whose solution crashes; the same four of time and memory
as for run twice, and the memory one again with no limit set (`memoryLimit` 0), which then only has the
wrong answer; a stress run (`stress`) whose generated test the solution does not end on, which is stopped
and kept as `_1`; one with a checker part that accepts an output that is not the answer token by token,
and rejects, with a reason of its own, one that is; a run twice task whose part has the constant for the
number of test cases switched on and whose test starts with a line `first`; and an interactor part that
exchanges 5000 lines with the solution, one at a time, within a time limit of ten seconds: it is about the tester not stalling
between the two, not about how fast a machine is.

The interactor that asks for the next run too late has a second to spare on either side: the time limit
is four seconds, so the end of its input comes four seconds after the run ended and it is given up on two
seconds after that; it asks after five.

### The tasks kept as tests

`interactions.kept` ends the walk: the project is told to keep tasks as tests in
`languages.<language>.testDirectory` (`enableUnitTests`, `testDirectory`); the task `disabled.task` is given
one test more, `disabled.test`, with `disabled.input` and an answer that is wrong, `disabled.answer`, switched
off as Edit Tests does it (`disabledTests` of its `task.json`); every task of `tasks`, which the
cases made, is archived with its tests, and `languages.<language>.command` is run in the root of the
project: a kept task is not run on a test it has switched off. It ends with 0, and what it prints, colours apart, has every text of
`languages.<language>.has`: the line of the task that is talked to in the console and is skipped, in the
words every tester has, and the summary, which counts and names it. For C++ the tests are run by ctest,
which shows what a test printed only if it failed: there it is ctest's list of the tests that did not run.
Then `stuck`: the kept task `stuck.task` gets `stuck.input` as its first test, on which its solution does not
end, and `stuck.timeLimit`; the same command, with nothing in the environment that says the tasks are kept,
now ends with something other than 0 within `stuck.seconds`, and says every text of `stuck.has`: it is the
run of the kept tasks that stops a run nobody watches.

### Java and Kotlin

The tester of Java and Kotlin tasks has no project of this kind to walk, and is run on the cases that are
marked `jvm`, ones about a program of the setters: for each, the `command`, the `files` and the test
the walk has by then are given to it with a solution that does what the solutions of this section do, and
it `passes` or not, says every text of `has` (of `jvmHas`, where the case has one: this tester has no Time
Limit) and none of `lacks`, and leaves no process of `gone`. That is `TesterTest.testTheCasesAllTestersShare`.

## Who runs it

- the plugin, headless: `ScenarioTest` (`./gradlew test --tests '*ScenarioTest*'`), the interactions too,
  and `TesterTest` for the cases of the JVM tester;
- the extension, in a real Visual Studio Code: `npm run integration` in `vscode/` (the walk of the task for the
  three languages, and the interactions for Python, less the ones typed in the console);
- the real IDEs (RustRover, CLion, PyCharm), up to a breakpoint in a debugger: `smoke/`.

`docker/run.sh` runs all of them in a container with a display of its own, so that no window opens on
yours.
