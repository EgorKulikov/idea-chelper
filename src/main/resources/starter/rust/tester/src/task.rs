//! A task: its programs, its tests, and how the solution is run on a test that is a file.

use crate::json::Json;
use crate::print::{first_lines, say, seconds, trimmed, BLUE, DEF};
use crate::process::{Process, Stream};
use crate::settings::Settings;
use std::cmp::Ordering;
use std::collections::HashMap;
use std::ffi::{OsStr, OsString};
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

/// How the solution of a task is given a test, see the header of main.rs: the first that applies.
#[derive(Clone)]
pub enum Interaction {
    /// `externalInteractor` of task.json with `{solution}` in it: a program that starts the
    /// solution itself. The command, split into its arguments.
    Tool(Vec<String>),
    /// `externalInteractor` of task.json without: a program used in the place of the interactor.
    External(Vec<String>),
    /// The part run_twice: an interactor, after which what the last run of the solution printed
    /// is checked as the output of the test.
    RunTwice(PathBuf),
    /// The part interactor: its verdict is the verdict.
    Interactor(PathBuf),
    /// `externalInteractor` of task.json that cannot be split into arguments: every test is a
    /// wrong answer that says this.
    Broken(String),
    /// `interactive` of task.json and none of the above: you type what the solution reads.
    Console,
    /// The solution reads the test and prints its output.
    Classic,
}

/// Which programs of a task can be started once and asked for one test after another, see
/// serve.rs: those whose source says so.
#[derive(Clone, Copy, Default)]
pub struct Serves {
    pub solution: bool,
    pub stress: bool,
    pub brute: bool,
    pub checker: bool,
}

impl Serves {
    /// Read from the sources of the task: `src/main.rs` is the solution, `src/bin/<task>_<part>.rs`
    /// a part. None does if CHELPER_STRESS_SERVE is 0: every program is then started for every test.
    fn of(name: &str, directory: &Path) -> Serves {
        if std::env::var_os("CHELPER_STRESS_SERVE").is_some_and(|value| value == "0") {
            return Serves::default();
        }
        let says = |file: PathBuf| read_file(&file).is_some_and(|source| source.contains("CHELPER_SERVE"));
        let part = |part: &str| says(directory.join("src").join("bin").join(format!("{name}_{part}.rs")));
        Serves {
            solution: says(directory.join("src").join("main.rs")),
            stress: part("stress"),
            brute: part("brute"),
            checker: part("checker"),
        }
    }
}

pub struct Task {
    pub name: String,
    /// Where its task.json is; the programs of the problem setters are started there.
    pub directory: PathBuf,
    pub tests: PathBuf,
    /// Milliseconds.
    pub time_limit: u64,
    pub interaction: Interaction,
    /// The names of the tests that are switched off, `disabledTests` of task.json: the IDE says
    /// which to leave out of a run of the task, and a task kept as a test leaves these out.
    pub disabled: Vec<String>,
    /// The task has an interactor part that is not used: its run_twice part is.
    pub interactor_unused: bool,
    pub solution: PathBuf,
    pub checker: Option<PathBuf>,
    pub stress: Option<PathBuf>,
    pub extra_tests: Option<PathBuf>,
    pub brute: Option<PathBuf>,
    /// Which of its programs can be asked for the tests of a whole stress run, see serve.rs.
    pub serves: Serves,
    /// A directory for the files of a run, gone when the task is.
    pub scratch: PathBuf,
    /// The tester made that directory itself, see `make_scratch`: only then is it its to remove.
    scratch_made: bool,
    /// Set while generated tests are run: what the solution says on the way is not shown.
    pub quiet: bool,
    /// How much memory the solution may use, in megabytes; 0 is no limit. See `Settings`.
    pub memory_limit: u64,
    /// The task is run as a test of the library and not by somebody who is working on it: only
    /// then is a run stopped for taking too long.
    pub kept: bool,
    /// Set while generated tests are run, see `run_stress`: nobody watches a single one of them, so
    /// a run is stopped for taking too long there too.
    pub stopping: bool,
    /// Whether the tests of the task can be opened in the IDE by their names: those of a task of
    /// the tasks directory can.
    pub located: bool,
    input_extension: String,
    answer_extension: String,
}

