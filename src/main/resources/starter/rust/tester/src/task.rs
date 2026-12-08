//! Testing a task without a tester file of its own: `main.rs` of the task says what the solution
//! is and how its tests are read, and names the optional parts the task has.
//!
//! ```ignore
//! let mut tester = tester::Task::new("a_task", run, &TEST_TYPE, &TASK_TYPE);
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

use crate::classic::default_checker;
use crate::interactive::{std_interactor, SolutionRunner};
use crate::test_set::GeneratedTestSet;
use crate::{read_line, Tester};
use algo_lib::io::input::Input;
use algo_lib::io::output::Output;
use algo_lib::misc::test_type::{TaskType, TestType};
use std::io::{Read, Write};
use std::thread::yield_now;

type Checker = fn(Input, Option<Input>, Input) -> Result<Option<i64>, String>;
type Interactor = fn(Input, Option<Input>, SolutionRunner) -> Result<Option<i64>, String>;
type TestSetRun = Box<dyn FnOnce(&Tester) -> bool>;

const PRINT_LIMIT: usize = 1000;
const DEFAULT_TIME_LIMIT: u64 = 2000;

pub struct Task {
    name: String,
    solution: fn(Input, Output) -> bool,
    test_type: &'static TestType,
    task_type: &'static TaskType,
    time_limit: Option<u64>,
    checker: Option<Checker>,
    interactor: Option<Interactor>,
    stress: Option<TestSetRun>,
    extra: Vec<TestSetRun>,
}

impl Task {
    /// `name` is the directory of the task among the tasks of the workspace.
    pub fn new(
        name: &str,
        solution: fn(Input, Output) -> bool,
        test_type: &'static TestType,
        task_type: &'static TaskType,
    ) -> Self {
        Self {
            name: name.to_string(),
            solution,
            test_type,
            task_type,
            time_limit: None,
            checker: None,
            interactor: None,
            stress: None,
            extra: Vec::new(),
        }
    }

    /// Time limit in milliseconds, for when it should not be the one in `task.json`.
    pub fn time_limit(&mut self, milliseconds: u64) {
        self.time_limit = Some(milliseconds);
    }

    /// The checker of the task: `Ok(None)` accepts, `Ok(Some(score))` accepts with a score,
    /// `Err(message)` is a wrong answer.
    pub fn checker(&mut self, checker: Checker) {
        self.checker = Some(checker);
    }

    /// The interactor of an interactive task; it starts the solution through the runner.
    pub fn interactor(&mut self, interactor: Interactor) {
        self.interactor = Some(interactor);
    }

    /// The stress set: run instead of the sample tests when stress testing is asked for
    /// (`tester::stress_requested()`), until a generated test fails.
    pub fn stress<Set: GeneratedTestSet + 'static>(&mut self, set: Set)
    where
        Set::TestId: 'static,
    {
        self.stress = Some(Box::new(move |tester| {
            tester.test_generated("Stress test", false, set)
        }));
    }

    /// A set of generated tests that is run, in full detail, after the sample tests every time.
    pub fn extra_tests<Set: GeneratedTestSet + 'static>(&mut self, name: &str, set: Set)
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
        let checker = self.checker.unwrap_or(default_checker);
        let run_twice = matches!(
            self.test_type,
            TestType::RunTwiceSingle | TestType::RunTwiceMultiNumber
        );
        let interactive = matches!(self.task_type, TaskType::Interactive) || run_twice;
        let tester = match self.interactor {
            Some(interactor) if interactive => Tester::new_interactive(
                time_limit,
                PRINT_LIMIT,
                self.name.clone(),
                self.solution,
                interactor,
            ),
            None if run_twice => Tester::new_run_twice(
                time_limit,
                PRINT_LIMIT,
                self.name.clone(),
                self.solution,
                matches!(self.test_type, TestType::RunTwiceMultiNumber),
                checker,
            ),
            None if interactive => Tester::new_interactive(
                time_limit,
                PRINT_LIMIT,
                self.name.clone(),
                self.solution,
                std_interactor,
            ),
            _ => Tester::new_classic(
                time_limit,
                PRINT_LIMIT,
                self.name.clone(),
                self.solution,
                checker,
            ),
        };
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
pub(crate) fn run_twice(
    multi: bool,
    checker: Checker,
    mut input: Input,
    expected: Option<Input>,
    mut runner: SolutionRunner,
) -> Result<Option<i64>, String> {
    let (mut sol, mut out) = runner.run();
    // the test starts with the line "first", as the statement shows it
    read_line(&mut input);
    out.print_line("first");
    let test_count = if multi {
        let t = input.read_size();
        out.print_line(t);
        Some(t)
    } else {
        None
    };
    let mut rest = Vec::new();
    input.read_to_end(&mut rest).unwrap();
    out.write_all(&rest).unwrap();
    out.flush();
    while !runner.is_finished() {
        yield_now();
    }
    let mut first_output = Vec::new();
    sol.read_to_end(&mut first_output).unwrap();

    let (mut sol, mut out) = runner.run();
    out.print_line("second");
    if let Some(t) = test_count {
        out.print_line(t);
    }
    out.write_all(&first_output).unwrap();
    out.flush();
    let mut answer = Vec::new();
    sol.read_to_end(&mut answer).unwrap();
    checker(Input::slice(&rest), expected, Input::slice(&answer))
}
