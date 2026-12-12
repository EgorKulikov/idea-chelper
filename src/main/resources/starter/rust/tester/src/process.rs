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
        let not_started = |why: String| Process {
            child: None,
            finished: true,
            exit_code: -1,
            description: format!("it could not be started: {} ({})", program.display(), why),
            not_started: Some(why),
            foreign: directory.is_some(),
            group: None,
            merged: None,
        };
        let (mut child, merged) = match Self::spawn(directory, program, arguments, input, output, errors) {
            Ok(spawned) => spawned,
            Err(error) => {
                if directory.is_some() {
                    Group::not_started();
                }
                return not_started(error.to_string());
            }
        };
        let mut group = None;
        if directory.is_some() {
            group = match Group::of(&child) {
                Ok(group) => group,
                Err(why) => {
                    // a program that cannot be stopped with what it starts is not run at all
                    let _ = child.kill();
                    let _ = child.wait();
                    return not_started(why);
                }
            };
        }
        let foreign = directory.is_some();
        Process { child: Some(child), finished: false, exit_code: -1, description: String::new(), not_started: None, foreign, group, merged }
    }

    fn spawn(
        directory: Option<&Path>,
        program: &Path,
        arguments: &[&OsStr],
        input: Stream,
        output: Stream,
        errors: Stream,
    ) -> std::io::Result<(Child, Option<PipeReader>)> {
        let mut command = Command::new(program);
        command.args(arguments);
        if let Some(directory) = directory {
            // a program of the problem setters; if it is a Python one, what it prints is to come
            // when it is printed and in that order, not when its buffer is full
            command.current_dir(directory).env("PYTHONUNBUFFERED", "1");
            Group::prepare(&mut command);
        }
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
            Ok(Some(status)) => (self.exit_code, self.description) = describe(status, self.foreign),
            Err(_) => self.description = "it was lost".to_string(),
        }
        self.finished = true;
        // What it has started and left behind goes with it, now: the number of the group is the
        // number of the program, which is free to be given to another from here on, so the group
        // is forgotten at once, by the signal handler too.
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

/// A program and the programs it has started, which are stopped together: a process group.
/// If the tester itself is stopped from the terminal, the group is not left behind either.
#[cfg(unix)]
struct Group {
    id: i32,
}

#[cfg(unix)]
mod signals {
    use std::sync::atomic::{AtomicBool, AtomicI32, Ordering};
    use std::sync::Once;

    // of the C library that the standard library is built on: the tester needs no crate for them
    extern "C" {
        pub fn kill(process: i32, signal: i32) -> i32;
        fn signal(signal: i32, handler: usize) -> usize;
        fn raise(signal: i32) -> i32;
    }

    pub const SIGKILL: i32 = 9;
    const STOPPING: [i32; 3] = [1, 2, 15]; // SIGHUP, SIGINT, SIGTERM
    const SIG_DFL: usize = 0;

    /// The group that is running, if one is: there is one at a time. It is set back to 0 when
    /// the program of the group has ended, see `Group::drop`: the number is not the group's then.
    pub static RUNNING: AtomicI32 = AtomicI32::new(0);
    /// A program is being started in a group of its own, and the group is not in `RUNNING` yet: a
    /// signal that comes now is kept in `PENDING` and acted on when the group is known, see
    /// `started`. So the tester is never stopped with a group it has started and does not know.
    static STARTING: AtomicBool = AtomicBool::new(false);
    static PENDING: AtomicI32 = AtomicI32::new(0);

    extern "C" fn stop_group(number: i32) {
        // In this order, and `started` in the other one (first `STARTING`, then `PENDING`): one of
        // the two sees what the other wrote, whichever thread the signal comes to.
        PENDING.store(number, Ordering::SeqCst);
        if STARTING.load(Ordering::SeqCst) {
            return;
        }
        stop(number);
    }

    /// Stops the group that is running and ends the tester the way the signal would have.
    fn stop(number: i32) {
        let group = RUNNING.load(Ordering::SeqCst);
        // SAFETY: the three are async-signal-safe functions of the C library
        unsafe {
            if group > 0 {
                kill(-group, SIGKILL);
            }
            signal(number, SIG_DFL);
            raise(number);
        }
    }

    /// A program is about to be started in a group of its own: from here to `started` a signal
    /// that stops the tester waits.
    pub fn starting() {
        watch();
        STARTING.store(true, Ordering::SeqCst);
    }

    /// The program was started, its group being that one, or could not be (0). A signal that came
    /// meanwhile stops the group and the tester now.
    pub fn started(group: i32) {
        RUNNING.store(group, Ordering::SeqCst);
        STARTING.store(false, Ordering::SeqCst);
        let number = PENDING.load(Ordering::SeqCst);
        if number != 0 {
            stop(number);
        }
    }

    /// A group is not in the foreground of the terminal: Ctrl+C reaches the tester only.
    fn watch() {
        static WATCHED: Once = Once::new();
        WATCHED.call_once(|| {
            let handler = stop_group as extern "C" fn(i32);
            for number in STOPPING {
                // SAFETY: the handler only calls async-signal-safe functions
                unsafe {
                    signal(number, handler as usize);
                }
            }
        });
    }
}

#[cfg(unix)]
impl Group {
    /// Called before the program is started; `of` or `not_started` follows. Between the two a
    /// signal that stops the tester is held back: the group exists as soon as the program is
    /// started and is known to the one who stops it only after that.
    fn prepare(command: &mut Command) {
        use std::os::unix::process::CommandExt;
        command.process_group(0);
        signals::starting();
    }

    fn of(child: &Child) -> Result<Option<Group>, String> {
        let id = child.id() as i32;
        signals::started(id);
        Ok(Some(Group { id }))
    }

    fn not_started() {
        signals::started(0);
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

#[cfg(unix)]
impl Drop for Group {
    fn drop(&mut self) {
        use std::sync::atomic::Ordering;
        let _ = signals::RUNNING.compare_exchange(self.id, 0, Ordering::SeqCst, Ordering::SeqCst);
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

    fn not_started() {}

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

    fn not_started() {}

    fn of(_child: &Child) -> Result<Option<Group>, String> {
        Ok(None)
    }

    fn kill(&self, _running: bool) {}
}
