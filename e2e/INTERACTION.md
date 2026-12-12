# How a task is interacted with: what every tester does

The testers of the three "tools in the project" languages (`starter/rust/tester`, `starter/cpp/tools/tester.cpp`,
`starter/python/tools/chelper.py`) behave the same. This is the contract; the JVM tester has its own classes.

## Which interaction a task has

Decided in this order:

1. `task.json` has a non-empty string `"externalInteractor"`: a command line of the problem setters'
   program (split the way a shell splits it, quotes keep an argument together), run in the directory of
   the task.
   - With `{solution}` in one of its arguments, it is a **testing tool** that starts the solution itself
     (Kattis, Code Jam).
   - Without, it is an **external interactor**, used in the place of the interactor part.
2. The task has the part `run_twice`: a **run twice** task. The part is an interactor (below); when it
   accepts, what the *last* run of the solution printed is checked as the output of the test (by the checker
   part, or token by token against the answer) and is what is left in `tests/<name>.out`. With no answer
   and no checker it is accepted.
3. The task has the part `interactor`: its verdict is the verdict.
4. `task.json` says `"interactive": true`: the solution is talked to from the console (`@@@` ends it).
5. Otherwise a classic task.

If both `run_twice` and `interactor` are there, `run_twice` is used and a line says that the other is not.

## An interactor (part, or external)

Started as `<program> <the test> <a file it may write to> <the answer of the test>`, as testlib has it; an
external one gets these three appended only if its command has none of the placeholders `{input}`,
`{output}`, `{answer}`, which are replaced by those three paths otherwise. Its standard input is what the
solution prints, its standard output what the solution reads. Exit code 0 accepts; anything else is a wrong
answer, with what it said on the standard error as the reason. The dialogue is shown, `<` for what the
solution is sent and `>` for what it printed.

### Starting the solution again

The tester is between the two, so an interactor can have the solution ended and started anew:

1. it prints the line `##chelper next` (and flushes);
2. the tester gives the solution the end of its input, waits for it to end (the time limit is for every
   run by itself; a run that does not end in time is a Time Limit, one that ends with an error a Runtime
   Error, both naming the run: "run 2");
3. the tester sends the interactor the rest of what that run printed and then the line `##chelper end`;
4. a new solution is started, and what the interactor prints from then on goes to it.

A solution may also end by itself before the interactor asks for the next run: reading its last answer and
then asking is the natural order. So when a run ends with no error and nothing was asked for, the input of
the interactor is kept open for one time limit more; then it is given the end of its input, and a
`##chelper next` after that is a wrong answer that says it came too late. After a run that ended with an
error or took longer than the time limit the input of the interactor ends at once (there is no next run
after such a run: a `##chelper next` then is that Runtime Error or Time Limit, not "too late").

Neither line is passed on to the solution or shown as part of the dialogue; the dialogue shows a line
`--- run 2 ---` in its place. When the interactor ends, the solution is given the end of its input and
waited for, as ever. The time shown for the test is the sum of the runs.

## A testing tool

The command is run with `{solution}` replaced by the command that runs the solution (several arguments if
it takes several, as `python3 main.py` does), and `{input}`, `{output}`, `{answer}` as above. The test is
also its standard input. What it prints is shown. Exit code 0 accepts, anything else is a wrong answer with
the end of what it printed as the reason. It may run for ten times the time limit and ten seconds more.
The tester does not see the dialogue (the JVM tester does, see "Java and Kotlin") and leaves no
`tests/<name>.out`.

## The run twice template

`templates/parts/run_twice.*`, a program like the interactor template. As it comes it does the usual thing:
reads the test (a first line `first`, as statements show it, is dropped), sends `first` and the test, asks
for the next run, reads what the first run printed up to `##chelper end`, sends `second` and that, and
ends with 0. A constant at its top says that the test starts with the number of test cases, which the second
run is then given too after `second`.

All five templates (`run_twice.rs`, `run_twice.cpp`, `run_twice.py`, `RunTwiceClass.template`,
`RunTwiceClassKotlin.template`) agree on this:

- The first line of the test is dropped if it is `first` once the white space around it is removed, whether
  or not a line end follows it.
- A line the template reads is `##chelper end` only if it equals it after the line end and one trailing `\r`
  are removed.
