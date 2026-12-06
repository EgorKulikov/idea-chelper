# CHelper

IntelliJ plugin for competitive programming in Java, Kotlin and Rust. It creates a task from its samples, runs
the solution against them, and builds a single source file for submission by inlining the library code the
solution uses.

Java and Kotlin tasks need IntelliJ IDEA (the plugin does the inlining itself). Rust tasks work in any
IntelliJ-based IDE, RustRover included: see [Rust](#rust).

CHelper is distributed under LGPL.

## Building and installing

Requires IntelliJ IDEA or RustRover 2026.3 or newer. The build downloads its own JDK and IDE.

```
./gradlew buildPlugin        # build/distributions/chelper-<version>.zip
./gradlew runIde             # start a sandbox IDE with the plugin
./gradlew test               # see "Tests" below
```

Install the zip with *Settings | Plugins | ⚙ | Install Plugin from Disk*.

## Setting up a project

A project becomes a CHelper project once it has a `chelper.properties` file in its root. Create it with
*Tools | CHelper | Edit CHelper Project Settings* (the actions are also on the main toolbar):

| Setting | Meaning |
|---|---|
| Language of new tasks | `java` or `kotlin` |
| Default directory | where new tasks go; must be a package inside a source root, e.g. `src/main/kotlin/tasks` |
| Archive directory | where *Archive Task* moves finished tasks |
| Output directory | where the submission file (`Main.java` / `Main.kt`) is written |
| Input class / Output class | the reader and writer handed to `solve` |
| Exclude packages | packages that are never inlined |

The tester runs inside the project's own JVM. For IDE-managed (non-Gradle) projects the plugin adds its
runtime jar as the project library `CHelper`. For Gradle and Maven projects it adds the jar to the classpath
when a task is run and keeps a copy in `lib/chelper-runtime.jar`; refer to that copy from the build file if
you write your own checkers or test generators:

```kotlin
dependencies {
    implementation(files("lib/chelper-runtime.jar"))
}
```

## Tasks

A task is a class with a `solve` method in a directory, and package, of its own; each task has a run
configuration, and running it builds the project, writes the submission file and runs the tests.

```
src/main/kotlin/tasks/
  a_minutes_before_the_new_year/
    AMinutesBeforeTheNewYear.kt   the solution; generator and checker go here too
    task.json                     settings
    tests/
      1.in  1.ans                 input and expected answer (the answer is optional)
      1.out                       what the solution printed on the last run
```

The directory is named after the task. Tests can be edited as files or with *Edit Tests*; the files are what
counts. A test is an input file `<name>.in` with, if its answer is known, `<name>.ans`; the name can be
anything, and nothing is ever renamed. Tests from the browser and from *Edit Tests* are numbered, the ones
kept by stress testing are `_1`, `_2`, ...; numbered tests run first, then the rest. A task sent from the browser again, or
created again under the same name, opens the existing one and changes nothing; "the same" means the same
address, or the same name and contest when there is no address. A different task whose folder name is taken
gets a number added to its folder (`a_sum_2`). Tasks created by
versions before this layout (one json file per task, tests inside) keep working as they are.

```kotlin
class TaskA {
    fun solve(testNumber: Int, inp: InputReader, out: OutputWriter) {
    }

    fun run(inp: InputReader, out: OutputWriter) {
        val testCount = inp.next().toInt()
        for (i in 1..testCount) {
            solve(i, inp, out)
        }
    }
}
```

The tester and the generated `main` call `run`, which reads the test cases and calls `solve`. The test type
of a task (single test, number of tests first, until the end of input) only decides what `run` looks like
when the task is created; to change it afterwards, edit `run`. A task class without `run` is treated as
before: `solve` is called according to the test type stored with the task.

Templates live in the `templates` directory of the project: `TaskClass.template` (Java) or
`TaskClassKotlin.template` (Kotlin) for new task files, and the checker, test case, test generator and
interactor templates next to them. They are created with defaults when first needed; edit them to taste.
Templates a project still has in its root are moved there when the project is opened. Besides the class and package names, a template can use `%Run%`, the body of `run`
for the test type of the new task, and `%TestType%`, its name (`SINGLE`, `MULTI_NUMBER`, `MULTI_EOF`), for
templates that keep the type in a constant and dispatch on it themselves.

The input class needs a constructor taking an `InputStream` and, for the "number of tests in the first line"
test type, a `next(): String` method. The output class needs constructors taking an `OutputStream` and a
`Writer`, and `close()`; if it buffers, give it a `flush()`.

### Kotlin inlining

The submission file consists of the task file as it is, a generated `main`, and every top-level function,
property and class of the project that the task reaches, each copied as written. Member functions that
nothing needs are dropped. Everything ends up in one file in the default package, so library code should

- import what it uses instead of referring to project code by fully qualified name;
- not use import aliases for project code;
- keep top-level names unique across the library (overloads are fine); a clash is reported when the
  submission is built.

### Tests and stress testing

Running a task shows its tests in the test runner window: one node per test, a diff for wrong answers,
*Rerun Failed Tests*, and *Run* on a single test in the tree.

Tests come from three places:

- the tests stored with the task (*Edit Tests*);
- test classes: a class with a method annotated `@TestCase` that returns a collection of tests, all of which
  are run every time;
- a test generator, used by *Stress Test*: a class implementing `TestGenerator`, whose `generate(iteration)`
  returns one test per call. The solution runs on these tests one after another until the verdict is not OK;
  that test is then kept with the tests of the task as `_1`, `_2`, .... A normal run does not use the generator. The first press of *Stress Test* creates the
  generator from `TestGeneratorClass.template` / `TestGeneratorClassKotlin.template`; press it again to run.
  A generated test may have no expected output, in which case only crashes and the checker's verdict count;
  to compare with a slow solution, compute the expected output in the generator. Stop the run with the
  stop button if nothing fails.

### Interactive and "run twice" tasks

Mark the task as interactive in *Edit Task* and choose its interactor, a class implementing `Interactor`:

```kotlin
class TaskAInteractor : Interactor {
    override fun interact(input: String, expected: String?, runner: SolutionRunner): Verdict {
        val solution = runner.run()                       // starts the solution; can be called again
        val sol = InputReader(solution.fromSolution)      // what the solution prints
        val out = OutputWriter(solution.toSolution)       // what the solution reads; flush after each message
        ...
        return Verdict.OK
    }
}
```

The dialogue is shown in the test output, `<` marking lines sent to the solution and `>` lines it printed.
The dialog creates the class from `InteractorClass.template` / `InteractorClassKotlin.template`. Ready-made
interactions, as classes to choose or as one-line calls on the runner:

| Class | Call | What it does |
|---|---|---|
| `StdinInteractor` (the default) | `runner.stdin()` | you type what the solution reads; `@@@` starts the solution anew |
| `RunTwiceInteractor`, `RunTwiceMultiInteractor` | `runner.runTwice(input, expected, multiNumber)` | runs the solution on `first` + the test, then on `second` + what the first run printed (after the number of test cases for the "multi" kind), and gives the second output to the checker of the task |
| | `runner.external(command, inputFile, input)` | a setters' interactor program talking over its standard input and output (testlib style); its exit status is the verdict |
| | `runner.externalTool(command, inputFile, input)` | a setters' testing tool that starts the solution itself (Kattis, Code Jam); needs python |

Programs are run in the directory of the task. A task Competitive Companion reports as interactive is
created interactive.

### Archiving

*Archive Task* (Alt+F6) is for a whole contest. Its dialog shows the tasks of one contest, the one the current
task belongs to unless you pick another, with what to do with each ("All tasks" sets them all at once):

- **Skip** leaves the task alone, **Delete** removes it.
- **Archive** moves the task, with its folder, to the archive directory of the project under
  `<year.month>/<date> - <contest>/`.
- **Archive with tests** does the same and also keeps the task as a test of the library. Its sources, in a
  package of their own, its `task.json`, all its tests and a test class `<Task>Test` that runs the tester on
  them go to the test directory of the project (`testDirectory` in `chelper.properties`, which has to be a
  test source root) under `on<year_month>/on<date>_<contest>/<task>/`. Go through `tests/` there and delete
  the files of the tests that add nothing. With Gradle, declare the test data as an input of the test task,
  or it will not notice such changes:

  ```kotlin
  tasks.test {
      useJUnitPlatform()
      inputs.files(fileTree("src/test/kotlin"))
  }
  ```

*Delete Task* removes the current task alone, and *Restore Task* brings an archived one back.

### Getting tasks from the browser

The plugin listens on port 4243. [Competitive Companion](https://github.com/jmerle/competitive-companion)
sends tasks there out of the box (CHelper is one of its built-in targets): click its button on a problem
page and the task is created and its source opened, without questions. Use *Edit Task* to change settings
such as the test type afterwards. The problem URL is stored with the task.

The globe button on the CHelper toolbar switches the listener: a green dot on it means tasks from the browser
are taken, a grey globe means they are not. The listener is on when a project opens, unless the port is taken
already, which is what happens with a second CHelper project: switch it off in one project to switch it on in
the other.

Any program on the machine can send a task to the port, and so could a web page through the browser. Requests
that carry the origin of a web page, or are addressed to another host name than the local one, are refused;
the extension's requests are not affected.

### Submitting

*Submit Solution* (Alt+F9) builds the submission file and runs
[submitter](https://github.com/EgorKulikov/submitter) on it. The submission appears in the *Submissions* tool
window (right side): one card per submission, newest on top, with the problem name, the time and the current
status, tinted yellow while it is judged and then green or red by the verdict. A sound is played when the
verdict arrives (the toolbar of the window mutes it). A card links to the submission and the problem and can
show what submitter printed. The history is kept with the project.

`submitter` has to be on the `PATH`; otherwise set `submitterCommand` in `chelper.properties`. The language
names passed to it are `kotlinSubmitLanguage` (default `Kotlin`) and `javaSubmitLanguage` (default `Java`).
Log in beforehand with `submitter login <site>`.

The plugin sets `SUBMITTER_EVENTS` for submitter. A submitter that knows the variable reports the submission
address, the progress and the verdict as `##submitter {json}` lines on standard error, and the window follows
those. With an older submitter the window reads its ordinary output instead: the verdict is then told from the
colour of the line, or from its wording when the output has no colours.

## Rust

A project is treated as a Rust project when it is a
[rust-competitive-helper](https://github.com/rust-competitive-helper/rust-competitive-helper) workspace: a
cargo workspace whose root has `templates/main.rs`. The plugin then does what the `rust-competitive-helper`
command line tool does, with the same files, so both can be used on the same workspace. Inlining stays where
it is: the `build.rs` of a task crate writes the submission to `main/src/main.rs` whenever the task is built.

- **Tasks from the browser.** Competitive Companion's task is turned into the crate `tasks/<name>` from the
  templates of the workspace (`Cargo.toml`, `build.rs`, `src/main.rs`, `task.json`, `tests/N.in` and
  `N.ans`), the crate is added to the workspace members, and `main.rs` opens with the caret
  where the template has `$CARET`. No dialog. The plugin listens on port 4243, the tool on 4244, so they do
  not collide.
- **New Task** asks for a name, the test type, the number of sample tests and whether the task is
  interactive.
- **Running.** Each task gets a *Rust Task* run configuration that runs `cargo run --package <task>` and
  shows the tests in the test runner window: a node per sample test with its output and a diff for wrong
  answers, *Rerun Failed Tests*, and *Run* on a single test in the tree or on a `tests/N.in` file. Generated
  test sets enabled in `tester.rs` (stress, max test) run after the samples; a quiet set such as the stress
  test is one node. The selected configuration follows the task whose file is open, and the other way round.
  This needs a `tester` crate that has `tester::Task`, reports to the IDE when `CHELPER_TEAMCITY` is set and
  honours `CHELPER_TESTS`, `CHELPER_SKIP_TESTS` and `CHELPER_STRESS`, as the one in
  [rust_algo](https://github.com/EgorKulikov/rust_algo) does.
- **Edit Tests** shows the tests of the task (the `tests/<name>.in` and `.ans` files) in a dialog: change,
  add, remove, switch off. A test switched off is listed in `task.json` and skipped by runs from the IDE.
- **Parts of a task.** A task has no tester file of its own. `main.rs` sets up the tester, and a checker,
  an interactor, a stress set or extra generated tests are files that are used if they are there:
  `src/checker.rs`, `src/interactor.rs`, `src/stress.rs`, `src/extra_tests.rs`, each made from the template
  of the same name in `templates/`. The task's `build.rs` tells the compiler which of them exist. Without a
  checker answers are compared token by token; without an interactor an interactive task is talked to from
  the console, and a "run twice" task is run twice by the tester itself.
- **Edit Task** changes the name, contest, problem page and time limit (kept in `task.json`), the test type
  (the `TEST_TYPE` constant in `main.rs`, the two "run twice" kinds included) and whether the task is
  interactive (`TASK_TYPE`), and creates the parts you tick: a checker or an interactor of its own, extra
  tests. A part that is there is left as it is; to drop one, delete its file.
- **Stress Test** runs the stress set of the task, `src/stress.rs`, until a generated test fails, and keeps
  that test as `_1`, `_2`, .... The first press creates the file from the template and opens it to be written.
  A normal run does not stress.
- **Tasks with a `tester.rs`**, created before this, keep working: Edit Task then switches between the
  alternatives listed in that file, and Stress Test uses the stress set in it (adding the line that hands
  over to it if needed).
- **Copy Source** builds the task and copies `main/src/main.rs`.
- **Submit Solution** builds the task and runs `submitter <url> rust main/src/main.rs`, showing the
  submission in the *Submissions* tool window (see [Submitting](#submitting)); for sites the submitter does
  not know, the source is copied to the clipboard instead.
- **Archive Task** archives a contest, see [Archiving](#archiving): a solution goes to
  `archive/<year>/<month>/<date> - <contest>/`, and "Archive with tests" also turns the task with its tests
  into a test of the library under `algo_lib/tests` (`main.rs`, the parts the task has as modules, and a
  test that sets the tester up the way the task's `main` does). **Delete Task** removes the current task.

For a workspace inside WSL opened from Windows, cargo and the submitter are run inside that distribution, in
a login shell, so they have to be on the `PATH` there.

To debug a solution use the IDE's own run configuration for the crate's `main.rs`.

## Tests

`./gradlew test` starts a headless IDE.

- `KotlinInlinerTest` inlines the sample tasks from `src/test/testData/tasks` against a real Kotlin library,
  then compiles every generated `Main.kt` with the IDE's Kotlin compiler, runs it on the task's `.in` file and
  compares with its `.ans`. The results are also written to `build/inlined`. The library is taken from
  `../kotlin/src/main/kotlin` or from the `chelperTestLibrary` Gradle property:

  ```
  ./gradlew test -PchelperTestLibrary=/path/to/library/src/main/kotlin
  ```
- `PluginTest` does the same for a Java task, feeds what the tester really prints into the test runner
  window, and parses a Competitive Companion payload.
- `runtime/TesterTest` runs the tester itself: `run`, interactors, stress testing, selected tests, what it
  reports to the IDE.
- `RustTaskTest` creates and archives Rust tasks in a small workspace under `src/test/testData/rust`; pass
  `-PchelperTestRustWorkspace=/path/to/workspace` to take the templates from a real one.
- `TaskLayoutTest` and `SubmissionsTest` cover the files of a task and the submissions window.

## Layout

- `src/main` — the plugin (Java, with the Kotlin-specific parts in Kotlin); `net.egork.chelper.rust` is the
  Rust side and uses nothing but the platform, everything Java-specific is registered in
  `META-INF/chelper-java.xml`
- `runtime` — tester, checkers and the task model; packaged as the self-contained `chelper-runtime.jar`
- `extension` — the old Chrome extension, superseded by Competitive Companion
