//! The test sets of a task: its stored tests, the tests its extra_tests part prints, and the
//! stress set, tests generated until one fails.

use crate::interactive::run_interactive;
use crate::print::{first_lines, ide_message, names_from, say, seconds, trimmed, BLUE, DEF, GREEN, LINE, RED};
use crate::process::{Process, Stream};
use crate::task::{read_file, run_classic, Interaction, Kind, Task, Verdict};
use std::ffi::OsStr;
use std::path::Path;
use std::time::Instant;

/// What is asked of a run, see the environment variables in main.rs.
#[derive(Default)]
pub struct Request {
    /// The names of the tests to run; all without it.
    pub tests: Option<Vec<String>>,
    /// The names of the tests that are switched off.
    pub skipped: Vec<String>,
    /// Generate tests until one fails.
    pub stress: bool,
}

impl Request {
    pub fn from_environment() -> Request {
        Request {
            tests: std::env::var_os("CHELPER_TESTS").map(|_| names_from("CHELPER_TESTS")),
            skipped: names_from("CHELPER_SKIP_TESTS"),
            stress: std::env::var_os("CHELPER_STRESS").is_some(),
        }
    }
}

/// What a run of the task is: a stress run if that is asked for, otherwise its tests.
/// Returns whether everything passed.
pub fn run_tests(task: &mut Task, request: &Request) -> bool {
    if task.interactor_unused {
        let (used, unused) = (task.part_file("run_twice"), task.part_file("interactor"));
        say(format!("{BLUE}The task has {used}: that is its interactor, and {unused} is not used{DEF}"));
    }
    if request.stress {
        return run_stress(task);
    }
    let mut passed = run_stored(task, request);
    // the generated tests are not among the ones that can be chosen: they are run with all of them
    if request.tests.is_none() && task.extra_tests.is_some() {
        passed = run_extra(task) && passed;
    }
    passed
}

/// Runs the solution on a test, the way the task has it; `shown` is whether what is said on the
/// way is for you to see. Returns the verdict and what the solution printed, if that is the output
/// of the test: it is for a classic task and for a run twice one whose interactor accepted. The
/// output of an earlier run of the test is gone when the test starts, whatever the task is.
fn run_test(task: &mut Task, input: &Path, answer: &Path, output: &Path, shown: bool) -> (Verdict, Option<String>) {
    let _ = std::fs::remove_file(output);
    let verdict = match &task.interaction {
        Interaction::Classic => run_classic(task, input, answer, output),
        Interaction::Broken(problem) => Verdict::new(Kind::WrongAnswer, problem.as_str()),
        _ => {
            let was_quiet = task.quiet;
            task.quiet = was_quiet || !shown;
            if !task.quiet {
                say(format!("{BLUE}{}{DEF}", match task.interaction {
                    Interaction::Tool(_) => "Running the testing tool",
                    _ => "Interacting",
                }));
            }
            let verdict = run_interactive(task, input, answer, output);
            task.quiet = was_quiet;
            verdict
        }
    };
    let printed = match task.interaction {
        Interaction::Classic | Interaction::RunTwice(_) => read_file(output),
        _ => None,
    };
    (verdict, printed)
}

/// Why the tests a program makes cannot be run, if they cannot: there is nobody to type.
fn needs_interactor(task: &Task) -> bool {
    matches!(task.interaction, Interaction::Console)
}

fn print_test(name: &str, input: Option<String>, answer: Option<&str>) {
    let mut text = format!("{LINE}\n{BLUE}Test {name}{DEF}\n{BLUE}Input:{DEF}\n{}", trimmed(&input.unwrap_or_default()));
    if let Some(answer) = answer {
        text.push_str(&format!("\n{BLUE}Expected:{DEF}\n{}", trimmed(answer)));
    }
    say(text);
}

fn print_verdict(task: &Task, verdict: &Verdict, output: Option<&str>) {
    let mut text = String::new();
    if let Some(output) = output.filter(|output| !output.is_empty()) {
        text.push_str(&format!("{BLUE}Output:{DEF}\n{}\n", trimmed(output)));
    }
    if task.quiet && verdict.kind == Kind::RuntimeError {
        // what the solution said as it died was not shown
        let said = first_lines(&read_file(&task.scratch.join("solution.err")).unwrap_or_default());
        if !said.is_empty() {
            text.push_str(&format!("{BLUE}Errors:{DEF}\n{said}\n"));
        }
    }
    text.push_str(&format!("{BLUE}Time elapsed: {}s{DEF}\n", seconds(verdict.milliseconds)));
    let colour = if verdict.passed() { GREEN } else { RED };
    text.push_str(&format!("{BLUE}Verdict: {colour}{verdict}{DEF}"));
    say(text);
}