/// Where a run that is told to leaves what the runs of the solution were sent, see
/// CHELPER_RUN_INPUTS in main.rs: the directory, made if it is not there. None if the run is not
/// told to, is a stress run, or cannot make it.
pub fn record_directory() -> Option<PathBuf> {
    let directory = std::env::var_os("CHELPER_RUN_INPUTS")
        .filter(|directory| !directory.is_empty() && std::env::var_os("CHELPER_STRESS").is_none())?;
    let directory = PathBuf::from(directory);
    std::fs::create_dir_all(&directory).is_ok().then_some(directory)
}

impl Task {
    /// The task of that directory, its programs taken by their names from the ones cargo built:
    /// `<name>` is the solution, `<name>_checker` its checker and so on. Nothing if the solution
    /// is not among them.
    pub fn new(settings: &Settings, name: &str, directory: &Path, programs: &HashMap<String, PathBuf>) -> Option<Task> {
        let part = |part: &str| programs.get(&format!("{name}_{part}")).cloned();
        let mut task = Task {
            name: name.to_string(),
            directory: directory.to_path_buf(),
            tests: directory.join("tests"),
            time_limit: 2000,
            interaction: Interaction::Classic,
            disabled: Vec::new(),
            interactor_unused: false,
            solution: programs.get(name)?.clone(),
            checker: part("checker"),
            stress: part("stress"),
            extra_tests: part("extra_tests"),
            brute: part("brute"),
            serves: Serves::of(name, directory),
            scratch: PathBuf::new(),
            scratch_made: false,
            quiet: false,
            // CHELPER_KEPT says so for a run that is not of the `tests` action, which says it itself
            kept: std::env::var_os("CHELPER_KEPT").is_some(),
            stopping: false,
            located: false,
            input_extension: settings.input_extension.clone(),
            answer_extension: settings.answer_extension.clone(),
            memory_limit: settings.memory_limit,
        };
        // A description that is not there says nothing, and that is no news. One that is there and
        // cannot be read says nothing either, which is said: the task is not run as it was set up.
        let described = match std::fs::read_to_string(directory.join("task.json")) {
            Ok(text) => Json::parse(&text)
                .filter(|described| matches!(described, Json::Object(_)))
                .ok_or_else(|| Some("it is not a JSON object".to_string())),
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => Err(None),
            Err(error) => Err(Some(error.to_string())),
        };
        if let Err(Some(why)) = &described {
            say(format!(
                "{BLUE}task.json of {name} could not be read ({why}): its defaults are assumed (a time limit of 2000 ms, no externalInteractor, not interactive, no test switched off){DEF}"
            ));
        }
        let mut interactive = false;
        let mut external = Ok(Vec::new());
        if let Ok(described) = described {
            let disabled = described.get("disabledTests").map(Json::as_array).unwrap_or_default();
            task.disabled = disabled.iter().filter_map(Json::as_str).map(str::to_string).collect();
            if let Some(limit) = described.get("timeLimit").and_then(Json::as_number) {
                task.time_limit = (limit as u64).max(1);
            }
            interactive = described.get("interactive").and_then(Json::as_bool) == Some(true);
            external = split_command(described.get("externalInteractor").and_then(Json::as_str).unwrap_or_default());
        }
        let (run_twice, interactor) = (part("run_twice"), part("interactor"));
        task.interaction = match external {
            Err(problem) => Interaction::Broken(format!("externalInteractor of task.json is not a command: {problem}")),
            Ok(external) if external.iter().any(|argument| argument.contains(SOLUTION)) => Interaction::Tool(external),
            Ok(external) if !external.is_empty() => Interaction::External(external),
            Ok(_) => {
                if let Some(run_twice) = run_twice {
                    task.interactor_unused = interactor.is_some();
                    Interaction::RunTwice(run_twice)
                } else if let Some(interactor) = interactor {
                    Interaction::Interactor(interactor)
                } else if interactive {
                    Interaction::Console
                } else {
                    Interaction::Classic
                }
            }
        };
        (task.scratch, task.scratch_made) = make_scratch(name);
        Some(task)
    }

