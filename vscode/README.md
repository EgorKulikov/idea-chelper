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
change. You need the toolchain of the language: `cargo`, or `cmake` with a compiler, or `python3`.

`chelper.properties` says where things are (`defaultDirectory`, `templatesDirectory`, `archiveDirectory`,
`outputFile`), and holds the arguments of the build (`cargoArguments`, `cmakeArguments`) or the command that
runs Python (`pythonCommand`, for instance `pypy3`).

## Tasks

- **From the browser.** With [Competitive Companion](https://github.com/jmerle/competitive-companion)
  installed, pressing its button on a problem page creates the task, with its samples as tests, and opens
  the solution. The status bar shows whether CHelper is listening; one window at a time can (port 4243).
  Only the extension is listened to: a request that comes from a web page (it has an `Origin` that is
  not that of a browser extension) is answered 403, one that is not a POST 405, and neither creates
  anything. A task from
  the browser never comes with an interactor: a command that is run is yours to give.
- **By hand.** *CHelper: New Task*, which asks for the name, how the tests are read and the interactor.
  If the interactor could not be set up, the task is created all the same, with a warning that says what
  is missing. A description with more than 100 tests is not made a task.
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
  for a task that is running already, with the button or from the view, waits for that run and shows its
  result instead of starting another. Stopping a run asks the tester to end, so that it can end what it
  started, and kills what is left two seconds later.
- **Stress Test** runs the solution on the tests its stress set prints until one fails, and keeps that one
  as a test of the task.
- **Run Task in Terminal** does the same in a terminal, where you can type: an interactive task with no
  interactor reads what you type there. Nothing can be typed to a run in the Testing view, so **Run Task**
  starts such a task in a terminal too, and the Testing view shows its tests as skipped, with a line that
  says why.
- **Debug Task** starts the debugger of the language on the solution with the first test: CodeLLDB for
  Rust, the Python Debugger for Python, CodeLLDB or the C/C++ extension for C++.
- **Switch Between Debug and Release Build** is kept per task, in its `task.json` (Rust and C++).

## Submitting

- **Copy Submission** (`Ctrl+Alt+C`) has the project write the submission and puts it in the clipboard.
  It is also left in the submission file of the project (`output/main.cpp`, `output/main.py`,
  `main/src/main.rs`).
- **Submit Solution** sends it with the [submitter](https://github.com/EgorKulikov/submitter) tool, in a
  terminal, for the sites that tool knows; for the rest the submission goes to the clipboard.

## Archive

- **Archive Tasks** moves solutions to `archive/<year>/<month>/<date> - <contest>/`, with the description
  and the tests of each, or deletes tasks. A task with an external interactor is archived with the other
  files of its directory, the program of the problem setters, and gets them back when it is restored. If the project keeps tasks as tests of its library
  (`enableUnitTests` and `testDirectory` in `chelper.properties`), a task can be archived with its tests,
  and **Run the Tasks Kept as Tests** runs them all.
- **Restore Task** makes an archived solution a task again.

## Settings

- `chelper.listen`: take tasks from the browser when a CHelper project is open (on by default).
- `chelper.port`: the port they come to (4243).

CHelper is distributed under LGPL.
