//! The programs the tester starts: the solution and the parts of a task.

use std::ffi::OsStr;
use std::fs::File;
use std::io::PipeReader;
use std::path::{Path, PathBuf};
use std::process::{Child, ChildStderr, ChildStdin, ChildStdout, Command, ExitStatus, Stdio};
use std::time::{Duration, Instant};

/// Where a standard stream of a started program goes.
pub enum Stream {
    /// The same place as the tester's.
    Inherit,
    /// Nowhere: an input that is empty.
    Null,
    /// A file: read as an input, written anew as an output.
    File(PathBuf),
    /// A pipe, whose other end `take_input` or `take_output` gives.
    Pipe,
    /// For the error stream: the same place the output goes. With an output that is a pipe the
    /// two are one pipe, whose other end `take_merged` gives: what is read there is in the order
    /// it was written.
    ToOutput,
}

thread_local! {
    /// Set while this thread starts a program that is to serve, see `start_served`.
    static SERVED: std::cell::Cell<bool> = const { std::cell::Cell::new(false) };
}

pub struct Process {
    child: Option<Child>,
    finished: bool,
    pub exit_code: i32,
    /// Empty for a program that ended well, otherwise how it ended.
    pub description: String,
    /// For a program that could not be started: what the system said.
    pub not_started: Option<String>,
    /// A program that is not of the project, see `start_in`: how it ended is said in the words
    /// every tester has, with nothing of Rust in them.
    foreign: bool,
    /// For a program that is not of the project: it and the programs it starts, stopped together.
    /// Gone once the program has ended: the group was stopped then, and is not named after that.
    group: Option<Group>,
    /// Where the program is written down for the one who stops the tester, see `signals`: until
    /// the program has ended.
    place: Option<usize>,
    merged: Option<PipeReader>,
}

impl Process {
    pub fn start(program: &Path, arguments: &[&OsStr], input: Stream, output: Stream, errors: Stream) -> Process {
        Self::start_in(None, program, arguments, input, output, errors)
    }

    /// Starts a program that is not of the project in that directory; with none it is `start`.
    /// Such a program may start others, the solution for one: they are a group (a job on
    /// Windows) that is stopped when the program ends or is stopped, however that comes about,
    /// so that nothing is left running and no pipe is left open by what it started.
    pub fn start_in(
        directory: Option<&Path>,
        program: &Path,
        arguments: &[&OsStr],
        input: Stream,
        output: Stream,
        errors: Stream,
    ) -> Process {
        let foreign = directory.is_some();
        Self::launch(directory, foreign, foreign, program, arguments, input, output, errors)
    }

    /// Starts cargo in that directory, to build what the tester runs: it prints to a pipe, and
    /// says what it has to say to you where the tester does. It is written down as every program
    /// is, so a tester that is stopped does not leave it building; with the compilers it has
    /// started, on unix, where it is a group of its own for that. (On Windows the IDE and the
    /// extension stop the whole tree of the tester, and cargo is started as it always was.)
    pub fn start_cargo(directory: &Path, program: &Path, arguments: &[&OsStr], aloud: bool) -> Process {
        let errors = if aloud { Stream::Inherit } else { Stream::Null };
        Self::launch(Some(directory), false, cfg!(unix), program, arguments, Stream::Null, Stream::Pipe, errors)
    }

    /// Starts a program of the task that is asked for the tests of a whole run, see serve.rs: it is
    /// told so by CHELPER_SERVE, is asked through one pipe and answers through another. What it
    /// says to you is not shown: a test that fails is run again the usual way, and shown then.
    pub fn start_served(program: &Path) -> Process {
        SERVED.with(|served| served.set(true));
        let process = Self::launch(None, false, false, program, &[], Stream::Pipe, Stream::Pipe, Stream::Null);
        SERVED.with(|served| served.set(false));
        process
    }

