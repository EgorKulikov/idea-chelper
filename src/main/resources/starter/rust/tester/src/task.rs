//! A task: its programs, its tests, and how the solution is run on a test that is a file.

use crate::json::Json;
use crate::print::{first_lines, seconds, trimmed};
use crate::process::{Process, Stream};
use crate::settings::Settings;
use std::cmp::Ordering;
use std::collections::HashMap;
use std::ffi::OsStr;
use std::path::{Path, PathBuf};
use std::time::Instant;

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Kind {
    Ok,
    WrongAnswer,
    TimeLimit,
    RuntimeError,
}

pub struct Verdict {
    pub kind: Kind,
    pub message: String,
    pub milliseconds: u64,
}

impl Verdict {
    pub fn ok() -> Verdict {
        Verdict { kind: Kind::Ok, message: String::new(), milliseconds: 0 }
    }

    pub fn new(kind: Kind, message: impl Into<String>) -> Verdict {
        Verdict { kind, message: message.into(), milliseconds: 0 }
    }

    pub fn passed(&self) -> bool {
        self.kind == Kind::Ok
    }
}

impl std::fmt::Display for Verdict {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(match self.kind {
            Kind::Ok => "OK",
            Kind::WrongAnswer => "Wrong Answer",
            Kind::TimeLimit => "Time Limit",
            Kind::RuntimeError => "Runtime Error",
        })?;
        if !self.message.is_empty() {
            write!(f, " ({})", self.message)?;
        }
        Ok(())
    }
}

pub struct Task {
    pub name: String,
    pub tests: PathBuf,
    /// Milliseconds.
    pub time_limit: u64,
    pub interactive: bool,
    pub solution: PathBuf,
    pub checker: Option<PathBuf>,
    pub interactor: Option<PathBuf>,
    pub stress: Option<PathBuf>,
    pub extra_tests: Option<PathBuf>,
    pub brute: Option<PathBuf>,
    /// A directory for the files of a run, gone when the task is.
    pub scratch: PathBuf,
    /// Set while generated tests are run: what the solution says on the way is not shown.
    pub quiet: bool,
    /// Whether the tests of the task can be opened in the IDE by their names: those of a task of
    /// the tasks directory can.
    pub located: bool,
    input_extension: String,
    answer_extension: String,
}

impl Task {
    /// The task of that directory, its programs taken by their names from the ones cargo built:
    /// `<name>` is the solution, `<name>_checker` its checker and so on. Nothing if the solution
    /// is not among them.
    pub fn new(settings: &Settings, name: &str, directory: &Path, programs: &HashMap<String, PathBuf>) -> Option<Task> {
        let part = |part: &str| programs.get(&format!("{name}_{part}")).cloned();
        let mut task = Task {
            name: name.to_string(),
            tests: directory.join("tests"),
            time_limit: 2000,
            interactive: false,
            solution: programs.get(name)?.clone(),
            checker: part("checker"),
            interactor: part("interactor"),
            stress: part("stress"),
            extra_tests: part("extra_tests"),
            brute: part("brute"),
            scratch: std::env::temp_dir().join(format!(
                "chelper_{}_{}_{}",
                name,
                std::process::id(),
                std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |d| d.subsec_nanos())
            )),
            quiet: false,
            located: false,
            input_extension: settings.input_extension.clone(),
            answer_extension: settings.answer_extension.clone(),
        };
        let described = std::fs::read_to_string(directory.join("task.json")).ok().and_then(|text| Json::parse(&text));
        if let Some(described) = described {
            if let Some(limit) = described.get("timeLimit").and_then(Json::as_number) {
                task.time_limit = (limit as u64).max(1);
            }
            task.interactive = described.get("interactive").and_then(Json::as_bool) == Some(true);
        }
        let _ = std::fs::create_dir_all(&task.scratch);
        Some(task)
    }

    /// The source file of a part, as the messages name it.
    pub fn part_file(&self, part: &str) -> String {
        format!("{}_{}.rs", self.name, part)
    }

    /// A solution that runs longer than this is stopped.
    pub fn kill_limit(&self) -> u64 {
        (2 * self.time_limit).max(self.time_limit + 2000)
    }

    pub fn input_file(&self, test: &str) -> PathBuf {
        self.tests.join(format!("{}{}", test, self.input_extension))
    }

    pub fn answer_file(&self, test: &str) -> PathBuf {
        self.tests.join(format!("{}{}", test, self.answer_extension))
    }

    pub fn output_file(&self, test: &str) -> PathBuf {
        self.tests.join(format!("{test}.out"))
    }

    pub fn test_names(&self) -> Vec<String> {
        let mut names = Vec::new();
        for entry in std::fs::read_dir(&self.tests).into_iter().flatten().flatten() {
            let file = entry.file_name().to_string_lossy().into_owned();
            let is_file = entry.file_type().is_ok_and(|kind| !kind.is_dir());
            if is_file && !file.starts_with('.') && file.len() > self.input_extension.len() {
                if let Some(name) = file.strip_suffix(&self.input_extension) {
                    names.push(name.to_string());
                }
            }
        }
        names.sort_by(|a, b| test_order(a, b));
        names
    }

    /// Where what the solution says to you goes: to the console, or to a file while that is not shown.
    pub fn solution_errors(&self) -> Stream {
        if self.quiet {
            Stream::File(self.scratch.join("solution.err"))
        } else {
            Stream::Inherit
        }
    }

    /// Called when the solution did not end well: a colour it set for what it says to you, as the
    /// one of sites/default.rs does, is still set.
    pub fn reset_colours(&self) {
        if !self.quiet {
            eprint!("\x1B[0m");
        }
    }

    /// The answer of a test for a program that is given a file: an empty one if the test has none.
    pub fn answer_given(&self, answer: &Path) -> PathBuf {
        if answer.exists() {
            return answer.to_path_buf();
        }
        let empty = self.scratch.join("no.ans");
        let _ = std::fs::write(&empty, "");
        empty
    }
}

