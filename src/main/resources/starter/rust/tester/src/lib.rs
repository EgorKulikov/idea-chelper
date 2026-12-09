use std::any::Any;
use std::fs::File;
use std::io::Write;
use std::path::Path;
use std::time::Duration;

use crate::classic::run_single_test_classic;
use crate::interactive::{run_single_test_interactive, SolutionRunner};
use std::io::Read;
#[cfg(not(feature = "test"))]
use test_set::GeneratedTests;
use test_set::{GeneratedTestSet, SampleTests, TestSet};

pub mod classic;
pub mod interactive;
mod print;
mod task;
pub mod test_set;

pub use task::Task;

/// The input and output types of the solutions, and how the tester makes them. The tester knows
/// nothing else about them: it deals in bytes, and hands the solution, the checker, the interactor
/// and the test generators of a task what these functions make. `main.rs` of a task implements it
/// for the library the workspace has:
///
/// ```ignore
/// struct TaskIo;
///
/// impl tester::Io for TaskIo {
///     type Input<'a> = Input;
///     type Output<'a> = Output<'a>;
///
///     fn input_from_slice(data: &[u8]) -> Input {
///         Input::slice(data)
///     }
///     ...
/// }
/// ```
pub trait Io: 'static {
    type Input<'a>;
    type Output<'a>;

    /// An input that reads the bytes.
    fn input_from_slice(data: &[u8]) -> Self::Input<'_>;
    /// An input that reads from the reader as it is asked to: the other side of an interaction.
    fn input_from_read(read: Box<dyn Read + Send>) -> Self::Input<'static>;
    /// An output that prints to the vector.
    fn output_to_vec(buf: &mut Vec<u8>) -> Self::Output<'_>;
    /// An output that prints to the writer: the other side of an interaction.
    fn output_to_write(write: Box<dyn Write>) -> Self::Output<'static>;
    /// Writes out what the output still holds. The tester calls it for an output a test generator
    /// printed to; a solution, a checker and an interactor own their outputs and flush them.
    fn flush(output: &mut Self::Output<'_>);
}

/// The solution of a task: reads the input, prints to the output and flushes it, and says whether
/// the input was read to its end.
pub type Solution<I> = for<'a> fn(<I as Io>::Input<'a>, <I as Io>::Output<'a>) -> bool;

/// A checker gets the test, the answer stored with it if there is one, and what the solution
/// printed. `Ok(None)` accepts, `Ok(Some(score))` accepts with a score, `Err(message)` is a wrong
/// answer.
pub type Checker<I> = for<'a> fn(
    <I as Io>::Input<'a>,
    Option<<I as Io>::Input<'a>>,
    <I as Io>::Input<'a>,
) -> Result<Option<i64>, String>;

/// An interactor gets the test, the answer stored with it if there is one, and the runner that
/// starts the solution.
pub type Interactor<I> = for<'a> fn(
    <I as Io>::Input<'a>,
    Option<<I as Io>::Input<'a>>,
    SolutionRunner<I>,
) -> Result<Option<i64>, String>;

/// Absolute path of the cargo workspace root, located by walking up from the
/// process's current working directory until a `Cargo.toml` with a
/// `[workspace]` table is found. Cached on first call.
///
/// All on-disk paths the tester emits (`tasks/<task>/tests/...`,
/// `tasks/<task>/tests/.failed_*`) are anchored here so that running a task's
/// binary from a subdirectory (e.g. when an IDE invokes `cargo run` inside
/// `tasks/<task>/`) still finds the right files.
pub(crate) fn workspace_root() -> &'static str {
    use std::sync::OnceLock;
    static ROOT: OnceLock<String> = OnceLock::new();
    ROOT.get_or_init(|| {
        let start = std::env::current_dir().expect("current dir");
        let mut dir = start.clone();
        loop {
            let manifest = dir.join("Cargo.toml");
            if manifest.is_file() {
                if let Ok(contents) = std::fs::read_to_string(&manifest) {
                    if contents.contains("[workspace]") {
                        return dir.to_string_lossy().into_owned();
                    }
                }
            }
            if !dir.pop() {
                return start.to_string_lossy().into_owned();
            }
        }
    })
}

/// How the workspace is laid out: where the tasks are and what the files of a test are called.
/// These are `defaultDirectory`, `inputExtension` and `answerExtension` of the workspace's
/// `chelper.properties`, the settings the CHelper IDE plugin edits; without that file, or without
/// a key, it is `tasks`, `.in` and `.ans`.
struct Layout {
    tasks: String,
    input: String,
    answer: String,
}