    /// `foreign` is whether the program is not of the project, `grouped` whether it is stopped
    /// with what it starts, see `start_in`.
    #[allow(clippy::too_many_arguments)]
    fn launch(
        directory: Option<&Path>,
        foreign: bool,
        grouped: bool,
        program: &Path,
        arguments: &[&OsStr],
        input: Stream,
        output: Stream,
        errors: Stream,
    ) -> Process {
        let not_started = |why: String| Process {
            child: None,
            finished: true,
            exit_code: -1,
            description: format!("it could not be started: {} ({})", program.display(), why),
            not_started: Some(why),
            foreign,
            group: None,
            place: None,
            merged: None,
        };
        // From here until the program is written down a signal that stops the tester waits: the
        // tester is never stopped with a program it has started and does not know of. Runs are not
        // stopped for their time, so a solution left behind would run for ever.
        signals::starting();
        let (mut child, merged) = match Self::spawn(directory, foreign, grouped, program, arguments, input, output, errors) {
            Ok(spawned) => spawned,
            Err(error) => {
                signals::started(0);
                return not_started(error.to_string());
            }
        };
        // as kill(2) names them: a program by its number, a group by the negative of its number
        let id = child.id() as i32;
        let place = signals::started(if grouped { -id } else { id });
        let mut group = None;
        if grouped {
            group = match Group::of(&child) {
                Ok(group) => group,
                Err(why) => {
                    // a program that cannot be stopped with what it starts is not run at all
                    let _ = child.kill();
                    let _ = child.wait();
                    if let Some(place) = place {
                        signals::ended(place);
                    }
                    return not_started(why);
                }
            };
        }
        Process { child: Some(child), finished: false, exit_code: -1, description: String::new(), not_started: None, foreign, group, place, merged }
    }

    #[allow(clippy::too_many_arguments)]
    fn spawn(
        directory: Option<&Path>,
        foreign: bool,
        grouped: bool,
        program: &Path,
        arguments: &[&OsStr],
        input: Stream,
        output: Stream,
        errors: Stream,
    ) -> std::io::Result<(Child, Option<PipeReader>)> {
        let mut command = Command::new(program);
        command.args(arguments);
        if let Some(directory) = directory {
            command.current_dir(directory);
        }
        if foreign {
            // a program of the problem setters; if it is a Python one, what it prints is to come
            // when it is printed and in that order, not when its buffer is full
            command.env("PYTHONUNBUFFERED", "1");
        }
        if grouped {
            Group::prepare(&mut command);
        }
        if SERVED.with(|served| served.get()) {
            command.env("CHELPER_SERVE", "1");
        }
        #[cfg(target_os = "linux")]
        die_with_tester(&mut command);
        command.stdin(match input {
            Stream::File(path) => Stdio::from(File::open(path)?),
            Stream::Pipe => Stdio::piped(),
            Stream::Null => Stdio::null(),
            _ => Stdio::inherit(),
        });
        // the other end of the output, for an error stream that goes the same place
        let mut written = None;
        let mut merged = None;
        command.stdout(match output {
            Stream::File(path) => {
                let file = File::create(path)?;
                written = Some(Stdio::from(file.try_clone()?));
                Stdio::from(file)
            }
            Stream::Pipe if matches!(errors, Stream::ToOutput) => {
                let (reader, writer) = std::io::pipe()?;
                written = Some(Stdio::from(writer.try_clone()?));
                merged = Some(reader);
                Stdio::from(writer)
            }
            Stream::Pipe => Stdio::piped(),
            Stream::Null => Stdio::null(),
            _ => Stdio::inherit(),
        });
        command.stderr(match (errors, written) {
            (Stream::File(path), _) => Stdio::from(File::create(path)?),
            (Stream::ToOutput, Some(written)) => written,
            (Stream::Pipe, _) => Stdio::piped(),
            (Stream::Null, _) => Stdio::null(),
            _ => Stdio::inherit(),
        });
        // the command, and with it this side's copies of what the program writes to, ends here
        Ok((command.spawn()?, merged))
    }