    /// Whether the runs of the task are stopped for taking too long: nobody watches them. Those of
    /// a task that is kept as a test, and the generated tests of a stress run.
    pub fn stops_runs(&self) -> bool {
        // (a run that is to leave what it was sent is one before a debugger: it is to end)
        self.kept || self.stopping || std::env::var_os("CHELPER_RUN_INPUTS").is_some_and(|directory| !directory.is_empty())
    }

    /// The source file of a part, as the messages name it.
    pub fn part_file(&self, part: &str) -> String {
        format!("{}_{}.rs", self.name, part)
    }

    /// A solution that runs longer than this is stopped, where runs are stopped at all: those of a
    /// task that is kept as a test, with nobody there to stop one that never ends, and those of a
    /// stress run, where a generated test on which the solution never ends is the failing test
    /// that is looked for. Another run of a task one is working on is let run to its end, and is a
    /// Time Limit then if it took too long.
    pub fn kill_limit(&self) -> u64 {
        if !self.stops_runs() {
            return u64::MAX / 4;
        }
        (2 * self.time_limit).max(self.time_limit + 2000)
    }

    pub fn input_file(&self, test: &str) -> PathBuf {
        self.tests.join(format!("{}{}", test, self.input_extension))
    }

    pub fn answer_file(&self, test: &str) -> PathBuf {
        self.tests.join(format!("{}{}", test, self.answer_extension))
    }

    pub fn output_file(&self, test: &str) -> PathBuf {
        // A run that is to leave what it was sent, one before a debugger, leaves what the solution
        // printed there as well, where it can: the file by the test is that of the run of the one
        // who works on the task, which may be going on.
        if let Some(directory) = std::env::var_os("CHELPER_RUN_INPUTS")
            .filter(|directory| !directory.is_empty() && std::env::var_os("CHELPER_STRESS").is_none())
        {
            let directory = PathBuf::from(directory);
            if std::fs::create_dir_all(&directory).is_ok() {
                return directory.join(format!("{test}.out"));
            }
            // (nor where it cannot: with what the tester keeps for itself then)
            return self.scratch.join(format!("{test}.out"));
        }
        self.tests.join(format!("{test}.out"))
    }