- A first run that failed ends the test: no second run is started.
- With the constant set, the number of test cases the second run is given after `second`, on a line of its
  own, is the first token of the test, the test being what is left after a first line `first` was dropped
  and a token what stands between white space (space, tab, line feed, carriage return, form feed).
- A test with no token in it is no error of the template: no line with a number is sent then.
- `SolutionRunner.runTwice` of the JVM runtime, which `RunTwiceMultiInteractor` calls, takes the number the
  same way, and a test with no token is no Wrong Answer of its own there any more.

## Details all three agree on

- The interactor part is used whatever `"interactive"` says.
- A run is named ("run 2: ...") in a Time Limit or Runtime Error of a run twice task always, of another
  task once the solution was started again: a `##chelper next` after which no run was started names nothing.
- The reason of an interactor's wrong answer is what it wrote to the standard error (the first 2000
  characters), or `interactor: exit code N` if it wrote nothing. The reason of a testing tool's is the last
  three lines it printed that are not empty, each cut to its first 2000 characters, or
  `testing tool: exit code N` if it printed nothing.
- Where a text is cut to 2000 characters, characters are counted and not bytes, no character is cut in two,
  and `...` follows what is left.
- A testing tool gets no arguments appended: only the placeholders are replaced.
- A program of the setters is started with `PYTHONUNBUFFERED=1`, so that what a Python one prints comes in
  the order it was printed. One named with a path is looked for in the directory of the task, a bare name
  on the PATH.
- A program named with a relative path is always looked for in the directory of the task, whether or not
  there is such a file: the tester does not fall back to its own directory.
- `PYTHONUNBUFFERED=1` is set for the program of the setters only: the solution and the parts of the task
  are started with the environment the tester has.
- An interactor that cannot be started, or does not end after the solution has, is a wrong answer saying so.
- An interactor does not end after the solution has if, the process of a run having exited, it has not taken
  all that the run printed (and the line `##chelper end`, once it asked for the next run) one time limit
  and two seconds later, or if it is still running two seconds after its input was ended.
- A program that cannot be started is told from one that ends with the exit code 127: only a failure the
  system reports when the program is started (of exec on POSIX, of CreateProcess or of putting the program
  into its job on Windows) is "could not be started"; a program that says nothing and ends with 127 is
  `interactor: exit code 127`.
- `externalInteractor` is split at ASCII spaces and tabs only: a line end, a no-break space and every other
  white space is a character of an argument.
- `externalInteractor` is split as a POSIX shell splits it: single quotes are literal; inside double quotes
  a backslash escapes only `"` and `\`; outside quotes it escapes the next character. On Windows a backslash
  is literal except before `"`. An unmatched quote makes every test a Wrong Answer
  "externalInteractor of task.json is not a command: …".
- The placeholders `{input}`, `{output}`, `{answer}` and `{solution}` are looked for and replaced in the
  arguments `externalInteractor` was split into, never in its text, and every argument is gone through
  once, from left to right: `{in""put}` is the placeholder `{input}`, and a path that was put in is not
  looked into again, so one that contains `{answer}` stays as it is.
- A line the interactor prints is `##chelper next` only if it equals it after one trailing `\r` is removed:
  `##chelper next ` with a space at its end is data and is passed on to the solution.
