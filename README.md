# CHelper

IntelliJ plugin for competitive programming in Java, Kotlin, Rust, C++ and Python. It creates a task from its samples, runs
the solution against them, and builds a single source file for submission by inlining the library code the
solution uses.

Java and Kotlin tasks need IntelliJ IDEA (the plugin does the inlining itself). Rust tasks work in any
IntelliJ-based IDE, RustRover included: see [Rust](#rust). C++ and Python tasks do too, CLion and PyCharm
included: see [C++](#c) and [Python](#python).

For Visual Studio Code there is an extension of its own, in [`vscode`](vscode/README.md): it works on the
same Rust, C++ and Python projects, with the same tools of the project.

CHelper is distributed under the MIT licence, see [`LICENSE`](LICENSE). Two parts it carries have licences of
their own: `VariableGridLayout.java` (Oracle, GPL 2 with the Classpath exception) and the ASM library
inside the jar that checks for integer overflow (BSD 3-Clause).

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
*Tools | CHelper | Edit CHelper Project Settings* (the actions are also on the main toolbar). For a project
that is not set up yet the dialog comes filled in to fit it, so that pressing OK is enough to start: tasks go
to the `tasks` package of the project's source root, the language is Kotlin if the project has Kotlin, and
the reader and writer are `java.util.Scanner` and `java.io.PrintWriter`. The templates new tasks, checkers
and test generators are made from are written to `templates/` the first time; they are yours to change.
(For a Rust project see [Rust](#rust).)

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
    fun solve(testNumber: Int, inp: Scanner, out: PrintWriter) {
    }

    // What the task reads with and prints with is made here, and nowhere else.
    fun run(input: InputStream, output: OutputStream) {
        val inp = Scanner(input)
        val out = PrintWriter(output)
        try {
            val testCount = inp.next().toInt()
            for (i in 1..testCount) {
                solve(i, inp, out)
            }
        } finally {
            out.close()
        }
    }
}
```

The tester and the generated `main` give `run` the streams; `run` makes the input and the output, reads the
test cases, calls `solve` and closes the output. Nothing else touches the input and output classes, so for
classes of your own that are made or closed differently only the template changes. The test type
of a task (single test, number of tests first, until the end of input) only decides what `run` looks like
when the task is created; to change it afterwards, edit `run`. A task class without `run` is treated as
before: `solve` is called according to the test type stored with the task.

Templates live in the `templates` directory of the project. They are created with defaults when first
needed; edit them to taste. Templates a project still has in its root are moved there when the project is
opened. Java templates are named as below, Kotlin ones have `Kotlin` before the extension
(`TaskClassKotlin.template`). The set is the same as for [Rust](#what-a-workspace-provides):

| Template | What it is | Rust |
| --- | --- | --- |
| `TaskClass.template` | a new task | `main.rs`, `sites/` |
| `Main.template` | the submission: `%Input%`, `%Output%`, `%Locale%` and `%Solve%` are filled with pieces, `%IMPORTS%` and `%INLINED_SOURCE%` (and `%TASK_SOURCE%` in Kotlin) with the code | `main.rs` |
| `Snippets.template` | the short pieces, each after its `//=== <piece>` line: `single`, `multi_number`, `multi_eof` for `%Run%` of a task; `main/stdin`, `main/file_in`, `main/regex`, `main/stdout`, `main/file_out`, `main/locale`, `main/run` for the main (`%InputFile%`, `%OutputFile%` and `%Pattern%` are the task's). A piece the file does not have is the plugin's | `snippets.rs` |
| `UnitTest.template` | the test a task archived with its tests becomes (`%package%`, `%TestClass%`, `%TaskFile%`) | `library_test.rs` |
| `CheckerClass.template`, `InteractorClass.template`, `RunTwiceClass.template`, `TestGeneratorClass.template`, `TestCaseClass.template` | the optional parts of a task: `RunTwiceClass.template` is the interactor of a ["run twice"](#interactive-and-run-twice-tasks) task (`%package%`, `%InteractorClass%`) | `parts/` |

Besides the class and package names, a task template can use `%Run%`, the body of `run`
for the test type of the new task, and `%TestType%`, its name (`SINGLE`, `MULTI_NUMBER`, `MULTI_EOF`), for
templates that keep the type in a constant and dispatch on it themselves.

What `%Run%` becomes calls `next(): String` on the input for the "number of tests in the first line" test
type; a template for an input class without it reads the count its own way instead of using `%Run%`.

Tasks made from older templates, whose `run` takes the input and the output themselves, keep working. For
those, and for a task class with no `run` at all, the tester and the generated `main` make the two: the
input class needs a constructor taking an `InputStream` (and `next(): String` when there is no `run`), the
output class constructors taking an `OutputStream` and a `Writer`, and `close()`; if it buffers, give it a
`flush()`.

### Debug and release builds

A task is run in the debug build or in the release build. The debug build, the default, runs with
assertions on (`-ea`) and, for a Java task that asks for it, with integer overflow detection: the `+`, `-`,
`*`, `/`, unary `-`, `++`, `--`, `+=` and `-=` of `int` and `long`, and the casts to a narrower type (`long`
to `int`, `int` to `byte`, `short` and `char`, `double` and `float` to `int` and `long`), throw an
`ArithmeticException` that says what was computed where the result does not fit. That is in the solution and
in the library it uses, as the classes are loaded, so it also stops code that is meant to wrap: a cast of
200 to `byte`, of -1 to `char`, the `(lo + hi) >>> 1` of a binary search, a hash. Every method `hashCode()`
is left alone, and `overflowUnchecked` of `chelper.properties` names what else is, prefixes of class names
separated by commas (`overflowUnchecked=lib.hash.,lib.Random`); a run that leaves classes out says which.
Not checked either: what the compiler computes itself, an expression of constants; the classes of Java and
of Kotlin, and a class Kotlin compiled; the tester; a class whose loader does not ask the loader of the
program for its classes. It needs Java 11 or newer to run the tests (with an older one the run goes without
the check, and says so); a class of a Java newer than the check can read is left unchecked, and the run says
so. In the debugger *Step Into* on a line of arithmetic goes into the check: add `net.egork.chelper.overflow.*`
to the classes the debugger does not step into (Settings | Build, Execution, Deployment | Debugger | Stepping).
The release
build runs as the judge does, with neither. It is a setting of the task: the **Debug Build / Release Build**
button on the toolbar switches it for the current task and shows which build is on, and it is among the
task's settings (Edit Task and the run configuration, advanced). Other options for the JVM are the
*VM arguments* there; they come after what the plugin adds, so `-da` there switches assertions off in the
debug build too.

### Where the library is

What a submission takes from a library is decided by the package of a class (*Exclude packages* of the
project settings), not by where its source is: a library that is kept as a project of its own can be added
to the project of the tasks as a module (File | New | Module from Existing Sources), with the module of the
tasks depending on it, and its classes are inlined as those of the project itself are. The sources have to
be there: what comes as a jar of compiled classes cannot be inlined.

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

The interactor of a task is a choice of **New Task** and **Edit Task**, the same one in every language:

| Interactor | | Java, Kotlin | Rust, C++, Python |
|---|---|---|---|
| None | a task that is not interactive | | |
| Default | you type what the solution reads in the console; `@@@` ends it | `StdinInteractor` | |
| External | a program of the problem setters: its command line, kept in `task.json` as `externalInteractor`. With `{solution}` in it, it is a testing tool that starts the solution itself (Kattis, Code Jam) | `ExternalInteractor` | |
| Custom interactor | an interactor of your own, made from its template | a class, from `InteractorClass.template` | the part `interactor` |
| Run twice | an interactor that comes written, for the usual way of running a solution twice (`first` and the test, then `second` and what the first run printed); what the second run printed is checked as the output of the test. Yours to change: a constant at its top says that the test starts with the number of test cases | a class `<Task>RunTwice`, from `RunTwiceClass.template` | the part `run_twice` |

A task Competitive Companion reports as interactive is created with the Default interactor. The command of
an external one is only ever what you type in the dialog: a task that comes from the browser has none.

The program of **External** is run in the directory of the task (a program named with a path is looked for
there, a bare name on the `PATH`), with `{input}`, `{output}` and `{answer}` in its command replaced by the
test, a file it may write to and the answer of the test; an interactor that names none of them gets the
three as its last arguments, as testlib has it. It reads what the solution prints and prints what the
solution reads; exit code 0 accepts, anything else is a wrong answer with what it wrote to the standard
error as the reason. The command of an external interactor is run as it is written, with what the user who runs the task may
do: a task with one is to be trusted as its solution is, and so is `chelper.properties`
of a project that was not made here: `submitterCommand` and the command that runs Python are run as they
are written there. It is kept in `task.json`, and so comes back with a
task restored from an archive and is run for a task kept as a test; a task from the browser never has one.

An interactor can have the solution ended and started again by printing the line
`##chelper next`; it is then sent the rest of what that run printed and the line `##chelper end`.
`e2e/INTERACTION.md` has all of it: the order in which the tester of a Rust, C++ or Python project decides,
the arguments and placeholders, the verdicts.

The dialogue is shown in the test output, `<` marking lines sent to the solution and `>` lines it printed,
with a line `--- run 2 ---` where the solution is started again.

#### In a Java or Kotlin project

The tester runs the solution inside its own process, and an interactor is a class implementing `Interactor`.
The dialog shows the class chooser for **Custom interactor** and **Run twice**: type a name (it offers
`<Task>Interactor` or `<Task>RunTwice`) and the class is made from its template next to the task, by
*Create* or when the dialog is closed with a name that is not a class yet. A custom interactor:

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

An interactor that throws, on reading something the solution should not have printed, say, is a Wrong
Answer, with its stack trace before the verdict; if the solution itself had thrown by then, that is the
Runtime Error (so it is with the testers of the other languages: a solution that failed first is what is
reported). Not where it is the machine that gave out or the test that was interrupted (a
`VirtualMachineError` such as a stack overflow or no memory left, an `InterruptedException`, an `IOException`): that is a
Runtime Error, "interactor: ...", and so is a checker that throws where the interactor asks it
(`runner.check`), "checker: ...", unless the interactor catches what it threw, which comes to it as it is. An interactor class that cannot be created, one with no public constructor without arguments,
say, or whose class cannot be initialized, is a Runtime Error that says so: it tells nothing of the
solution. (An interactor of the other languages is a program, and one that cannot be started is a Wrong
Answer there, as any way of its ending with an error is.)

Ready-made interactions, as classes or as one-line calls on the runner for an interactor of your own:

| Class | Call | What it does |
|---|---|---|
| `StdinInteractor` (Default) | `runner.stdin()` | you type what the solution reads; `@@@` ends the interaction |
| `ExternalInteractor` (External) | `runner.externalInteractor(commandLine, input, expected)` | runs a program of the problem setters as described above; `runner.externalCommand()` is the command line of the task |
| `RunTwiceInteractor`, `RunTwiceMultiInteractor` | `runner.runTwice(input, expected, multiNumber)` | what the run twice template does, in one call: runs the solution on `first` + the test, then on `second` + what the first run printed (after the number of test cases for the "multi" kind), and gives the second output to the checker of the task |
| | `runner.check(input, expected, output)` | the checker of the task on an output: how an interactor of a run twice task ends |
| | `runner.external(command, inputFile, input)` | the older call for a setters' interactor: the test is written to `inputFile` in the directory of the task, the exit status is the verdict |
| | `runner.externalTool(command, inputFile, input)` | the older call for a setters' testing tool that starts the solution itself |

A task that names one of the ready-made classes, as tasks made before the choice do, runs as it did; the
dialog shows `RunTwiceInteractor` and `RunTwiceMultiInteractor` as **Run twice**, and any other class as
**Custom interactor** unless it was made by the **Run twice** choice, which `task.json` remembers as
`runTwice`.

The files of the program of an **External** task belong in the directory of the task and go where it goes:
to the archive, and into the test a task archived with its tests becomes (what the directory has besides
sources and tests is copied there).

What differs from the other languages, the solution being a part of the tester and not a program: no run is
stopped for taking too long (a solution that loops makes the test wait until you stop it, with an interactor as
without one; only a run that does not end after its input has is given up on, two seconds after an
external interactor has accepted and half a minute after a run was ended for the next one, and a testing
tool that does not end, after its own limit), and where an interactor is given "one time limit more" to ask for the next
run after a run has ended by itself, that is two seconds. A testing tool is given, in the place of
`{solution}`, a small python script that passes everything on to the solution, so python has to be
installed; the dialogue is shown for it too. A solution that throws is a runtime error, naming the run
("run 2") once the solution was started again, unless the program of the setters has rejected: then that is
the verdict.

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

*Log In to a Judge* (Tools | CHelper, in a project of any language) has submitter log in to a judge now, and
not at the first submission of a contest, where there is least time for it: some judges keep a session for
a short time only. It runs `submitter login <judge>` for the judge chosen from a list, the judge of the task
that is open first, and shows it as a card among the submissions, green once submitter has ended well
(yellow if it warned that it could not keep the session). What submitter has to ask for it, it asks through
the IDE, as for a submission. The card says what submitter said last, while it runs and at its end: a code
to enter at the judge, or "Already logged in", which is its word that it has a session stored, not that the
judge still takes it. That text, and the output of a login, are not kept with the history of the project:
only how it ended is. Neither a login nor a submission is started in a project that is not trusted (the
submitter is a program the settings of the project name), and the list of judges says which program it is.

Submitter keeps its sessions in `.submitter_cookies.json`, in the directory of the project, in plain text:
cookies, and for some judges the password or the API key themselves. Whoever has that file is logged in as
you. A new Rust, C++ or Python project ignores it for git; in an older one, and in a Java or Kotlin one, add
it to `.gitignore` yourself: a login says so where git would take the file.

`submitter` has to be on the `PATH`; otherwise set `submitterCommand` in `chelper.properties`. It is a command
line: quotes keep a path with spaces together, and what follows the program is given to it before the
address (`wsl --exec submitter` runs the one inside WSL; plain `wsl submitter` hands its command line to a
shell, and a problem whose address has an `&` in it is then not submitted; the same goes for a submitter that is
run through `ssh`, `cmd`, a shell or a `.cmd`/`.bat` script). The address is kept
percent-encoded: every character other than letters, digits and `. _ ~ : / ? # @ % = + , & -` is `%XX`. It is run on the
machine of the IDE, also for a project inside WSL (so on Windows it is the Windows `submitter` that is needed):
it opens pages in the browser. The language
names passed to it are `kotlinSubmitLanguage` (default `Kotlin`) and `javaSubmitLanguage` (default `Java`).

The plugin sets `SUBMITTER_EVENTS` for submitter. A submitter that knows the variable reports the submission
address, the progress and the verdict as `##submitter {json}` lines on standard error, and the window follows
those. With an older submitter the window reads its ordinary output instead: the verdict is then told from the
colour of the line, or from its wording when the output has no colours.

The variable is set to `ask`, which lets submitter ask the plugin what it would ask you in a terminal: a
login and a password the first time, cookies when a session has expired. The plugin shows the question as a
dialog, with what submitter says about where to get the answer, and gives it your answer; cancelling the
dialog ends the submission. So there is no need to log in beforehand. A submitter older than that cannot
ask here: the submission then fails saying that you are not logged in, and `submitter login <address of
the problem>` in a terminal is the way.

If submitter cannot be started, the card of the submission says which command was tried. For a site
submitter does not know, the submission is copied to the clipboard instead.

## Rust

A project is a Rust project when its `chelper.properties` says `language=rust`. The file is the same one a
Java or Kotlin project has, and **Edit CHelper Project Settings** edits it:

| Property | Default | |
|---|---|---|
| `defaultDirectory` | `tasks` | where the crates of the tasks are |
| `templatesDirectory` | `templates` | the templates tasks and their parts are made from |
| `archiveDirectory` | `archive` | where solutions are archived |
| `outputFile` | `main/src/main.rs` | the single-file submission that building a task writes |
| `enableUnitTests`, `testDirectory` | `false`, none | archiving a task with its tests, as a test in that directory |
| `cargoArguments` | none | extra arguments for cargo when it builds a task (`cargo run` with a tester that is a library), such as `--features x`; quotes keep an argument with spaces together |
| `submitterCommand`, `rustSubmitLanguage` | `submitter`, `rust` | how solutions are submitted |
| `memoryLimit` | `16384` | how much memory a solution may use when it is run here, in megabytes: the tester stops one that uses more, with a Runtime Error. Not a limit of a task: it keeps a solution that goes wrong from taking all the memory of the machine. `0` is no limit. Digits only, at most eight; anything else is reported and the default is used |
| `inputExtension`, `answerExtension` | `.in`, `.ans` | the files of a test (only in the file) |

Paths are relative to the project and stay inside it. A value that cannot be used is reported and replaced
by its default. Keys the plugin does not know are kept when it saves the file, and a change made to the file
by hand is picked up when the IDE sees it. The tasks directory cannot be changed in the dialog while it has
tasks: they are crates the workspace manifest names by their path. The tester of the workspace has to find
the tasks and their tests too, so it should read `defaultDirectory` and the two extensions from this file.

### Starting from nothing

In a project that has no templates yet, an empty directory or what `cargo init` made, the settings dialog
offers to create what tasks need (the box is ticked; OK does it):

- `templates/`: the templates of a task and of its parts, see [below](#what-a-workspace-provides);
- `algo_lib/`: the least of a library, to grow your own in: an `Input` over any reader with `read()` and
  `read_line()`, an `Output` over any writer with `print`, `println` and `flush`, and the test types. What a
  solution uses of it is put into its submission;
- `tester/`: the program that tests a task: `cargo run --package tester -- run <task>` builds the task and
  runs its solution on every test in a process of its own, giving it the test on the standard input, as the
  testers of the C++ and Python projects do. It knows nothing of the library, and a solution is the same
  program here and on the judge;
- `main/`: where the submission of the task built last is written (`main/src/main.rs`);
- `Cargo.toml`: a workspace of these, or, if the project has a manifest, the workspace section added to it.

Nothing that is there already is written over, and from then on all of it belongs to the project: the plugin
does not update it. Generated tests use the `rand` crate. The build script of a task takes the code that
assembles the submission from the
[rust-competitive-helper](https://github.com/rust-competitive-helper/rust-competitive-helper) repository
(cargo downloads it on the first build); it expects tasks one directory below the root and the submission
in `main/src/main.rs`, so for another layout the templates have to be changed.

The defaults are the layout of a
[rust-competitive-helper](https://github.com/rust-competitive-helper/rust-competitive-helper) workspace, and
a cargo workspace that has `templates/main.rs` and no `chelper.properties` is taken for a Rust project with
them. The plugin creates and archives tasks the way the `rust-competitive-helper` command line tool does,
with the same files, so both can create tasks in the same workspace. Such a workspace has a tester that
is a library its tasks call, with a `tester.rs` in every task: the plugin runs those tasks as before, with
`cargo run --package <task>`. It tells the two apart by `tester/src/main.rs`, which only a tester that is a
program has. Inlining stays where it is: the `build.rs` of a task crate writes the
submission whenever the task is built.

The plugin knows nothing about the library or the tester of a workspace. Everything a task is made of comes
from the workspace's templates, and what the plugin expects of a workspace is listed under
[What a workspace provides](#what-a-workspace-provides).

- **Tasks from the browser.** Competitive Companion's task is turned into the crate `tasks/<name>` from the
  templates of the workspace (`Cargo.toml`, `build.rs`, `src/main.rs`, `task.json`, `tests/N.in` and
  `N.ans`), the crate is added to the workspace members, and `main.rs` opens with the caret where the
  template has `$CARET`. No dialog. The plugin listens on port 4243, the tool on 4244, so they do not
  collide.
- **New Task** asks for a name, the test type, the number of sample tests and the interactor of the task
  (see [Interactive and "run twice" tasks](#interactive-and-run-twice-tasks)). The test type, and whether
  there is an interactor, pick the template pieces the task is made from; afterwards they live in the source
  of the task.
- **Running.** Each task gets a *CHelper Task (Rust, C++, Python)* run configuration that runs the tester of the workspace on it
  (`cargo run --quiet --package tester -- run <task>`; with a tester that is a library, `cargo run --package
  <task>`) and shows the tests in the test runner window: a node per test with its output and a diff for wrong answers,
  *Rerun Failed Tests*, and *Run* on a single test in the tree or on a `tests/<name>.in` file. The selected
  configuration follows the task whose file is open, and the other way round. A Rust task whose tester is a
  program is built first, in the Build window, with the warnings and errors of the compiler as a tree that
  leads to their places in the code; its tests are started only if it was built, and then build nothing
  (see `CHELPER_PROGRAMS` under [What a workspace provides](#what-a-workspace-provides) for which projects that is).
- **Debug Build / Release Build** on the toolbar switches the current task between the debug build and the
  release build (`cargo run --release`), and shows which one is on. Debugging always takes the debug build.
  The switch is what says which build it is: `--release` among the arguments for cargo is dropped, while a
  `--profile` there is used as it is, whatever the switch says.
- **Task settings.** Edit Task and the task's run configuration show the same settings: name, contest,
  problem page, time limit, the release build, and arguments for `cargo run` of this task (added after the
  `cargoArguments` of the project settings). They are kept in `task.json`. The run configuration saves
  them when it is applied, and only the ones changed in it. Edit Task also creates parts; the run
  configuration only shows which ones the task has.
- **Edit Tests** shows the tests of the task (the `tests/<name>.in` and `.ans` files) in a dialog: change,
  add, remove, switch off. A test switched off is listed in `task.json` and skipped by runs from the IDE.
- **Parts.** A part is an optional source file of a task: a checker, an interactor, a stress set, whatever
  the workspace offers. Each file in `templates/parts` is the template of a part, and creating the part
  copies it into the task: as the program `src/bin/<task>_<part>.rs` with a tester that is a program, as the
  module `src/<part>.rs` with one that is a library. A part that is there is left as it is; to drop one, delete its file.
- **Stress Test** runs the task in stress mode. The first press creates the part called `stress` and opens
  it to be written; after that the button runs it, and a generated test that fails is kept with the tests of
  the task as `_1`, `_2`, .... A normal run does not stress.
- **Copy Source** builds the task and copies the submission file (`main/src/main.rs`).
- **Submit Solution** builds the task and runs `submitter <url> rust <file>` on a copy of
  the submission file, showing the submission in the *Submissions* tool window (see
  [Submitting](#submitting)); for sites the submitter does not know, the source is copied to the clipboard
  instead.
- **Archive Task** archives a contest, see [Archiving](#archiving): a solution goes to
  `archive/<year>/<month>/<date> - <contest>/<task>.rs` and its description with its tests to `<task>.json`
  next to it; everything else of the task (its parts, other source files, the files of an external
  interactor, in whatever directories they are) goes to the directory `<task>/` there, under the paths it
  had in the task. Not kept is what is made again or kept otherwise: the inputs and answers of the tests
  (they are in the description) and the outputs of runs next to them, `tests/*.out`, the directories
  `target`, `build` and `.git` of the task itself, and every `__pycache__`. Whatever else `tests` holds, and
  a directory called `build` or a `.out` file deeper in the task, is kept. In `tests`, only the
  `.out` of a test that is there counts as the output of a run. A task with a file whose name has a `:` in
  it is not archived: rename the file. Restoring a task whose tests had names other than letters, digits
  and `_` numbers them anew, and the tests that were switched off stay switched off under the new names. A task with a test that is not
  UTF-8 text is not archived, and the message names the file. In the name of the contest's folder,
  characters that cannot be in a file name and control characters become `_`, and it is cut to 120
  characters. Archiving a task again replaces what was archived of it. An archive that was interrupted while it replaced an earlier one is put back by the next archive of that task. "Archive with tests", offered when the workspace is
  set up for it, also turns the task with its tests into a test; a task that cannot become one (see below)
  is left where it is, with a message saying why. **Delete Task** removes the current task.
- **Restore Task** makes tasks of archived solutions again: choose the `<task>.rs` files in the archive.
  The task comes back with what is in `<task>/` and, from `<task>.json`, its description and tests; an
  archive made before that file was kept gives a task with no tests, of the contest and the date of its
  folder, and one made when the other files were kept next to the solution as `<task>_<file>` is restored
  from those. The archive itself is left as it is.

For a workspace inside WSL opened from Windows, cargo is run inside that distribution, in a login shell, so
it has to be on the `PATH` there. The submitter is not: it is run on Windows, see
[Submitting](#submitting).

**Debug** on a task's run configuration hands the task to the Rust plugin, as a cargo configuration of its
own kind (`cargo run --package <task>`), which builds it and starts it under the debugger. With a tester that is a
program it is the solution itself that is debugged, reading the first of the tests a run would take from
its standard input; with one that is a library, the task with its tester, on all of them, their results
going to the console as plain text. It needs the Rust plugin, so it is
there in RustRover and in IDEA with that plugin installed.

A **run twice** task whose solution is debugged by itself (Rust with a tester that is a program, C++,
Python) is debugged run by run. Debug first runs the test with the tester, without a debugger, to have what
every run of the solution is sent (the tester leaves it in `target/chelper_debug/<task>/`, or
`build/chelper_debug/<task>/`, in a directory of that Debug, which is there until a Debug of the task that runs the test
so again, after its last session, removes it, as `<test>.<run>.in`; a file `<directory>.in_use` beside it says, to another IDE or
editor that has the project open, that it is read from, and is believed for a day. It is the test Debug
would take that is run so, a test that is a file: a task that has none is debugged as any other is. A task whose name is not a plain directory name, with
a `:` in it say, has no such directory: it is debugged reading the test as it is); then the first run is
debugged, reading "first" and the test as the part `run_twice` sends it, and once that session has ended
with 0 the second run is, in a session of its own ("`<configuration>` (debug, run 2)"). The run before
the debugger is not let run for as long as it likes, as a run of yours is: a solution that never ends is
stopped as one nobody watches is, at twice the time limit or two seconds over it, and what it was sent till
then is what its debug session reads. What the second run reads is
what the first one printed in the run that came before the debugger, in the debug build as well: not what it
printed in its debug session, so a value that was changed in the debugger, or a solution that does not print
the same every time, is not seen there. A run that fails or is stopped is the last, and a notification says
that the second was not debugged (a Debug of a run twice task that is asked for while an earlier one of it is still starting, running the
test or waiting for a session, is not started: a notification says so, and offers to debug anyway, for the
case that nothing comes of the earlier one. A session the IDE says nothing of for ten minutes is not waited
for any longer; a Debug that is started while such a session may still come, or anyway, has sessions that
are called otherwise, "… run 1, anew 1", as the IDE starts what is called the same once at a time). That a run was stopped is known by the
code its program ended with, which is not 0 in RustRover and CLion (as seen on Linux: where a debugger ends
a stopped program with 0, the second run is debugged after it), and in PyCharm by the tool, see below. (On Windows a
Rust task cannot be built while its program runs: stop a Debug of it that goes on before you debug the task
anew.) A run
that is started anew from its tab (Rerun) is not followed any more: the Debug is over with the run that was
ended for it, so Debug the task again instead; so is the first run of a Debug that another Debug of the same task has
taken the place of. If the first run fails without the debugger too, there is nothing for a second one to
read, and only the first is debugged: a notification says so, with what the run printed. If that run leaves nothing at all (the task does not build, say), a
notification shows what it printed and the solution is debugged reading the test as it is. The tester of a
project that was set up by an older plugin does not leave these files: the solution is then debugged reading
the test as it is, and a notification says so, once in a project while the IDE is open, until *Update
Project Files* has brought the tester up to date.

(The test is named to the tester as `CHELPER_TESTS` names tests: one whose name has a comma in it, or a
space at its start or end, is debugged reading the test as it is. In CLion the run before the debugger is of
the Debug build, and the debugger is given the first CMake profile that takes the configuration: keep a
Debug profile first for the two to be the same program.)

A **generated test**, one the part `extra_tests` makes, is debugged from the test tree: Debug on its node,
"Extra test 3" (Run there runs that test alone). There is no file of such a test, so the tester runs it
first, without a debugger, and leaves it in the directory of that Debug (`extra.in`, with its answer as
`extra.ans` if the task has a `brute` that made one), which the solution then reads under the debugger; a run twice task
is debugged run by run on it, as on a stored test. It needs a tester that knows `CHELPER_EXTRA_TESTS`
(*Update Project Files* in a project that was set up before), and a solution that is debugged by itself:
not a Rust task whose tester is a library (Run of such a test by itself is refused there, and with a tester
that is older, with a message that says so). The test is made anew by its number each time, so the program
that makes the tests is to print the same test for the same number, as its template does; a number there is
no test of any more is a test that failed. In a configuration a generated test is `extra/<number>` among its
tests ("Only tests"), and Rerun Failed Tests takes the generated tests that failed with the stored ones; a
debugger takes the first of the tests of its configuration, if that is a generated one (of a number up to
2147483647 in the plugin, and of fifteen digits in the extension; the testers take eighteen), and the first of
its stored tests, as the task has them, otherwise; what is written after `extra/` and is no number of a test
is a test that failed. (The run that comes before the debugger is a run of that test, with its `brute` and
the solution: it takes what they take.)

Only run twice tasks are debugged so. A task with an interactor of its own, or with an external one, is
debugged reading the test as it is, as before, though the tester leaves what its runs were sent as well
when it is told to.

### Updating the files of a project

The tester and the templates are files of the project: a project keeps the ones it was set up with, and a
newer plugin does not change them by itself, so what a new version brings in them (a faster stress run, say)
reaches a project only when they are updated. **Tools | CHelper | Update Project Files** compares them with
what a new project is given today, for a Rust, C++ or Python project:

- a file that is, to the letter, a version an earlier plugin gave (the plugin keeps the SHA-256 of every
  version of every such file, `starter/history.txt` in its resources) was not changed by anybody, and is
  replaced; line ends do not count;
- a file a new version has more is added, in a crate (or among the tools) whose other files are there;
- a file that was changed in the project stays as it is. So do the other files of its crate (for C++ and
  Python: of `tools`, with `CMakeLists.txt`): they work together, and half a new tester is none. *Show
  differences* opens each of them next to the one a new project is given, to carry over what is wanted.

`Cargo.toml` of the workspace, `.gitignore`, the file the submission is written to and the tasks that are
there already are not touched. When a project is opened whose files are not the ones of the plugin, the same
is offered in a notification, once for a version of the plugin's files (*Not now* is remembered).

### What a workspace provides

- **A submission of its own**: Submit and Copy Source read a file of their own, which the `build.rs` of the
  task writes when `CHELPER_SUBMISSION` of the environment names one (see `templates/build.rs` of a new
  project). A workspace whose `build.rs` does not do that keeps working through the shared output file,
  where running another task while a submission is built can change what is submitted: take the lines from
  the starter.
- **Task templates**, as the command line tool uses them: `templates/main.rs`, `Cargo.toml`, `build.rs`,
  `sites/<site>.rs`, the pieces for the test type and for input and output, with their `$TASK`, `$SOLVE`,
  `$CARET` and other placeholders. The short pieces (`single`, `multi_number`, `multi_eof`, `classic`,
  `interactive`, `main/stdin`, `main/stdout`, `main/file_in`, `main/file_out`, `main/regex`) are either a
  file each, `templates/<piece>.rs`, as the command line tool has them, or sections of one file,
  `templates/snippets.rs`, each after its `//=== <piece>` line; a file of its own wins.
- **Part templates** in `templates/parts/<part>.rs`, with `$TASK`. With a tester that is a program, a part
  is a program too, `src/bin/<task>_<part>.rs` of the crate of the task (the name of the task is in it so
  that no two programs of the workspace have one name), started by the tester the way the parts of a C++
  task are: `checker`, `interactor`, `run_twice`, `stress`, `extra_tests` and `brute`. With a tester that is a library a
  part is the module `src/<part>.rs`, and how it gets used is the workspace's business.
- **A tester that talks to the IDE.** The tester, or with a tester that is a library the task itself, is
  told through its environment:
  - `CHELPER_TEAMCITY`: report tests as TeamCity service messages. A test kept in files is started with
    `locationHint='chelper-rust://<task>/<test name>'`: that is what opens its file, and what
    *Rerun Failed Tests* takes the name of the test from, so the node itself can be called anything. A
    generated test is reported with `locationHint='chelper-extra://<task>/<number>'`, which opens the
    program that makes it, and is what the plugin runs and debugs it by itself by (the extension goes by
    what it is called, "Extra test <number>"); so is a number that was asked for and has no test.
  - `CHELPER_TESTS`: comma separated names of the tests to run, and nothing else (but the generated tests
    that `CHELPER_EXTRA_TESTS` names); a test named here is run
    even if it is switched off. A test name is the name of its input file without the extension, so it has
    no comma in it.
  - `CHELPER_EXTRA_TESTS` (a tester that is a program only): comma separated numbers of the generated tests
    to run, and no others; the stored tests are then only those `CHELPER_TESTS` names. With
    `CHELPER_RUN_INPUTS` the generated test is left in that directory as `extra.in`, and its answer, if it
    has one, as `extra.ans`: what a debugger is given.
  - `CHELPER_SKIP_TESTS`: comma separated names of tests that are switched off. The plugin sets it only
    when it does not set `CHELPER_TESTS`.
  - `CHELPER_RUN_INPUTS` (a tester that is a program only): a directory, from where the tester is started (the root of the project, when it
    is the plugin that starts it); what an interactor (the part
    `run_twice` among them) sends every run of the solution on a test is left there, as
    `<test>.<run>.in`, and what the solution printed, where the tester keeps it (a run twice task whose runs
    were both made), as `<test>.out`, which the file by the test is not changed for; what a generated test
    before it left there under the same name may remain (not in a stress run; a run that is told this is stopped as one nobody watches
    is; a run that was to be started has a file, also one that could not be). It is for one test at a time: Debug names the one it runs so, a stored test or, by `CHELPER_EXTRA_TESTS`, a generated one. The tests a program makes are all called `extra` there, each
    over the one before, and nothing is left of a testing tool, which runs the solution itself. Debug of a run twice task sets it, on a run of one test that comes before the
    debugger, and gives every run that file to read.
  - `CHELPER_STRESS`: generate tests from the stress part until one fails, and keep that one as
    `tests/_<n>.in` (and `.ans`), `n` being the first number not taken. The plugin sets neither of the two
    above then.
    The tester of a Rust project runs ten generated tests at a time (`CHELPER_STRESS_WORKERS` says
    another number, 1 to 32), each by a worker with files of its own: worker k of n runs the tests k,
    k + n, k + 2n, .... The first failure any of them comes to ends the run and is the test that is
    kept; it need not be the one with the smallest number. The other workers end the test they are at
    first.
    A worker of a Rust project does not start the programs of the task for every test: the solution,
    the stress set, the brute and the checker are each started once, with `CHELPER_SERVE` set, and
    asked for one test after another, which is some twenty times as many small tests a second. A
    program is asked this way if its source has the text `CHELPER_SERVE`, as the ones made from the
    templates have (`templates/main.rs`, `templates/parts/stress.rs`, `brute.rs`, `checker.rs`); a
    task made before that, or a part written without it, is started for every test as before, each
    program by itself. A request is a line of the program's standard input with tabs between its
    fields (the stress set: the number of the test and the file to print it to; the solution and the
    brute: the file of the test and the file to print to; the checker: the test, what the solution
    printed and the answer), and the program answers with the line `##chelper ok`, or a checker that
    does not accept with `##chelper wrong <reason>`; `tester/src/serve.rs` has all of it. A test that
    fails this way, or whose program ends or takes too long, is run once more by programs started for
    it alone, and that run is the one that is shown and kept. A program that is asked keeps what it
    keeps between tests, a static say, which it does not on the judge: a test that fails among the
    others and passes alone is reported as such. `CHELPER_STRESS_SERVE=0` has every program started
    for every test.
    The testers of C++ and Python projects take the same two variables and run ten tests at a time
    as well (fewer by themselves on a machine with fewer than ten cores), but never keep a program
    from one test to the next: where the system can copy a running
    program (fork: Linux, macOS, WSL), each program of the task is started once and makes a copy of
    itself for every test, and the copy runs the test and ends. Nothing in a task or a template has
    to be written for it. For C++ that is `tools/serve.cpp`, which the build links into every
    program of a task (never into a submission), which does nothing unless `CHELPER_SERVE` is set,
    and which takes over before anything of the program is run: the globals of the program are made
    in the copy, so one that takes its seed from the clock has another seed in every test (it needs
    glibc or macOS; with another C library the programs are started for every test). For Python it
    is `python tools/chelper.py serve <part> <program>`, which also imports once and for all its
    copies the modules of the standard library that the program imports at its very top, before any
    other statement. A Python program that cannot be ended as a copy the way an interpreter ends it
    (one with a `__del__`, or that leaves a thread running), or that has a module named as one of
    Python's own, is started for every test instead. Several times as many small tests are run in
    a second that way, in both languages (four to six times with ten workers where it was
    measured). A seed taken from an address is the same in every copy of one program, unlike one
    taken from the clock or from the number of the test. A test that does not pass is run
    once more, each program started for it alone, and that run is shown and kept. It is the same
    test, what the generator printed (unless it is the generator that failed, which is then run
    anew). One the solution was too slow for is run again with the other workers waiting, so that
    the time is its own; it, one that took too much memory, and one that could not be run at all,
    are no failures if they pass then, while a program that ended badly as a copy and well alone is
    reported as one that does not do the same thing every time. The answer of a test that is kept is
    one the brute made started for that test. With `CHELPER_STRESS_SERVE=0`, and on Windows,
    the workers start the programs for every test. A task with an interactor is run one test at a
    time by programs started for each.
  - `CHELPER_PROGRAMS` (Rust only): the plugin has built the task itself, with the arguments the tester
    gives to cargo, shown that build in the Build window, and names the programs it left:
    `<name>=<file>` separated by commas, a name being the name of a program of the task (`a_sum`,
    `a_sum_checker`). If the solution is among them and every file is there, the tester runs them as they
    are and builds nothing. That is a build saved and not only a line: every build of a task has something
    to do, its build script writes the submission anew. Programs are not named if a name or a file of
    them has a comma in it, or a name an equals sign: the tester builds then, a second time and without
    a word.
  - `CHELPER_BUILT` (Rust only), set after that build whether its programs are named or not: the build
    was shown already. A tester that has to
    build after all builds without showing what cargo says; if that build fails, it builds once more in the
    open. The plugin builds first only in a project whose tester knows `CHELPER_PROGRAMS` (its source is
    looked at); a project with an older tester, or with a tester that is a library, is run as it always
    was, and builds in the console of the run. A project whose tester is a program already gets the build
    into the Build window by taking `tester/src` of a new project; one whose tester is a library has its
    tasks and templates written for that library, and stays as it is.
    While the task is being built there is no run yet to stop: the build is stopped by Stop of the
    Build window, or by cancelling "Building <task>" in the status bar. A run that was not built first
    is given both variables empty, which is as if they were not there.
  - `RUST_BACKTRACE=1` is set as well, so that a panic comes with its stack trace.

  The plugin shows a diff for a failed test that is reported as a `comparisonFailure` with `expected` and
  `actual`. When the run ends it re-reads the directory of the task, so whatever the tester wrote there,
  such as the output of a test as `tests/<name>.out`, shows up; Edit Tests removes `<name>.out` together
  with a test it removes. Debugging runs the solution itself with the first of its tests on the standard
  input (a run twice task: run by run, each reading what it is sent, see Debug above; the run that comes
  before the debugger leaves what the solution printed with what the runs were sent, and not in `tests`); with a tester that is a library, the same program as a run with the same variables except
  `CHELPER_TEAMCITY`.
- **For "Archive with tests"**: unit tests switched on in the project settings, with their directory
  (`algo_lib/tests`, say). With a tester that is a program the task is kept as an example of the crate the
  tests are of, a program cargo builds with it: its source goes to `<directory>/../examples/<task>.rs`, its
  parts to `examples/<task>_<part>.rs`, its description and tests to `<directory>/<task>/task.json` and
  `<directory>/<task>/tests/`. `cargo run --package tester -- tests` runs every task kept so, and the
  starter's `algo_lib/tests/kept_tasks.rs` does that as one test of `cargo test`. With a tester that is a
  library the workspace needs a template `templates/library_test.rs`: the test is written to
  `<directory>/<task>.rs` and the tests of the task move to `<directory>/<task>/`; in the template `$TASK`
  is the task, `$TIME_LIMIT` its time limit and `$MAIN` the source of the task. Either way the source is
  made to stand on its own outside its crate:
  - a module `main.rs` keeps in another file of `src/` is put in place (`mod x;`, `pub mod x;` become
    `mod x { ... }`), a part or not;
  - `#[cfg(feature = "...")]` is removed, whatever the feature, so that what is for running locally is
    switched on, and `#[cfg(not(feature = "..."))]` becomes `#[cfg(any())]`, which switches off what is for
    the judge;
  - `#[cfg(<part>)]` is removed for a part the task has and becomes `#[cfg(any())]` for one it does not
    have; `#[cfg(not(<part>))]` the other way round.

  Only these plain attributes are understood. A task is refused, and stays where it is, if a feature or a
  part is used in a condition written another way (`all(...)`, `any(...)`, `cfg_attr`, `cfg!`), if a module
  it names is in a file that is not `src/<module>.rs` or has modules in files of its own, or if it has a
  `src/tester.rs` while the templates have no `tester.rs`: such a task was made from older templates.

## C++

A project is a C++ project when its `chelper.properties` says `language=cpp` and it has a `CMakeLists.txt`.
As with Rust, the project builds and tests its tasks itself, with tools that are files of the project; the
plugin creates the files and starts the build. **Edit CHelper Project Settings** on a project that is not set
up yet offers the language, and creates what a new project needs:

```
CMakeLists.txt        a program for every task and every part of one
tools/tester.cpp      runs a solution on its tests
tools/inliner.cpp     writes the single file to submit
tools/chelper.cmake   builds a task and runs it: what the plugin starts
tools/settings.cmake  reads the directories below from chelper.properties
templates/            main.cpp, snippets.cpp, sites/default.cpp, parts/
library/              the headers solutions include
tasks/<task>/         main.cpp, task.json, tests/<name>.in and .ans, the parts
output/main.cpp       the submission of the task built last
```

All of it belongs to the project once it is there, and nothing is written over. The settings are the ones of
a [Rust](#rust) project, with `cmakeArguments` and `cppSubmitLanguage` in place of `cargoArguments` and
`rustSubmitLanguage`; the build reads `defaultDirectory`, `outputFile`, `enableUnitTests` and `testDirectory`
from the file, so a change there needs nothing else. It has been run with GCC and Clang on Linux and with
Visual Studio on Windows.

- **A task** is `tasks/<task>/main.cpp`: a plain program that reads standard input, as the judge runs it.
  It is made from `templates/main.cpp` with the pieces of `templates/snippets.cpp`, the same set as for
  [Rust](#what-a-workspace-provides): `single`, `multi_number`, `multi_eof`; `classic`, `interactive`;
  `main/stdin`, `main/file_in`, `main/regex`; `main/stdout`, `main/file_out`. `LOCAL` is defined when it is
  built here. A task that reads or writes a file does so under `#ifndef LOCAL`, on the judge only: here it
  uses the standard streams like any other.
- **Running** a task runs `cmake -DTASK=<task> -DCONFIG=Debug|Release -P tools/chelper.cmake`, which
  configures the project in `build/<config>` the first time (with `cmakeArguments` of the project settings,
  such as `-G Ninja` or `-DCMAKE_CXX_COMPILER=clang++`), builds the task and starts the tester, and ends with an error if a test failed. The same
  command works in a terminal. *Debug Build / Release Build*, *Edit Task*, *Edit Tests* and the test runner
  window are the ones of Rust.
- **The tester** runs the solution in a process of its own on every test, with the time limit of
  `task.json`: a crash is the verdict of that test and nothing more, and so is a run that took longer than
  the limit. No run of a task you are working on is stopped for its time, in any of the languages: a slow
  solution is let run to its end and is a Time Limit then, and one that never ends runs until you stop the
  run. Only runs nobody watches are stopped, at twice the limit or two seconds over it if that is later: those
  of a task kept as a test, the generated tests of a stress run, and the trial the Python tool makes of a
  submission it wrote (a trial that was stopped is said, "was not tried to the end", and the submission is
  written all the same). What does stop a run is the
  memory it takes: more than `memoryLimit` of the project settings, 16 GB unless you say otherwise. What the solution
  printed is left in `tests/<name>.out`. It reports to the test runner window the way the Rust tester does.
- **Parts** are programs next to the solution, made from `templates/parts` by *Edit Task*:
  - `checker.cpp` is started as `checker <test> <output> <answer>` and accepts by ending with 0. Without
    it the output is compared with the answer word by word.
  - `interactor.cpp` talks to the solution of an interactive task through its standard streams and
    accepts by ending with 0. Without it you are the interactor, typing in the console; `@@@` ends it.
  - `run_twice.cpp` is an interactor that comes written, for a task whose solution is run twice; the
    interactor of the task is chosen in *New Task* and *Edit Task*, see
    [Interactive and "run twice" tasks](#interactive-and-run-twice-tasks).
  - `stress.cpp` prints a test, given its number; *Stress Test* runs the solution on such tests until one
    fails and keeps that one as a test. Ten are run at a time (fewer on a machine with fewer cores),
    and where a program can be copied as it runs the programs are not started for every test, see
    `CHELPER_STRESS` under
    [What a workspace provides](#what-a-workspace-provides).
  - `extra_tests.cpp` prints tests that are run after the ones in files every time, a maximal test for
    instance: started with no arguments it says how many it has, with a number it prints that one.
  - `brute.cpp`, a slow solution that is right, gives the answers of the tests the two above print.

  Checkers and interactors written with `testlib.h` follow the same conventions and work as they are.
- **The submission** is `main.cpp` with every `#include "..."` it finds next to the file or in `library/`
  put in place, once, with what is under `#ifdef LOCAL` left out, and without what the solution does not use
  of the included files. That last part is done by name, with no compiler at hand, and errs on the side of
  keeping:
  - what can go is a whole declaration of a namespace: a function, a class, an alias, a variable, a macro.
    Nothing is taken out of a class or a function, and nothing out of `main.cpp` itself;
  - a declaration stays if its name occurs anywhere in what stays; operators, specializations and members
    defined outside their class stay with the types they are about;
  - a variable whose making may do something (initialized by a call, or of a class with a constructor of
    its own) always stays, and so does anything of an unusual shape or under a conditional directive.

  A header with the line `// chelper: keep` is put in whole; one that is found only in ways a name does not
  show (a macro that pastes names together) needs that. `-DCHELPER_REMOVE_UNUSED=OFF` among the
  `cmakeArguments` switches the removal off. **Copy Source** and **Submit Solution** also compile the
  submission, without `LOCAL`, and stop if it does not compile: what you submit is not what the tests ran,
  and this is where something that was left out but needed shows.
- **Debug** on a task's run configuration hands the task to CLion as a *CMake Application*: the program
  `<task>`, which is the solution itself, with the first test a run would take as its input. It needs CLion
  (it is CLion that builds it, its own way, from the same `CMakeLists.txt`). The runs of a run twice task are
  debugged one after the other, as for [Rust](#rust).
- **Archive Task**, **Restore Task** and tasks from the browser work as for Rust; solutions are submitted as
  `c++`. **Archive with tests**, when "Archive tasks with their tests" is on in the project settings, also
  keeps the task as it is, with its tests, in the test directory (`library_tests/<task>/`). Every task there
  goes on being built, as the program `test.<task>`, and is a test of the CMake project:
  `cmake -DACTION=tests -P tools/chelper.cmake` (or `ctest` in the build directory, or CLion's own test
  runner) runs the old solutions on their tests, which is how a change of the library that breaks one is
  seen.

## Python

A project is a Python project when its `chelper.properties` says `language=python` and it has
`tools/chelper.py`. That one file, which needs Python 3.8 and nothing but the standard library, is what a
Python project has for tools: it runs a solution on its tests and writes the single file to submit. **Edit
CHelper Project Settings** on a project that is not set up yet offers the language, and creates what a new
project needs:

```
tools/chelper.py      runs a task on its tests, writes its submission: what the plugin starts
templates/            main.py, snippets.py, sites/default.py, parts/
library/              the modules solutions import
tasks/<task>/         main.py, task.json, tests/<name>.in and .ans, the parts
output/main.py        the submission of the task run last
```

The settings are the ones of a [Rust](#rust) project, with `pythonCommand` and `pythonSubmitLanguage`
(`pypy3` unless you change it) in place of `cargoArguments` and `rustSubmitLanguage`. `pythonCommand` is the
command that runs Python, `pypy3` or `py -3` for instance; left empty it is `python3`, and `python` on
Windows. It runs the tool, and the tool runs the solutions with the same Python.

- **A task** is `tasks/<task>/main.py`, a plain program that reads standard input, made from
  `templates/main.py` with the pieces of `templates/snippets.py` (the same set as for the other languages,
  each starting at its `#=== name` line). A classic task gets an `input()` that reads `sys.stdin` directly.
  The project is on the path of a solution, so a module of it is imported by its place:
  `from library.dsu import DSU` is `library/dsu.py`. `CHELPER_LOCAL` is in the environment of a solution
  run here; a task that reads or writes a file does so only without it, on the judge.
- **Running** a task runs `python3 tools/chelper.py run <task>`, which also works in a terminal. Every test
  is a process of its own with the time limit of `task.json`; the tests are reported to the test runner
  window as for Rust. *Edit Task*, *Edit Tests*, *Stress Test* and running one test are the same too.
- **Parts** are the ones of [C++](#c), as programs in Python: `checker.py`, `interactor.py`,
  `run_twice.py`, `stress.py`, `extra_tests.py` and `brute.py`, started the same way and accepting by ending with 0.
- **The submission** is `main.py` with the modules of the project it imports put in. A module imported as
  `from module import names` is written out where it is first imported, once, with what it imports itself
  before it, and the import goes: the submission reads as one program. Of such a module the functions,
  classes, plain variables and imports that nothing names are left out; a statement that does something (a
  call, a loop, an `if`) always stays, and so does a variable whose value is made by a call. An
  `if __name__ == "__main__":` of a module is dropped.

  Written out, a module shares its global names with the solution, so it is put in *as a module* instead,
  its source in a string that Python imports it from exactly as it is, whenever that could matter: when it
  is imported as `import module`; when a global name of it means something else in the solution or in
  another module; when it redefines a builtin, `input` say, that somebody else uses without importing it
  from there; when it looks at its own `__name__`. The modules such a module imports are put in the same
  way.

  A module with the line `# chelper: keep` is put in whole, and `removeUnused=false` in `chelper.properties`
  switches the leaving out off. **Copy Source** and **Submit Solution** also run the submission on the tests
  of the task, in a directory of its own, away from the project: if it dies there on a test the solution
  itself survives, something it needs was left out, and it is not handed on. The answers are not looked at.
- **Debug** on a task's run configuration hands the task to PyCharm, or to the Python plugin, as a *Python*
  configuration: the solution, run from the project, with the first test a run would take as its input.
  The runs of a run twice task are debugged one after the other, as for [Rust](#rust). (What the debugger
  is started on is the tool, `tools/chelper.py debug <task> [test [file]]`, which runs the solution in its
  own process reading the test, or the file that is given in its place, through `sys.stdin` and through
  the standard input itself, in the encoding the standard input has there. PyCharm ends a program it is told
  to stop with 0, so the tool says that a run came to its end with a file beside the one it read,
  `<file>.ended`, and the second run is debugged after a first one that left it: not after one that was
  stopped, nor after one that ended the process past Python, with `os._exit`.)
- **Archive Task**, **Restore Task** and tasks from the browser work as for Rust. **Archive with tests**
  keeps the task as it is in the test directory (`library_tests/<task>/`), and
  `python3 tools/chelper.py tests` runs every task there on its tests: a change of the library that breaks
  an old solution is seen.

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
  `-PchelperTestRustWorkspace=/path/to/workspace` to take the templates from a real one, and with it
  `-PchelperTestRustCargo=/path/to/build/in` to have cargo compile the test a task is archived as.
- `RustStarterTest` sets up empty Rust projects from the starter the plugin ships
  (`src/main/resources/starter/rust`, whose `files.txt` lists its files); with `-PchelperTestRustCargo` it
  also builds and runs a task there and compiles the submission.
- `CppTaskTest` sets up an empty C++ project from its starter (`src/main/resources/starter/cpp`), makes,
  archives and restores tasks, and, where cmake and a compiler are there, builds and runs one on its tests:
  the submission without what it does not use, generated tests, stress testing, and a task archived with
  its tests run as a test of the project.
- `PythonTaskTest` does the same for a Python project (`src/main/resources/starter/python`), and, where
  `python3` is there, runs a task with `tools/chelper.py`: modules written out and put in as modules,
  what is left out, the submission that is refused when it lacks something, generated tests, stress testing.
- `TaskLayoutTest` and `SubmissionsTest` cover the files of a task and the submissions window.

### End to end

`e2e/scenario.json` describes one walk through the life of a task (set up a project, create the task, solve
it, run, submit, fail, stress, archive, restore) for Rust, C++ and Python; `e2e/README.md` says what each
step checks. Three things do that walk, each with its own code:

- `ScenarioTest` here, with the real tools of each language and no IDE window;
- the extension in a real Visual Studio Code (`npm run integration` in `vscode/`, which also starts a
  debug session for each language, and `npm run smoke`, which goes through the user interface);
- `smoke/`, a Gradle build of its own that starts the real RustRover, CLion and PyCharm with the plugin
  installed and checks that a project is set up, a task from the browser is created, run, copied and
  debugged up to a breakpoint: `./gradlew -p smoke test` after `./gradlew buildPlugin`. The IDEs are
  downloaded to `~/.cache/chelper-smoke` (some 20 GB), and start a trial licence of their own.

The last two open windows. `e2e/docker/run.sh [all|plugin|vscode|smoke]` runs everything in a container
with a display of its own instead, from a copy of the sources.

## The Visual Studio Code extension

`vscode/` is the extension. It has no code in common with the plugin, and the same starters: `npm run
compile` copies `src/main/resources/starter` into it.

```
cd vscode
npm install
npm test               the logic, without an editor; runs a Python task for real if python3 is there
npm run integration    downloads Visual Studio Code and drives the extension in it (needs a display)
npm run package        chelper-<version>.vsix
```

## Layout

- `src/main` — the plugin (Java, with the Kotlin-specific parts in Kotlin); `net.egork.chelper.rust` is the
  Rust, C++ and Python side and uses nothing but the platform, everything Java-specific is registered in
  `META-INF/chelper-java.xml`
- `runtime` — tester, checkers and the task model; packaged as the self-contained `chelper-runtime.jar`
- `extension` — the old Chrome extension, superseded by Competitive Companion
