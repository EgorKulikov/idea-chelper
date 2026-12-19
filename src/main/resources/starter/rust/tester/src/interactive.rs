//! Tasks whose solution talks to something: to an interactor, which is a part of the task or a
//! program of the problem setters and can have the solution started again; to a testing tool,
//! which starts the solution itself; or, with none of them, to you.

use crate::print::{first_lines, say, seconds, trimmed, BLUE, DEF, PRINT_LIMIT};
use crate::process::{Process, Stream};
use crate::task::{check, Interaction, Kind, Task, Verdict, PRINTED_LIMIT, PRINTED_TOO_MUCH};
use std::ffi::OsStr;
use std::io::{BufRead, Read, Write};
use std::path::Path;
use std::process::{ChildStdin, ChildStdout};
use std::collections::VecDeque;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::mpsc::{Receiver, RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex, OnceLock};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

/// The line an interactor prints to have the solution ended and started anew. It is not passed on
/// to the solution.
const NEXT: &[u8] = b"##chelper next";
/// The line the interactor is sent after the rest of what the run that was ended printed.
const END: &[u8] = b"##chelper end\n";
/// A program that has ended is read to the end of what it said, but not waited for longer than
/// this: a program it started may hold the other end of the pipe for as long as it likes. It is
/// the reading that is not waited for: what was read is passed on, all of it.
const DRAIN: Duration = Duration::from_secs(1);
/// An interactor has this long to end after its input has, and this long more than the time
/// limit to take what a run printed after the solution of the run ended.
const AFTER_END: Duration = Duration::from_secs(2);
/// An interactor that will print nothing more has, as a rule, ended. The solution is given the end
/// of its input when the interactor is seen to have ended, or this long after it fell silent if it
/// goes on: so a solution that fails at the end of its input is not taken to have failed before
/// an interactor that rejected it, the tester having seen the one end and not yet the other.
const LINGER: Duration = Duration::from_millis(100);
/// How often the memory of a run that talks to an interactor is looked at: as often as that of a
/// classic run, and not at every turn of the loop, which asking the system is too much for.
const MEMORY_LOOK: Duration = Duration::from_millis(20);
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

/// What the thread that writes to the interactor is told. It is the only one that writes there,
/// for all the runs of a test: a run whose reading is given up takes nothing of the interactor
/// with it, and an interactor that does not read holds up nobody but this thread.
enum ToInteractor {
    /// A run of the solution, the one of that number, printed this.
    Printed(usize, Vec<u8>),
    /// What that run printed is read, or is not read any more: what comes of it after this is not
    /// passed on.
    Read(usize),
    /// The line that ends what a run printed.
    End,
    /// The end of the input of the interactor.
    Close,
}

/// Writes to the interactor what it is told to, in that order, to the end: nothing is left out
/// because it took long. `done` counts the messages other than `Printed` that were dealt with,
/// which is how the one who sent them knows that all before them is with the interactor.
///
/// `waiting` is how many bytes of what the runs printed were read and are not dealt with here yet:
/// the one who reads adds to it, see `hear_solution`, and what is written or left out is taken off.
fn tell_interactor(mut to: Option<ChildStdin>, told: Receiver<ToInteractor>, done: Arc<AtomicUsize>, waiting: Arc<AtomicUsize>) {
    // the run whose output is passed on, and whether it has ended in the middle of a line
    let mut current = 0;
    let mut in_line = false;
    let write = |to: &mut Option<ChildStdin>, data: &[u8]| {
        // a program that has ended does not read: the rest is for nobody
        if to.as_mut().is_some_and(|to| to.write_all(data).and_then(|_| to.flush()).is_err()) {
            *to = None;
        }
    };
    for message in told {
        match message {
            ToInteractor::Printed(run, data) => {
                if run >= current && !data.is_empty() {
                    in_line = data[data.len() - 1] != b'\n';
                    write(&mut to, &data);
                }
                waiting.fetch_sub(data.len(), Ordering::SeqCst);
                continue;
            }
            ToInteractor::Read(run) => current = run + 1,
            ToInteractor::End => {
                // the line is a line of its own, also after a run that did not end its last one
                if in_line {
                    write(&mut to, b"\n");
                }
                write(&mut to, END);
                in_line = false;
            }
            ToInteractor::Close => to = None,
        }
        done.fetch_add(1, Ordering::SeqCst);
    }
}