    /// The end of the pipe that is the input of the program. Dropping it ends that input.
    pub fn take_input(&mut self) -> Option<ChildStdin> {
        self.child.as_mut().and_then(|child| child.stdin.take())
    }

    /// The end of the pipe the program prints to.
    pub fn take_output(&mut self) -> Option<ChildStdout> {
        self.child.as_mut().and_then(|child| child.stdout.take())
    }

    /// The end of the pipe the program says its errors to.
    pub fn take_errors(&mut self) -> Option<ChildStderr> {
        self.child.as_mut().and_then(|child| child.stderr.take())
    }

    /// The end of the one pipe the program both prints and says its errors to, see `ToOutput`.
    pub fn take_merged(&mut self) -> Option<PipeReader> {
        self.merged.take()
    }

    /// How much memory the program holds now, in bytes: what of it is in memory and, on Linux,
    /// what of it was swapped out (its working set or what it committed on Windows). None for a
    /// program that has ended, and where it cannot be told.
    pub fn memory(&self) -> Option<u64> {
        if self.finished {
            return None;
        }
        resident(self.child.as_ref()?)
    }

    /// Waits for the program to finish, at most that many milliseconds; forever with no limit.
    /// Returns whether it has finished.
    pub fn wait_for(&mut self, milliseconds: Option<u64>) -> bool {
        if self.finished {
            return true;
        }
        let Some(child) = self.child.as_mut() else {
            return true;
        };
        let status = match milliseconds {
            None => child.wait().map(Some),
            Some(milliseconds) => {
                let until = Instant::now() + Duration::from_millis(milliseconds);
                let mut pause = Duration::from_micros(50);
                loop {
                    match child.try_wait() {
                        Ok(None) if Instant::now() < until => {
                            std::thread::sleep(pause);
                            pause = (pause * 2).min(Duration::from_millis(2));
                        }
                        other => break other,
                    }
                }
            }
        };
        match status {
            Ok(None) => return false,
            Ok(Some(status)) => {
                // A tester that is being stopped has killed what it started: a program that ended
                // by that did nothing wrong, and no verdict is made of it, no test kept for it.
                signals::hold();
                (self.exit_code, self.description) = describe(status, self.foreign)
            }
            Err(_) => self.description = "it was lost".to_string(),
        }
        self.finished = true;
        // its number is free to be given to another program from here on: no signal goes to it
        if let Some(place) = self.place.take() {
            signals::ended(place);
        }
        // What it has started and left behind goes with it, now: the number of the group is the
        // number of the program, so the group is forgotten at once too.
        if let Some(group) = self.group.take() {
            group.kill(false);
        }
        true
    }

    pub fn kill(&mut self) {
        if !self.finished {
            if let Some(group) = &self.group {
                group.kill(true);
            }
            if let Some(child) = self.child.as_mut() {
                let _ = child.kill();
            }
        }
    }

    /// Stops a program that is still running, and waits until it is gone.
    pub fn stop(&mut self) {
        self.kill();
        self.wait_for(None);
    }
}

impl Drop for Process {
    fn drop(&mut self) {
        self.stop();
    }
}

/// The exit code of a program that has ended and, unless it ended well, how it ended: the words
/// are the ones the testers of the other languages have, see "The words" of the contract. A
/// program of the project is a Rust one, and 101 is how one that panicked ends.
fn describe(status: ExitStatus, foreign: bool) -> (i32, String) {
    #[cfg(unix)]
    {
        use std::os::unix::process::ExitStatusExt;
        if let Some(signal) = status.signal() {
            let name = match signal {
                11 => " (segmentation fault)",
                6 => " (aborted)",
                8 => " (arithmetic error)",
                9 => " (killed)",
                _ => "",
            };
            return (128 + signal, format!("signal {signal}{name}"));
        }
    }
    match status.code() {
        Some(0) => (0, String::new()),
        // the way Windows says how a program crashed
        Some(code) if (code as u32) >= 0x8000_0000 => (code, format!("exit code 0x{:08X}", code as u32)),
        // how a Rust program that panicked ends
        Some(101) if !foreign => (101, "exit code 101, a panic".to_string()),
        Some(code) => (code, format!("exit code {code}")),
        None => (-1, "it was stopped".to_string()),
    }
}

