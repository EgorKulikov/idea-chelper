//! The test sets of a task: its stored tests, the tests its extra_tests part prints, and the
//! stress set, tests generated until one fails.

use crate::interactive::run_interactive;
use crate::print::{first_lines, ide_message, names_from, say, seconds, trimmed, BLUE, DEF, GREEN, LINE, RED};
use crate::process::{Process, Stream};
use crate::serve::{sendable, Gone, Server, Watch};
use crate::task::{check, read_file, run_classic, used_too_much, Interaction, Kind, Task, Verdict, PRINTED_LIMIT, PRINTED_TOO_MUCH};
use std::ffi::OsStr;
use std::path::Path;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Mutex;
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
    /// The numbers of the generated tests to run, and no others; all of them without it, where
    /// the stored tests are all run.
    pub extra: Option<Vec<String>>,
}

impl Request {
    pub fn from_environment() -> Request {
        Request {
            tests: std::env::var_os("CHELPER_TESTS").map(|_| names_from("CHELPER_TESTS")),
            skipped: names_from("CHELPER_SKIP_TESTS"),
            stress: std::env::var_os("CHELPER_STRESS").is_some(),
            extra: std::env::var_os("CHELPER_EXTRA_TESTS").map(|_| names_from("CHELPER_EXTRA_TESTS")),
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
    // The generated tests are run with all the stored ones, and not with chosen ones; or it is they
    // that are chosen, by their numbers, and then the stored ones are only those that are named.
    // (An empty list of names with them is no stored test, and not all of them.)
    let mut passed = request.extra.is_some() && request.tests.as_ref().is_none_or(|names| names.is_empty()) || run_stored(task, request);
    if request.extra.is_some() {
        if let Some(directory) = crate::task::record_directory() {
            // (what a run before this one left there of a generated test is not this run's, whatever comes of it)
            let _ = std::fs::remove_file(directory.join("extra.in"));
            let _ = std::fs::remove_file(directory.join("extra.ans"));
        } else if let Some(directory) = std::env::var_os("CHELPER_RUN_INPUTS").filter(|directory| !directory.is_empty()) {
            if std::env::var_os("CHELPER_STRESS").is_none() {
                eprintln!("The generated test could not be kept in {}: the directory could not be made", directory.to_string_lossy());
            }
        }
    }
    // (none of them where none is chosen; ones that are chosen of a task that has none are tests that failed)
    let chosen = request.extra.as_deref();
    if chosen.is_some_and(|chosen| !chosen.is_empty()) || chosen.is_none() && request.tests.is_none() && task.extra_tests.is_some() {
        passed = run_extra(task, chosen) && passed;
    } else if chosen.is_some() && request.tests.as_ref().is_none_or(|names| names.is_empty()) {
        say(format!("{BLUE}No test is chosen: none is run{DEF}"));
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

/// How many generated tests of a stress run are run at the same time, unless CHELPER_STRESS_WORKERS
/// says another number: each takes a few programs that are started and are over at once, which is
/// work for more than one core and little for any of them.
const STRESS_WORKERS: usize = 10;

/// How a generated test failed.
enum Failed {
    /// A program that makes the test did, the generator or the brute: there is no test to keep.
    Made(String),
    /// The solution did, with that verdict and what it printed.
    Run(Verdict, Option<String>),
}

/// Generated tests, until one fails: that one is kept as a test of the task. Returns false then.
///
/// Several are run at the same time, each by a worker with files of its own: worker k of n runs
/// the tests k, k + n, k + 2n and so on. The first failure any of them comes to ends the run; it
/// need not be the one with the smallest number.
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
    if task.stress.is_none() {
        return fail(format!("The task has no {}, the program that prints a test", task.part_file("stress")));
    }
    if needs_interactor(task) {
        return fail("An interactive task needs an interactor to be stress tested".to_string());
    }
    task.quiet = true;
    // Nobody watches a single generated test: a solution that does not end on one is stopped, a
    // Time Limit, and that test is kept as any other that failed.
    task.stopping = true;
    let count = std::env::var("CHELPER_STRESS_WORKERS")
        .ok()
        .and_then(|count| count.parse::<usize>().ok())
        .filter(|count| (1..=32).contains(count))
        .unwrap_or(STRESS_WORKERS);
    let mut workers: Vec<Task> = (0..count).map(|number| task.worker(number)).collect();
    let started = Instant::now();
    // the programs that are asked for one test after another, see serve.rs, are watched by this
    let watch = Watch::default();
    // the first failure, with the worker it is of and the number of its test; the rest stop for it
    let found: Mutex<Option<(usize, u64, Failed)>> = Mutex::new(None);
    let stop = AtomicBool::new(false);
    let passed = AtomicU64::new(0);
    // the second of the run that was last told of
    let reported = AtomicU64::new(0);
    std::thread::scope(|scope| {
        scope.spawn(|| watch.run());
        let mut running = Vec::new();
        for (index, worker) in workers.iter_mut().enumerate() {
            let (found, stop, passed, reported, watch) = (&found, &stop, &passed, &reported, &watch);
            running.push(scope.spawn(move || {
                let mut served = Served::new(watch);
                let mut number = index as u64 + 1;
                while !stop.load(Ordering::SeqCst) {
                    if let Some(failed) = served_test(worker, &mut served, number) {
                        // a test another worker has failed already is the one of the run; this one,
                        // which may only have been stopped with the tester, is not looked at
                        let mut found = found.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
                        if found.is_none() && !stop.swap(true, Ordering::SeqCst) {
                            *found = Some((index, number, failed));
                        }
                        break;
                    }
                    let total = passed.fetch_add(1, Ordering::SeqCst) + 1;
                    let second = started.elapsed().as_secs();
                    if second > reported.load(Ordering::SeqCst) && reported.swap(second, Ordering::SeqCst) < second {
                        say(format!("{total} tests passed in {second} s."));
                    }
                    number += count as u64;
                }
            }));
        }
        for worker in running {
            let _ = worker.join();
        }
        watch.end();
    });
    let found = found.into_inner().unwrap_or_else(|poisoned| poisoned.into_inner());
    let Some((index, number, failed)) = found else {
        return true;
    };
    let worker = &workers[index];
    match failed {
        Failed::Made(problem) => fail(problem),
        Failed::Run(verdict, printed) => {
            let (input, answer) = (worker.scratch.join("stress.in"), worker.scratch.join("stress.ans"));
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
            print_verdict(worker, &verdict, printed.as_deref());
            fail(format!("Generated test {number} failed and is now test {kept}: {verdict}"))
        }
    }
}

/// The programs of a worker that were started to be asked for one test after another, see
/// serve.rs: each is started when it is first asked, and anew after one it did not answer.
struct Served<'w> {
    watch: &'w Watch,
    stress: Option<Server<'w>>,
    brute: Option<Server<'w>>,
    solution: Option<Server<'w>>,
    checker: Option<Server<'w>>,
}

impl<'w> Served<'w> {
    fn new(watch: &'w Watch) -> Served<'w> {
        Served { watch, stress: None, brute: None, solution: None, checker: None }
    }
}

/// Asks the program of that place, started if it is not there; one that did not answer is gone.
fn ask<'w>(
    watch: &'w Watch,
    place: &mut Option<Server<'w>>,
    program: &Path,
    fields: &[&str],
    limit: u64,
    printed: Option<(&Path, u64)>,
) -> Result<String, Gone> {
    if place.is_none() {
        *place = Server::start(watch, program, PRINTED_LIMIT, printed.map_or(0, |(_, memory)| memory));
    }
    let Some(server) = place else {
        return Err(Gone::Ended);
    };
    let answer = server.ask(fields, limit, printed.map(|(file, _)| file));
    if answer.is_err() {
        *place = None;
    }
    answer
}

/// What is said of a test that fails among the others and not alone.
const ONLY_TOGETHER: &str = "only when it is run after other tests in one process: started for this test alone it passes, \
    so something is kept from one test to the next, which the judge, who starts it for every test, does not have";

/// What `stress_test` does, with the programs that can be asked, see serve.rs, asked instead of
/// started: a classic task whose programs were made from the templates has thousands of small
/// tests run in the time it takes to start a few programs. A test that fails this way is run once
/// more the other way, and it is that run that is told of.
fn served_test<'w>(worker: &mut Task, served: &mut Served<'w>, number: u64) -> Option<Failed> {
    let serves = worker.serves;
    let classic = matches!(worker.interaction, Interaction::Classic);
    if !(serves.stress || serves.brute || (classic && serves.solution)) {
        return stress_test(worker, number);
    }
    let Some(stress) = worker.stress.clone() else {
        return stress_test(worker, number);
    };
    let input = worker.scratch.join("stress.in");
    let answer = worker.scratch.join("stress.ans");
    let output = worker.scratch.join("stress.out");
    // the names are sent in a line each, its fields separated by tabs
    let (Some(input_name), Some(answer_name), Some(output_name)) = (input.to_str(), answer.to_str(), output.to_str()) else {
        return stress_test(worker, number);
    };
    if ![input_name, answer_name, output_name].into_iter().all(sendable) {
        return stress_test(worker, number);
    }
    // a brute writes the answer anew; without one there is none, and one that was left is not it
    if worker.brute.is_none() {
        let _ = std::fs::remove_file(&answer);
    }
    if serves.stress {
        if ask(served.watch, &mut served.stress, &stress, &[&number.to_string(), input_name], 60000, None).is_err() {
            // made anew by a generator started for it, and run: what that says is what is known
            return Some(stress_test(worker, number).unwrap_or_else(|| {
                Failed::Made(format!("The generator failed on test {number} {ONLY_TOGETHER}"))
            }));
        }
    } else {
        let problem = produce(&stress, &[number.to_string().as_ref()], Stream::Null, &input, 60000);
        if !problem.is_empty() {
            return Some(Failed::Made(format!("The generator failed on test {number}: {problem}")));
        }
    }
    if let Some(brute) = worker.brute.clone() {
        let asked = serves.brute && ask(served.watch, &mut served.brute, &brute, &[input_name, answer_name], 600000, None).is_ok();
        if !asked {
            let problem = produce(&brute, &[], Stream::File(input.clone()), &answer, 600000);
            if !problem.is_empty() {
                return Some(Failed::Made(format!("{} failed on test {number}: {problem}", worker.part_file("brute"))));
            }
            if serves.brute {
                return Some(Failed::Made(format!("{} failed on test {number} {ONLY_TOGETHER}", worker.part_file("brute"))));
            }
        }
    }
    if !(classic && serves.solution) {
        let (verdict, printed) = run_test(worker, &input, &answer, &output, false);
        return (!verdict.passed()).then_some(Failed::Run(verdict, printed));
    }
    // the solution writes its output anew: the file is not removed first, which takes as long
    let started = Instant::now();
    let solution = worker.solution.clone();
    let ran = ask(
        served.watch,
        &mut served.solution,
        &solution,
        &[input_name, output_name],
        worker.kill_limit(),
        Some((&output, worker.memory_limit)),
    );
    let milliseconds = started.elapsed().as_millis() as u64;
    let failed = match ran {
        Err(Gone::Time) => Some(Verdict::new(Kind::TimeLimit, "")),
        Err(Gone::Memory) => Some(Verdict::new(Kind::RuntimeError, used_too_much(worker))),
        Err(Gone::Printed) => Some(Verdict::new(Kind::RuntimeError, PRINTED_TOO_MUCH)),
        Err(Gone::Ended) => Some(Verdict::new(Kind::RuntimeError, "it ended")),
        Ok(_) if milliseconds > worker.time_limit => Some(Verdict::new(Kind::TimeLimit, "")),
        Ok(_) if std::fs::metadata(&output).is_ok_and(|file| file.len() > PRINTED_LIMIT) => {
            Some(Verdict::new(Kind::RuntimeError, PRINTED_TOO_MUCH))
        }
        Ok(_) => {
            let verdict = match worker.checker.clone().filter(|_| serves.checker) {
                Some(checker) => {
                    let given = worker.answer_given(&answer);
                    match given.to_str().filter(|given| sendable(given)) {
                        Some(given) => match ask(served.watch, &mut served.checker, &checker, &[input_name, output_name, given], 60000, None) {
                            Ok(said) if said == "ok" => Verdict::ok(),
                            Ok(said) => Verdict::new(Kind::WrongAnswer, said.strip_prefix("wrong").unwrap_or(&said).trim()),
                            Err(_) => Verdict::new(Kind::WrongAnswer, "the checker did not answer"),
                        },
                        None => check(worker, &input, &answer, &output),
                    }
                }
                None => check(worker, &input, &answer, &output),
            };
            (!verdict.passed()).then_some(verdict)
        }
    };
    let failed = failed?;
    // once more, each program started for this test alone: that is the run that is told of
    let (verdict, printed) = run_test(worker, &input, &answer, &output, false);
    if !verdict.passed() {
        return Some(Failed::Run(verdict, printed));
    }
    // The time and the memory of a program that has run thousands of tests, among others that
    // do, are not those of one that is started for a test: alone it was in time, and that counts.
    if failed.kind == Kind::TimeLimit || matches!(ran, Err(Gone::Memory)) {
        return None;
    }
    let what = if failed.message.is_empty() { String::new() } else { format!("{}, ", failed.message) };
    Some(Failed::Run(Verdict::new(failed.kind, format!("{what}{ONLY_TOGETHER}")), printed))
}

/// Makes the generated test of that number in the directory of the worker and runs the solution on
/// it. Returns how it failed, if it did.
fn stress_test(worker: &mut Task, number: u64) -> Option<Failed> {
    let stress = worker.stress.clone()?;
    let input = worker.scratch.join("stress.in");
    let answer = worker.scratch.join("stress.ans");
    let output = worker.scratch.join("stress.out");
    let _ = std::fs::remove_file(&answer);
    let problem = produce(&stress, &[number.to_string().as_ref()], Stream::Null, &input, 60000);
    if !problem.is_empty() {
        return Some(Failed::Made(format!("The generator failed on test {number}: {problem}")));
    }
    if let Some(brute) = worker.brute.clone() {
        let problem = produce(&brute, &[], Stream::File(input.clone()), &answer, 600000);
        if !problem.is_empty() {
            return Some(Failed::Made(format!("{} failed on test {number}: {problem}", worker.part_file("brute"))));
        }
    }
    let (verdict, printed) = run_test(worker, &input, &answer, &output, false);
    (!verdict.passed()).then_some(Failed::Run(verdict, printed))
}

/// The tests the extra_tests part of the task prints, each run once. Returns whether all passed.
///
/// @param chosen the numbers of the ones to run, all without it
fn run_extra(task: &mut Task, chosen: Option<&[String]>) -> bool {
    let set = "Extra tests";
    say(format!("{LINE}\n{BLUE}Test set: {set}{DEF}"));
    ide_message("testSuiteStarted", &[("name", set)]);
    // a test that cannot be made is a failed test, so that it is seen
    // (The tests that were asked for by their numbers are the ones that failed then, each where a test of
    // its number would be: they are run again as the ones that failed.)
    let mut asked: Vec<String> = Vec::new();
    for entry in chosen.unwrap_or_default() {
        // (also what was written for a number and is none: it is no test, said without a place)
        let plain = if !entry.is_empty() && entry.bytes().all(|digit| digit.is_ascii_digit()) {
            let plain = entry.trim_start_matches('0');
            if plain.is_empty() { "0".to_string() } else { plain.to_string() }
        } else {
            entry.clone()
        };
        if !asked.contains(&plain) {
            asked.push(plain);
        }
    }
    let of = task.name.clone();
    let broken = |problem: String| {
        if asked.is_empty() {
            ide_message("testStarted", &[("name", set)]);
            ide_message("testFailed", &[("name", set), ("message", &problem)]);
            ide_message("testFinished", &[("name", set)]);
        }
        for number in &asked {
            let ide_name = format!("Extra test {number}");
            let location = format!("chelper-extra://{of}/{number}");
            if number.bytes().all(|digit| digit.is_ascii_digit()) {
                ide_message("testStarted", &[("name", &ide_name), ("locationHint", &location)]);
            } else {
                ide_message("testStarted", &[("name", &ide_name)]);
            }
            ide_message("testFailed", &[("name", &ide_name), ("message", &problem)]);
            ide_message("testFinished", &[("name", &ide_name)]);
        }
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
    // The numbers of the ones that are run: all, or the ones that are chosen, each once, in their order.
    // One that is asked for and is not there is a test that failed: it was there when it was chosen. A
    // number is written as it is counted, in digits; what is not one is no test either.
    let mut numbers: Vec<u64> = Vec::new();
    match chosen {
        None => {}
        Some(chosen) => {
            let mut missing: Vec<String> = Vec::new();
            for entry in chosen {
                let digits = entry.bytes().all(|digit| digit.is_ascii_digit());
                let plain = if digits { entry.trim_start_matches('0') } else { entry.as_str() };
                // (a number of eighteen digits at most, in every tester: what is longer is no test)
                match plain.parse::<u64>().ok().filter(|&number| digits && plain.len() <= 18 && number >= 1 && number <= count) {
                    Some(number) => numbers.push(number),
                    None => {
                        let absent = if !digits { entry.clone() } else if plain.is_empty() { "0".to_string() } else { plain.to_string() };
                        if !missing.contains(&absent) {
                            missing.push(absent);
                        }
                    }
                }
            }
            numbers.sort_unstable();
            numbers.dedup();
            for entry in missing {
                let ide_name = format!("Extra test {entry}");
                let problem = format!("there is no generated test {entry}: {} has {count}", task.part_file("extra_tests"));
                // (said to be where a test of that number would be, so that it is run again as the one that failed)
                let location = format!("chelper-extra://{}/{}", task.name, entry);
                if entry.bytes().all(|digit| digit.is_ascii_digit()) {
                    ide_message("testStarted", &[("name", &ide_name), ("locationHint", &location)]);
                } else {
                    ide_message("testStarted", &[("name", &ide_name)]);
                }
                ide_message("testFailed", &[("name", &ide_name), ("message", &problem)]);
                ide_message("testFinished", &[("name", &ide_name)]);
                say(format!("{RED}{problem}{DEF}"));
                total += 1;
                failed += 1;
            }
        }
    }
    let all = chosen.is_none();
    let mut next = 0u64;
    let mut at = 0usize;
    loop {
        // (the ones that are chosen, and not every number up to the last: there may be a great many)
        let number = if all {
            next += 1;
            if next > count {
                break;
            }
            next
        } else {
            let Some(&number) = numbers.get(at) else {
                break;
            };
            at += 1;
            number
        };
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
        // (told apart from a stored test by where it is said to be: there is no file of it)
        let location = format!("chelper-extra://{}/{}", task.name, number);
        ide_message("testStarted", &[("name", &ide_name), ("locationHint", &location)]);
        let expected = read_file(&answer);
        if let Some(directory) = crate::task::record_directory() {
            // A run that is to leave what it was sent, one before a debugger, leaves the test itself
            // there as well, and its answer if there is one: a generated test is no file otherwise.
            // What a test before this one left there is gone first, and a file is there whole or not
            // at all. (The test is left where it was made, whatever became of its answer.)
            let made = problem.is_empty() || !problem.starts_with(&format!("{} failed", task.part_file("extra_tests")));
            for (from, name, there) in [(&input, "extra.in", made), (&answer, "extra.ans", problem.is_empty() && answer.is_file())] {
                let _ = std::fs::remove_file(directory.join(name));
                if !there {
                    continue;
                }
                let part = directory.join(format!("{name}.part"));
                if let Err(error) = std::fs::copy(from, &part).and_then(|_| std::fs::rename(&part, directory.join(name))) {
                    let _ = std::fs::remove_file(&part);
                    eprintln!("The generated test could not be kept in {}: {error}", directory.display());
                }
            }
        }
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