/// The thread that writes to the interactor, see `tell_interactor`, as the one who looks after the
/// programs has it.
struct Teller {
    to: Sender<ToInteractor>,
    /// How many of the messages that are not what a run printed it was sent, and how many of them
    /// it has dealt with: with the two equal, all is with the interactor that was to be.
    sent: usize,
    done: Arc<AtomicUsize>,
    /// How much of what the runs printed is on its way to the interactor.
    waiting: Arc<AtomicUsize>,
}

impl Teller {
    /// With no pipe to write to, what it is told goes nowhere, and at once.
    fn start(to: Option<ChildStdin>) -> Teller {
        let (sender, told) = std::sync::mpsc::channel();
        let (done, waiting) = (Arc::new(AtomicUsize::new(0)), Arc::new(AtomicUsize::new(0)));
        let (dealt, queued) = (done.clone(), waiting.clone());
        std::thread::spawn(move || tell_interactor(to, told, dealt, queued));
        Teller { to: sender, sent: 0, done, waiting }
    }

    /// Returns the number of the message: it is dealt with once `dealt` is that or more.
    fn tell(&mut self, message: ToInteractor) -> usize {
        self.sent += 1;
        let _ = self.to.send(message);
        self.sent
    }

    fn dealt(&self) -> usize {
        self.done.load(Ordering::SeqCst)
    }
}

