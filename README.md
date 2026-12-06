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

The directory is named after the task. Tests can be edited as files or with *Edit Tests*. Tasks created by
versions before this layout (one json file per task, tests inside) keep working as they are.

```kotlin
class TaskA {
    fun solve(testNumber: Int, inp: InputReader, out: OutputWriter) {
    }
}
```

New task files come from `TaskClass.template` (Java) or `TaskClassKotlin.template` (Kotlin) in the project
root; edit them to taste.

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
  that test is then added to the tests stored with the task. A normal run does not use the generator. The first press of *Stress Test* creates the
  generator from `TestGeneratorClass.template` / `TestGeneratorClassKotlin.template`; press it again to run.
  A generated test may have no expected output, in which case only crashes and the checker's verdict count;
  to compare with a slow solution, compute the expected output in the generator. Stop the run with the
  stop button if nothing fails.

### Getting tasks from the browser

The plugin listens on port 4243. [Competitive Companion](https://github.com/jmerle/competitive-companion)
sends tasks there out of the box (CHelper is one of its built-in targets): click its button on a problem
page and the task is created and its source opened, without questions. Use *Edit Task* to change settings
such as the test type afterwards. The problem URL is stored with the task.

### Submitting

*Submit Solution* (Alt+F9) builds the submission file and runs
[submitter](https://github.com/EgorKulikov/submitter) on it, showing the output and the verdict in the Run
tool window. `submitter` has to be on the `PATH`; otherwise set `submitterCommand` in `chelper.properties`.
The language names passed to it are `kotlinSubmitLanguage` (default `Kotlin`) and `javaSubmitLanguage`
(default `Java`). Log in beforehand with `submitter login <site>`.

## Rust

A project is treated as a Rust project when it is a
[rust-competitive-helper](https://github.com/rust-competitive-helper/rust-competitive-helper) workspace: a
cargo workspace whose root has `templates/main.rs`. The plugin then does what the `rust-competitive-helper`
command line tool does, with the same files, so both can be used on the same workspace. Inlining stays where
it is: the `build.rs` of a task crate writes the submission to `main/src/main.rs` whenever the task is built.

- **Tasks from the browser.** Competitive Companion's task is turned into the crate `tasks/<name>` from the
  templates of the workspace (`Cargo.toml`, `build.rs`, `src/main.rs`, `src/tester.rs`, `task.json`,
  `tests/N.in` and `N.ans`), the crate is added to the workspace members, and `main.rs` opens with the caret
  where the template has `$CARET`. No dialog. The plugin listens on port 4243, the tool on 4244, so they do
  not collide.
- **New Task** asks for a name, the test type, the number of sample tests and whether the task is
  interactive.
- **Running.** Each task gets a *Rust Task* run configuration that runs `cargo run --package <task>` and
  shows the tests in the test runner window: a node per sample test with its output and a diff for wrong
  answers, *Rerun Failed Tests*, and *Run* on a single test in the tree or on a `tests/N.in` file. Generated
  test sets enabled in `tester.rs` (stress, max test) run after the samples; a quiet set such as the stress
  test is one node. The selected configuration follows the task whose file is open, and the other way round.
  This needs a `tester` crate that reports to the IDE when `CHELPER_TEAMCITY` is set and honours
  `CHELPER_TESTS`, as the one in [rust_algo](https://github.com/EgorKulikov/rust_algo) does.
- **Copy Source** builds the task and copies `main/src/main.rs`.
- **Submit Solution** builds the task and runs `submitter <url> rust main/src/main.rs`; for sites the
  submitter does not know, the source is copied to the clipboard instead.
- **Archive Task** moves the solution to `archive/<year>/<month>/<date> - <contest>/`, optionally turning the
  task with its tests into a test of the library under `algo_lib/tests`; **Delete Task** just removes it.

For a workspace inside WSL opened from Windows, cargo and the submitter are run inside that distribution, in
a login shell, so they have to be on the `PATH` there.

To debug a solution use the IDE's own run configuration for the crate's `main.rs`.

## Tests

`./gradlew test` starts a headless IDE. `RustTaskTest` creates and archives Rust tasks in a small workspace
under `src/test/testData/rust`; pass `-PchelperTestRustWorkspace=/path/to/workspace` to take the templates
from a real one. `KotlinInlinerTest` inlines the sample tasks from
`src/test/testData/tasks` against a real Kotlin library and writes the results to `build/inlined`; the library
is taken from `../kotlin/src/main/kotlin` or from the `chelperTestLibrary` Gradle property:

```
./gradlew test -PchelperTestLibrary=/path/to/library/src/main/kotlin
```

## Layout

- `src/main` — the plugin (Java, with the Kotlin-specific parts in Kotlin); `net.egork.chelper.rust` is the
  Rust side and uses nothing but the platform, everything Java-specific is registered in
  `META-INF/chelper-java.xml`
- `runtime` — tester, checkers and the task model; packaged as the self-contained `chelper-runtime.jar`
- `extension` — the old Chrome extension, superseded by Competitive Companion
