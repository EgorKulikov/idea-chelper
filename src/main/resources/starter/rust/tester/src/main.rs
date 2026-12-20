// The tester of the tasks: builds a task and runs its solution on its tests, each in a process of
// its own that reads the test from its input, the way a judge does, and says which passed. It is
// started in the root of the workspace, by the IDE and by you:
//
//     cargo run --quiet --package tester -- run <task> [--release] [-- <arguments for cargo build>]
//     cargo run --quiet --package tester -- tests [--release] [-- <arguments for cargo build>]
//
// "run" builds the package of the task, <tasks directory>/<task>, and tests it. The programs of a
// task are <task> itself, the solution (src/main.rs), and its optional parts, each a file of
// src/bin: <task>_checker.rs, <task>_interactor.rs, <task>_run_twice.rs (an interactor of a task
// whose solution is run twice), <task>_stress.rs (prints a test to look for a failing one),
// <task>_extra_tests.rs (prints tests that are run every time) and <task>_brute.rs (a slow
// solution that is right). The tests are tests/<name>.in with the answer in tests/<name>.ans if it
// is known; what the solution printed is left in tests/<name>.out. The time limit, whether the
// task is interactive and the program of the problem setters it is tested with, if there is one,
// is what its task.json says.
//
// A run is not stopped for taking longer than the time limit: it is let run to its end, and is a
// Time Limit then. The runs nobody watches are stopped, at twice the time limit, or two seconds
// over it if that is later: the runs of a task kept as a test (the tests action, or CHELPER_KEPT
// in the environment) and the runs of the generated tests of a stress run. A run that holds more
// memory than "memoryLimit" of chelper.properties says (megabytes; 16384 without, none at 0) is
// stopped wherever it is run, and is a Runtime Error. A tester that is stopped (SIGINT, SIGTERM,
// SIGHUP), or whose launcher is gone, stops what it has started.
//
// How the parts are started:
//     <task>_checker <the test> <what the solution printed> <the answer>
//                                    accepts by ending with 0; what it printed is the reason
//     <task>_interactor <the test> <a file it may write to> <the answer>
//                                    its input is what the solution prints and the other way
//                                    round; accepts by ending with 0, and what it said on its
//                                    error stream is the reason if it does not
//     <task>_run_twice               the same
//     <task>_stress <number>         prints the test of that number: 1, 2, 3, ...
//     <task>_extra_tests [<number>]  prints how many tests it has, or the test of that number
//     <task>_brute                   reads a test, prints its answer
//
// How the solution is given a test, the first of these that applies:
//  1. "externalInteractor" of task.json is a command: a program of the problem setters, started in
//     the directory of the task. The command is split the way a shell splits it; {input}, {output}
//     and {answer} in it are the test, a file that may be written to and the answer of the test.
//     With {solution} in it, which is replaced by the program of the solution, it is a testing
//     tool that starts the solution itself: the test is its input, what it prints is shown, it
//     accepts by ending with 0 and the end of what it printed is the reason if it does not. It may
//     run for ten times the time limit and ten seconds more; nothing is left in tests/<name>.out.
//     It and what it starts are stopped together, when it ends and when it is stopped.
//     Without {solution} it is used in the place of the interactor part, and is given the three
//     files at the end of its command if the command names none of them.
//  2. The part run_twice: an interactor. When it accepts, what the last run of the solution
//     printed is the output of the test: checked by the checker or against the answer, and left
//     in tests/<name>.out. The part interactor is not used then.
//  3. The part interactor: its verdict is the verdict.
//  4. "interactive" of task.json: the solution talks to you, what you type is what it reads. A
//     solution that ends with an error is a Runtime Error; nothing is checked otherwise.
//  5. Otherwise the test is its input, and what it prints is checked.
//
// An interactor, a part or a program of the problem setters, can have the solution ended and
// started anew, the tester being between the two. It prints the line "##chelper next"; the tester
// ends the input of the solution, waits for it to end, sends the interactor the rest of what
// that run printed and then the line "##chelper end", and starts the solution again: what the
// interactor prints from then on the new run reads. Neither line is seen by the solution; the
// dialogue shows "--- run 2 ---" there. The time limit is for every run by itself, a run that
// fails is named in the verdict ("run 2"), and the time of the test is the sum of the runs. When
// the interactor ends, the solution is given the end of its input. The other way round it takes a
// while: the input of the interactor stays open for the time limit after the solution ended, as
// the interactor may yet ask for the next run.
//
// "tests" runs the tasks that are kept as tests of the library. Such a task is a directory of the
// tests directory with its task.json and tests/, and its programs are examples of the crate the
// tests directory is in: examples/<task>.rs, examples/<task>_checker.rs and so on. A task that
// cannot be run there, one that is talked to in the console or has no example, is skipped: a line
// says so, and the summary counts it. The tests of a kept task that are switched off,
// "disabledTests" of its task.json, are not run.
//
// Where the tasks and the kept tests are is what chelper.properties says. The tester ends with 0
// if everything passed.
//
// What the IDE asks for comes through the environment:
//     CHELPER_TEAMCITY    tests are also reported as TeamCity service messages (a test tree)
//     CHELPER_TESTS       the names of the tests to run, comma separated; all without it (and
//                         without CHELPER_EXTRA_TESTS)
//     CHELPER_SKIP_TESTS  the names of the tests that are switched off
//     CHELPER_EXTRA_TESTS the numbers of the generated tests to run, comma separated, and no others:
//                         the stored tests are then only those CHELPER_TESTS names, and a number
//                         there is no test of is a test that failed. A debugger is
//                         given a generated test so: with CHELPER_RUN_INPUTS the test is left in
//                         that directory as extra.in, with its answer, if it has one, as extra.ans
//     CHELPER_STRESS      generate tests until one fails, and keep that one as a test
//     CHELPER_STRESS_WORKERS  how many generated tests are run at the same time: 10 without it
//     CHELPER_STRESS_SERVE    0: every program is started for every generated test, also those
//                         that can be asked for one test after another, see serve.rs
//     CHELPER_PROGRAMS    the programs of the task the IDE has built, <name>=<file> separated by
//                         commas: they are run as they are, and nothing is built
//     CHELPER_BUILT       the IDE has built the task and shown the build: a build here, if there
//                         is one after all, is not shown again
//     CHELPER_RUN_INPUTS  a directory, from where the tester is started: what an interactor sent
//                         every run of the solution on a test is left there, as <test>.<run>.in. A debugger, which starts the
//                         solution by itself, gives it that: Debug of a run twice task runs the
//                         test this way first, and then debugs one run after the other. Such a run
//                         is stopped as one nobody watches is, and what the solution printed is left
//                         there too, as <test>.out, and not by the test; nothing is left of a
//                         stress run
//
// It needs nothing but the standard library. This crate belongs to the project: change it as you
// like.

