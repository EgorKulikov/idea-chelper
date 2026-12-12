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

- The test is taken as the bytes it is (UTF-8 that is not decoded into anything else; the JVM templates are
  given it as a string and send it as UTF-8), split into lines at `\n` only (not at `\f`, `\v`, a lone `\r`
  or U+2028), one trailing `\r` is removed from every line, what follows the last `\n` is a line only if it
  is not empty, and every line is sent followed by `\n`.
- The first line of the test is dropped if it is `first` once the white space around it is removed, whether
  or not a line end follows it; that white space is space, tab, `\r`, `\f` and `\v`, and no other character.
- The checker of a run twice task of the JVM is given the test as the first run read it: the lines as above,
  without a first line `first`.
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

- A run of the solution is not stopped for taking too long when the task is run by the one who works on it
  (a run of the task, the tests a program of extra_tests makes): it is let run to its end, however long
  that takes, and is a Time Limit then if it took longer than the time limit; a solution that never ends
  runs until its user stops the tester. The runs nobody watches are stopped, at twice the time limit or two
  seconds over it, whichever is later: those of a task that is kept as a test (the `tests` action, or
  `CHELPER_KEPT` in the environment of a run), of the generated tests of a stress run, and of the trial the
  Python tester makes of a submission it wrote. Such a run is a Time Limit `stopped after Ss`; a stress run
  keeps the generated test as a test of the task (`_1`, `_2`, ...) like any other that failed. A testing
  tool keeps its own limit everywhere, and so do the limits of an interactor: those are not on the solution.
- When the tester is stopped by SIGINT, SIGTERM or SIGHUP it kills every program it has started that still
  runs (the solution, the parts of the task, the group of a program of the setters) before it ends. On
  Linux every program the Rust and the C++ tester start is also killed by the system when the tester dies
  with no chance to do anything (SIGKILL); the Python tester has no such thing. On Windows only a program of the setters ends with the tester by itself (its
  job); the IDE and the extension stop the whole tree of the tester when a run is stopped.
- On POSIX a tester also ends when the program that started it is gone without having stopped it (an IDE
  that crashed, `cargo run` or `cmake -P` that was killed): it looks a few times a second whether it still
  has the parent it was started with, and stops as on SIGTERM if not, killing what it started. A tester
  whose parent was process 1 from the start does not look, and nothing of the kind is done on Windows.
- The `cargo build` the Rust tester starts is stopped with the tester on POSIX, in a process group of its
  own, so with the compilers and build scripts it started.
- A program that is seen to end while the tester is being stopped is no verdict: nothing is reported for
  it, and a stress run keeps no test for it.
- The trial the Python tester makes of a submission is run as every run of a test is (memory, 64 MiB,
  stopped for its time). A trial run the tester stopped is said, `The submission of <task> was not tried to
  the end on test <test>: <verdict>`, and is not held against the submission.
- A run asked for by `##chelper next` that cannot be started is a Runtime Error `it could not be started:
  <program> (<why>)`, named `run N: ` where runs are named.
- The directory for the files of a run is a new one under the directory for temporary files, made by the
  tester (never one that was there; on POSIX for its owner alone) and removed when the task is done.
- When an interactor has exited and something it started still holds its output, the end of that output is
  waited for for one second; then what was read is passed on and the solution is given the end of its
  input, after an interactor that accepted as after one that rejected. That second counts in the time of
  the run, and nothing that comes after it is taken. The same second is given to an interactor that asked
  for the next run and exited while something holds its input: what it has not taken is dropped then.

- The interactor part is used whatever `"interactive"` says.
- A run is named ("run 2: ...") in a Time Limit or Runtime Error of a run twice task always, of another
  task once the solution was started again: a `##chelper next` after which no run was started names nothing.
