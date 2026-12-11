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
6. **wrong answer**: with `wrong.answer` as `1.ans` the run fails, on test `wrong.test`; the answer is put back;
7. **stress**: with `stressFiles` written, the stress run fails and keeps the test as `_1.in` / `_1.ans` of `stress`;
   those and the stress files are removed again;
8. **archive** the task with its solution: its directory is gone and a file named `archived` is in the archive;
9. **restore** it from that file: the task is back, and a run passes.

Who runs it:

- the plugin, headless: `ScenarioTest` (`./gradlew test --tests '*ScenarioTest*'`);
- the extension, in a real Visual Studio Code: `npm run integration` in `vscode/`;
- the real IDEs (RustRover, CLion, PyCharm), up to a breakpoint in a debugger: `smoke/`.

`docker/run.sh` runs all of them in a container with a display of its own, so that no window opens on
yours.