/// A program started on Linux ends when the tester does, however the tester ends: one that is
/// killed outright gets to stop nothing itself. The system does it, told so in the program
/// before it becomes the program. (It is the thread that started the program whose end counts:
/// the tester starts its programs from its main thread.)
#[cfg(target_os = "linux")]
fn die_with_tester(command: &mut Command) {
    use std::os::unix::process::CommandExt;
    // of the C library that the standard library is built on: the tester needs no crate for them
    extern "C" {
        fn prctl(option: i32, ...) -> i32;
    }
    const PR_SET_PDEATHSIG: i32 = 1;
    const ESRCH: i32 = 3;
    let tester = std::process::id() as i32;
    // SAFETY: what runs between fork and exec is two async-signal-safe calls, and nothing is
    // allocated there
    unsafe {
        command.pre_exec(move || {
            // where it cannot be asked for, the program runs as it did before
            if prctl(PR_SET_PDEATHSIG, signals::SIGKILL as std::ffi::c_ulong) == 0 && signals::getppid() != tester {
                // the tester ended before it was asked for: nothing would tell of it later
                return Err(std::io::Error::from_raw_os_error(ESRCH));
            }
            Ok(())
        });
    }
}

/// A program and the programs it has started, which are stopped together: a process group.
#[cfg(unix)]
struct Group {
    id: i32,
}

/// The tester ends, and stops what it has started, when the program that started it is gone
/// without having stopped it: `cargo run` that was killed, an IDE that crashed. Called once, when
/// the tester starts. Nothing of the kind is done on Windows, where the IDE and the extension
/// stop the whole tree of the tester.
pub fn watch_launcher() {
    signals::watch_launcher();
}

/// What the tester has started and is still running is stopped if the tester itself is stopped
/// (from the terminal, or by the IDE): its solution, the parts of the task, and the group of a
/// program that is not of the project. A run is not stopped for the time it takes, so what is
/// left behind may run for ever.
#[cfg(unix)]
mod signals {
    use std::sync::atomic::{AtomicBool, AtomicI32, AtomicUsize, Ordering};
    use std::sync::Once;
    use std::time::Duration;

    // of the C library that the standard library is built on: the tester needs no crate for them
    extern "C" {
        pub fn kill(process: i32, signal: i32) -> i32;
        pub fn getppid() -> i32;
        fn signal(signal: i32, handler: usize) -> usize;
        fn raise(signal: i32) -> i32;
    }

    pub const SIGKILL: i32 = 9;
    const SIGTERM: i32 = 15;
    const STOPPING: [i32; 3] = [1, 2, SIGTERM]; // SIGHUP, SIGINT, SIGTERM
    const SIG_DFL: usize = 0;

    /// What is running, as kill(2) names it: the number of a program, the negative of the number
    /// of a group; 0 is a free place. A place is set back to 0 when its program has ended, see
    /// `ended`: the number is not its own then. The tester runs a few programs at a time (the
    /// solution, an interactor, a checker), and a stress run that many for each of its workers;
    /// one that finds no place is not written down.
    static RUNNING: [AtomicI32; 128] = [const { AtomicI32::new(0) }; 128];
    /// How many programs are being started and are not in `RUNNING` yet: a signal that comes now
    /// is kept in `PENDING` and acted on when they are written down, see `started`. So the tester
    /// is never stopped with a program it has started and does not know.
    static STARTING: AtomicUsize = AtomicUsize::new(0);
    static PENDING: AtomicI32 = AtomicI32::new(0);
    /// The tester is being stopped and is killing what it started, see `hold`.
    static HALTING: AtomicBool = AtomicBool::new(false);