impl Drop for Task {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.scratch);
    }
}

/// The text of a file, or nothing if there is no such file.
pub fn read_file(path: &Path) -> Option<String> {
    std::fs::read(path).ok().map(|content| String::from_utf8_lossy(&content).into_owned())
}

/// Numbered tests by number, then the rest by name with the numbers in them compared as numbers.
fn test_order(a: &str, b: &str) -> Ordering {
    let number = |name: &str| !name.is_empty() && name.bytes().all(|c| c.is_ascii_digit());
    if number(a) != number(b) {
        return if number(a) { Ordering::Less } else { Ordering::Greater };
    }
    let (a, b) = (a.as_bytes(), b.as_bytes());
    let (mut i, mut j) = (0, 0);
    while i < a.len() && j < b.len() {
        if a[i].is_ascii_digit() && b[j].is_ascii_digit() {
            let digits = |text: &[u8], from: usize| {
                let length = text[from..].iter().take_while(|c| c.is_ascii_digit()).count();
                let zeros = text[from..from + length - 1].iter().take_while(|&&c| c == b'0').count();
                (from + zeros, from + length)
            };
            let (from_a, to_a) = digits(a, i);
            let (from_b, to_b) = digits(b, j);
            let (value_a, value_b) = (&a[from_a..to_a], &b[from_b..to_b]);
            let order = value_a.len().cmp(&value_b.len()).then(value_a.cmp(value_b));
            if order != Ordering::Equal {
                return order;
            }
            i = to_a;
            j = to_b;
        } else {
            if a[i] != b[j] {
                return a[i].cmp(&b[j]);
            }
            i += 1;
            j += 1;
        }
    }
    (a.len() - i).cmp(&(b.len() - j)).then(a.cmp(b))
}

/// Compares the output with the answer word by word; says where they differ, if they do.
fn compare_tokens(answer: &str, output: &str) -> Option<String> {
    let expected: Vec<&str> = answer.split_ascii_whitespace().collect();
    let actual: Vec<&str> = output.split_ascii_whitespace().collect();
    for (i, (one, other)) in expected.iter().zip(&actual).enumerate() {
        if one != other {
            return Some(format!("token #{}: expected '{}', found '{}'", i + 1, trimmed(one), trimmed(other)));
        }
    }
    if expected.len() != actual.len() {
        return Some(format!("expected {} tokens, found {}", expected.len(), actual.len()));
    }
    None
}

/// Has the output checked: by the checker of the task if it has one, otherwise against the answer.
fn check(task: &Task, input: &Path, answer: &Path, output: &Path) -> Verdict {
    if let Some(checker) = &task.checker {
        // as testlib has it: the test, the output, the answer; the exit code is the verdict
        let said = task.scratch.join("checker.txt");
        let answer = task.answer_given(answer);
        let arguments: [&OsStr; 3] = [input.as_ref(), output.as_ref(), answer.as_ref()];
        let mut checker = Process::start(checker, &arguments, Stream::Null, Stream::File(said.clone()), Stream::ToOutput);
        if !checker.wait_for(Some(60000)) {
            checker.stop();
            return Verdict::new(Kind::WrongAnswer, "the checker did not finish in a minute");
        }
        let message = first_lines(&read_file(&said).unwrap_or_default());
        if !checker.description.is_empty() {
            let message = if message.is_empty() { format!("checker: {}", checker.description) } else { message };
            return Verdict::new(Kind::WrongAnswer, message);
        }
        return Verdict::new(Kind::Ok, message);
    }
    if let Some(expected) = read_file(answer) {
        if let Some(difference) = compare_tokens(&expected, &read_file(output).unwrap_or_default()) {
            return Verdict::new(Kind::WrongAnswer, difference);
        }
    }
    Verdict::ok()
}

/// Runs the solution on a test that is a file, its output going to a file.
pub fn run_classic(task: &Task, input: &Path, answer: &Path, output: &Path) -> Verdict {
    let started = Instant::now();
    let mut solution = Process::start(
        &task.solution,
        &[],
        Stream::File(input.to_path_buf()),
        Stream::File(output.to_path_buf()),
        task.solution_errors(),
    );
    let finished = solution.wait_for(Some(task.kill_limit()));
    if !finished {
        solution.stop();
    }
    let milliseconds = started.elapsed().as_millis() as u64;
    if !finished || !solution.description.is_empty() {
        task.reset_colours();
    }
    let mut verdict = if !finished {
        Verdict::new(Kind::TimeLimit, format!("stopped after {}s", seconds(milliseconds)))
    } else if !solution.description.is_empty() {
        Verdict::new(Kind::RuntimeError, solution.description.clone())
    } else if milliseconds > task.time_limit {
        Verdict::new(Kind::TimeLimit, "")
    } else {
        check(task, input, answer, output)
    };
    verdict.milliseconds = milliseconds;
    verdict
}
