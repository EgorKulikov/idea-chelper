//! Testing a task without a tester file of its own: `main.rs` of the task says what the solution
//! is and what its input and output are (`TaskIo`, see [`crate::Io`]), and names the optional parts
//! the task has.
//!
//! ```ignore
//! let mut tester = tester::Task::<TaskIo>::new("a_task", run);
//! if matches!(TASK_TYPE, TaskType::Interactive) {
//!     tester.interactive();
//! }
//! #[cfg(checker)]
//! tester.checker(checker::check);
//! #[cfg(interactor)]
//! tester.interactor(interactor::interact);
//! #[cfg(stress)]
//! tester.stress(stress::StressTest);
//! #[cfg(extra_tests)]
//! tester.extra_tests("Extra tests", extra_tests::ExtraTests);
//! tester.run();
//! ```
//!
//! Without a checker the answers are compared token by token; without an interactor an
//! interactive task is talked to from the console, and a "run twice" task is run twice with the
//! output of the first run given to the second. The time limit comes from `task.json` of the task.

use crate::interactive::SolutionRunner;
use crate::test_set::GeneratedTestSet;
use crate::{Checker, Interactor, Io, Runner, Solution, Tester};
use std::io::{Read, Write};
use std::thread::yield_now;

type TestSetRun<I> = Box<dyn FnOnce(&Tester<I>) -> bool>;

const PRINT_LIMIT: usize = 1000;
const DEFAULT_TIME_LIMIT: u64 = 2000;

pub struct Task<I: Io> {
    name: String,
    solution: Solution<I>,
    interactive: bool,
    run_twice: Option<bool>,
    time_limit: Option<u64>,
    checker: Option<Checker<I>>,
    interactor: Option<Interactor<I>>,
    stress: Option<TestSetRun<I>>,
    extra: Vec<TestSetRun<I>>,
}

impl<I: Io> Task<I> {
    /// `name` is the directory of the task among the tasks of the workspace.
    pub fn new(name: &str, solution: Solution<I>) -> Self {
        Self {
            name: name.to_string(),
            solution,
            interactive: false,
            run_twice: None,
            time_limit: None,
            checker: None,
            interactor: None,
            stress: None,
            extra: Vec::new(),
        }
    }

    /// The task is interactive: the solution talks to the interactor, or to the console when the
    /// task has none.
    pub fn interactive(&mut self) {
        self.interactive = true;
    }

    /// The task is a "run twice" one: see [`Runner::RunTwice`]. With `multi` the test starts with
    /// the number of test cases.
    pub fn run_twice(&mut self, multi: bool) {
        self.run_twice = Some(multi);
    }

    /// Time limit in milliseconds, for when it should not be the one in `task.json`.
    pub fn time_limit(&mut self, milliseconds: u64) {
        self.time_limit = Some(milliseconds);
    }

    /// The checker of the task: `Ok(None)` accepts, `Ok(Some(score))` accepts with a score,
    /// `Err(message)` is a wrong answer.
    pub fn checker(&mut self, checker: Checker<I>) {
        self.checker = Some(checker);
    }

    /// The interactor of an interactive task; it starts the solution through the runner.
    pub fn interactor(&mut self, interactor: Interactor<I>) {
        self.interactor = Some(interactor);
    }

    /// The stress set: run instead of the sample tests when stress testing is asked for
    /// (`tester::stress_requested()`), until a generated test fails.
    pub fn stress<Set: GeneratedTestSet<I> + 'static>(&mut self, set: Set)
    where
        Set::TestId: 'static,
    {
        self.stress = Some(Box::new(move |tester| {
            tester.test_generated("Stress test", false, set)
        }));
    }

    /// A set of generated tests that is run, in full detail, after the sample tests every time.
    pub fn extra_tests<Set: GeneratedTestSet<I> + 'static>(&mut self, name: &str, set: Set)
    where
        Set::TestId: 'static,
    {
        let name = name.to_string();
        self.extra
            .push(Box::new(move |tester| tester.test_generated(&name, true, set)));
    }