mod cargo;
mod interactive;
mod json;
mod print;
mod process;
mod serve;
mod settings;
mod task;
mod test_set;

use print::{ide_message, say, seconds, BLUE, DEF, GREEN, RED};
use settings::Settings;
use std::ffi::OsString;
use std::process::ExitCode;
use std::time::Instant;
use task::{Interaction, Task};
use test_set::{run_tests, Request};

const USAGE: &str = "usage:
    cargo run --quiet --package tester -- run <task> [--release] [-- <arguments for cargo build>]
    cargo run --quiet --package tester -- tests [--release] [-- <arguments for cargo build>]";

fn main() -> ExitCode {
    // before anything is started: the tester does not outlive the one that started it
    process::watch_launcher();
    let arguments: Vec<OsString> = std::env::args_os().skip(1).collect();
    // what is after "--" is for cargo
    let split = arguments.iter().position(|argument| argument == "--").unwrap_or(arguments.len());
    let mut mine: Vec<String> = arguments[..split].iter().map(|a| a.to_string_lossy().into_owned()).collect();
    let mut for_cargo: Vec<OsString> = arguments[(split + 1).min(arguments.len())..].to_vec();
    if let Some(at) = mine.iter().position(|argument| argument == "--release") {
        mine.remove(at);
        for_cargo.insert(0, "--release".into());
    }
    let settings = Settings::read();
    let passed = match mine.iter().map(String::as_str).collect::<Vec<_>>()[..] {
        ["run", task] => run(&settings, task, for_cargo),
        ["tests"] => tests(&settings, for_cargo),
        _ => {
            eprintln!("{USAGE}");
            return ExitCode::from(2);
        }
    };
    if passed {
        ExitCode::SUCCESS
    } else {
        ExitCode::FAILURE
    }
}

/// Says that something could not be built. The IDE is told of a failed test: that is what it shows.
fn not_built(message: String) -> bool {
    say(format!("{RED}{message}{DEF}"));
    ide_message("testStarted", &[("name", "Build")]);
    ide_message("testFailed", &[("name", "Build"), ("message", &message)]);
    ide_message("testFinished", &[("name", "Build")]);
    false
}