/// Reads what a run of the solution prints, showing it, keeping it if that is asked for, and
/// handing it to the thread that writes to the interactor, if there is one. It ends at the end
/// of what the run prints, or when it is told to stop and something still comes.
///
/// Nothing is read beyond what a run may print, `PRINTED_LIMIT`: of what is kept, or of what waits
/// for an interactor that is slow to take it (`waiting`, see `tell_interactor`). `flooded` is set
/// then, and the reading ends: the one who started the run stops it.
fn hear_solution(
    from: Option<ChildStdout>,
    to: Option<(usize, Sender<ToInteractor>, Arc<AtomicUsize>)>,
    quiet: bool,
    kept: Option<Arc<Mutex<Vec<u8>>>>,
    stop: Arc<AtomicBool>,
    flooded: Arc<AtomicBool>,
) {
    let mut echo = Echo { mark: "> ", quiet, line: Vec::new(), printed: 0 };
    let mut buffer = [0; 4096];
    if let Some(mut from) = from {
        while let Ok(size) = from.read(&mut buffer) {
            if size == 0 || stop.load(Ordering::SeqCst) {
                break;
            }
            echo.add(&buffer[..size]);
            let mut much = 0;
            if let Some(kept) = &kept {
                let mut kept = kept.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
                kept.extend_from_slice(&buffer[..size]);
                much = kept.len();
            }
            if let Some((run, to, waiting)) = &to {
                much = much.max(waiting.fetch_add(size, Ordering::SeqCst) + size);
                if to.send(ToInteractor::Printed(*run, buffer[..size].to_vec())).is_err() {
                    waiting.fetch_sub(size, Ordering::SeqCst);
                }
            }
            if much as u64 > PRINTED_LIMIT {
                flooded.store(true, Ordering::SeqCst);
                break;
            }
        }
    }
    if !stop.load(Ordering::SeqCst) {
        echo.finish();
    }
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
/// It ends at the end of what the interactor prints, or when it is told to stop and something
/// still comes: that is then from a program the interactor left behind, and is for nobody.
fn hear_interactor(from: Option<ChildStdout>, events: Sender<Event>, stop: Arc<AtomicBool>) {
    let mut buffer = [0; 4096];
    let mut held: Vec<u8> = Vec::new();
    // the line that is being read is known not to be the one
    let mut passing = false;
    if let Some(mut from) = from {
        while let Ok(size) = from.read(&mut buffer) {
            if size == 0 {
                break;
            }
            if stop.load(Ordering::SeqCst) {
                held.clear();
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

/// Reads what an interactor says on its error stream to the end, keeping the start of it, and
/// with `show` passing it on as it comes.
fn overhear(from: Option<impl Read>, kept: &Mutex<Vec<u8>>, show: bool) {
    let mut buffer = [0; 4096];
    let Some(mut from) = from else {
        return;
    };
    while let Ok(size) = from.read(&mut buffer) {
        if size == 0 {
            break;
        }
        if show {
            let mut errors = std::io::stderr().lock();
            let _ = errors.write_all(&buffer[..size]).and_then(|_| errors.flush());
        }
        let mut kept = kept.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let room = KEPT_LIMIT.saturating_sub(kept.len()).min(size);
        kept.extend_from_slice(&buffer[..room]);
    }
}

/// The last three lines a testing tool printed that are not empty, each no longer than is shown:
/// the reason if it does not accept.
#[derive(Default)]
struct LastLines {
    lines: VecDeque<String>,
    /// The line that is being printed: its start, which is all that is ever shown of it.
    line: Vec<u8>,
}

impl LastLines {
    fn add(&mut self, data: &[u8]) {
        for &c in data {
            if c == b'\n' {
                self.end_line();
            } else if self.line.len() < 4 * PRINT_LIMIT + 4 {
                self.line.push(c);
            }
        }
    }

    fn end_line(&mut self) {
        let line = String::from_utf8_lossy(&self.line).trim_end().to_string();
        self.line.clear();
        if !line.is_empty() {
            self.lines.push_back(trimmed(&line));
            if self.lines.len() > 3 {
                self.lines.pop_front();
            }
        }
    }
}

/// Reads what a testing tool prints to the end, keeping the last lines of it, and with `show`
/// showing it line by line.
fn watch_tool(from: Option<impl Read>, last: &Mutex<LastLines>, show: bool) {
    let mut buffer = [0; 4096];
    let mut line = Vec::new();
    let Some(mut from) = from else {
        return;
    };
    while let Ok(size) = from.read(&mut buffer) {
        if size == 0 {
            break;
        }
        if show {
            for &c in &buffer[..size] {
                if c == b'\n' {
                    say(String::from_utf8_lossy(&line).trim_end_matches('\r'));
                    line.clear();
                } else {
                    line.push(c);
                }
            }
        }
        last.lock().unwrap_or_else(|poisoned| poisoned.into_inner()).add(&buffer[..size]);
    }
    if !line.is_empty() {
        say(String::from_utf8_lossy(&line));
    }
    last.lock().unwrap_or_else(|poisoned| poisoned.into_inner()).end_line();
}

/// Waits for a thread that reads what a program that has ended said, but not for long, see
/// `DRAIN`. Returns what the thread did if it is done; one that is not is left to itself.
fn wait_briefly<T: Default>(thread: JoinHandle<T>) -> Option<T> {
    let until = Instant::now() + DRAIN;
    while Instant::now() < until && !thread.is_finished() {
        std::thread::sleep(Duration::from_millis(1));
    }
    thread.is_finished().then(|| thread.join().unwrap_or_default())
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
    // A thread of its own writes to the solution: one that does not read what was typed, a lot of
    // it pasted at once, holds up that thread and not the look-out for @@@ and the end of the input.
    let mut input = solution.take_input();
    let (to_solution, typed) = std::sync::mpsc::channel::<String>();
    std::thread::spawn(move || {
        for line in typed {
            if input.as_mut().is_some_and(|input| writeln!(input, "{line}").and_then(|_| input.flush()).is_err()) {
                // the solution has ended, or reads no more: the rest is for nobody
                break;
            }
        }
        // the end of the input of the solution, after all that was typed
    });
    let stop = Arc::new(AtomicBool::new(false));
    let told = stop.clone();
    let shown = std::thread::spawn(move || hear_solution(from_solution, None, quiet, None, told, Default::default()));
    // it takes more memory than a solution may here: looked for every 20 ms, between the looks at
    // what was typed, and while it is waited for after that
    let mut bloated = false;
    while !solution.wait_for(Some(0)) {
        bloated = crate::task::over_memory(task, &solution);
        if bloated {
            break;
        }
        let line = match Console::line(Duration::from_millis(20)) {
            Typed::Line(line) => line,
            Typed::Nothing => continue,
            Typed::End => break,
        };
        let line = line.trim_end_matches(['\r', ' ']);
        if line == "@@@" {
            break;
        }
        if to_solution.send(line.to_string()).is_err() {
            break;
        }
    }
    // The input of the solution ends, once what was typed is written. The solution is then waited
    // for, for as long as it takes: the one who typed is there and stops the tester if it never
    // ends, as with every run that is watched. Where runs are stopped for their time, with nobody
    // there, it has two seconds from now, whether or not it has taken all that was typed.
    drop(to_solution);
    let until = task.stops_runs().then(|| Instant::now() + Duration::from_secs(2));
    let mut ended = false;
    while !bloated && !ended && until.is_none_or(|until| Instant::now() < until) {
        ended = solution.wait_for(Some(20));
        bloated = !ended && crate::task::over_memory(task, &solution);
    }
    if !ended {
        solution.stop();
    }
    // something the solution started may still hold what it printed to: not waited for long
    if wait_briefly(shown).is_none() {
        stop.store(true, Ordering::SeqCst);
    }
    if !ended || !solution.description.is_empty() {
        task.reset_colours();
    }
    // nothing is checked, but a solution that crashed did not pass
    let mut verdict = if bloated {
        Verdict::new(Kind::RuntimeError, crate::task::used_too_much(task))
    } else if !ended {
        Verdict::new(Kind::RuntimeError, "the solution did not end after its input had, and was stopped")
    } else if !solution.description.is_empty() {
        Verdict::new(Kind::RuntimeError, solution.description.clone())
    } else {
        Verdict::ok()
    };
    verdict.milliseconds = started.elapsed().as_millis() as u64;
    verdict
}

/// A run of the solution that an interactor talks to.
struct Run {
    solution: Process,
    /// What is sent here the solution reads; with it gone its input ends.
    to_solution: Option<Sender<Vec<u8>>>,
    /// The file what the run is sent is kept in, if it is, see `start`.
    record: std::cell::RefCell<Option<(std::fs::File, std::path::PathBuf)>>,
    /// The thread that reads what it prints, until that is all read or given up.
    heard: Option<JoinHandle<()>>,
    /// What it printed, if that is kept: the output of the test, if this is the last run.
    printed: Arc<Mutex<Vec<u8>>>,
    /// Tells the thread that reads what it prints that nothing more is wanted of it.
    stop: Arc<AtomicBool>,
    /// Set by that thread when the run printed more than a run may, see `hear_solution`.
    flooded: Arc<AtomicBool>,
    started: Instant,
}

impl Run {
    /// Starts the solution anew; what it prints goes to the interactor, as the output of the run
    /// of that number.
    ///
    /// What the run is sent is also written to a file of the directory `record` names, for the
    /// test it names: the input of the run, for a debugger to give the solution, see
    /// CHELPER_RUN_INPUTS in main.rs.
    fn start(task: &Task, number: usize, to_interactor: Sender<ToInteractor>, waiting: Arc<AtomicUsize>, keep: bool,
             record: Option<(&Path, &str)>) -> Run {
        let mut solution = Process::start(&task.solution, &[], Stream::Pipe, Stream::Pipe, task.solution_errors());
        let (from_solution, mut input) = (solution.take_output(), solution.take_input());
        let quiet = task.quiet;
        // a thread of its own writes to the solution: one that does not read holds up nothing else
        let (to_solution, sent) = std::sync::mpsc::channel::<Vec<u8>>();
        // (a run that is sent nothing has a file too)
        let record = record.and_then(|(directory, test)| {
            if let Err(error) = std::fs::create_dir_all(directory) {
                eprintln!("What the runs are sent could not be kept in {}: {error}", directory.display());
                return None;
            }
            let file = directory.join(format!("{test}.{number}.in"));
            match std::fs::File::create(&file) {
                Ok(created) => Some((created, file)),
                Err(error) => {
                    eprintln!("What run {number} is sent could not be kept in {}: {error}", file.display());
                    None
                }
            }
        });
        std::thread::spawn(move || {
            for data in sent {
                if input.as_mut().is_some_and(|input| input.write_all(&data).and_then(|_| input.flush()).is_err()) {
                    input = None;
                }
            }
        });
        let printed = Arc::new(Mutex::new(Vec::new()));
        let stop = Arc::new(AtomicBool::new(false));
        let flooded = Arc::new(AtomicBool::new(false));
        let (kept, told, full) = (keep.then(|| printed.clone()), stop.clone(), flooded.clone());
        let to = Some((number, to_interactor, waiting));
        Run {
            solution,
            to_solution: Some(to_solution),
            record: std::cell::RefCell::new(record),
            heard: Some(std::thread::spawn(move || hear_solution(from_solution, to, quiet, kept, told, full))),
            printed,
            stop,
            flooded,
            started: Instant::now(),
        }
    }

    fn send(&self, data: Vec<u8>) {
        if let Some(to_solution) = &self.to_solution {
            // kept before it is sent, and here: the file is whole when the tester ends, whatever
            // the solution has read by then. One that could not be written is not left half written.
            let mut record = self.record.borrow_mut();
            if record.as_mut().is_some_and(|(file, _)| file.write_all(&data).is_err()) {
                if let Some((file, path)) = record.take() {
                    drop(file);
                    eprintln!("What a run is sent could not be kept in {}", path.display());
                    let _ = std::fs::remove_file(path);
                }
            }
            let _ = to_solution.send(data);
        }
    }
}

/// Runs the solution on a test of a task that is not a classic one. For a run twice task whose
/// interactor accepted what the last run of the solution printed is left in `output`; nothing is
/// left there otherwise.
pub fn run_interactive(task: &Task, input: &Path, answer: &Path, output: &Path) -> Verdict {
    match &task.interaction {
        Interaction::Tool(command) => run_tool(task, command, input, answer),
        Interaction::Broken(problem) => Verdict::new(Kind::WrongAnswer, problem.as_str()),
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
///
/// The time of a run is taken when its solution ends. What the run printed is then read to its
/// end, for no longer than `DRAIN` if something the solution started holds on to it, and all that
/// was read is handed to the interactor, however slowly it takes it: that is the business of the
/// interactor, which has the time limit and `AFTER_END` after the solution ended to take it, the
/// line that ends the run too if it asked for the next one, and `AFTER_END` to end once its input
/// has. One that does not "did not end after the solution had".
fn run_with_interactor(task: &Task, input: &Path, answer: &Path, output: &Path) -> Verdict {
    let quiet = task.quiet;
    let twice = matches!(task.interaction, Interaction::RunTwice(_));
    // as testlib has it: the test, a file for what the interactor wants to keep, the answer
    let kept = task.scratch.join("interactor.out");
    let answer_given = task.answer_given(answer);
    // the program as the command names it: what is said of one that could not be started
    let written;
    let mut interactor = match &task.interaction {
        Interaction::External(command) => {
            let (program, arguments, name) = task.command(command, input, &kept, &answer_given);
            written = name;
            let arguments: Vec<&OsStr> = arguments.iter().map(|argument| argument.as_os_str()).collect();
            Process::start_in(Some(&task.directory), &program, &arguments, Stream::Pipe, Stream::Pipe, Stream::Pipe)
        }
        Interaction::RunTwice(program) | Interaction::Interactor(program) => {
            let arguments: [&OsStr; 3] = [input.as_ref(), kept.as_ref(), answer_given.as_ref()];
            written = program.display().to_string();
            Process::start(program, &arguments, Stream::Pipe, Stream::Pipe, Stream::Pipe)
        }
        _ => unreachable!("the task has no interactor"),
    };
    if let Some(why) = &interactor.not_started {
        return Verdict::new(Kind::WrongAnswer, format!("the interactor could not be started: {written} ({why})"));
    }
    let (sender, events) = std::sync::mpsc::channel();
    let from_interactor = interactor.take_output();
    // set when what the interactor prints is not listened to any more, see `deaf` below
    let unheard = Arc::new(AtomicBool::new(false));
    let told = unheard.clone();
    std::thread::spawn(move || hear_interactor(from_interactor, sender, told));
    // what the interactor says to you is shown as it comes, and is the reason if it does not accept
    let reason = Arc::new(Mutex::new(Vec::new()));
    let (errors, said) = (interactor.take_errors(), reason.clone());
    let overheard = std::thread::spawn(move || overhear(errors, &said, !quiet));
    // the one thread that writes to the interactor
    let mut teller = Teller::start(interactor.take_input());

    // where what every run is sent is kept, if that was asked for; the test is named as its file is
    let record = std::env::var_os("CHELPER_RUN_INPUTS").filter(|directory| !directory.is_empty() && std::env::var_os("CHELPER_STRESS").is_none())
        .map(|directory| (std::path::PathBuf::from(directory), task.test_of(input)));
    let mut number = 1;
    let mut run = Run::start(task, number, teller.to.clone(), teller.waiting.clone(), twice, record.as_ref().map(|(directory, test)| (directory.as_path(), test.as_str())));
    // the runs are told apart if there are to be several, or once there are
    let named = |number: usize| twice || number > 1;
    let mut echo = Echo { mark: "< ", quiet, line: Vec::new(), printed: 0 };
    // the sum of the runs
    let mut milliseconds = 0;
    // when the solution of the run ended: that is the time of the run
    let mut exited: Option<Instant> = None;
    // what the run printed is read, to its end or for as long as it is waited for, and the
    // interactor is to be told nothing more of it: the number of that message
    let mut read: Option<usize> = None;
    // when that was: an interactor that has ended is not written to for long after it, see below
    let mut read_at: Option<Instant> = None;
    // what the last run printed, as far as it was read
    let mut printed = Vec::new();
    // the run crashed or took too long: no other is started after it
    let mut failed: Option<Kind> = None;
    // The interactor asked for the next run, which is not started yet. What it says after that is
    // not listened to until the run is started: it is for that run, and the interactor may
    // itself be gone by then.
    let mut next_asked = false;
    // the line that ends the run is on its way to the interactor: the number of that message
    let mut ending: Option<usize> = None;
    let mut silent = false;
    let mut silent_since: Option<Instant> = None;
    // The interactor has ended, and the end of what it printed did not come in `DRAIN`: something
    // it started still holds its output, and may write there for as long as it likes. Nothing new
    // is taken from then on; what had come by then is passed on, and then it is `silent`.
    let mut deaf = false;
    // when the input of the interactor was ended, and when the interactor itself did
    let mut closed: Option<Instant> = None;
    let mut gone: Option<Instant> = None;
    // a verdict that needs no more waiting
    let mut verdict: Option<Verdict> = None;
    // The interactor has ended and did not accept: its wrong answer is the verdict, whatever the
    // solution does from then on. A run that still goes on is given the end of its input, and
    // `AFTER_END` from that moment (`cut_off`) to end; then it is stopped, and nothing is made of it.
    let mut rejected = false;
    let mut cut_off: Option<Instant> = None;
    // when the memory of the run was last looked at: not at every turn, which is every millisecond
    let mut measured = Instant::now();
    loop {
        let event = if silent || next_asked {
            std::thread::sleep(Duration::from_millis(1));
            None
        } else if deaf {
            // what had come is not waited for, and after the last of it there is nothing more
            Some(events.try_recv().unwrap_or(Event::Silent))
        } else {
            match events.recv_timeout(Duration::from_millis(1)) {
                Ok(event) => Some(event),
                Err(RecvTimeoutError::Timeout) => None,
                Err(RecvTimeoutError::Disconnected) => Some(Event::Silent),
            }
        };
        match event {
            Some(Event::Said(said)) => {
                echo.add(&said);
                run.send(said);
            }
            Some(Event::Next) => {
                if closed.is_some() && failed.is_none() {
                    let message = format!(
                        "##chelper next came too late: run {number} had ended more than a time limit before, and the interactor was given the end of its input"
                    );
                    verdict = Some(Verdict::new(Kind::WrongAnswer, message));
                    break;
                }
                next_asked = true;
                echo.finish();
                // the end of its input
                run.to_solution = None;
            }
            Some(Event::Silent) => {
                // the end of the input of the solution follows, see `LINGER`
                silent = true;
                silent_since = Some(Instant::now());
            }
            None => {}
        }
        // How the two have ended is looked at first, the run and then the interactor, and what is
        // made of the run after that goes by both: an interactor that has just rejected is the
        // verdict, and the memory the run holds or what it printed at that moment is not. A run
        // that is seen to end in the same look as the interactor is taken to have ended first:
        // `rejected` is still what it was before this look there.
        if exited.is_none() && run.solution.wait_for(Some(0)) {
            let took = run.started.elapsed().as_millis() as u64;
            exited = Some(Instant::now());
            milliseconds += took;
            if rejected {
                // how a run ends after the interactor has rejected is nobody's failure
            } else if !run.solution.description.is_empty() {
                failed = Some(Kind::RuntimeError);
            } else if took > task.time_limit {
                failed = Some(Kind::TimeLimit);
            }
        }
        let interactor_ended = interactor.wait_for(Some(0));
        if interactor_ended && gone.is_none() {
            gone = Some(Instant::now());
        }
        // known from here on: a run that is seen to end after this has ended after the interactor
        rejected = interactor_ended && !interactor.description.is_empty();
        let measure = !rejected && failed.is_none() && exited.is_none() && measured.elapsed() >= MEMORY_LOOK;
        if measure {
            measured = Instant::now();
        }
        if measure && crate::task::over_memory(task, &run.solution) {
            // Asking how much it holds can take a while (`ps`, where there is no /proc), and the run
            // may have ended by itself meanwhile, or the interactor rejected: the two are looked at
            // again, the run first, and either comes before the memory. The end of the run is made
            // of in the next look, as every end is, with `rejected` what it was before this one.
            if run.solution.wait_for(Some(0)) {
                continue;
            }
            if interactor.wait_for(Some(0)) && !interactor.description.is_empty() {
                gone.get_or_insert_with(Instant::now);
                rejected = true;
                continue;
            }
            // it takes more memory than a solution may here: stopped before it is all there is
            run.solution.stop();
            milliseconds += run.started.elapsed().as_millis() as u64;
            let reason = crate::task::used_too_much(task);
            verdict = Some(Verdict::new(Kind::RuntimeError, of_run(named(number), number, &reason)));
            break;
        }
        if !rejected && failed.is_none() && run.flooded.load(Ordering::SeqCst) {
            // it prints faster than the interactor reads, without end: stopped before it is all the
            // memory there is
            if exited.is_none() {
                run.solution.stop();
                milliseconds += run.started.elapsed().as_millis() as u64;
            }
            verdict = Some(Verdict::new(Kind::RuntimeError, of_run(named(number), number, PRINTED_TOO_MUCH)));
            break;
        }
        if let (Some(kind), true) = (failed, next_asked) {
            // there is no next run after one that failed: how it ended is for the tester to say
            verdict = Some(Verdict::new(kind, of_run(named(number), number, &run.solution.description)));
            break;
        }
        if let (Some(exited), None) = (exited, read) {
            // all it printed is read first; a program it started may keep that from ever ending
            let all = run.heard.as_ref().is_none_or(|heard| heard.is_finished());
            if all || exited.elapsed() > DRAIN {
                run.stop.store(true, Ordering::SeqCst);
                if let Some(heard) = run.heard.take().filter(|_| all) {
                    let _ = heard.join();
                }
                printed = std::mem::take(&mut *run.printed.lock().unwrap_or_else(|poisoned| poisoned.into_inner()));
                read = Some(teller.tell(ToInteractor::Read(number)));
                read_at = Some(Instant::now());
            }
        }
        if silent && run.to_solution.is_some() && (interactor_ended || silent_since.is_some_and(|since| since.elapsed() > LINGER)) {
            run.to_solution = None;
        }
        // An interactor that has ended says nothing more, but the end of what it printed never
        // comes if something it started still holds its output, and that may go on writing there
        // without end: it is not waited for long. What had come is passed on, see `deaf`, and the
        // solution gets the end of its input (above, once it is `silent`): without that a
        // solution that reads to the end never ends after an interactor that accepted, and no run
        // is stopped for its time.
        if interactor_ended && !silent && !deaf && gone.is_some_and(|gone| gone.elapsed() > DRAIN) {
            unheard.store(true, Ordering::SeqCst);
            deaf = true;
        }
        // all that the run printed and was read is with the interactor, or with nobody if the
        // interactor has ended
        let dealt = teller.dealt();
        let delivered = read.is_some_and(|read| dealt >= read);
        // An interactor that has ended takes nothing, and writing to it fails at once. But something
        // it started may still hold what it read from, and then what is written there is not
        // refused: it fills the pipe, and the thread that writes waits there for as long as that
        // lasts. So what an interactor that asked for the next run and has ended has not taken
        // `DRAIN` after the run was read (and after it was seen to have ended) is dropped, and the
        // line that ends the run with it: the thread is left where it waits, with all it was sent,
        // and another that writes nowhere takes its place for the runs to come.
        let taken = delivered && ending.is_some_and(|ending| dealt >= ending);
        let long_ago = |moment: Option<Instant>| moment.is_some_and(|moment| moment.elapsed() > DRAIN);
        let dropped = next_asked && !taken && interactor_ended && long_ago(read_at) && long_ago(gone);
        if dropped {
            teller = Teller::start(None);
        }
        if next_asked && (delivered || dropped) {
            // now the line that ends the run, and then the next run, also for an interactor that
            // has ended since it asked
            match ending {
                None if !dropped => ending = Some(teller.tell(ToInteractor::End)),
                Some(ending) if !dropped && dealt < ending => {}
                _ => {
                    number += 1;
                    if !quiet {
                        say(format!("--- run {number} ---"));
                    }
                    run = Run::start(task, number, teller.to.clone(), teller.waiting.clone(), twice, record.as_ref().map(|(directory, test)| (directory.as_path(), test.as_str())));
                    next_asked = false;
                    ending = None;
                    exited = None;
                    read = None;
                    read_at = None;
                    cut_off = None;
                    continue;
                }
            }
        }
        if let Some(exited) = exited {
            // what the interactor printed last is read before it is over; not waited for long if a
            // program it started still holds its output
            if read.is_some() && !next_asked && interactor_ended && (silent || gone.is_some_and(|gone| gone.elapsed() > DRAIN)) {
                break;
            }
            let not_ended = match closed {
                // An interactor that waits for the end of its input gets it once it has all the
                // run printed: at once after a run that failed, otherwise not before a time limit
                // has passed, as it may yet ask for the next run and is then sent the line that
                // ends this one.
                None if delivered && !next_asked && (failed.is_some() || exited.elapsed() > Duration::from_millis(task.time_limit)) => {
                    teller.tell(ToInteractor::Close);
                    closed = Some(Instant::now());
                    false
                }
                // it has not taken what the run printed, or the line that ends the run
                None => exited.elapsed() > Duration::from_millis(task.time_limit) + AFTER_END,
                Some(closed) => !interactor_ended && closed.elapsed() > AFTER_END,
            };
            if not_ended {
                interactor.stop();
                verdict = Some(match failed {
                    // what the solution did wrong comes first: an interactor may well wait for
                    // ever for one that crashed
                    Some(kind) => Verdict::new(kind, of_run(named(number), number, &run.solution.description)),
                    None => Verdict::new(Kind::WrongAnswer, "the interactor did not end after the solution had"),
                });
                break;
            }
        } else if rejected {
            // the run goes on after the interactor said no: what the interactor printed last is
            // passed on first, not waited for long if something it started still holds its output
            if run.to_solution.is_some() && gone.is_some_and(|gone| gone.elapsed() > DRAIN) {
                run.to_solution = None;
            }
            if run.to_solution.is_none() && cut_off.get_or_insert_with(Instant::now).elapsed() > AFTER_END {
                // the usual solution that reads until there is nothing and never looks: no Time Limit
                run.solution.stop();
                milliseconds += run.started.elapsed().as_millis() as u64;
                break;
            }
        } else if run.started.elapsed() > Duration::from_millis(task.kill_limit()) {
            run.solution.stop();
            let took = run.started.elapsed().as_millis() as u64;
            milliseconds += took;
            let stopped = format!("stopped after {}s", seconds(took));
            verdict = Some(Verdict::new(Kind::TimeLimit, of_run(named(number), number, &stopped)));
            break;
        }
    }
    interactor.stop();
    run.to_solution = None;
    run.solution.stop();
    // a run that was stopped: what it printed is of no use, and is not waited for long
    if let Some(heard) = run.heard.take() {
        if wait_briefly(heard).is_none() {
            run.stop.store(true, Ordering::SeqCst);
        }
    }
    teller.tell(ToInteractor::Close);
    echo.finish();
    wait_briefly(overheard);
    if verdict.is_some() || failed.is_some() {
        task.reset_colours();
    }
    let mut verdict = if let Some(verdict) = verdict {
        verdict
    } else if let Some(kind) = failed {
        // What counts is which of the two ended first. `failed` is only ever set for a run that was
        // seen to end before the interactor was seen to have rejected (in the same look, too): an
        // interactor that then ends with an error, as one does that reads the end of its input
        // where it wanted an answer, says nothing of a solution that had crashed already.
        Verdict::new(kind, of_run(named(number), number, &run.solution.description))
    } else if !interactor.description.is_empty() {
        // it ended while the run was going on, and knows best: how the run ended after that is
        // nobody's failure
        let said = first_lines(text_of(&reason).trim());
        let said = if said.is_empty() { format!("interactor: {}", interactor.description) } else { said };
        Verdict::new(Kind::WrongAnswer, said)
    } else if twice {
        // what the last run printed is the output of the test, and is kept only now
        match std::fs::write(output, &printed) {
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
/// given the test as its input: the tester sees nothing of what the two say to each other. The
/// tool and what it starts are a group, see `Process::start_in`: none of it is left running.
fn run_tool(task: &Task, command: &[String], input: &Path, answer: &Path) -> Verdict {
    let started = Instant::now();
    let kept = task.scratch.join("tool.out");
    let answer = task.answer_given(answer);
    let (program, arguments, written) = task.command(command, input, &kept, &answer);
    let arguments: Vec<&OsStr> = arguments.iter().map(|argument| argument.as_os_str()).collect();
    let test = Stream::File(input.to_path_buf());
    // what it prints and what it says on the error stream come through one pipe, in their order
    let mut tool = Process::start_in(Some(&task.directory), &program, &arguments, test, Stream::Pipe, Stream::ToOutput);
    if let Some(why) = &tool.not_started {
        return Verdict::new(Kind::WrongAnswer, format!("the testing tool could not be started: {written} ({why})"));
    }
    // it is shown, and the end of it is the reason if the tool does not accept
    let printed = Arc::new(Mutex::new(LastLines::default()));
    let (output, last, show) = (tool.take_merged(), printed.clone(), !task.quiet);
    let shown = std::thread::spawn(move || watch_tool(output, &last, show));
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
        // its last three lines that say something, each as long as is shown
        let last = printed.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        let said = last.lines.iter().map(String::as_str).collect::<Vec<_>>().join("\n");
        let said = if said.is_empty() { format!("testing tool: {}", tool.description) } else { said };
        Verdict::new(Kind::WrongAnswer, said)
    } else {
        Verdict::ok()
    };
    verdict.milliseconds = milliseconds;
    verdict
}
