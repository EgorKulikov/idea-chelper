//! Interactive tasks: the solution talks to the interactor of the task or, with none, to you.

use crate::print::{say, seconds, trimmed, BLUE, DEF, PRINT_LIMIT};
use crate::process::{Process, Stream};
use crate::task::{Kind, Task, Verdict};
use std::ffi::OsStr;
use std::io::{BufRead, Read, Write};
use std::path::Path;
use std::process::{ChildStdin, ChildStdout};
use std::sync::mpsc::{Receiver, RecvTimeoutError};
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};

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

/// Copies what comes from one program to another, showing it; closes the other's input at the end.
fn pump(from: Option<ChildStdout>, mut to: Option<ChildStdin>, mark: &'static str, quiet: bool) {
    let mut echo = Echo { mark, quiet, line: Vec::new(), printed: 0 };
    let mut buffer = [0; 4096];
    if let Some(mut from) = from {
        while let Ok(size) = from.read(&mut buffer) {
            if size == 0 {
                break;
            }
            echo.add(&buffer[..size]);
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

/// Runs the solution against the interactor of the task; with none, against what is typed in the console.
pub fn run_interactive(task: &Task, input: &Path, answer: &Path) -> Verdict {
    let started = Instant::now();
    let elapsed = || started.elapsed().as_millis() as u64;
    let quiet = task.quiet;
    let mut solution = Process::start(&task.solution, &[], Stream::Pipe, Stream::Pipe, task.solution_errors());
    let Some(interactor) = &task.interactor else {
        say(format!("{BLUE}The task has no interactor: type what the solution is to read; @@@ ends it{DEF}"));
        let from_solution = solution.take_output();
        let mut to_solution = solution.take_input();
        let shown = std::thread::spawn(move || pump(from_solution, None, "> ", quiet));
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
        verdict.milliseconds = elapsed();
        return verdict;
    };
    // as testlib has it: the test, a file for what the interactor wants to keep, the answer
    let kept = task.scratch.join("interactor.out");
    let answer = task.answer_given(answer);
    let arguments: [&OsStr; 3] = [input.as_ref(), kept.as_ref(), answer.as_ref()];
    let errors = if quiet { Stream::File(task.scratch.join("interactor.err")) } else { Stream::Inherit };
    let mut interactor = Process::start(interactor, &arguments, Stream::Pipe, Stream::Pipe, errors);
    let (from_solution, to_interactor) = (solution.take_output(), interactor.take_input());
    let (from_interactor, to_solution) = (interactor.take_output(), solution.take_input());
    let pumps = [
        std::thread::spawn(move || pump(from_solution, to_interactor, "> ", quiet)),
        std::thread::spawn(move || pump(from_interactor, to_solution, "< ", quiet)),
    ];
    let mut in_time = true;
    loop {
        let solution_ended = solution.wait_for(Some(0));
        if interactor.wait_for(Some(0)) && solution_ended {
            break;
        }
        if elapsed() > task.kill_limit() {
            in_time = false;
            solution.stop();
            interactor.stop();
            break;
        }
        std::thread::sleep(Duration::from_millis(1));
    }
    for pump in pumps {
        let _ = pump.join();
    }
    let milliseconds = elapsed();
    if !solution.description.is_empty() {
        task.reset_colours();
    }
    let mut verdict = if !in_time {
        Verdict::new(Kind::TimeLimit, format!("stopped after {}s", seconds(milliseconds)))
    } else if !interactor.description.is_empty() {
        // the interactor knows best: a solution it has stopped talking to may well have crashed after
        Verdict::new(Kind::WrongAnswer, format!("interactor: {}", interactor.description))
    } else if !solution.description.is_empty() {
        Verdict::new(Kind::RuntimeError, solution.description.clone())
    } else if milliseconds > task.time_limit {
        Verdict::new(Kind::TimeLimit, "")
    } else {
        Verdict::ok()
    };
    verdict.milliseconds = milliseconds;
    verdict
}
