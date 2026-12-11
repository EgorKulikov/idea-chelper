# How a task is interacted with: what every tester does

The testers of the three "tools in the project" languages (`starter/rust/tester`, `starter/cpp/tools/tester.cpp`,
`starter/python/tools/chelper.py`) behave the same. This is the contract; the JVM tester has its own classes.

## Which interaction a task has

Decided in this order:

1. `task.json` has a non-empty string `"externalInteractor"`: a command line of the problem setters'
   program (split the way a shell splits it, quotes keep an argument together), run in the directory of
   the task.
   - With `{solution}` in it, it is a **testing tool** that starts the solution itself (Kattis, Code Jam).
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
error the input of the interactor ends at once.

Neither line is passed on to the solution or shown as part of the dialogue; the dialogue shows a line
`--- run 2 ---` in its place. When the interactor ends, the solution is given the end of its input and
waited for, as ever. The time shown for the test is the sum of the runs.

## A testing tool

The command is run with `{solution}` replaced by the command that runs the solution (several arguments if
it takes several, as `python3 main.py` does), and `{input}`, `{output}`, `{answer}` as above. The test is
also its standard input. What it prints is shown. Exit code 0 accepts, anything else is a wrong answer with
the end of what it printed as the reason. It may run for ten times the time limit and ten seconds more.
The tester does not see the dialogue and leaves no `tests/<name>.out`.

## The run twice template

`templates/parts/run_twice.*`, a program like the interactor template. As it comes it does the usual thing:
reads the test (a first line `first`, as statements show it, is dropped), sends `first` and the test, asks
for the next run, reads what the first run printed up to `##chelper end`, sends `second` and that, and
ends with 0. A constant at its top says that the test starts with the number of test cases, which the second
run is then given too after `second`.

## Details all three agree on

- The interactor part is used whatever `"interactive"` says.
- A run is named ("run 2: ...") in a Time Limit or Runtime Error of a run twice task always, of another
  task once the solution was started again.
- The reason of an interactor's wrong answer is what it wrote to the standard error (the first 2000
  characters), or `interactor: exit code N` if it wrote nothing. The reason of a testing tool's is the last
  three lines it printed that are not empty.
- A testing tool gets no arguments appended: only the placeholders are replaced.
- A program of the setters is started with `PYTHONUNBUFFERED=1`, so that what a Python one prints comes in
  the order it was printed. One named with a path is looked for in the directory of the task, a bare name
  on the PATH.
- An interactor that cannot be started, or does not end after the solution has, is a wrong answer saying so.
- `externalInteractor` is split as a POSIX shell splits it: single quotes are literal; inside double quotes
  a backslash escapes only `"` and `\`; outside quotes it escapes the next character. On Windows a backslash
  is literal except before `"`. An unmatched quote makes every test a Wrong Answer
  "externalInteractor of task.json is not a command: …".
- `externalInteractor` is the property of that name of the root object of task.json only.
- `tests/<name>.out` of a test is removed when the test starts, for every kind of task; it is written for a
  classic task as before, for a run twice task only when the part accepted (the last run's output), and
  never for a testing tool.
- A program of the setters (testing tool, external interactor) is started in a process group of its own (a
  job on Windows), and the group is killed when the program ends or is stopped, on every path.
- After a program has ended, what it printed is read for at most one second more: a test always ends with
  a verdict, also when a program that was started by the solution, the interactor or the tool keeps a pipe open.
- The standard output and the standard error of a testing tool are one stream, so "the last three lines"
  are in the order they were written.
- A `##chelper next` is honoured also when the interactor ends before the run it ends has: the next run is
  started and reads what the interactor printed after that line.
- `##chelper end` is delivered under the limits: an interactor that does not read it is one that does not
  end after the solution has.
- When the solution failed (Runtime Error, Time Limit) and the interactor then does not end, the verdict
  is the solution's failure.
- A console run is a Runtime Error if the solution ends with a non-zero exit code, or does not end within
  two seconds after the end of its input and is stopped.
- The `tests` action (tasks kept as tests) never waits for typed input: a console task is skipped with a
  line saying so, and every skipped task (also one with no program to run) is counted and named in the
  summary, e.g. "All N tasks passed, M skipped: a, b" (for C++ the summary is ctest's "did not run" list).