impl Layout {
    fn parse(properties: &str) -> Self {
        let mut layout = Layout {
            tasks: "tasks".to_string(),
            input: "in".to_string(),
            answer: "ans".to_string(),
        };
        for line in properties.lines() {
            let line = line.trim();
            if line.starts_with('#') || line.starts_with('!') {
                continue;
            }
            let Some(at) = line.find(['=', ':']) else {
                continue;
            };
            // a properties file escapes some characters with a backslash
            let value = line[at + 1..].trim().replace("\\:", ":").replace("\\=", "=");
            let value = value.replace("\\\\", "/");
            if value.is_empty() {
                continue;
            }
            match line[..at].trim() {
                "defaultDirectory" => layout.tasks = value.trim_matches('/').to_string(),
                "inputExtension" => layout.input = value.trim_start_matches('.').to_string(),
                "answerExtension" => layout.answer = value.trim_start_matches('.').to_string(),
                _ => {}
            }
        }
        layout
    }
}

fn layout() -> &'static Layout {
    use std::sync::OnceLock;
    static LAYOUT: OnceLock<Layout> = OnceLock::new();
    LAYOUT.get_or_init(|| {
        let file = format!("{}/chelper.properties", workspace_root());
        Layout::parse(&std::fs::read_to_string(file).unwrap_or_default())
    })
}

/// Absolute path of the directory of a task.
pub(crate) fn task_directory(task: &str) -> String {
    format!("{}/{}/{}", workspace_root(), layout().tasks, task)
}

/// Extension of the input file of a test, without the dot.
pub(crate) fn input_extension() -> &'static str {
    &layout().input
}

/// Extension of the answer file of a test, without the dot.
pub(crate) fn answer_extension() -> &'static str {
    &layout().answer
}

/// True when the run was started by the "Stress Test" button of the CHelper IDE plugin. The tester of a
/// task then runs its stress set instead of the sample tests:
///
/// ```ignore
/// if tester::stress_requested() {
///     return tester.test_generated("Stress test", false, StressTest);
/// }
/// ```
///
/// In such a run a failing generated test is kept as a sample test of the task, named `_1`, `_2`, ...
pub fn stress_requested() -> bool {
    print::stress()
}

pub enum Outcome {
    /// `score` is `Some(n)` when the test passed with a numeric score (e.g.,
    /// for a heuristic problem) and `None` when the test passed with no score
    /// (binary checker). Aggregate stats in `Tester::test` are computed only
    /// over tests with `Some(_)` scores.
    OK {
        duration: Duration,
        input_exhausted: bool,
        score: Option<i64>,
    },
    TimeLimit {
        duration: Duration,
        input_exhausted: bool,
    },
    WrongAnswer {
        checker_output: String,
        input_exhausted: bool,
    },
    RuntimeError {
        panic_reason: String,
    },
}

/// How the solution is run on a test and judged.
pub enum Runner<I: Io> {
    /// On the test, its output given to the checker; without one the output is compared with the
    /// answer token by token.
    Classic { checker: Option<Checker<I>> },
    /// By the interactor; without one the solution is talked to from the console.
    Interactive { interactor: Option<Interactor<I>> },
    /// Twice, the second time on what the first run printed: the solution is run on the line
    /// `first` and the test, then on the line `second` and what the first run printed, and the
    /// checker gets the output of the second run. With `multi` the test starts with the number of
    /// test cases, which both runs are given.
    RunTwice {
        multi: bool,
        checker: Option<Checker<I>>,
    },
}

impl<I: Io> Clone for Runner<I> {
    fn clone(&self) -> Self {
        *self
    }
}

impl<I: Io> Copy for Runner<I> {}

pub struct Tester<I: Io> {
    pub(crate) time_limit: u64,
    pub(crate) print_limit: usize,
    pub(crate) task_folder: String,
    pub(crate) solution: Solution<I>,
    runner: Runner<I>,
}

impl<I: Io> Tester<I> {
    /// `time_limit` is in milliseconds, `print_limit` is how much of a test and of an output is
    /// shown, `task_folder` the directory of the task among the tasks of the workspace.
    pub fn new(
        time_limit: u64,
        print_limit: usize,
        task_folder: String,
        solution: Solution<I>,
        runner: Runner<I>,
    ) -> Self {
        Self {
            time_limit,
            print_limit,
            task_folder,
            solution,
            runner,
        }
    }

    pub fn test_samples(&self) -> bool {
        let test_set = SampleTests {
            task_folder: self.task_folder.clone(),
        };
        self.test(test_set)
    }

