# CHelper for Visual Studio Code

Competitive programming in Rust, C++ and Python. CHelper makes a task from its samples, runs the solution
on them, and has the project write the single file to submit, with the library code the solution uses put
in. It works on the same projects as the [CHelper plugin](https://github.com/EgorKulikov/idea-chelper) for
IntelliJ-based IDEs: the two can be used on one project.

What a task is, how it is built and tested and how its submission is made belongs to the project: a cargo
workspace for Rust, a CMake project for C++, one Python script for Python. The extension creates the files
and starts the commands. Java and Kotlin projects of the IntelliJ plugin are not supported here.

## Starting

Open a folder and run **CHelper: Set Up Project**. It asks for the language, writes `chelper.properties`,
and creates what a new project needs: the templates tasks are made from and the tools that test them
(for C++ a `CMakeLists.txt`, a tester and an inliner; for Python `tools/chelper.py`; for Rust the tester
and a small input/output library). Nothing that is there already is written over, and all of it is yours to
change. You need the toolchain of the language: `cargo`, or `cmake` with a compiler, or `python3` (`python` on Windows).

A project keeps the tester and the templates it was set up with: a newer version of the extension does not
change them by itself. **CHelper: Update Project Files (Tester, Templates)** replaces those of them that
nobody changed since (it knows every version it ever gave) and adds the new ones; a file that was changed in
the project stays, with the other files of its crate or of `tools`, and *Show Differences* opens each next
to the one a new project is given. The same is offered when a folder is opened whose files are older.

`chelper.properties` says where things are (`defaultDirectory`, `templatesDirectory`, `archiveDirectory`,
`outputFile`), and holds the arguments of the build (`cargoArguments`, `cmakeArguments`) or the command that
runs Python (`pythonCommand`, for instance `pypy3`). `memoryLimit` is how much memory a solution may use when it is run
here, in megabytes: the tester stops one that uses more, with a Runtime Error. It is 16384 where the file
does not say, and `0` is no limit. If the file is there and cannot be read, setting the project up fails
with a message and leaves it as it is.

## Tasks

- **From the browser.** With [Competitive Companion](https://github.com/jmerle/competitive-companion)
  installed, pressing its button on a problem page creates the task, with its samples as tests, and opens
  the solution. The status bar shows whether CHelper is listening; one window at a time can (port 4243).
  Only the extension is listened to: a request that comes from a web page (it has an `Origin` that is
  not that of a browser extension), or that is addressed to another name than `localhost`, `127.0.0.1`
  or `[::1]` (its `Host`), is answered 403, one that is not a POST 405, and none of them creates
  anything. A task from
  the browser never comes with an interactor: a command that is run is yours to give. The directory of
  a task is named after the task, in at most 64 characters, and never as a device of Windows (`con`,
  `nul`, `com1`, ...: those get `task_` before them); the address of the task is kept as a browser
  writes it.
- **By hand.** *CHelper: New Task*, which asks for the name, how the tests are read and the interactor.
  If the interactor could not be set up, the task is created all the same, with a warning that says what
  is missing. A description with more than 100 tests is not made a task. In a Rust project, a task that
  `Cargo.toml` lists among its members and that has no directory is in the way of a new task of that
  name: the error says which line to remove.
- A task is `tasks/<task>/` with its solution (`main.cpp`, `main.py`, `src/main.rs`), `task.json` and
  `tests/<name>.in` with `tests/<name>.ans`. *CHelper: Add Test* makes the next test; tests are files and
  can be edited, added and removed as such.
- *CHelper: Add Part* gives a task a checker, a stress set, generated tests or a slow solution to compare
  with, from the templates of the project.
- *CHelper: Set Interactor* says how a task is interacted with: not at all; by you, typing what the
  solution reads; by a program of the problem setters, an interactor or a testing tool that starts the
  solution itself (`{solution}` in its command), kept as `externalInteractor` in `task.json`; by an
  interactor of your own, made from the template; or by the "run twice" interactor, which runs the
  solution twice and gives the second run what the first one printed. The interactor of another choice is
  removed if it was not written yet, and left and named if it was. If the new interactor cannot be made,
  the task stays as it was.

## Running

- **Run Task** (the button in the title of the editor, the task in the status bar, `Ctrl+Alt+R`) runs the
  task of the file you are in on all its tests. The results are in the Testing view: a test that failed
  shows what was expected next to what was printed. Tasks and their tests are also listed there, and one
  test can be run by itself, from the view or from its `.in` file. A task runs once at a time: asking
  for a task to be run while it is running, with the button or from the view and whatever it is being run
  for, stops that run with everything it started and starts the new one when it is gone. A run is not
  stopped for taking long (only for the memory it takes, `memoryLimit` above; the generated tests of a
  stress run and the tasks kept as tests are stopped, at twice the time limit or two seconds over it), so this is how a solution
  that loops is run again after it is fixed. Of a run that prints very much, the first and the last 10000
  lines (4 MB each) are kept and shown, with a line saying how many were left out. Stopping a run asks the tester to end, so that it can end what it
  started, and kills what is left two seconds later; closing or reloading the window stops the runs that
  are under way, and none of the ones that waited is started then. A run is over when its tester has ended: a program that outlives it does not hold the
  result back. Running a task from the view with some of its tests left out does not run the tests that
  are switched off (`disabledTests` of `task.json`); a test that is chosen itself is run either way.
- **Stress Test** runs the solution on the tests its stress set prints until one fails, and keeps that one
  as a test of the task.
- **Run Task in Terminal** does the same in a terminal, where you can type: an interactive task with no
  interactor reads what you type there. Nothing can be typed to a run in the Testing view, so **Run Task**
  starts such a task in a terminal too, and the Testing view shows its tests as skipped, with a line that
  says why.
- **Debug Task** starts the debugger of the language on the solution with the first test (one Debug of a
  task at a time: while one is still starting, building or waiting for its session, another is not started,
  and a message that says so offers to debug anyway, which is also the way on where a debugger never
  says whether its session started): CodeLLDB for
  Rust, the Python Debugger for Python, CodeLLDB or the C/C++ extension for C++. The runs of a run twice
  task (Rust with a tester that is a program, C++, Python) are debugged one after the other, a session each
  ("CHelper: `<task>`, run 1"): the test is run by the tester first, in the debug build, which leaves
  what every run of the solution is sent (`target/chelper_debug/<task>/` or `build/chelper_debug/<task>/`,
  in a directory of that Debug, which the Debug after its last session removes; a file `<directory>.in_use`
  beside it says, to an IDE or another editor that has the project open, that it is read from, and is
  believed for a day; it is the test Debug would take that is run so, a test that is a file),
  the first run reads "first" and the test, and once the debugger says it has ended with 0 the second one
  reads what the first printed in that run of the tester (not in its debug session). A run that fails or is
  stopped is the last (one that you start anew in its debugger is that run still; on Windows a Rust task cannot be built while
  its program runs: stop a session of it that goes on before you debug the task anew) (a message says that the second was not debugged, also where the debugger did not
  say how the first ended), and so is one of a Debug that another one of the task replaced. The run of the tester is stopped at twice the time
  limit, or two seconds over it, so a solution that never ends is debugged too; if it leaves what only the
  first run read (a first run that failed), a warning says so and that run is debugged. If it leaves
  nothing (the task does not build, say; a C++ task that does not build, with its interactor and its other
  parts, is not debugged at all: the build comes first there), a warning says so, what the run printed is in the output of
  CHelper, and the solution is debugged reading the test as it is. A project whose
  tester is older needs **Update Project Files** for that (which leaves a tester you have changed as it
  is: such a project is debugged as before). A task whose name is not a plain directory
  name, with a `:` in it say, is debugged reading the test as it is, and so is a task with an interactor of
  another kind. On Windows the debugger of a Python task is started on the tool of the project,
  `tools/chelper.py debug`, which gives the solution its input; elsewhere on the solution itself.
  A generated test, one the part `extra_tests` makes, is debugged from the Testing view: Debug on "Extra
  test N", which is there once a run has reported it, until the next run of the task that does not run them. The tester runs that test first and leaves it
  (`extra.in` in the directory of that Debug), and the solution reads it under the debugger (a run twice task
  is debugged run by run on it, each run reading what it was sent, as on a stored test); it needs a
  tester that knows `CHELPER_EXTRA_TESTS` (**Update Project Files** in a project that was set up before), and
  a solution that is debugged by itself: not a Rust task whose tester is a library, where a message says so.
  The test is made anew by its number, so the program that makes the tests is to print the same test for the
  same number, as its template does. (Run on such an item alone runs nothing: generated tests are run with their task, by Run on
  the task.)
- **Switch Between Debug and Release Build** is kept per task, in its `task.json` (Rust and C++). A
  `task.json` that cannot be read is not written over: the error says so.

## Submitting

- **Copy Submission** (`Ctrl+Alt+C`) has the project write the submission and puts it in the clipboard.
  It is also left in the submission file of the project (`output/main.cpp`, `output/main.py`,
  `main/src/main.rs`). Every task writes that one file, so it is not what is copied if it can be helped:
  the tools of a C++ and a Python project are told of a file of this submission alone
  (`CHELPER_SUBMISSION` in their environment, `build/chelper/<time>/main.<ext>`), and that one is read; a
  tool of an older project, which does not know of it, writes the file of the project as before. In a
  Rust project the build script of the task writes the file: the submissions of a project are written
  one at a time, and the file is taken only if it was written since the build was started. If cargo
  found nothing to do for the task, the task is built once more with its build script made to run (its
  `build.rs` gets the time of now); a file that is still not written is an error, "the submission of
  <task> was not written by its build: build it again", and nothing is copied or submitted.
- **Submit Solution** sends it with the [submitter](https://github.com/EgorKulikov/submitter) tool, in a
  terminal, for the sites that tool knows; for the rest the submission goes to the clipboard.
  `submitterCommand` of `chelper.properties` is the command line of the tool (`submitter` if it is not
  set): quotes keep an argument with spaces together, and the address of the task, the language and the
  file follow as further arguments. The file is one of this submission alone, under `build/chelper`
  (`target/chelper` for Rust). An address that is asked for, for a task that has none, is added to the
  `task.json` as it is by then.
- **Log In to a Judge** runs `submitter login <judge>` in a terminal, for the judge chosen from a list (the
  one of the task that is open first): ahead of a contest, so that the first submission is not where the
  login happens. Some judges keep a session for a short time only. The list says which program is started.
  The submitter keeps its sessions in `.submitter_cookies.json`, in the folder of the project, in plain text:
  cookies, and for some judges the password or the API key themselves. Whoever has that file is logged in as
  you. A new project ignores it for git; in an older one add it to `.gitignore` yourself: the command says so
  where git would take the file. The extension does not run in a folder that is not trusted.

## Archive

- **Archive Tasks** moves tasks to `archive/<year>/<month>/<date> - <contest>/`, or deletes them. In that
  folder a task is `<task>.<ext>`, its solution, and `<task>.json`, its description with its tests; every
  other file it has is under the directory `<task>/`, where it was in the directory of the task:
  `<task>/checker.py`, `<task>/src/helper.rs`, `<task>/src/bin/<task>_checker.rs`,
  `<task>/judge/tools/judge.py`. All of them are copied as they are, byte for byte. Not archived: the
  inputs and answers of the tests (they are in the `.json`) and the outputs runs leave next to them,
  `tests/*.out`; the directories `target`, `build` and `.git` of the task itself; every `__pycache__`;
  and for Rust the `Cargo.toml` and `build.rs` of the task while
  they are what the templates give (and `src/tester.rs`, in a project whose tester is a library); once
  you have changed one of those it is archived, and restored. Anything else in `tests`, and a directory or a `.out` file of yours
  deeper in the task, is archived and restored too. A task with a test file that is not UTF-8 text is not
  archived: the message names the file. A task with nothing but its solution has
  no directory there. Archiving a task again over its own archive replaces it: what the earlier one had
  and the task has no more is gone. An archive made by an earlier version, which kept the files of a
  task next to its solution as `<task>_<file>`, is restored as before, and its files are removed when
  the task is archived again. One thing is refused: a task `p_x` where the folder has `p_x.<ext>` as such
  a file of a task `p` ("rename this task"). If the directory of a task cannot be deleted once the task is
  archived, the task is archived all the same and a warning says which directory to delete; a task that
  was to be deleted and could not be stays a member of the cargo workspace. If the
  project keeps tasks as tests of its library (`enableUnitTests` and `testDirectory` in
  `chelper.properties`), a task can be archived with its tests, and **Run the Tasks Kept as Tests** runs
  them all. A C++ or Python task is kept there whole, with its directories; of a Rust task the files
  that are no sources of its crate are kept next to its description, where they were, so that the
  command of an external interactor finds them. A task is not archived with tests over a test of its
  name, or over an example called as one of its parts. If archiving with tests fails half way, what was written where the tests are kept is
  removed again and the task is a member of the cargo workspace as before: it can be archived again
  (what was written to the archive folder stays).
- **Restore Task** makes an archived solution a task again: pick its `<task>.<ext>`. Its files come back
  where they were; a `Cargo.toml` and a `build.rs` that were archived are the ones the task gets. A task
  that runs a program of its own as its
  interactor is restored with a warning that shows the command: it came with the archive, and is run when
  the task is. So is a task with arguments for cargo of its own (`cargoArguments` of its description). In
  a Rust project whose parts are programs, a file named as a part of a task would be (`a_checker.rs`) is
  not restored as a task: rename it. Nor is, in any Rust project, one named as another package of the
  workspace (`main`, `tester`, `algo_lib`) or as a dependency of the tasks (`rand`); New Task gives a
  task of such a name the next free one (`main_2`).

## Settings

- `chelper.listen`: take tasks from the browser when a CHelper project is open (on by default).
- `chelper.port`: the port they come to (4243).

CHelper is distributed under the MIT licence, see `LICENSE`.
