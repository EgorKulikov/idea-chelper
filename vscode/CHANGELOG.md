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
- Archive: the files of an external interactor are archived with the task (`"files"` in its `.json`) and
  restored with it; a Rust task with a module and a part of one name is refused; a Rust task is taken out
  of the workspace before its directory is deleted; in a Rust project whose tester is a library, a task is
  not archived with tests over a test of the same name.

## 0.1.0

The first version: Rust, C++ and Python projects; tasks from Competitive Companion; tests in the Testing
view; stress testing; the submission to the clipboard or to the submitter tool; archive and restore.