fn print_total(total: usize, failed: usize, max_time: u64) {
    if failed == 0 {
        say(format!("{BLUE}All {GREEN}{total}{BLUE} tests passed, max time elapsed: {}s{DEF}", seconds(max_time)));
    } else {
        say(format!("{RED}{failed}/{total}{BLUE} tests failed{DEF}"));
    }
}

/// Tells the IDE how a test ended.
fn report(name: &str, verdict: &Verdict, expected: Option<&str>, printed: Option<&str>, limit: bool) {
    if !verdict.passed() {
        let message = verdict.to_string();
        match (verdict.kind, expected, printed) {
            (Kind::WrongAnswer, Some(expected), Some(printed)) => {
                let shown = |text: &str| if limit { trimmed(text) } else { text.to_string() };
                ide_message("testFailed", &[
                    ("name", name),
                    ("message", &message),
                    ("type", "comparisonFailure"),
                    ("expected", &shown(expected)),
                    ("actual", &shown(printed)),
                ]);
            }
            _ => ide_message("testFailed", &[("name", name), ("message", &message)]),
        }
    }
    ide_message("testFinished", &[("name", name), ("duration", &verdict.milliseconds.to_string())]);
}

/// The stored tests of the task. Returns whether all of them passed.
fn run_stored(task: &mut Task, request: &Request) -> bool {
    let set = "Sample tests";
    say(format!("{LINE}\n{BLUE}Test set: {set}{DEF}"));
    ide_message("testSuiteStarted", &[("name", set)]);
    let (mut total, mut failed, mut max_time) = (0, 0, 0);
    for test in task.test_names() {
        if request.tests.as_ref().is_some_and(|tests| !tests.contains(&test)) {
            continue;
        }
        let ide_name = format!("Test {test}");
        if request.tests.is_none() && request.skipped.contains(&test) {
            ide_message("testIgnored", &[("name", &ide_name), ("message", "Test is switched off")]);
            continue;
        }
        total += 1;
        let (input, answer, output) = (task.input_file(&test), task.answer_file(&test), task.output_file(&test));
        let expected = read_file(&answer);
        if task.located {
            let location = format!("chelper-rust://{}/{}", task.name, test);
            ide_message("testStarted", &[("name", &ide_name), ("locationHint", &location)]);
        } else {
            ide_message("testStarted", &[("name", &ide_name)]);
        }
        print_test(&test, read_file(&input), expected.as_deref());
        let (verdict, printed) = run_test(task, &input, &answer, &output, true);
        print_verdict(task, &verdict, printed.as_deref());
        max_time = max_time.max(verdict.milliseconds);
        failed += usize::from(!verdict.passed());
        report(&ide_name, &verdict, expected.as_deref(), printed.as_deref(), false);
    }
    print_total(total, failed, max_time);
    ide_message("testSuiteFinished", &[("name", set)]);
    failed == 0
}

/// Runs a program of the task that prints to a file; says how it failed, if it did.
fn produce(program: &Path, arguments: &[&OsStr], input: Stream, output: &Path, limit: u64) -> String {
    let mut process = Process::start(program, arguments, input, Stream::File(output.to_path_buf()), Stream::Inherit);
    if !process.wait_for(Some(limit)) {
        process.stop();
        return format!("did not finish in {}s", seconds(limit));
    }
    process.description.clone()
}

