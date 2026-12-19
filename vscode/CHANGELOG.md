# Changes

## Unreleased

- **Debug Task** on a run twice task (Rust with a tester that is a program, C++, Python) debugs its runs one after the other, each reading what the part
  `run_twice` sends it; it used to give the solution the test as it is, which a solution takes for its
  second run. (The tester has to leave what the runs are sent: **Update Project Files** in a project that
  was set up before.)
- A generated test (one the part `extra_tests` makes) is debugged from the Testing view: Debug on "Extra test N",
  once a run has reported it; not a Rust task whose tester is a library. (**Update Project Files** in a
  project that was set up before.)
- **Debug Task** is not started for a task while an earlier Debug of it is still starting; the message that
  says so offers to debug anyway.
- Python on Windows: a debugged solution reads its test in the encoding of the standard input, also by its
  descriptor (after **Update Project Files** in a project that was set up before).
- **Log In to a Judge**: has the submitter log in to a judge ahead of a contest, in a terminal.
- A new project ignores `.submitter_cookies.json`, where the submitter keeps its sessions, for git.
- The listener takes a task only from a POST with no `Origin`, or with the `Origin` of a browser extension
  (`chrome-extension://`, `moz-extension://`, `safari-web-extension://`): a web page that is open in the
  browser can no longer create tasks in the project: its request is answered 403, and one that is not a
  POST 405.
- The listener also refuses (403) a request whose `Host` is not `localhost`, `127.0.0.1` or `[::1]`, with
  or without a port, as the plugin does.
- The name of the directory of a task from outside is cut to 64 characters, and a name Windows keeps for a
  device (`con`, `prn`, `aux`, `nul`, `com1`-`com9`, `lpt1`-`lpt9`) gets `task_` before it. The address
  of a task is kept the way a browser writes it (`new URL(...).href`), so that the submitter gets it as
  one clean argument; two ways of writing one address are one task.
- New Task (Rust): a task that `Cargo.toml` lists and that has no directory is no longer taken for a task
  that is there: "Cargo.toml lists the task tasks/x, which has no directory: remove that line".
- Stopping the listener while it is starting no longer leaves it on, and starts that overlap are one.
- A task runs once at a time: Run Task and the Testing view asking for a task that is running wait for
  that run and take its result, if they ask for the same (the same tests, or a stress run as well).
  A request for something else, Stress Test while the tests run, or the whole task while one test runs,
  waits for that run to end and then runs itself, where it used to take the result of the other. A run
  of several tasks keeps the failed tests of all of them.
- Stopping a run sends SIGTERM first, so that the tester ends the programs it started, and SIGKILL two
  seconds later; on Windows the run itself is ended if `taskkill` could not end its tree.
- An interactive task with no interactor is not run in the Testing view, where nothing can be typed: its
  tests are shown as skipped, and Run Task starts it in a terminal.
- New Task: an interactor that could not be set up is a warning, and the task is created; an external
  interactor with no command is not set. A task that cannot be created leaves no directory behind. A
  description with more than 100 tests is refused.
- Set Interactor makes the new interactor before it changes the task, and leaves the task as it was if it
  cannot; an interactor that cannot be deleted is reported.
- Archive has a new layout. In the folder of the contest a task is `<task>.<ext>` and `<task>.json` as
  before, and every other file of it is under a directory `<task>/`, by its path in the directory of the
  task (`<task>/checker.py`, `<task>/src/helper.rs`, `<task>/src/bin/<task>_checker.rs`,
  `<task>/judge/tools/judge.py`), where it used to be flat, as `<task>_<file>`, with files in
  directories left out. Everything is copied byte for byte, the solution too. Not archived: `tests` (they
  are in the `.json`), directories called `target`, `build`, `__pycache__`, `.git`, files ending in `.out`,
  and for Rust `Cargo.toml`, `build.rs` and the `src/tester.rs` of a project whose tester is a library
  while they are what the templates give; one that was changed is archived, and is the one a restored
  task gets. The `.json` has no `"files"` list any more.
- Archiving a task over its own earlier archive replaces it: its directory in the folder is written anew,
  and the flat files an earlier version wrote for it are removed.
