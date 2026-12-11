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
   (an exit status that is not 0) if `failedRunEndsWithError` says so, and with 0 if not: a C++ task is run
   by a script of cmake, for which a failed test is not a failure of its own. The answer is put back;
7. **stress**: with `stressFiles` written, the stress run fails: it says `stress.says`, ends as a failed run
   does, and keeps the test as `_1.in` / `_1.ans` of `stress`; those and the stress files are removed again;
8. **archive** the task with its solution: `taskDirectory` is gone and a file named `archived` is in the archive;
9. **restore** it from that file: the task is back, and a run passes.

## Interactions

`interactions` of the same file is a second walk, in a project of its own: tasks that are interacted with in
every way there is (see `INTERACTION.md` for what the testers do), each set up the way New Task and Edit Task
set it up and run by the tester of the language. The tasks are made from `interactions.task`, and every one
gets the same solution, `languages.<language>.edits` applied to its `main`: it reads a word and a number, and
prints the number doubled if the word is `first`, and the number plus one otherwise. In the paths of this
section `{task}` is the directory of the task the case is about.

The `cases` are walked in order. For each:

1. with `create`, a task is created from `task` with that `name` and `interactive`, together with the
   `interaction` (`RUN_TWICE`, `CUSTOM`, `EXTERNAL`) and its `command`, as New Task does: it is the
   directory `create.directory`, nothing could not be done, and the solution is written. Without `create` the
   case is about the task of the case before it, and an `interaction` it names is set on that task, as Edit
   Task does: nothing could not be done either;
2. the task then says that it is interacted with that way, with that command;
3. `answer` is written as the answer of test 1; the text of `part.<language>` is written over the file of the
   part, which is there by then; the `files` are written into the directory of the task;
4. the task is run: with `passes` the run ends with 0 and test 1 is finished and not failed, without it
   test 1 is failed and the run ends as a failed run of the language does (`failedRunEndsWithError` of the
   first walk); either way what is printed has every text of `has`;
5. with `out`, that is `1.out` of the tests of the task.

A case that `needs` a program that is not there (`<program> --version` does not run) is passed over, and
so are the cases after it that are about the task it was to create. `python3`, as a need and as the first
word of a command, stands for the Python of the machine: `python` on Windows.

What the cases are: a solution that is run twice with the part as its template gives it, the same with a
wrong answer stored, an interactor part that has the solution started again with `##chelper next`, an
external interactor that rejects with a reason, and a testing tool that runs the solution itself.

## Who runs it

- the plugin, headless: `ScenarioTest` (`./gradlew test --tests '*ScenarioTest*'`), the interactions too;
- the extension, in a real Visual Studio Code: `npm run integration` in `vscode/` (the walk of the task; the
  interactions are there for it to walk the same way);
- the real IDEs (RustRover, CLion, PyCharm), up to a breakpoint in a debugger: `smoke/`.

`docker/run.sh` runs all of them in a container with a display of its own, so that no window opens on
yours.