    extern "C" fn stop_all(number: i32) {
        // In this order, and `started` in the other one (first `STARTING`, then `PENDING`): one of
        // the two sees what the other wrote, whichever thread the signal comes to.
        PENDING.store(number, Ordering::SeqCst);
        if STARTING.load(Ordering::SeqCst) > 0 {
            return;
        }
        stop(number);
    }

    /// Stops all that is running and ends the tester the way the signal would have.
    fn stop(number: i32) {
        // before anything is killed: whoever sees a program end from here on knows why
        HALTING.store(true, Ordering::SeqCst);
        // SAFETY: the three are async-signal-safe functions of the C library
        unsafe {
            for place in &RUNNING {
                let target = place.load(Ordering::SeqCst);
                // never 1, -1 or 0, which name more than a program of the tester
                if !(-1..=1).contains(&target) {
                    kill(target, SIGKILL);
                }
            }
            signal(number, SIG_DFL);
            raise(number);
        }
    }

    /// A program is about to be started: from here to `started` a signal that stops the tester
    /// waits. If one is waiting already nothing more is started, and this does not return: with
    /// several threads that start programs one after another, as a stress run has, there may be no
    /// moment at which none of them is starting one, and the tester would not be stopped for as
    /// long as they go on.
    pub fn starting() {
        watch();
        STARTING.fetch_add(1, Ordering::SeqCst);
        let number = PENDING.load(Ordering::SeqCst);
        if number != 0 {
            if STARTING.fetch_sub(1, Ordering::SeqCst) == 1 {
                stop(number);
            }
            loop {
                std::thread::sleep(Duration::from_millis(10));
            }
        }
    }

    /// The program was started, and that is what kill(2) is to be told to stop it, or it could not
    /// be started (0). A signal that came meanwhile stops all and the tester now. Returns the
    /// place the program has in `RUNNING`, for `ended`.
    pub fn started(target: i32) -> Option<usize> {
        let free = |place: &AtomicI32| place.compare_exchange(0, target, Ordering::SeqCst, Ordering::SeqCst).is_ok();
        let place = if target == 0 { None } else { RUNNING.iter().position(free) };
        let starting = STARTING.fetch_sub(1, Ordering::SeqCst) - 1;
        let number = PENDING.load(Ordering::SeqCst);
        if number != 0 && starting == 0 {
            stop(number);
        }
        place
    }

    /// The program of that place has ended.
    pub fn ended(place: usize) {
        RUNNING[place].store(0, Ordering::SeqCst);
    }

    /// Does not return while the tester is being stopped. The signal may have come to another
    /// thread than the one that looks after the programs, which goes on for a moment more: it
    /// would take a program the tester has just killed for one that failed, and a stress run
    /// would keep the generated test for it.
    pub fn hold() {
        while HALTING.load(Ordering::SeqCst) {
            std::thread::sleep(Duration::from_millis(10));
        }
    }

    /// Nothing tells a program that the one that started it is gone, and no run is stopped for its
    /// time: a tester left behind by `cargo run` that was killed, or by an IDE that crashed, would
    /// run a solution that loops for ever. So a thread looks, four times a second, whether the
    /// tester still has the parent it was started with, and has the tester stopped the way SIGTERM
    /// stops it if not. A tester that was started with no parent of its own (1: it is run by init,
    /// or is the first program of a container) is not looked after. The system is not asked to
    /// send a signal at the death of the parent, as it is for the programs the tester starts: that
    /// goes by the thread of the parent that started the tester, which in an IDE may end long
    /// before the IDE does.
    pub fn watch_launcher() {
        // SAFETY: a call of the C library that takes nothing and cannot fail
        let launcher = unsafe { getppid() };
        if launcher <= 1 {
            return;
        }
        watch();
        std::thread::spawn(move || {
            // SAFETY: as above
            while unsafe { getppid() } == launcher {
                std::thread::sleep(Duration::from_millis(250));
            }
            // SAFETY: the signal is one the tester has a handler for, see `watch`, and that is run
            // here, in this thread; where a program is being started it is acted on in `started`
            unsafe {
                raise(SIGTERM);
            }
        });
    }