- Restore Task restores from the directory of the task where there is one, and from the flat files of an
  earlier version where there is none. A file next to a task that has a `.json` of its own is another
  task, and no module or part of this one.
- With files in directories of their own, the names of two tasks, or of two files of one, cannot meet in
  the archive: those refusals are gone. What is left is a task `p_x` where the folder has `p_x.<ext>` as
  a flat file of a task `p`.
- Archive with tests keeps a C++ or Python task whole, with its directories, and of a Rust task the files
  outside `src`, in their directories, next to its description.
- A Rust task is not given, and not restored under, the name of another package of the workspace (`main`,
  `tester`, `algo_lib`) or of a dependency the template of its `Cargo.toml` names (`rand`): New Task takes
  the next free name (`main_2`), Restore Task says "a task cannot be called main in this project: it is
  the name of a package of the workspace".
- Deleting a task whose directory cannot be deleted leaves it a member of the cargo workspace.
- Copy Submission and Submit Solution no longer take the submission of another task that was built in
  between. C++ and Python: the tool is given a file of this submission alone, `CHELPER_SUBMISSION`, and
  that is what is read (the file of the project, for a tool that does not know of it). Rust: one
  submission is written at a time, and the submission file is to have been written since the build was
  started; if cargo had nothing to do, the task is built once more with its build script made to run, and
  if the file is not written then either: "the submission of <task> was not written by its build: build
  it again".
- Submit Solution adds an address it asked for to the `task.json` as it is then, not as it was before the
  question; it gives the submitter the file the tool wrote for this submission.
- A task from the browser that cannot be opened is an error message.
- Closing or reloading the window: a run that waited for another one, and a run of several tasks, start
  nothing more once the runs are being stopped. Stopping a run no longer signals its group two seconds
  later when the run has ended with everything it started.
- Run Task in Terminal, Run the Tasks Kept as Tests and Submit Solution resolve to the command they
  started, for whoever calls them as commands.
- Archive checks everything before it writes, takes a Rust task out of the workspace before its directory
  is deleted (the line of the member is found whatever else is on it), and moves the tests of a task that
  is kept as a test only after that. A directory that cannot be deleted once the task is archived is a
  warning, not a failure: the task is archived. New Task and Restore Task say so when they find a directory with no `task.json` and no
  solution in the place of the task, instead of taking it for the task. In a Rust project whose tester is
  a library, a task is not archived with tests over a test of the same name.
- Restore Task warns when the restored task runs a program of its own as its interactor, with the command,
  and when it has arguments for cargo of its own. In a Rust project whose parts are programs it refuses a
  file whose name is that of a part of a task (`<task>_<part>.rs`), as New Task avoids such a name.
- Archive with tests looks at every name it is going to write where the tests are kept before it writes
  anything, the examples that the parts of the task become too. If it fails after that, it takes away
  what it wrote there, moves the tests back if it had moved them and gives `Cargo.toml` its member line
  back, so that the task is as it was.
- `submitterCommand` is a command line: a setting that is blank is `submitter`.
- Switch Between Debug and Release Build does not write over a `task.json` that cannot be read, and says
  so; a stress set or the URL of a task that cannot be written is an error message, not a silent failure.
- Copy Submission, Submit and the build before debugging are over when their command has ended, a second
  after at the latest, even if a program it started keeps its output open.
- A part counts as not written yet only while its lines are those of its template: the ends of the lines
  and blank lines at the end of the file aside, any change is one, also of the indentation. Set Interactor
  takes the interactor it made away again if the task could not be saved.
- A task from the browser that names a file to read or write with a directory, a drive or `..` in the name
  reads and writes the standard streams instead.
- The Testing view: a task that is run with some of its tests left out no longer runs the tests that are
  switched off. A run ends when its tester has ended, a second after at the latest, even if a program that
  outlives it keeps its output open; stopping a run ends what is left of its programs when the tester
  itself is gone already; closing or reloading the window stops the runs that are under way.

## 0.1.0

The first version: Rust, C++ and Python projects; tasks from Competitive Companion; tests in the Testing
view; stress testing; the submission to the clipboard or to the submitter tool; archive and restore.