- The reason of an interactor's wrong answer is what it wrote to the standard error (the first 2000
  characters, taken after the white space around it is removed), or `interactor: exit code N` if it wrote
  nothing or white space only. The reason of a testing tool's is the last
  three lines it printed that are not empty, each cut to its first 2000 characters, or
  `testing tool: exit code N` if it printed nothing; the three lines are kept while the tool prints, so a
  last line of any length does not push the two before it out.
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
- Between a failure of the solution and a rejection by the interactor, what counts is which ended first, by
  the exit times the tester observes: if the process of the solution had already exited with an error (or
  had exited over its time limit) when the interactor exited, the verdict is the solution's Runtime Error or
  Time Limit, whatever exit code the interactor then ends with (one that exits with a non-zero code because
  its input ended is no Wrong Answer); if the interactor exited with a non-zero code while the run was still
  going on, the verdict is the interactor's Wrong Answer, and nothing the run does after that (ending with an
  error, taking longer than the time limit, not ending) is a Runtime Error or a Time Limit.
- After the output of the interactor has ended, the solution is given the end of its input only once the
  interactor is seen to have exited, or 100 ms after its output ended if it has not exited by then: a
  solution that fails on the end of its input has not ended before an interactor that rejected.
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
- A console run is a Runtime Error if the solution ends with a non-zero exit code. After the end of its
  input the solution is waited for however long it takes, as in every run somebody watches, the memory
  limit still being looked at: the one who typed stops the tester if it never ends. (Only the Rust tester,
  run with `CHELPER_KEPT` on a console task, still stops it two seconds after the end of its input.)