    /// Ctrl+C reaches a group of its own not at all, and a signal sent to the tester alone, as an
    /// IDE that stops it sends one, reaches nothing the tester started.
    fn watch() {
        static WATCHED: Once = Once::new();
        WATCHED.call_once(|| {
            let handler = stop_all as extern "C" fn(i32);
            for number in STOPPING {
                // SAFETY: the handler only calls async-signal-safe functions
                unsafe {
                    signal(number, handler as usize);
                }
            }
        });
    }
}

/// Where nothing is known of signals nothing is written down.
#[cfg(not(unix))]
mod signals {
    pub fn starting() {}

    pub fn started(_target: i32) -> Option<usize> {
        None
    }

    pub fn ended(_place: usize) {}

    pub fn hold() {}

    pub fn watch_launcher() {}
}

#[cfg(unix)]
impl Group {
    /// Called before the program is started; `of` follows once it is.
    fn prepare(command: &mut Command) {
        use std::os::unix::process::CommandExt;
        command.process_group(0);
    }

    fn of(child: &Child) -> Result<Option<Group>, String> {
        Ok(Some(Group { id: child.id() as i32 }))
    }

    /// Stops every program of the group; `running` is whether the program itself still runs.
    fn kill(&self, _running: bool) {
        if self.id > 1 {
            // SAFETY: a call of kill(2) with plain numbers
            unsafe {
                signals::kill(-self.id, signals::SIGKILL);
            }
        }
    }
}

/// A program and the programs it has started, which are stopped together: a job object, which
/// also ends when the tester does. The program is started suspended, put in the job and only then
/// let run, so nothing it starts is outside the job. A program still
/// running is first stopped with what it started by `taskkill /T`, since not every program leaves
/// what it starts in its job (the Python of the Microsoft Store does not).
#[cfg(windows)]
struct Group {
    job: isize,
    process: u32,
}

#[cfg(windows)]
mod job {
    use std::ffi::c_void;

    // of kernel32, which the standard library is built on: the tester needs no crate for them
    extern "system" {
        pub fn CreateJobObjectW(attributes: *const c_void, name: *const u16) -> isize;
        pub fn SetInformationJobObject(job: isize, class: i32, information: *const c_void, length: u32) -> i32;
        pub fn AssignProcessToJobObject(job: isize, process: isize) -> i32;
        pub fn TerminateJobObject(job: isize, exit_code: u32) -> i32;
        pub fn CloseHandle(handle: isize) -> i32;
        pub fn CreateToolhelp32Snapshot(flags: u32, process: u32) -> isize;
        pub fn Thread32First(snapshot: isize, entry: *mut ThreadEntry) -> i32;
        pub fn Thread32Next(snapshot: isize, entry: *mut ThreadEntry) -> i32;
        pub fn OpenThread(access: u32, inherit: i32, thread: u32) -> isize;
        pub fn ResumeThread(thread: isize) -> u32;
    }

    /// For `Command::creation_flags`: the program does not run until its thread is resumed.
    pub const CREATE_SUSPENDED: u32 = 0x4;
    const SNAPSHOT_OF_THREADS: u32 = 0x4;
    const THREAD_SUSPEND_RESUME: u32 = 0x2;
    const INVALID_HANDLE: isize = -1;

    /// THREADENTRY32, as tlhelp32.h has it.
    #[repr(C)]
    #[derive(Default)]
    pub struct ThreadEntry {
        size: u32,
        usage: u32,
        thread: u32,
        owner: u32,
        base_priority: i32,
        delta_priority: i32,
        flags: u32,
    }

