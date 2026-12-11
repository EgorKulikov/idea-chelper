//! Tasks whose solution talks to something: to an interactor, which is a part of the task or a
//! program of the problem setters and can have the solution started again; to a testing tool,
//! which starts the solution itself; or, with none of them, to you.

use crate::print::{first_lines, say, seconds, trimmed, BLUE, DEF, PRINT_LIMIT};
use crate::process::{Process, Stream};
use crate::task::{check, Interaction, Kind, Task, Verdict};
use std::ffi::OsStr;
use std::io::{BufRead, Read, Write};
use std::path::Path;
use std::process::{ChildStdin, ChildStdout};
use std::sync::mpsc::{Receiver, RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

/// The line an interactor prints to have the solution ended and started anew. It is not passed on
/// to the solution.
const NEXT: &[u8] = b"##chelper next";
/// The line the interactor is sent after the rest of what the run that was ended printed.
const END: &[u8] = b"##chelper end\n";
/// At most this much of what a program said is kept to be the reason of a verdict.
const KEPT_LIMIT: usize = 1 << 16;

/// Prints what goes one way of an interaction, line by line, each line marked.
struct Echo {
    mark: &'static str,
    quiet: bool,
    line: Vec<u8>,
    printed: usize,
}

impl Echo {
    fn add(&mut self, data: &[u8]) {
        for &c in data {
            if c == b'\n' {
                self.flush();
            } else if c != b'\r' {
                self.line.push(c);
            }
        }
    }

    fn flush(&mut self) {
        if !self.quiet && self.printed < PRINT_LIMIT * 20 {
            say(format!("{}{}", self.mark, trimmed(&String::from_utf8_lossy(&self.line))));
            self.printed += self.line.len().min(PRINT_LIMIT) + 1;
            if self.printed >= PRINT_LIMIT * 20 {
                say(format!("{}... (the rest is not shown)", self.mark));
            }
        }
        self.line.clear();
    }

    fn finish(&mut self) {
        if !self.line.is_empty() {
            self.flush();
        }
    }
}

/// What a run of the solution printed, once it has ended.
#[derive(Default)]
struct Printed {
    /// The input of the interactor, given back for the next run to print to.
    to_interactor: Option<ChildStdin>,
    /// All of it, if it was asked for.
    output: Vec<u8>,
    /// Whether it ended in the middle of a line.
    in_line: bool,
}

/// Copies what a run of the solution prints to the interactor, showing it.
fn hear_solution(from: Option<ChildStdout>, mut to: Option<ChildStdin>, quiet: bool, keep: bool) -> Printed {
    let mut echo = Echo { mark: "> ", quiet, line: Vec::new(), printed: 0 };
    let mut printed = Printed::default();
    let mut buffer = [0; 4096];
    if let Some(mut from) = from {
        while let Ok(size) = from.read(&mut buffer) {
            if size == 0 {
                break;
            }
            echo.add(&buffer[..size]);
            printed.in_line = buffer[size - 1] != b'\n';
            if keep {
                printed.output.extend_from_slice(&buffer[..size]);
            }
            if let Some(target) = to.as_mut() {
                // a program that has ended does not read; what is said to it is still read here, so
                // that the one saying it is not left waiting
                if target.write_all(&buffer[..size]).and_then(|_| target.flush()).is_err() {
                    to = None;
                }
            }
        }
    }
    echo.finish();
    printed.to_interactor = to;
    printed
}

/// What the interactor does, as the thread that reads what it prints sees it.
enum Event {
    /// It printed this for the solution.
    Said(Vec<u8>),
    /// It printed the line that asks for the next run of the solution.
    Next,
    /// It will print nothing more.
    Silent,
}

/// Reads what the interactor prints and tells of it. What is not the line that asks for the next
/// run is passed on at once: only the start of a line that may still become that line is held.
fn hear_interactor(from: Option<ChildStdout>, events: Sender<Event>) {
    let mut buffer = [0; 4096];
    let mut held: Vec<u8> = Vec::new();
    // the line that is being read is known not to be the one
    let mut passing = false;
    if let Some(mut from) = from {
        while let Ok(size) = from.read(&mut buffer) {
            if size == 0 {
                break;
            }
            let mut said = Vec::with_capacity(size);
            for &c in &buffer[..size] {
                if passing {
                    said.push(c);
                    passing = c != b'\n';
                } else if c == b'\n' {
                    if held.strip_suffix(b"\r").unwrap_or(&held) == NEXT {
                        held.clear();
                        if !said.is_empty() {
                            let _ = events.send(Event::Said(std::mem::take(&mut said)));
                        }
                        let _ = events.send(Event::Next);
                    } else {
                        said.append(&mut held);
                        said.push(c);
                    }
                } else {
                    held.push(c);
                    let line = held.strip_suffix(b"\r").unwrap_or(&held);
                    if !(NEXT.starts_with(line) && (line.len() == held.len() || line.len() == NEXT.len())) {
                        said.append(&mut held);
                        passing = true;
                    }
                }
            }
            if !said.is_empty() {
                let _ = events.send(Event::Said(said));
            }
        }
    }
    if !held.is_empty() {
        let _ = events.send(Event::Said(held));
    }
    let _ = events.send(Event::Silent);
}

/// Reads what a program says to the end, keeping the start or the end of it; with `show` what it
/// says is also shown: as it comes on the error stream, or line by line with the rest.
fn overhear(from: Option<impl Read>, kept: &Mutex<Vec<u8>>, keep_end: bool, show: Option<bool>) {
    let mut buffer = [0; 4096];
    let mut line = Vec::new();
    let Some(mut from) = from else {
        return;
    };
    while let Ok(size) = from.read(&mut buffer) {
        if size == 0 {
            break;
        }
        match show {
            Some(true) => {
                let mut errors = std::io::stderr().lock();
                let _ = errors.write_all(&buffer[..size]).and_then(|_| errors.flush());
            }
            Some(false) => {
                for &c in &buffer[..size] {
                    if c == b'\n' {
                        say(String::from_utf8_lossy(&line).trim_end_matches('\r'));
                        line.clear();
                    } else {
                        line.push(c);
                    }
                }
            }
            None => {}
        }
        let mut kept = kept.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        if keep_end {
            kept.extend_from_slice(&buffer[..size]);
            if kept.len() > 2 * KEPT_LIMIT {
                let extra = kept.len() - KEPT_LIMIT;
                kept.drain(..extra);
            }
        } else {
            let room = KEPT_LIMIT.saturating_sub(kept.len()).min(size);
            kept.extend_from_slice(&buffer[..room]);
        }
    }
    if !line.is_empty() {
        say(String::from_utf8_lossy(&line));
    }
}

/// Waits for threads that read what a program that has ended said, but not for long: a program
/// it started may still hold the other end.
fn wait_briefly(threads: Vec<JoinHandle<()>>) {
    let until = Instant::now() + Duration::from_secs(1);
    while Instant::now() < until && threads.iter().any(|thread| !thread.is_finished()) {
        std::thread::sleep(Duration::from_millis(1));
    }
}

fn text_of(kept: &Mutex<Vec<u8>>) -> String {
    String::from_utf8_lossy(&kept.lock().unwrap_or_else(|poisoned| poisoned.into_inner())).into_owned()
}

/// The lines typed in the console, read by a thread of their own so that waiting for one can end.
struct Console {
    lines: Receiver<String>,
    ended: bool,
}

enum Typed {
    Line(String),
    Nothing,
    End,
}

impl Console {
    /// The next line typed, if there is one after that long.
    fn line(timeout: Duration) -> Typed {
        static CONSOLE: OnceLock<Mutex<Console>> = OnceLock::new();
        let console = CONSOLE.get_or_init(|| {
            let (sender, lines) = std::sync::mpsc::channel();
            std::thread::spawn(move || {
                for line in std::io::stdin().lock().lines().map_while(Result::ok) {
                    if sender.send(line).is_err() {
                        break;
                    }
                }
            });
            Mutex::new(Console { lines, ended: false })
        });
        let mut console = console.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        if console.ended {
            return Typed::End;
        }
        match console.lines.recv_timeout(timeout) {
            Ok(line) => Typed::Line(line),
            Err(RecvTimeoutError::Timeout) => Typed::Nothing,
            Err(RecvTimeoutError::Disconnected) => {
                console.ended = true;
                Typed::End
            }
        }
    }
}

/// The solution talks to you: what you type in the console is what it reads.
fn run_with_console(task: &Task) -> Verdict {
    let started = Instant::now();
    let quiet = task.quiet;
    let mut solution = Process::start(&task.solution, &[], Stream::Pipe, Stream::Pipe, task.solution_errors());
    say(format!("{BLUE}The task has no interactor: type what the solution is to read; @@@ ends it{DEF}"));
    let from_solution = solution.take_output();
    let mut to_solution = solution.take_input();
    let shown = std::thread::spawn(move || hear_solution(from_solution, None, quiet, false));
    while !solution.wait_for(Some(0)) {
        let line = match Console::line(Duration::from_millis(20)) {
            Typed::Line(line) => line,
            Typed::Nothing => continue,
            Typed::End => break,
        };
        let line = line.trim_end_matches(['\r', ' ']);
        if line == "@@@" {
            break;
        }
        let sent = to_solution.as_mut().is_some_and(|to| writeln!(to, "{line}").and_then(|_| to.flush()).is_ok());
        if !sent {
            break;
        }
    }
    drop(to_solution);
    if !solution.wait_for(Some(2000)) {
        solution.stop();
    }
    let _ = shown.join();
    if !solution.description.is_empty() {
        task.reset_colours();
    }
    let mut verdict = Verdict::ok();
    verdict.milliseconds = started.elapsed().as_millis() as u64;
    verdict
}

/// A run of the solution that an interactor talks to.
struct Run {
    solution: Process,
    /// What is sent here the solution reads; with it gone its input ends.
    to_solution: Option<Sender<Vec<u8>>>,
    /// The thread that reads what it prints, until what it read is taken.
    heard: Option<JoinHandle<Printed>>,
    started: Instant,
}

impl Run {
    /// Starts the solution anew; what it prints goes to the interactor.
    fn start(task: &Task, to_interactor: Option<ChildStdin>, keep: bool) -> Run {
        let mut solution = Process::start(&task.solution, &[], Stream::Pipe, Stream::Pipe, task.solution_errors());
        let (from_solution, mut input) = (solution.take_output(), solution.take_input());
        let quiet = task.quiet;
        // a thread of its own writes to the solution: one that does not read holds up nothing else
        let (to_solution, sent) = std::sync::mpsc::channel::<Vec<u8>>();
        std::thread::spawn(move || {
            for data in sent {
                if input.as_mut().is_some_and(|input| input.write_all(&data).and_then(|_| input.flush()).is_err()) {
                    input = None;
                }
            }
        });
        Run {
            solution,
            to_solution: Some(to_solution),
            heard: Some(std::thread::spawn(move || hear_solution(from_solution, to_interactor, quiet, keep))),
            started: Instant::now(),
        }
    }

    fn send(&self, data: Vec<u8>) {
        if let Some(to_solution) = &self.to_solution {
            let _ = to_solution.send(data);
        }
    }
}

/// Runs the solution on a test of a task that is not a classic one. For a run twice task what the
/// last run of the solution printed is left in `output`; the others leave nothing there.
pub fn run_interactive(task: &Task, input: &Path, answer: &Path, output: &Path) -> Verdict {
    match &task.interaction {
        Interaction::Tool(command) => run_tool(task, command, input, answer),
        Interaction::Console | Interaction::Classic => run_with_console(task),
        _ => run_with_interactor(task, input, answer, output),
    }
}

/// "run 2: " before what is said of a run, if the runs are to be told apart.
fn of_run(named: bool, number: usize, text: &str) -> String {
    match (named, text.is_empty()) {
        (false, _) => text.to_string(),
        (true, true) => format!("run {number}"),
        (true, false) => format!("run {number}: {text}"),
    }
}

/// Runs the solution against an interactor: a part of the task or a program of the problem
/// setters. The tester is between the two, and starts the solution again when the interactor
/// asks for it.
fn run_with_interactor(task: &Task, input: &Path, answer: &Path, output: &Path) -> Verdict {
    let quiet = task.quiet;
    let twice = matches!(task.interaction, Interaction::RunTwice(_));
    if twice {
        let _ = std::fs::remove_file(output);
    }
    // as testlib has it: the test, a file for what the interactor wants to keep, the answer
    let kept = task.scratch.join("interactor.out");
    let answer_given = task.answer_given(answer);
    let mut interactor = match &task.interaction {
        Interaction::External(command) => {
            let (program, arguments) = task.command(command, input, &kept, &answer_given);
            let arguments: Vec<&OsStr> = arguments.iter().map(|argument| argument.as_os_str()).collect();
            Process::start_in(Some(&task.directory), &program, &arguments, Stream::Pipe, Stream::Pipe, Stream::Pipe)
        }
        Interaction::RunTwice(program) | Interaction::Interactor(program) => {
            let arguments: [&OsStr; 3] = [input.as_ref(), kept.as_ref(), answer_given.as_ref()];
            Process::start(program, &arguments, Stream::Pipe, Stream::Pipe, Stream::Pipe)
        }
        _ => unreachable!("the task has no interactor"),
    };
    let (sender, events) = std::sync::mpsc::channel();
    let from_interactor = interactor.take_output();
    std::thread::spawn(move || hear_interactor(from_interactor, sender));
    // what the interactor says to you is shown as it comes, and is the reason if it does not accept
    let reason = Arc::new(Mutex::new(Vec::new()));
    let (errors, said) = (interactor.take_errors(), reason.clone());
    let overheard = std::thread::spawn(move || overhear(errors, &said, false, (!quiet).then_some(true)));

    let mut run = Run::start(task, interactor.take_input(), twice);
    let mut number = 1;
    // the runs are told apart once there may be several
    let mut named = twice;
    let mut echo = Echo { mark: "< ", quiet, line: Vec::new(), printed: 0 };
    // the sum of the runs
    let mut milliseconds = 0;
    // what the run that ended last left
    let mut printed = Printed::default();
    // when the run ended, while no other is started
    let mut ended: Option<Instant> = None;
    // the run crashed or took too long: no other is started after it
    let mut failed: Option<Kind> = None;
    // the interactor asked for the next run, which is not started yet, and what it said since
    let mut next_asked = false;
    let mut for_next: Vec<u8> = Vec::new();
    let mut silent = false;
    // when the input of the interactor was ended, and when the interactor itself did
    let mut closed: Option<Instant> = None;
    let mut gone: Option<Instant> = None;
    // a verdict that needs no more waiting
    let mut verdict: Option<Verdict> = None;
    loop {
        let event = if silent {
            std::thread::sleep(Duration::from_millis(1));
            None
        } else {
            match events.recv_timeout(Duration::from_millis(1)) {
                Ok(event) => Some(event),
                Err(RecvTimeoutError::Timeout) => None,
                Err(RecvTimeoutError::Disconnected) => Some(Event::Silent),
            }
        };
        match event {
            Some(Event::Said(said)) if next_asked => for_next.extend(said),
            Some(Event::Said(said)) => {
                echo.add(&said);
                run.send(said);
            }
            Some(Event::Next) => {
                named = true;
                if let Some(kind) = failed {
                    // there is no next run after one that failed
                    verdict = Some(Verdict::new(kind, of_run(true, number, &run.solution.description)));
                    break;
                }
                if closed.is_some() {
                    let waited = seconds(task.time_limit);
                    let message = format!("the interactor asked for run {} too late: its input was ended {waited}s after run {number} ended", number + 1);
                    verdict = Some(Verdict::new(Kind::WrongAnswer, message));
                    break;
                }
                next_asked = true;
                echo.finish();
                // the end of its input
                run.to_solution = None;
            }
            Some(Event::Silent) => {
                silent = true;
                run.to_solution = None;
            }
            None => {}
        }
        if ended.is_none() && run.solution.wait_for(Some(0)) && !run.heard.as_ref().is_some_and(|heard| !heard.is_finished()) {
            let took = run.started.elapsed().as_millis() as u64;
            milliseconds += took;
            printed = run.heard.take().and_then(|heard| heard.join().ok()).unwrap_or_default();
            ended = Some(Instant::now());
            if !run.solution.description.is_empty() {
                failed = Some(Kind::RuntimeError);
            } else if took > task.time_limit {
                failed = Some(Kind::TimeLimit);
            }
            if let Some(kind) = failed {
                if next_asked {
                    verdict = Some(Verdict::new(kind, of_run(true, number, &run.solution.description)));
                    break;
                }
                // the interactor has the last word, as it has when there is one run
                printed.to_interactor = None;
                closed = ended;
            }
        }
        let interactor_ended = interactor.wait_for(Some(0));
        if interactor_ended && gone.is_none() {
            gone = Some(Instant::now());
        }
        if ended.is_some() && next_asked && !interactor_ended {
            // the rest of what the run printed is with the interactor: now the line that ends it
            if let Some(to_interactor) = printed.to_interactor.as_mut() {
                let line = if printed.in_line { &b"\n##chelper end\n"[..] } else { END };
                let _ = to_interactor.write_all(line).and_then(|_| to_interactor.flush());
            }
            number += 1;
            if !quiet {
                say(format!("--- run {number} ---"));
            }
            run = Run::start(task, printed.to_interactor.take(), twice);
            echo.add(&for_next);
            run.send(std::mem::take(&mut for_next));
            if silent {
                run.to_solution = None;
            }
            next_asked = false;
            ended = None;
        }
        if let Some(at) = ended {
            // what the interactor printed last is read before it is over; not waited for long if a
            // program it started still holds its output
            if interactor_ended && (silent || gone.is_some_and(|gone| gone.elapsed() > Duration::from_secs(1))) {
                break;
            }
            match closed {
                // an interactor that waits for the end of its input gets it, but not at once: it
                // may yet ask for the next run, and is then sent the line that ends this one
                None if at.elapsed() > Duration::from_millis(task.time_limit) => {
                    printed.to_interactor = None;
                    closed = Some(Instant::now());
                }
                Some(at) if !interactor_ended && at.elapsed() > Duration::from_millis(task.time_limit.max(2000)) => {
                    interactor.stop();
                    verdict = Some(match failed {
                        Some(kind) => Verdict::new(kind, of_run(named, number, &run.solution.description)),
                        None => Verdict::new(Kind::WrongAnswer, "the interactor did not end"),
                    });
                    break;
                }
                _ => {}
            }
        } else if run.started.elapsed() > Duration::from_millis(task.kill_limit()) {
            run.solution.stop();
            let took = run.started.elapsed().as_millis() as u64;
            milliseconds += took;
            verdict = Some(Verdict::new(Kind::TimeLimit, of_run(named, number, &format!("stopped after {}s", seconds(took)))));
            break;
        }
    }
    interactor.stop();
    run.to_solution = None;
    run.solution.stop();
    if let Some(heard) = run.heard.take() {
        printed = heard.join().unwrap_or_default();
    }
    drop(printed.to_interactor.take());
    echo.finish();
    wait_briefly(vec![overheard]);
    if verdict.is_some() || failed.is_some() {
        task.reset_colours();
    }
    let mut verdict = if let Some(verdict) = verdict {
        verdict
    } else if !interactor.description.is_empty() {
        // the interactor knows best: a solution it has stopped talking to may well have crashed after
        let said = first_lines(text_of(&reason).trim());
        let said = if said.is_empty() { format!("interactor: {}", interactor.description) } else { said };
        Verdict::new(Kind::WrongAnswer, said)
    } else if let Some(kind) = failed {
        Verdict::new(kind, of_run(named, number, &run.solution.description))
    } else if twice {
        // what the last run printed is the output of the test
        match std::fs::write(output, &printed.output) {
            Ok(()) => check(task, input, answer, output),
            Err(error) => Verdict::new(Kind::RuntimeError, format!("{} could not be written: {error}", output.display())),
        }
    } else {
        Verdict::ok()
    };
    verdict.milliseconds = milliseconds;
    verdict
}

/// Runs a testing tool, a program of the problem setters that starts the solution itself and is
/// given the test as its input: the tester sees nothing of what the two say to each other.
fn run_tool(task: &Task, command: &[String], input: &Path, answer: &Path) -> Verdict {
    let started = Instant::now();
    let kept = task.scratch.join("tool.out");
    let answer = task.answer_given(answer);
    let (program, arguments) = task.command(command, input, &kept, &answer);
    let arguments: Vec<&OsStr> = arguments.iter().map(|argument| argument.as_os_str()).collect();
    let test = Stream::File(input.to_path_buf());
    let mut tool = Process::start_in(Some(&task.directory), &program, &arguments, test, Stream::Pipe, Stream::Pipe);
    // what it prints is shown, and the end of it is the reason if it does not accept
    let printed = Arc::new(Mutex::new(Vec::new()));
    let show = (!task.quiet).then_some(false);
    let (output, errors) = (tool.take_output(), tool.take_errors());
    let (one, other) = (printed.clone(), printed.clone());
    let shown = vec![
        std::thread::spawn(move || overhear(output, &one, true, show)),
        std::thread::spawn(move || overhear(errors, &other, true, show)),
    ];
    // it runs the solution, perhaps many times, and does work of its own
    let limit = 10 * task.time_limit + 10000;
    let finished = tool.wait_for(Some(limit));
    if !finished {
        tool.stop();
    }
    wait_briefly(shown);
    let milliseconds = started.elapsed().as_millis() as u64;
    let mut verdict = if !finished {
        Verdict::new(Kind::TimeLimit, format!("the testing tool was stopped after {}s", seconds(milliseconds)))
    } else if !tool.description.is_empty() {
        let text = text_of(&printed);
        let mut last: Vec<&str> = text.lines().map(str::trim_end).filter(|line| !line.is_empty()).rev().take(3).collect();
        last.reverse();
        let said = first_lines(&last.join("\n"));
        let said = if said.is_empty() { format!("testing tool: {}", tool.description) } else { said };
        Verdict::new(Kind::WrongAnswer, said)
    } else {
        Verdict::ok()
    };
    verdict.milliseconds = milliseconds;
    verdict
}