    #[cfg(feature = "test")]
    pub fn test_generated<Set: GeneratedTestSet<I>>(
        &self,
        _name: &str,
        _print_details: bool,
        _set: Set,
    ) -> bool {
        true
    }

    #[cfg(not(feature = "test"))]
    pub fn test_generated<Set: GeneratedTestSet<I>>(
        &self,
        name: &str,
        print_details: bool,
        set: Set,
    ) -> bool
    where
        Set::TestId: 'static,
    {
        let test_set = GeneratedTests {
            name: name.to_string(),
            print_details,
            set,
            io: std::marker::PhantomData::<I>,
        };
        self.test(test_set)
    }

    fn test<T: TestSet>(&self, test_set: T) -> bool {
        let selected = print::selected_tests();
        if selected.is_some() && !test_set.is_stored() {
            return true;
        }
        let mut test_failed = 0usize;
        let mut test_total = 0usize;
        print::start_test_set(test_set.name());
        // In the IDE a detailed set is a suite with a node per test; a quiet one (stress) is a single node.
        let details = test_set.print_details();
        if details {
            print::ide_message("testSuiteStarted", &[("name", test_set.name())]);
        } else {
            print::ide_message("testStarted", &[("name", test_set.name())]);
        }
        let mut max_time = Duration::default();
        let mut scores: Vec<Option<i64>> = Vec::new();
        // In the IDE a quiet set does not print a line per test (there may be millions): it says how far
        // it is once a second.
        let quiet_in_ide = !details && print::ide();
        let started = std::time::Instant::now();
        let mut last_report = started;
        for test in test_set.tests() {
            if let Some(selected) = selected {
                if !selected.contains(&test.to_string()) {
                    continue;
                }
            }
            // a test that is asked for by name is run even if it is switched off
            if selected.is_none()
                && test_set.is_stored()
                && print::skipped_tests().contains(&test.to_string())
            {
                let ide_name = format!("Test {}", test);
                print::ide_message(
                    "testIgnored",
                    &[("name", &ide_name), ("message", "Test is switched off")],
                );
                continue;
            }
            test_total += 1;
            let input = test_set.input(&test);
            let expected = test_set.output(&test, &input);
            let ide_name = format!("Test {}", test);
            if details {
                if test_set.is_stored() {
                    let location = format!("chelper-rust://{}/{}", self.task_folder, test);
                    print::ide_message(
                        "testStarted",
                        &[("name", &ide_name), ("locationHint", &location)],
                    );
                } else {
                    print::ide_message("testStarted", &[("name", &ide_name)]);
                }
            }
            if !quiet_in_ide {
                print::start_test(
                    &test,
                    self.trim(&input),
                    expected.as_ref().map(|v| self.trim(v.as_slice())),
                    details,
                );
            }
            let outcome = self.run_single_test(&input, expected.as_deref(), &test_set, &test);
            let failure = match &outcome {
                Outcome::OK { .. } => None,
                Outcome::TimeLimit { .. } => Some("Time Limit".to_string()),
                Outcome::WrongAnswer { checker_output, .. } => {
                    Some(format!("Wrong Answer ({})", checker_output))
                }
                Outcome::RuntimeError { panic_reason } => {
                    Some(format!("Runtime Error ({})", panic_reason))
                }
            };
            let is_wrong_answer = matches!(outcome, Outcome::WrongAnswer { .. });
            let duration = match &outcome {
                Outcome::OK { duration, .. } | Outcome::TimeLimit { duration, .. } => {
                    duration.as_millis().to_string()
                }
                _ => "0".to_string(),
            };
            if let Outcome::OK { duration, score, .. } = outcome {
                max_time = max_time.max(duration);
                scores.push(score);
            } else {
                test_failed += 1;
                if !details {
                    print::start_test(
                        &test,
                        self.trim(&input),
                        expected.as_ref().map(|v| self.trim(v.as_slice())),
                        true,
                    );
                    print::end_test(outcome, true);
                    if print::stress() {
                        // asked for by the IDE: the failing test is kept as a sample test named _1, _2, ...,
                        // apart from the numbered tests of the task
                        let tests = format!("{}/tests", task_directory(&self.task_folder));
                        let mut number = 1usize;
                        if let Ok(entries) = std::fs::read_dir(&tests) {
                            for entry in entries.flatten() {
                                let path = entry.path();
                                if path.extension().and_then(|e| e.to_str()) != Some(input_extension()) {
                                    continue;
                                }
                                let stem = path.file_stem().and_then(|s| s.to_str()).unwrap_or("");
                                if let Some(Ok(n)) = stem.strip_prefix('_').map(|n| n.parse::<usize>()) {
                                    number = number.max(n + 1);
                                }
                            }
                        }
                        std::fs::write(
                            format!("{}/_{}.{}", tests, number, input_extension()),
                            &input,
                        )
                        .unwrap();
                        if let Some(expected) = &expected {
                            std::fs::write(
                                format!("{}/_{}.{}", tests, number, answer_extension()),
                                expected,
                            )
                            .unwrap();
                        }
                        println!("{}Added to the task as test _{}{}", print::BLUE, number, print::DEF);
                    } else {
                        for i in (0..1000).rev() {
                            let in_file = format!(
                                "{}/tests/.failed_{:03}.{}",
                                task_directory(&self.task_folder),
                                i,
                                input_extension()
                            );
                            if Path::new(&in_file).exists() {
                                continue;
                            }
                            File::create(in_file).unwrap().write_all(&input).unwrap();
                            if let Some(expected) = &expected {
                                File::create(format!(
                                    "{}/tests/.failed_{:03}.{}",
                                    task_directory(&self.task_folder),
                                    i,
                                    answer_extension()
                                ))
                                .unwrap()
                                .write_all(expected)
                                .unwrap();
                            }
                            break;
                        }
                    }
                    let message = format!("{}: {}", ide_name, failure.unwrap_or_default());
                    print::ide_message(
                        "testFailed",
                        &[("name", test_set.name()), ("message", &message)],
                    );
                    print::ide_message("testFinished", &[("name", test_set.name())]);
                    return false;
                }
            }
            if quiet_in_ide {
                if last_report.elapsed() >= Duration::from_secs(1) {
                    last_report = std::time::Instant::now();
                    println!(
                        "{} tests passed in {} s.",
                        test_total,
                        started.elapsed().as_secs()
                    );
                }
            } else {
                print::end_test(outcome, details);
            }
            if details {
                if let Some(message) = failure {
                    // the IDE shows a diff when it is given both sides
                    let actual = if is_wrong_answer {
                        test_set.saved_output(&test)
                    } else {
                        None
                    };
                    match (&expected, actual) {
                        (Some(expected), Some(actual)) => print::ide_message(
                            "testFailed",
                            &[
                                ("name", &ide_name),
                                ("message", &message),
                                ("type", "comparisonFailure"),
                                ("expected", &String::from_utf8_lossy(expected)),
                                ("actual", &String::from_utf8_lossy(&actual)),
                            ],
                        ),
                        _ => print::ide_message(
                            "testFailed",
                            &[("name", &ide_name), ("message", &message)],
                        ),
                    }
                }
                print::ide_message(
                    "testFinished",
                    &[("name", &ide_name), ("duration", &duration)],
                );
            }
        }
        print::end_test_set(test_failed, test_total, max_time, &scores);
        if details {
            print::ide_message("testSuiteFinished", &[("name", test_set.name())]);
        } else {
            print::ide_message("testFinished", &[("name", test_set.name())]);
        }
        test_failed == 0
    }