    #[cfg(not(feature = "test"))]
    fn stored_time_limit(&self) -> Option<u64> {
        let path = format!("{}/task.json", crate::task_directory(&self.name));
        let json = std::fs::read_to_string(path).ok()?;
        let at = json.find("\"timeLimit\"")?;
        let rest = json[at + "\"timeLimit\"".len()..].trim_start().strip_prefix(':')?;
        let digits: String = rest
            .trim_start()
            .chars()
            .take_while(|c| c.is_ascii_digit())
            .collect();
        digits.parse().ok()
    }

    #[cfg(feature = "test")]
    fn stored_time_limit(&self) -> Option<u64> {
        None
    }

    /// Runs the tests of the task and says whether all of them passed.
    pub fn run(self) -> bool {
        let time_limit = self
            .time_limit
            .or_else(|| self.stored_time_limit())
            .unwrap_or(DEFAULT_TIME_LIMIT);
        let interactive = self.interactive || self.run_twice.is_some();
        let runner = match (self.interactor, self.run_twice) {
            (Some(interactor), _) if interactive => Runner::Interactive {
                interactor: Some(interactor),
            },
            (None, Some(multi)) => Runner::RunTwice {
                multi,
                checker: self.checker,
            },
            _ if interactive => Runner::Interactive { interactor: None },
            _ => Runner::Classic {
                checker: self.checker,
            },
        };
        let tester = Tester::new(
            time_limit,
            PRINT_LIMIT,
            self.name.clone(),
            self.solution,
            runner,
        );
        if crate::stress_requested() {
            return match self.stress {
                Some(stress) => stress(&tester),
                None => {
                    // the IDE shows it as a failed test, not as a run that tested nothing
                    let message = "The task has no stress set: create src/stress.rs";
                    println!("{}", message);
                    crate::print::ide_message("testStarted", &[("name", "Stress test")]);
                    crate::print::ide_message(
                        "testFailed",
                        &[("name", "Stress test"), ("message", message)],
                    );
                    crate::print::ide_message("testFinished", &[("name", "Stress test")]);
                    false
                }
            };
        }
        let mut passed = tester.test_samples();
        for set in self.extra {
            passed &= set(&tester);
        }
        passed
    }
}

/// The solution is run on "first" and the test, then on "second" and what the first run printed;
/// the output of the second run goes to the checker.
pub(crate) fn run_twice<I: Io>(
    multi: bool,
    checker: Option<Checker<I>>,
    input: &[u8],
    expected: Option<&[u8]>,
    mut runner: SolutionRunner<I>,
) -> Result<Option<i64>, String> {
    // the test starts with the line "first", as the statement shows it
    let mut rest = after_line(input);
    let mut head = Vec::new();
    if multi {
        // the number of test cases, which both runs are given
        let from = rest.iter().position(|c| !c.is_ascii_whitespace()).unwrap_or(rest.len());
        let count = &rest[from..];
        let len = count.iter().position(|c| c.is_ascii_whitespace()).unwrap_or(count.len());
        head.extend_from_slice(&count[..len]);
        head.push(b'\n');
        rest = after_line(&count[len..]);
    }

    let (mut sol, mut out) = runner.run_raw();
    let message = [b"first\n".as_slice(), &head, rest].concat();
    out.write_all(&message).map_err(|e| e.to_string())?;
    // that is all the run is given: its input ends here
    drop(out);
    while !runner.is_finished() {
        yield_now();
    }
    let mut first_output = Vec::new();
    sol.read_to_end(&mut first_output).unwrap();

    let (mut sol, mut out) = runner.run_raw();
    let message = [b"second\n".as_slice(), &head, &first_output].concat();
    out.write_all(&message).map_err(|e| e.to_string())?;
    // that is all the run is given: its input ends here
    drop(out);
    let mut answer = Vec::new();
    sol.read_to_end(&mut answer).unwrap();
    crate::classic::check(checker, rest, expected, &answer)
}

/// What follows the end of the current line; `\r\n` counts as one end of line.
fn after_line(data: &[u8]) -> &[u8] {
    match data.iter().position(|&c| c == b'\n') {
        Some(at) => &data[at + 1..],
        None => &[],
    }
}
