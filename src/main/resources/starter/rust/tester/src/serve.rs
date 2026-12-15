//! Programs of a task that are started once for a stress run and asked for one test after
//! another, instead of being started for every test: starting a program takes far longer than a
//! small test does.
//!
//! A program can be asked this way if its source says CHELPER_SERVE, as the ones made from the
//! templates do. It is started with that variable set, and then reads its requests from its
//! standard input, a line each, the fields of a line separated by tabs:
//!
//!     the stress set          <the number of the test> <the file to print the test to>
//!     the solution, the brute <the file of the test> <the file to print to>
//!     the checker             <the test> <what the solution printed> <the answer of the test>
//!
//! When it is done with one it prints the line `##chelper ok` to its standard output; a checker
//! that does not accept prints `##chelper wrong <the reason>`. Other lines it prints there are
//! passed over. A program that ends instead has failed that test, whatever it ended with; so has
//! one that takes too long, which is stopped. Such a test is then run once more the way every
//! other test is, each program started for it alone, and it is that run that is shown.
//!
//! What a program keeps from one test to the next, a static say, it has here and has not on the
//! judge, where it is started for every test: a test that fails here and passes alone is said to
//! be such a one.

use crate::process::Process;
use std::io::{BufRead, BufReader, Write};
use std::path::{Path, PathBuf};
use std::process::{ChildStdin, ChildStdout};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicU8, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

/// What a served program answers with, before the answer itself.
const MARK: &str = "##chelper ";

/// Why a request was not answered.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Gone {
    /// The program took too long and was stopped.
    Time,
    /// It printed more than a run may print, and was stopped.
    Printed,
    /// It used more memory than a solution may, and was stopped.
    Memory,
    /// It ended, or could not be started or asked.
    Ended,
}

const STOPPED_FOR_TIME: u8 = 1;
const STOPPED_FOR_PRINTED: u8 = 2;
const STOPPED_FOR_MEMORY: u8 = 3;

/// What the one who watches the served programs knows of one.
struct Watched {
    process: Mutex<Process>,
    /// When the request it is working on is to be over, in milliseconds from `clock`; 0 while it
    /// has none.
    deadline: AtomicU64,
    /// The file it prints to for that request, which may not become longer than `printed_limit`.
    file: Mutex<Option<PathBuf>>,
    printed_limit: u64,
    /// How much memory it may hold, in bytes; 0 is no limit.
    memory_limit: u64,
    /// Why it was stopped, if it was: one of the numbers above.
    stopped: AtomicU8,
}

fn clock() -> u64 {
    static START: OnceLock<Instant> = OnceLock::new();
    // never 0, which is no time at all
    START.get_or_init(Instant::now).elapsed().as_millis() as u64 + 1
}

/// The one who stops the served programs of a run that take too long, print too much or hold too
/// much memory: `run` looks at them all every few milliseconds, until `end`.
#[derive(Default)]
pub struct Watch {
    programs: Mutex<Vec<Arc<Watched>>>,
    over: AtomicBool,
}

impl Watch {
    pub fn run(&self) {
        // a request that is over within a tick is never looked at: only what was seen working on
        // the same request twice has its file and its memory asked about
        while !self.over.load(Ordering::SeqCst) {
            std::thread::sleep(Duration::from_millis(20));
            let programs: Vec<Arc<Watched>> = self.programs.lock().unwrap_or_else(|poisoned| poisoned.into_inner()).clone();
            let now = clock();
            for program in programs {
                let deadline = program.deadline.load(Ordering::SeqCst);
                if deadline == 0 {
                    continue;
                }
                let mut why = 0;
                if now > deadline {
                    why = STOPPED_FOR_TIME;
                } else {
                    let file = program.file.lock().unwrap_or_else(|poisoned| poisoned.into_inner()).clone();
                    if file.is_some_and(|file| std::fs::metadata(file).is_ok_and(|file| file.len() > program.printed_limit)) {
                        why = STOPPED_FOR_PRINTED;
                    } else if program.memory_limit > 0 {
                        let process = program.process.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
                        if process.memory().is_some_and(|bytes| bytes > program.memory_limit) {
                            why = STOPPED_FOR_MEMORY;
                        }
                    }
                }
                // still the same request: one that was answered meanwhile is not stopped for it
                if why != 0 && program.deadline.load(Ordering::SeqCst) == deadline {
                    program.stopped.store(why, Ordering::SeqCst);
                    program.process.lock().unwrap_or_else(|poisoned| poisoned.into_inner()).kill();
                }
            }
        }
    }