/// Generated tests, until one fails: that one is kept as a test of the task. Returns false then.
fn run_stress(task: &mut Task) -> bool {
    let set = "Stress";
    say(format!("{LINE}\n{BLUE}Test set: {set}{DEF}"));
    ide_message("testStarted", &[("name", set)]);
    let fail = |message: String| {
        say(format!("{RED}{message}{DEF}"));
        ide_message("testFailed", &[("name", set), ("message", &message)]);
        ide_message("testFinished", &[("name", set)]);
        false
    };
    let Some(stress) = task.stress.clone() else {
        return fail(format!("The task has no {}, the program that prints a test", task.part_file("stress")));
    };
    if needs_interactor(task) {
        return fail("An interactive task needs an interactor to be stress tested".to_string());
    }
    let input = task.scratch.join("stress.in");
    let answer = task.scratch.join("stress.ans");
    let output = task.scratch.join("stress.out");
    task.quiet = true;
    // Nobody watches a single generated test: a solution that does not end on one is stopped, a
    // Time Limit, and that test is kept as any other that failed.
    task.stopping = true;
    let started = Instant::now();
    let mut reported = started;
    for number in 1u64.. {
        let _ = std::fs::remove_file(&answer);
        let problem = produce(&stress, &[number.to_string().as_ref()], Stream::Null, &input, 60000);
        if !problem.is_empty() {
            return fail(format!("The generator failed on test {number}: {problem}"));
        }
        if let Some(brute) = &task.brute {
            let problem = produce(brute, &[], Stream::File(input.clone()), &answer, 600000);
            if !problem.is_empty() {
                return fail(format!("{} failed on test {number}: {problem}", task.part_file("brute")));
            }
        }
        let (verdict, printed) = run_test(task, &input, &answer, &output, false);
        if !verdict.passed() {
            // kept as a test of the task: _1, _2, ...
            let taken = task.test_names();
            let free = (1..).find(|free| !taken.contains(&format!("_{free}"))).unwrap_or(1);
            let kept = format!("_{free}");
            let _ = std::fs::create_dir_all(&task.tests);
            let _ = std::fs::copy(&input, task.input_file(&kept));
            if answer.exists() {
                let _ = std::fs::copy(&answer, task.answer_file(&kept));
            }
            print_test(&number.to_string(), read_file(&input), read_file(&answer).as_deref());
            print_verdict(task, &verdict, printed.as_deref());
            return fail(format!("Generated test {number} failed and is now test {kept}: {verdict}"));
        }
        if reported.elapsed().as_secs() >= 1 {
            reported = Instant::now();
            say(format!("{number} tests passed in {} s.", started.elapsed().as_secs()));
        }
    }
    true
}

/// The tests the extra_tests part of the task prints, each run once. Returns whether all passed.
fn run_extra(task: &mut Task) -> bool {
    let set = "Extra tests";
    say(format!("{LINE}\n{BLUE}Test set: {set}{DEF}"));
    ide_message("testSuiteStarted", &[("name", set)]);
    // a test that cannot be made is a failed test, so that it is seen
    let broken = |problem: String| {
        ide_message("testStarted", &[("name", set)]);
        ide_message("testFailed", &[("name", set), ("message", &problem)]);
        ide_message("testFinished", &[("name", set)]);
        say(format!("{RED}{problem}{DEF}"));
        ide_message("testSuiteFinished", &[("name", set)]);
        false
    };
    let Some(extra_tests) = task.extra_tests.clone() else {
        return broken(format!("The task has no {}", task.part_file("extra_tests")));
    };
    if needs_interactor(task) {
        return broken("An interactive task needs an interactor for its generated tests".to_string());
    }
    let input = task.scratch.join("extra.in");
    let answer = task.scratch.join("extra.ans");
    let output = task.scratch.join("extra.out");
    let count_file = task.scratch.join("extra.count");
    let mut problem = produce(&extra_tests, &[], Stream::Null, &count_file, 60000);
    let mut count = 0u64;
    if problem.is_empty() {
        match read_file(&count_file).unwrap_or_default().trim().parse() {
            Ok(number) => count = number,
            Err(_) => problem = "it did not print a number".to_string(),
        }
    }
    if !problem.is_empty() {
        return broken(format!("{}, asked how many tests it has: {problem}", task.part_file("extra_tests")));
    }
    let (mut total, mut failed, mut max_time) = (0, 0, 0);
    for number in 1..=count {
        let ide_name = format!("Extra test {number}");
        let _ = std::fs::remove_file(&answer);
        let mut problem = produce(&extra_tests, &[number.to_string().as_ref()], Stream::Null, &input, 60000);
        if !problem.is_empty() {
            problem = format!("{} failed: {problem}", task.part_file("extra_tests"));
        } else if let Some(brute) = &task.brute {
            problem = produce(brute, &[], Stream::File(input.clone()), &answer, 600000);
            if !problem.is_empty() {
                problem = format!("{} failed: {problem}", task.part_file("brute"));
            }
        }
        total += 1;
        ide_message("testStarted", &[("name", &ide_name)]);
        let expected = read_file(&answer);
        print_test(&format!("extra {number}"), read_file(&input), expected.as_deref());
        let (verdict, printed) = if !problem.is_empty() {
            (Verdict::new(Kind::RuntimeError, problem), None)
        } else {
            // what a generated test says on the way is not shown: there may be a lot of it
            run_test(task, &input, &answer, &output, false)
        };
        print_verdict(task, &verdict, printed.as_deref());
        max_time = max_time.max(verdict.milliseconds);
        failed += usize::from(!verdict.passed());
        report(&ide_name, &verdict, expected.as_deref(), printed.as_deref(), true);
    }
    print_total(total, failed, max_time);
    ide_message("testSuiteFinished", &[("name", set)]);
    failed == 0
}