- The `tests` action (tasks kept as tests) never waits for typed input: a console task is skipped with a
  line saying so, and every skipped task (also one with no program to run) is counted and named in the
  summary, e.g. "All N tasks passed, M skipped: a, b" (for C++ the summary is ctest's "did not run" list).
- A kept task, for the `tests` action, is a directory of the tests directory that has a `task.json`: one
  with a `task.json` and no program is listed and skipped, one with a program and no `task.json` is not a
  task and is neither listed nor run.
- The switched-off tests of a task kept as a test are not run by the `tests` action: they are the names in
  the array of strings `disabledTests` of the root object of the kept task's own `task.json`; a run of a task
  that is not kept takes the switched-off tests from `CHELPER_SKIP_TESTS` only.
- A tool ends with a non-zero exit status when a test of the task it ran failed, a kept task failed, or the
  tester ended before reporting, in the three languages alike (`cmake -P tools/chelper.cmake` ends with the
  tester's status from CMake 3.29 on and with 1 before that).
- A `task.json` that is there and cannot be read, or is not a JSON object, is said in one line, `task.json of
  <task> could not be read (<why>): its defaults are assumed (a time limit of 2000 ms, no externalInteractor,
  not interactive, no test switched off)`, `<why>` being what the system said or `it is not a JSON object`,
  and nothing of such a file is used; a `task.json` that is not there says nothing.
- `chelper.properties` is read the way Java writes it: the white space before a value and the unescaped
  white space after it are dropped, then `\uXXXX` is the UTF-16 unit of that number (a surrogate pair is one
  character), `\t`, `\n`, `\r` and `\f` are those characters, a backslash before any other character
  leaves that character, and a backslash that ends the value is dropped.
- What is typed in a console run is written to the solution by a writer of its own, from a queue: `@@@` and
  the end of the input are noticed at once, also while a solution that has stopped reading leaves the pipe
  full, the wait for the solution to end starts at that moment, and the input of the solution is ended once what was queued
  has been written.
- A run of the solution that holds more memory than the project lets one is stopped and is a Runtime Error
  `the solution used more than N MB of memory and was stopped` (`run N: ` before it where runs are named):
  in a classic run, with an interactor or run twice, and in a console run, where it is looked at while the
  solution waits for what is typed and for as long as it is waited for after its input ended. A solution that a testing
  tool starts itself is not measured: the tester does not see it. With an interactor, a run is not measured
  once the interactor has rejected or the run has ended: the verdict is the one there was (the two exits are
  looked at before the memory in every look, the run first, and once more after a sample that is over the
  limit: a run that has ended by itself meanwhile is its own verdict, an interactor that has rejected
  meanwhile is its Wrong Answer). The limit is `memoryLimit` of chelper.properties,
  megabytes, 16384 where the file does not say and none at 0 (with the ASCII white space around it removed
  the value is one to eight ASCII digits; anything else, `+5`, `1_000`, nine digits, is 16384); it is of the project and not of a task, and
  is there to keep a solution that goes wrong from taking the memory of the machine. What is measured is
  what the program of the solution itself holds in memory, looked at every 20 ms or so (on Linux its resident set and what of it was swapped out;
  on Windows the larger of its working set and what it has committed; where there is no /proc, what `ps`
  says, four times a second): not what programs it starts hold (but for Python on Windows in a virtual
  environment, whose python.exe only starts the real interpreter: that one is counted, and is stopped with the python.exe
  that started it), and a solution may be over the limit for
  a moment before it is seen. The Java and Kotlin tester has no such limit: the heap of its JVM is the one.
- A run that prints without end is stopped and is a Runtime Error `the solution printed more than 64 MiB`
  (67108864 bytes): with an interactor, as soon as what the tester has read from the runs and the interactor
  has not yet taken is more than that; in a classic task and in a run twice task, whose output is kept, as
  soon as all that the run printed is more than that (a classic run writes to `tests/<name>.out`, whose size
  is looked at while it runs and once more when it has ended); a flood after the interactor has rejected is
  no failure, and a console run has no such limit.
- On Windows a program of the setters is started suspended, put into its job and only then let run, so
  nothing it starts is outside the job; if it cannot be put into the job or be let run, it is ended and
  that is "could not be started".
- A stop signal (SIGINT, SIGTERM, SIGHUP) that arrives while a program of the setters is being started is
  acted on once the group of the program is registered or the start has failed: the tester never ends
  between putting a program into a group of its own and knowing that group.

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
| A run of a task kept as a test, of a generated test of a stress run, or of the trial of a submission is stopped at twice the time limit (two seconds more, if that is longer) | Time Limit | `stopped after Ss` |
| A run ended by itself after more than the time limit | Time Limit | nothing, or `run N` where runs are named |
| A console run of the Rust tester with `CHELPER_KEPT` does not end within two seconds after the end of its input | Runtime Error | `the solution did not end after its input had, and was stopped` |
| A run printed more than 64 MiB that the interactor has not taken, or at all where its output is kept | Runtime Error | `the solution printed more than 64 MiB` |
| A run of the solution held more memory than `memoryLimit` of chelper.properties says, in megabytes (16384 without; 0 is no limit) | Runtime Error | `the solution used more than N MB of memory and was stopped` |
| An external interactor accepts and the solution has not ended two seconds after the end of its input (JVM, which cannot stop it) | Runtime Error | `the solution did not end after its input had` |
| `task.json` cannot be read or is not a JSON object (a line of the tester, no verdict) | | `task.json of <task> could not be read (<why>): its defaults are assumed (a time limit of 2000 ms, no externalInteractor, not interactive, no test switched off)` |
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
- Which ended first, the solution or the interactor, is told by two moments: a run has ended with an error
  at the moment its thread threw, and the interactor has exited at the moment the tester first saw its output
  end or its process gone; a run that threw at or after that moment is no Runtime Error if the interactor is
  seen to have exited with a non-zero code within 250 ms (`ExternalProgram.EXIT_GRACE`).
- The descendants that were seen are killed as soon as the interactor is seen to have exited, and a
  `##chelper end` that the exited interactor does not take is waited for for two seconds
  (`SolutionRunner.PUMP_TIMEOUT`) and no longer: the next run is started all the same.
- An external interactor that exits with 0 while the run is still going on two seconds
  (`SolutionRunner.PUMP_TIMEOUT`) after the end of its input is a Runtime Error `the solution did not end
  after its input had` (named `run N: ` once the solution was started again); the thread cannot be stopped,
  it is interrupted and what it prints is dropped, as for every JVM test.
- The limit of 64 MiB (`ExternalProgram.BACKLOG_LIMIT`) is on what the runs printed and an external
  interactor has not yet taken; a testing tool, an `Interactor` class and a classic JVM run have no such limit.
- A program that was ended by a signal is `exit code N` with N 128 more than the signal, the JVM not telling
  the two apart; a negative exit code, which is how a crash on Windows comes, is `exit code 0xC0000005` as in
  the other testers.
- `<program>` and the splitting of `externalInteractor` at spaces and tabs only are as in the other testers.