    /// The name of the test whose input the file is: the name of the file less the extension of an
    /// input, or less its last extension if it has another.
    pub fn test_of(&self, input: &Path) -> String {
        let file = input.file_name().unwrap_or_default().to_string_lossy();
        match file.strip_suffix(&self.input_extension) {
            Some(name) if !name.is_empty() && !self.input_extension.is_empty() => name.to_string(),
            _ => input.file_stem().unwrap_or_default().to_string_lossy().into_owned(),
        }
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

impl Task {
    /// The task once more, for one of several that run its generated tests at the same time: with
    /// a directory of its own for the files of its runs, inside the one of the task and gone with
    /// it.
    pub fn worker(&self, number: usize) -> Task {
        let scratch = self.scratch.join(format!("worker{number}"));
        let _ = std::fs::create_dir_all(&scratch);
        Task {
            name: self.name.clone(),
            directory: self.directory.clone(),
            tests: self.tests.clone(),
            time_limit: self.time_limit,
            interaction: self.interaction.clone(),
            disabled: self.disabled.clone(),
            interactor_unused: self.interactor_unused,
            solution: self.solution.clone(),
            checker: self.checker.clone(),
            stress: self.stress.clone(),
            extra_tests: self.extra_tests.clone(),
            brute: self.brute.clone(),
            serves: self.serves,
            scratch,
            scratch_made: false,
            quiet: self.quiet,
            memory_limit: self.memory_limit,
            kept: self.kept,
            stopping: self.stopping,
            located: self.located,
            input_extension: self.input_extension.clone(),
            answer_extension: self.answer_extension.clone(),
        }
    }
}

impl Drop for Task {
    fn drop(&mut self) {
        if self.scratch_made {
            let _ = std::fs::remove_dir_all(&self.scratch);
        }
    }
}

/// Makes the directory for the files of a run, and says whether it did. The directory is a new
/// one under the directory for temporary files, which every user of the machine may share: it is
/// made, never taken over, so a directory or a link that somebody else put there under the name
/// is not written into, and another name is tried; on unix it is for its owner alone. The name
/// ends with a number that is not known beforehand.
fn make_scratch(task: &str) -> (PathBuf, bool) {
    use std::hash::{BuildHasher, Hasher};
    // for its owner alone, where there are such rights
    #[cfg_attr(not(unix), allow(unused_mut))]
    let mut builder = std::fs::DirBuilder::new();
    #[cfg(unix)]
    std::os::unix::fs::DirBuilderExt::mode(&mut builder, 0o700);
    let mut scratch = PathBuf::new();
    let mut problem = String::new();
    for _ in 0..100 {
        // what the standard library keys its hash tables with: a new number at every call
        let number = std::collections::hash_map::RandomState::new().build_hasher().finish();
        scratch = std::env::temp_dir().join(format!("chelper_{task}_{}_{number:016x}", std::process::id()));
        match builder.create(&scratch) {
            Ok(()) => return (scratch, true),
            Err(error) => {
                problem = error.to_string();
                if error.kind() != std::io::ErrorKind::AlreadyExists {
                    break;
                }
            }
        }
    }
    // the files of a run have no place then, and the runs that need one say so
    say(format!("{BLUE}No directory for the files of a run could be made: {} ({problem}){DEF}", scratch.display()));
    (scratch, false)
}

/// A run of the solution may print this much, 64 MiB: one that prints more is stopped and is a
/// Runtime Error. With an interactor it is what the run printed and the interactor has not taken
/// yet that may be this much, and for a run twice task, where what a run printed is kept, all of it.
pub const PRINTED_LIMIT: u64 = 64 << 20;
pub const PRINTED_TOO_MUCH: &str = "the solution printed more than 64 MiB";

/// The reason of a run that was stopped for the memory it used.
pub fn used_too_much(task: &Task) -> String {
    format!("the solution used more than {} MB of memory and was stopped", task.memory_limit)
}

/// Whether the program uses more memory than a solution of the task may.
pub fn over_memory(task: &Task, program: &Process) -> bool {
    task.memory_limit > 0 && program.memory().is_some_and(|bytes| bytes > task.memory_limit * 1024 * 1024)
}

/// What stands for the command that runs the solution in the command of a testing tool.
const SOLUTION: &str = "{solution}";
/// What stands for the test, a file that may be written to and the answer of the test in the
/// command of a program of the problem setters.
const FILES: [&str; 3] = ["{input}", "{output}", "{answer}"];

/// Splits a command line the way a POSIX shell does: at the spaces and tabs (and at nothing
/// else: a line end or a space that is not the ASCII one is a character of an argument) that are
/// not between quotes. Between single quotes everything is as it is written; between double quotes a
/// backslash makes the `"` or `\` after it an ordinary character and is one itself before anything
/// else; outside quotes it makes the character after it, whatever that is, an ordinary one. On
/// Windows, where it is a part of every path, a backslash is an ordinary character except before
/// a `"`. A quote that is not closed is an error.
pub fn split_command(line: &str) -> Result<Vec<String>, String> {
    let mut arguments = Vec::new();
    let mut argument = String::new();
    // an argument can be empty: ""
    let mut begun = false;
    let mut quote = None;
    let mut characters = line.chars().peekable();
    while let Some(c) = characters.next() {
        let next = characters.peek().copied();
        let escapes = c == '\\'
            && match (quote, next) {
                (Some('\''), _) | (_, None) => false,
                (_, Some(next)) if cfg!(windows) => next == '"',
                (Some(_), Some(next)) => next == '"' || next == '\\',
                (None, Some(_)) => true,
            };
        if escapes {
            argument.extend(characters.next());
            begun = true;
        } else if let Some(open) = quote {
            if c == open {
                quote = None;
            } else {
                argument.push(c);
            }
        } else if c == '\'' || c == '"' {
            quote = Some(c);
            begun = true;
        } else if c == ' ' || c == '\t' {
            if begun {
                arguments.push(std::mem::take(&mut argument));
                begun = false;
            }
        } else {
            argument.push(c);
            begun = true;
        }
    }
    if quote.is_some() {
        return Err("no closing quotation".to_string());
    }
    if begun {
        arguments.push(argument);
    }
    Ok(arguments)
}

impl Task {
    /// The command of a program of the problem setters for a test: its program and its arguments
    /// with the placeholders replaced. A command that names none of the three files is given
    /// them at its end, the way an interactor is started, unless it is a testing tool.
    /// The third is the program as the command names it, which is what a message says.
    pub fn command(&self, command: &[String], input: &Path, kept: &Path, answer: &Path) -> (PathBuf, Vec<OsString>, String) {
        let files = [input, kept, answer];
        let tool = matches!(self.interaction, Interaction::Tool(_));
        let named = command.iter().any(|argument| FILES.iter().any(|file| argument.contains(file)));
        // the solution is one program here; a command of several arguments would be several
        let mut values = vec![(SOLUTION, self.solution.to_string_lossy().into_owned())];
        values.extend(FILES.iter().zip(files).map(|(placeholder, file)| (*placeholder, file.to_string_lossy().into_owned())));
        let mut arguments: Vec<OsString> = Vec::new();
        for argument in command {
            // In one pass, from left to right: what was put in is not looked into again, so a path
            // that itself has a placeholder in it stays as it is.
            let mut filled = String::new();
            let mut rest = argument.as_str();
            while let Some(c) = rest.chars().next() {
                match values.iter().find(|(placeholder, _)| rest.starts_with(placeholder)) {
                    Some((placeholder, value)) => {
                        filled.push_str(value);
                        rest = &rest[placeholder.len()..];
                    }
                    None => {
                        filled.push(c);
                        rest = &rest[c.len_utf8()..];
                    }
                }
            }
            arguments.push(filled.into());
        }
        if !named && !tool {
            arguments.extend(files.iter().map(|file| file.as_os_str().to_os_string()));
        }
        let mut program = PathBuf::from(arguments.remove(0));
        let written = program.to_string_lossy().into_owned();
        // a program named by a path is in the directory of the task; a bare name is looked for
        // where programs are
        if program.is_relative() && program.components().count() > 1 {
            program = self.directory.join(program);
        }
        (program, arguments, written)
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
pub fn check(task: &Task, input: &Path, answer: &Path, output: &Path) -> Verdict {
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
    // an output that cannot be written, a directory being in its place, is said to be that
    if let Err(error) = std::fs::File::create(output) {
        return Verdict::new(Kind::RuntimeError, format!("{} could not be written: {error}", output.display()));
    }
    let started = Instant::now();
    let mut solution = Process::start(
        &task.solution,
        &[],
        Stream::File(input.to_path_buf()),
        Stream::File(output.to_path_buf()),
        task.solution_errors(),
    );
    // what it prints goes to the file, which is looked at while it runs: a solution that prints
    // without end is stopped when that is more than a run may print, not when the disk is full
    let mut finished = false;
    let mut flooded = false;
    let mut bloated = false;
    while !finished && !flooded && !bloated && (started.elapsed().as_millis() as u64) < task.kill_limit() {
        let left = task.kill_limit().saturating_sub(started.elapsed().as_millis() as u64);
        finished = solution.wait_for(Some(left.min(20)));
        flooded = !finished && std::fs::metadata(output).is_ok_and(|file| file.len() > PRINTED_LIMIT);
        // looked at as often: a solution that goes wrong does not get to take all the memory there is
        bloated = !finished && over_memory(task, &solution);
    }
    if !finished {
        solution.stop();
    }
    let milliseconds = started.elapsed().as_millis() as u64;
    if !finished || !solution.description.is_empty() {
        task.reset_colours();
    }
    // one that printed too much and ended by itself is seen here
    flooded = flooded || std::fs::metadata(output).is_ok_and(|file| file.len() > PRINTED_LIMIT);
    if flooded {
        // what is left of it is no more than a run may print
        let _ = std::fs::OpenOptions::new().write(true).open(output).and_then(|file| file.set_len(PRINTED_LIMIT));
    }
    let mut verdict = if bloated {
        Verdict::new(Kind::RuntimeError, used_too_much(task))
    } else if flooded {
        Verdict::new(Kind::RuntimeError, PRINTED_TOO_MUCH)
    } else if !finished {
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