    /// Lets a program that was started suspended run. The standard library keeps the handle of
    /// the process and not the one of its thread, so the thread, the only one such a program has,
    /// is looked for among the threads there are.
    pub fn resume(process: u32) -> Result<(), String> {
        let failed = |what: &str| Err(format!("{what}: {}", std::io::Error::last_os_error()));
        // SAFETY: calls of kernel32 with a structure of the size it is said to have and handles
        // that are ours
        unsafe {
            let snapshot = CreateToolhelp32Snapshot(SNAPSHOT_OF_THREADS, 0);
            if snapshot == INVALID_HANDLE {
                return failed("its thread could not be looked for");
            }
            let mut entry = ThreadEntry { size: std::mem::size_of::<ThreadEntry>() as u32, ..Default::default() };
            let mut resumed = 0;
            let mut result = Ok(());
            let mut more = Thread32First(snapshot, &mut entry);
            while more != 0 {
                if entry.owner == process {
                    let thread = OpenThread(THREAD_SUSPEND_RESUME, 0, entry.thread);
                    if thread == 0 {
                        result = failed("its thread could not be opened");
                        break;
                    }
                    let before = ResumeThread(thread);
                    if before == u32::MAX {
                        result = failed("its thread could not be resumed");
                    }
                    CloseHandle(thread);
                    if result.is_err() {
                        break;
                    }
                    resumed += 1;
                }
                more = Thread32Next(snapshot, &mut entry);
            }
            CloseHandle(snapshot);
            match result {
                Ok(()) if resumed == 0 => Err("it has no thread to resume".to_string()),
                result => result,
            }
        }
    }

    pub const EXTENDED_LIMIT_INFORMATION: i32 = 9;
    pub const KILL_ON_JOB_CLOSE: u32 = 0x2000;

    /// JOBOBJECT_EXTENDED_LIMIT_INFORMATION, as winnt.h has it.
    #[repr(C)]
    #[derive(Default)]
    pub struct Limits {
        pub per_process_user_time_limit: i64,
        pub per_job_user_time_limit: i64,
        pub limit_flags: u32,
        pub minimum_working_set_size: usize,
        pub maximum_working_set_size: usize,
        pub active_process_limit: u32,
        pub affinity: usize,
        pub priority_class: u32,
        pub scheduling_class: u32,
        pub io_counters: [u64; 6],
        pub process_memory_limit: usize,
        pub job_memory_limit: usize,
        pub peak_process_memory_used: usize,
        pub peak_job_memory_used: usize,
    }
}

#[cfg(windows)]
impl Group {
    /// The program is started suspended: `of` lets it run once it is in its job.
    fn prepare(command: &mut Command) {
        use std::os::windows::process::CommandExt;
        command.creation_flags(job::CREATE_SUSPENDED);
    }

    /// A program that cannot be put into a job, or cannot be let run after that, is not one that
    /// was started: the error says why.
    fn of(child: &Child) -> Result<Option<Group>, String> {
        use std::os::windows::io::AsRawHandle;
        let limits = job::Limits { limit_flags: job::KILL_ON_JOB_CLOSE, ..Default::default() };
        // SAFETY: calls of kernel32 with a structure of the size it is said to have and the
        // handle of a process that is ours
        unsafe {
            let created = job::CreateJobObjectW(std::ptr::null(), std::ptr::null());
            if created == 0 {
                return Err(format!("no job for it: {}", std::io::Error::last_os_error()));
            }
            let size = std::mem::size_of::<job::Limits>() as u32;
            job::SetInformationJobObject(created, job::EXTENDED_LIMIT_INFORMATION, (&raw const limits).cast(), size);
            if job::AssignProcessToJobObject(created, child.as_raw_handle() as isize) == 0 {
                let error = std::io::Error::last_os_error();
                job::CloseHandle(created);
                return Err(format!("it could not be put into a job: {error}"));
            }
            let group = Group { job: created, process: child.id() };
            // dropping the group closes the job, which ends what is in it
            job::resume(child.id()).map_err(|why| format!("it could not be let run in its job: {why}"))?;
            Ok(Some(group))
        }
    }