- `externalInteractor` is the property of that name of the root object of task.json only.
- `tests/<name>.out` of a test is removed when the test starts, for every kind of task; it is written for a
  classic task as before, for a run twice task only when the part accepted (the last run's output), and
  never for a testing tool.
- If `tests/<name>.out` cannot be written (a directory is in its place), the verdict is a Runtime Error
  whose reason is `<the file> could not be written: <what the system said>`: nothing is graded as if it had
  been written.
- A program of the setters (testing tool, external interactor) is started in a process group of its own (a
  job on Windows), and the group is killed when the program ends or is stopped, on every path.
- The group is killed at the moment the tester takes the exit status of the program, and its id is not
  used after that: no signal is sent later to a group id that may have been given to another program.
- The time of a run is taken when the process of the solution exits, not when what it printed has been
  read or delivered.
- After a program has exited, what it printed is read for at most one second more: a test always ends with
  a verdict, also when a program that was started by the solution, the interactor or the tool keeps a pipe open.
- The one second bounds only the reading from a program that has exited: what was read of a run is always
  delivered to the interactor in full, however slowly the interactor takes it (the limits of the interactor
  above are what bounds that), and all of it is what a run twice task keeps as the output.
- The standard output and the standard error of a testing tool are one stream, so "the last three lines"
  are in the order they were written.
- A `##chelper next` is honoured also when the interactor ends before the run it ends has: the next run is
  started and reads what the interactor printed after that line.
- `##chelper end` is delivered under the limits, which are watched while it is being written: an interactor
  that does not read it is one that does not end after the solution has.
- When the solution failed (Runtime Error, Time Limit) and the interactor then does not end, the verdict
  is the solution's failure.
- Once the interactor has exited with a non-zero code, its Wrong Answer is the verdict whatever the solution
  does afterwards: nothing a run does after that (ending with an error, taking longer than the time limit,
  not ending) is a Runtime Error or a Time Limit.
- A run that is still going on when the interactor has exited with a non-zero code is given the end of its
  input, after what the interactor printed last, and is stopped if it has not ended two seconds after the
  later of the two, the exit of the interactor and the end of its input; stopping it does not change the
  verdict.
- A solution that failed before the interactor exited keeps its verdict where it had it: a `##chelper next`
  after such a run is that Runtime Error or Time Limit, and so is an interactor that does not end after it;
  when the tester sees both ended in the same look, the solution is taken to have ended first.
- The tester always keeps reading what the interactor prints, also between a `##chelper next` and the start
  of the run it asks for: what is read then is kept for that run, and an interactor is never left waiting
  at a full pipe because the tester is busy ending a run.
- How a program ended is said in the same words by the three testers, see "The words": wherever such a
  text stands (the reason of a Runtime Error, after `interactor: `, `testing tool: ` or `checker: `).
- A console run is a Runtime Error if the solution ends with a non-zero exit code, or does not end within
  two seconds after the end of its input and is stopped.
- The `tests` action (tasks kept as tests) never waits for typed input: a console task is skipped with a
  line saying so, and every skipped task (also one with no program to run) is counted and named in the
  summary, e.g. "All N tasks passed, M skipped: a, b" (for C++ the summary is ctest's "did not run" list).
- A kept task, for the `tests` action, is a directory of the tests directory that has a `task.json`: one
  with a `task.json` and no program is listed and skipped, one with a program and no `task.json` is not a
  task and is neither listed nor run.

## The words

The reason of a verdict is the same text in the three testers (and in the JVM one where it has the
situation), so that one test can look for it. `N` is the number of a run, `S` seconds with three decimals
(`4.012`), `<program>` the program as the command names it (the first argument `externalInteractor` was split
into, its placeholders replaced, and not the path the tester made of it; for a part of the task, the program
the tester starts), `<why>` what the system said, which differs between systems. A reason about a run
starts with `run N: ` (or is `run N` alone) where runs are named.

| Situation | Verdict | Reason |
|---|---|---|
| `##chelper next` after the input of the interactor was ended | Wrong Answer | `##chelper next came too late: run N had ended more than a time limit before, and the interactor was given the end of its input` |
| The interactor does not end after the solution has | Wrong Answer | `the interactor did not end after the solution had` |
| The interactor cannot be started | Wrong Answer | `the interactor could not be started: <program> (<why>)` |
| The testing tool cannot be started | Wrong Answer | `the testing tool could not be started: <program> (<why>)` |
| `externalInteractor` has an unmatched quote | Wrong Answer | `externalInteractor of task.json is not a command: no closing quotation` |
| The interactor rejects and wrote nothing to the standard error | Wrong Answer | `interactor: exit code N` |
| The testing tool rejects and printed nothing | Wrong Answer | `testing tool: exit code N` |
| The testing tool runs longer than it may | Time Limit (JVM: Wrong Answer) | `the testing tool was stopped after Ss` |
| A run is stopped at twice the time limit (two seconds more, if that is longer) | Time Limit | `stopped after Ss` |
| A console run does not end within two seconds after the end of its input | Runtime Error | `the solution did not end after its input had, and was stopped` |
| `tests/<name>.out` cannot be written | Runtime Error | `<the file> could not be written: <why>` |
| The checker runs for more than a minute | Wrong Answer | `the checker did not finish in a minute` |
| The run twice template never read `##chelper end` (its standard error) | | `the first run was not ended with ##chelper end` |
| A program was ended by a signal (POSIX) | Runtime Error, if it is the solution | `signal N`, and after it ` (segmentation fault)` for 11, ` (aborted)` for 6, ` (arithmetic error)` for 8, ` (killed)` for 9: `signal 11 (segmentation fault)`, `signal 15` |
| A program ended with an exit code of 0x80000000 or more (a crash on Windows) | Runtime Error, if it is the solution | `exit code 0x` and the code as eight hexadecimal digits in upper case: `exit code 0xC0000005` |
| A program ended with any other exit code that is not 0 | Runtime Error, if it is the solution | `exit code N`, in decimal: `exit code 3` |
| A program of the project (the solution, a part) ended with 101, in the Rust tester only | Runtime Error, if it is the solution | `exit code 101, a panic` (a program of the setters that ends with 101 is `exit code 101`) |
| The task is set to an external interactor and its command is blank (JVM only) | Wrong Answer | `the task has no command of an external interactor` |

The lines of the `tests` action for a task that is not run are `skipped <task>: <why it is>`, with

- `the solution is talked to in the console, and nobody types here` for a console task,
- `it has a task.json, but there is no <the program>` for a directory with no program to run, the program
  being `main.py`, `main.cpp` or `example <task>.rs`.

## Java and Kotlin

The JVM tester (`runtime/`, the class `ExternalProgram` for a program of the setters) follows the above
where it can. The solution is a thread of the tester and not a process, so:

- There is no time limit and no Time Limit verdict: no run is stopped for taking too long, and a solution
  that loops, never answering an external interactor or never ending, makes the test wait until the user
  stops it, as every JVM test does.
- Where the contract waits for a time limit, the constant `ExternalProgram.TIME_LIMIT` (two seconds) stands
  for it, and an interactor whose input was ended has two of them to end.
- A run that was given the end of its input because the next one was asked for and has not ended thirty
  seconds later (`SolutionRunner.RUN_END_TIMEOUT`) is a Runtime Error `run N of the solution did not end`.
- A `##chelper next` of an interactor that then ends while the run it ended is still finishing is honoured
  within that same wait: the next run is started, reads what the interactor printed after the line, and is
  itself waited for that long.
- A run is named in a Runtime Error once the solution was started again, in every kind of task.
- The programs a program of the setters starts are found by looking at its descendants from the moment it
  is started and while it runs (there are no process groups); all that were seen are killed when it ends or
  is stopped, on every path, also the ones it left behind by ending itself.
- A testing tool that ends with 0 and never started the solution is a Wrong Answer
  `the testing tool ended without running the solution`.
- A testing tool is given, in the place of the solution, a small Python script that passes everything on to
  the tester, so `python3` (`python` on Windows) has to be on the PATH for a task with a testing tool.
- The dialogue a testing tool has with the solution goes through the tester, and the JVM tester shows it
  (`<` and `>`, and `--- run N ---` where the tool starts the solution again), which the other testers
  cannot.
- An external interactor whose command is blank (empty, or white space only) is a Wrong Answer
  `the task has no command of an external interactor`.
- A run has ended when the thread of the solution has, whatever of what it printed is still on its way: the
  interactor is written to by a thread of its own, and one that has not taken all that the run printed (and
  `##chelper end`, once it asked for the next run) three `TIME_LIMIT` after that does not end after the
  solution had, a Wrong Answer and not `run N of the solution did not end`.
- What the interactor prints is read by a thread that does nothing else, as in the other testers.
- Once the interactor has exited with a non-zero code, a run that is still going on is waited for for two
  seconds (`SolutionRunner.PUMP_TIMEOUT`) and no longer, also one that was given the end of its input because
  the next run was asked for, and a run that throws after that is no Runtime Error.
- A program that was ended by a signal is `exit code N` with N 128 more than the signal, the JVM not telling
  the two apart; a negative exit code, which is how a crash on Windows comes, is `exit code 0xC0000005` as in
  the other testers.
- `<program>` and the splitting of `externalInteractor` at spaces and tabs only are as in the other testers.
