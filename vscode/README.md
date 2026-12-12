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

`chelper.properties` says where things are (`defaultDirectory`, `templatesDirectory`, `archiveDirectory`,
`outputFile`), and holds the arguments of the build (`cargoArguments`, `cmakeArguments`) or the command that
runs Python (`pythonCommand`, for instance `pypy3`).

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
  again for what a task is being run for already (its tests, the same chosen tests, a stress run), with
  the button or from the view, waits for that run and shows its result instead of starting another;
  asking for something else of it, a stress run while its tests run, or all its tests while one of them
  runs, waits for that run to end and then starts. Stopping a run asks the tester to end, so that it can end what it
  started, and kills what is left two seconds later; closing or reloading the window stops the runs that
  are under way. A run is over when its tester has ended: a program that outlives it does not hold the
  result back. Running a task from the view with some of its tests left out does not run the tests that
  are switched off (`disabledTests` of `task.json`); a test that is chosen itself is run either way.
- **Stress Test** runs the solution on the tests its stress set prints until one fails, and keeps that one
  as a test of the task.
- **Run Task in Terminal** does the same in a terminal, where you can type: an interactive task with no
  interactor reads what you type there. Nothing can be typed to a run in the Testing view, so **Run Task**
  starts such a task in a terminal too, and the Testing view shows its tests as skipped, with a line that
  says why.
- **Debug Task** starts the debugger of the language on the solution with the first test: CodeLLDB for
  Rust, the Python Debugger for Python, CodeLLDB or the C/C++ extension for C++.
- **Switch Between Debug and Release Build** is kept per task, in its `task.json` (Rust and C++). A
  `task.json` that cannot be read is not written over: the error says so.

## Submitting

- **Copy Submission** (`Ctrl+Alt+C`) has the project write the submission and puts it in the clipboard.
  It is also left in the submission file of the project (`output/main.cpp`, `output/main.py`,
  `main/src/main.rs`).
- **Submit Solution** sends it with the [submitter](https://github.com/EgorKulikov/submitter) tool, in a
  terminal, for the sites that tool knows; for the rest the submission goes to the clipboard.
  `submitterCommand` of `chelper.properties` is the command line of the tool (`submitter` if it is not
  set): quotes keep an argument with spaces together, and the address of the task, the language and the
  file follow as further arguments.

## Archive

- **Archive Tasks** moves solutions to `archive/<year>/<month>/<date> - <contest>/`, with the description
  and the tests of each, or deletes tasks. Every file of the directory of a task is archived with it, as
  `<task>_<file>` next to the solution (for Rust the files of `src` too), and comes back when the task is
  restored; directories other than the tests are not kept. A name in the folder of a contest belongs to
  one task: a task whose file would be written over another archived task, or whose own name is a file of
  one, is refused, and says what to rename; so is a task two of whose files would have one name in the
  archive (`src/notes.txt` and `notes.txt`). If the directory of a task cannot be deleted once the task is
  archived, the task is archived all the same and a warning says which directory to delete. If the
  project keeps tasks as tests of its library (`enableUnitTests` and `testDirectory` in
  `chelper.properties`), a task can be archived with its tests, and **Run the Tasks Kept as Tests** runs
  them all. A task is not archived with tests over a test of its name, or over an example called as one
  of its parts. If archiving with tests fails half way, what was written where the tests are kept is
  removed again and the task is a member of the cargo workspace as before: it can be archived again
  (what was written to the archive folder stays).
- **Restore Task** makes an archived solution a task again. A task that runs a program of its own as its
  interactor is restored with a warning that shows the command: it came with the archive, and is run when
  the task is. So is a task with arguments for cargo of its own (`cargoArguments` of its description). In
  a Rust project whose parts are programs, a file named as a part of a task would be (`a_checker.rs`) is
  not restored as a task: rename it.

## Settings

- `chelper.listen`: take tasks from the browser when a CHelper project is open (on by default).
- `chelper.port`: the port they come to (4243).

CHelper is distributed under LGPL.