    /// Stops every program of the group; `running` is whether the program itself still runs.
    fn kill(&self, running: bool) {
        if running {
            let _ = Command::new("taskkill")
                .args(["/T", "/F", "/PID", &self.process.to_string()])
                .stdin(Stdio::null())
                .stdout(Stdio::null())
                .stderr(Stdio::null())
                .status();
        }
        // SAFETY: the handle of the job is ours
        unsafe {
            job::TerminateJobObject(self.job, 1);
        }
    }
}

#[cfg(windows)]
impl Drop for Group {
    fn drop(&mut self) {
        // SAFETY: the handle of the job is ours and is not used after this
        unsafe {
            job::CloseHandle(self.job);
        }
    }
}

#[cfg(not(any(unix, windows)))]
struct Group;

#[cfg(not(any(unix, windows)))]
impl Group {
    fn prepare(_command: &mut Command) {}

    fn of(_child: &Child) -> Result<Option<Group>, String> {
        Ok(None)
    }

    fn kill(&self, _running: bool) {}
}

/// The memory a running program holds, in bytes. Linux says it in /proc: what of the program is
/// in memory and what of it was swapped out, so that a machine with little memory does not let a
/// solution grow past the limit unseen.
#[cfg(target_os = "linux")]
fn resident(child: &Child) -> Option<u64> {
    let status = std::fs::read_to_string(format!("/proc/{}/status", child.id())).ok()?;
    let kilobytes = |name: &str| -> Option<u64> {
        let line = status.lines().find(|line| line.starts_with(name))?;
        line.split_whitespace().nth(1)?.parse().ok()
    };
    // a program that is ending has neither line any more
    Some((kilobytes("VmRSS:")? + kilobytes("VmSwap:").unwrap_or(0)) * 1024)
}

/// The memory a running program holds, in bytes. Where there is no /proc, `ps` is asked, which
/// takes its time: not more often than four times a second, and what it said is kept between.
#[cfg(all(unix, not(target_os = "linux")))]
fn resident(child: &Child) -> Option<u64> {
    use std::sync::Mutex;
    static LAST: Mutex<Option<(u32, Instant, Option<u64>)>> = Mutex::new(None);
    let mut last = LAST.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    if let Some((id, when, memory)) = *last {
        if id == child.id() && when.elapsed() < Duration::from_millis(250) {
            return memory;
        }
    }
    let asked = Command::new("ps").args(["-o", "rss=", "-p", &child.id().to_string()]).stdin(Stdio::null()).output().ok();
    let memory = asked
        .and_then(|output| String::from_utf8_lossy(&output.stdout).trim().parse::<u64>().ok())
        .map(|kilobytes| kilobytes * 1024);
    *last = Some((child.id(), Instant::now(), memory));
    memory
}

/// The memory a running program holds, in bytes: its working set.
#[cfg(windows)]
fn resident(child: &Child) -> Option<u64> {
    use std::os::windows::io::AsRawHandle;
    #[repr(C)]
    #[derive(Default)]
    struct Counters {
        size: u32,
        page_faults: u32,
        peak_working_set: usize,
        working_set: usize,
        quota_peak_paged: usize,
        quota_paged: usize,
        quota_peak_non_paged: usize,
        quota_non_paged: usize,
        pagefile: usize,
        peak_pagefile: usize,
    }
    #[link(name = "kernel32")]
    extern "system" {
        fn K32GetProcessMemoryInfo(process: isize, counters: *mut Counters, size: u32) -> i32;
    }
    let mut counters = Counters { size: std::mem::size_of::<Counters>() as u32, ..Counters::default() };
    // the larger of what is in memory and what was committed: a solution that takes memory it
    // has not touched yet is seen too
    let told = unsafe { K32GetProcessMemoryInfo(child.as_raw_handle() as isize, &mut counters, counters.size) };
    (told != 0).then(|| counters.working_set.max(counters.pagefile) as u64)
}