    fn run_single_test<T: TestSet>(
        &self,
        input: &[u8],
        expected: Option<&[u8]>,
        test_set: &T,
        test_id: &T::TestId,
    ) -> Outcome {
        match self.runner {
            Runner::Classic { checker } => {
                run_single_test_classic(self, checker, input, expected, test_set, test_id)
            }
            Runner::Interactive { interactor } => run_single_test_interactive(
                self,
                move |input, expected, runner| match interactor {
                    Some(interactor) => interactor(
                        I::input_from_slice(input),
                        expected.map(I::input_from_slice),
                        runner,
                    ),
                    None => interactive::std_interactor(runner),
                },
                input,
                expected,
                test_set.print_details(),
            ),
            Runner::RunTwice { multi, checker } => run_single_test_interactive(
                self,
                move |input, expected, runner| {
                    task::run_twice(multi, checker, input, expected, runner)
                },
                input,
                expected,
                test_set.print_details(),
            ),
        }
    }

    pub(crate) fn trim<'a>(&self, s: &'a [u8]) -> &'a [u8] {
        if s.len() > self.print_limit {
            &s[..self.print_limit]
        } else {
            s
        }
    }
}

pub(crate) fn process_error(err: Box<dyn Any + Send>) -> Outcome {
    match err.downcast::<&str>() {
        Ok(as_string) => Outcome::RuntimeError {
            panic_reason: as_string.to_string(),
        },
        Err(_) => Outcome::RuntimeError {
            panic_reason: String::new(),
        },
    }
}
