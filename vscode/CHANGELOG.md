# Changes

## Unreleased

- The listener takes a task only from a POST with no `Origin`, or with the `Origin` of a browser extension
  (`chrome-extension://`, `moz-extension://`, `safari-web-extension://`): a web page that is open in the
  browser can no longer create tasks in the project: its request is answered 403, and one that is not a
  POST 405.
- Stopping the listener while it is starting no longer leaves it on, and starts that overlap are one.
- A task runs once at a time: Run Task and the Testing view asking for a task that is running wait for
  that run and take its result. A run of several tasks keeps the failed tests of all of them.
- Stopping a run sends SIGTERM first, so that the tester ends the programs it started, and SIGKILL two
  seconds later; on Windows the run itself is ended if `taskkill` could not end its tree.
- An interactive task with no interactor is not run in the Testing view, where nothing can be typed: its
  tests are shown as skipped, and Run Task starts it in a terminal.
- New Task: an interactor that could not be set up is a warning, and the task is created; an external
  interactor with no command is not set. A task that cannot be created leaves no directory behind. A
  description with more than 100 tests is refused.
- Set Interactor makes the new interactor before it changes the task, and leaves the task as it was if it
  cannot; an interactor that cannot be deleted is reported.
- Archive: every other file of the directory of a task is archived with it (`"files"` in its `.json`) and
  restored with it, whether or not the task has an external interactor; for Rust so are the files of `src`
  that are no modules of the solution (`src/<name>` in the list). A C++ or Python source that is no part
  of the task is archived as it is, and listed, where it used to be archived without being listed.
- Archive refuses a task one of whose files would be written over another task of the same archive folder,
  and a task whose own name is there as a file of another task. A Rust task with a file `src/<name>.rs`
  and a part of the same name is refused, whether the solution names the file as its module or not.
- Archive checks everything before it writes, takes a Rust task out of the workspace before its directory
  is deleted (the line of the member is found whatever else is on it), and moves the tests of a task that
  is kept as a test only after that. A directory that cannot be deleted is a warning, not a failure: the
  task is archived. New Task and Restore Task say so when they find a directory with no `task.json` and no
  solution in the place of the task, instead of taking it for the task. In a Rust project whose tester is
  a library, a task is not archived with tests over a test of the same name.
- Restore Task warns when the restored task runs a program of its own as its interactor, with the command.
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