    pub fn end(&self) {
        self.over.store(true, Ordering::SeqCst);
    }

    fn add(&self, program: &Arc<Watched>) {
        self.programs.lock().unwrap_or_else(|poisoned| poisoned.into_inner()).push(program.clone());
    }

    fn remove(&self, program: &Arc<Watched>) {
        self.programs.lock().unwrap_or_else(|poisoned| poisoned.into_inner()).retain(|other| !Arc::ptr_eq(other, program));
    }
}

/// A program that was started to be asked, see the head of this file.
pub struct Server<'w> {
    watch: &'w Watch,
    watched: Arc<Watched>,
    input: ChildStdin,
    output: BufReader<ChildStdout>,
}

impl<'w> Server<'w> {
    /// Starts the program; nothing if it could not be started. `memory_limit` is in megabytes.
    pub fn start(watch: &'w Watch, program: &Path, printed_limit: u64, memory_limit: u64) -> Option<Server<'w>> {
        let mut process = Process::start_served(program);
        let (input, output) = (process.take_input()?, process.take_output()?);
        let watched = Arc::new(Watched {
            process: Mutex::new(process),
            deadline: AtomicU64::new(0),
            file: Mutex::new(None),
            printed_limit,
            memory_limit: memory_limit * 1024 * 1024,
            stopped: AtomicU8::new(0),
        });
        watch.add(&watched);
        Some(Server { watch, watched, input, output: BufReader::new(output) })
    }

    /// Asks for a test, see the head of this file: `fields` are the fields of the request, `limit`
    /// how long it may take, in milliseconds, and `file` the file it prints to, if that is watched
    /// for its length. Returns the answer without its mark. A server that did not answer is of no
    /// use after that.
    pub fn ask(&mut self, fields: &[&str], limit: u64, file: Option<&Path>) -> Result<String, Gone> {
        *self.watched.file.lock().unwrap_or_else(|poisoned| poisoned.into_inner()) = file.map(Path::to_path_buf);
        self.watched.deadline.store(clock().saturating_add(limit), Ordering::SeqCst);
        let answer = self.exchange(fields);
        self.watched.deadline.store(0, Ordering::SeqCst);
        answer.ok_or_else(|| match self.watched.stopped.load(Ordering::SeqCst) {
            STOPPED_FOR_TIME => Gone::Time,
            STOPPED_FOR_PRINTED => Gone::Printed,
            STOPPED_FOR_MEMORY => Gone::Memory,
            _ => Gone::Ended,
        })
    }

    fn exchange(&mut self, fields: &[&str]) -> Option<String> {
        let mut request = fields.join("\t");
        request.push('\n');
        self.input.write_all(request.as_bytes()).ok()?;
        self.input.flush().ok()?;
        let mut line = Vec::new();
        loop {
            line.clear();
            if self.output.read_until(b'\n', &mut line).ok()? == 0 {
                return None;
            }
            let line = String::from_utf8_lossy(&line);
            if let Some(answer) = line.trim_end_matches(['\n', '\r']).strip_prefix(MARK) {
                return Some(answer.to_string());
            }
        }
    }
}

impl Drop for Server<'_> {
    fn drop(&mut self) {
        self.watch.remove(&self.watched);
        // it ends when its input does; one that does not is stopped
        let mut process = self.watched.process.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
        process.stop();
    }
}

/// Whether a field can be sent in a request: a tab or a line end in it would end it early.
pub fn sendable(field: &str) -> bool {
    !field.contains(['\t', '\n', '\r'])
}