/// Builds a task of the tasks directory and runs its tests.
fn run(settings: &Settings, name: &str, for_cargo: Vec<OsString>) -> bool {
    let directory = settings.tasks.join(name);
    if !directory.join("Cargo.toml").is_file() {
        eprintln!("There is no task {}: no {}", name, directory.join("Cargo.toml").display());
        return false;
    }
    let mut arguments: Vec<OsString> = vec!["--package".into(), name.into(), "--bins".into()];
    arguments.extend(for_cargo);
    let Some(programs) = cargo::build_for_run(&settings.root, &arguments, name) else {
        return not_built(format!("{name} could not be built"));
    };
    let Some(mut task) = Task::new(settings, name, &directory, &programs) else {
        return not_built(format!("{name} was built, but cargo named no program {name}: is that the name of its package?"));
    };
    task.located = true;
    run_tests(&mut task, &Request::from_environment())
}

/// Builds the tasks kept as tests of the library and runs the tests of each.
fn tests(settings: &Settings, for_cargo: Vec<OsString>) -> bool {
    let Some(directory) = &settings.kept_tests else {
        eprintln!("The project keeps no tasks as tests: enableUnitTests and testDirectory of chelper.properties say where");
        return false;
    };
    // a directory with no task.json is no task: other tests may live there too
    let mut names: Vec<String> = std::fs::read_dir(directory)
        .into_iter()
        .flatten()
        .flatten()
        .filter(|entry| entry.path().join("task.json").is_file())
        .map(|entry| entry.file_name().to_string_lossy().into_owned())
        .collect();
    names.sort();
    let mut programs = Default::default();
    if !names.is_empty() {
        let manifest = directory.parent().unwrap_or(&settings.root).join("Cargo.toml");
        let mut arguments: Vec<OsString> = vec!["--examples".into(), "--manifest-path".into(), manifest.into()];
        arguments.extend(for_cargo);
        match cargo::build(&settings.root, &arguments, "example") {
            Some(built) => programs = built,
            None => return not_built("The tests could not be built".to_string()),
        }
    }
    let mut total = 0;
    let mut failed = Vec::new();
    // a task that is not run is said to be, here and in the summary: it did not pass
    let mut skipped = Vec::new();
    let mut skip = |name: &str, why: &str| {
        say(format!("{BLUE}skipped{DEF} {name}: {why}"));
        ide_message("testIgnored", &[("name", name), ("message", why)]);
        skipped.push(name.to_string());
    };
    for name in &names {
        let Some(mut task) = Task::new(settings, name, &directory.join(name), &programs) else {
            skip(name, &format!("it has a task.json, but there is no example {name}.rs"));
            continue;
        };
        if matches!(task.interaction, Interaction::Console) {
            skip(name, "the solution is talked to in the console, and nobody types here");
            continue;
        }
        total += 1;
        let started = Instant::now();
        // the IDE gets every test, in a suite of the task; you get the tests of a task that failed
        ide_message("testSuiteStarted", &[("name", name)]);
        task.kept = true;
        if !print::ide() {
            task.quiet = true;
            print::keep();
        }
        // what is asked of the run of one task is not asked of these: the tests of a kept task that
        // are switched off are the ones its own task.json names
        let request = Request { skipped: task.disabled.clone(), ..Request::default() };
        let passed = run_tests(&mut task, &request);
        let said = print::kept();
        ide_message("testSuiteFinished", &[("name", name)]);
        let took = seconds(started.elapsed().as_millis() as u64);
        if passed {
            say(format!("{GREEN}passed{DEF}  {name}  {took}s"));
        } else {
            failed.push(name.as_str());
            say(format!("{RED}FAILED{DEF}  {name}  {took}s"));
            if !said.is_empty() {
                say(said.trim_end_matches('\n'));
            }
        }
    }
    let mut summary = if failed.is_empty() {
        format!("All {GREEN}{total}{DEF} tasks passed")
    } else {
        format!("{RED}{}/{total}{DEF} tasks failed: {}", failed.len(), failed.join(", "))
    };
    if !skipped.is_empty() {
        summary.push_str(&format!(", {BLUE}{} skipped{DEF}: {}", skipped.len(), skipped.join(", ")));
    }
    say(summary);
    failed.is_empty()
}
