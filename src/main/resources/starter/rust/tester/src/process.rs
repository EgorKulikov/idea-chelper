//! The programs the tester starts: the solution and the parts of a task.

use std::ffi::OsStr;
use std::fs::File;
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
    /// For the error stream: the same place the output goes.
    ToOutput,
}

pub struct Process {
    child: Option<Child>,
    finished: bool,
    pub exit_code: i32,
    /// Empty for a program that ended well, otherwise how it ended.
    pub description: String,
}

impl Process {
    pub fn start(program: &Path, arguments: &[&OsStr], input: Stream, output: Stream, errors: Stream) -> Process {
        Self::start_in(None, program, arguments, input, output, errors)
    }

    /// Starts a program that is not of the project in that directory; with none it is `start`.
    pub fn start_in(
        directory: Option<&Path>,
        program: &Path,
        arguments: &[&OsStr],
        input: Stream,
        output: Stream,
        errors: Stream,
    ) -> Process {
        match Self::spawn(directory, program, arguments, input, output, errors) {
            Ok(child) => Process { child: Some(child), finished: false, exit_code: -1, description: String::new() },
            Err(error) => Process {
                child: None,
                finished: true,
                exit_code: -1,
                description: format!("it could not be started: {} ({})", program.display(), error),
            },
        }
    }

    fn spawn(
        directory: Option<&Path>,
        program: &Path,
        arguments: &[&OsStr],
        input: Stream,
        output: Stream,
        errors: Stream,
    ) -> std::io::Result<Child> {
        let mut command = Command::new(program);
        command.args(arguments);
        if let Some(directory) = directory {
            // a program of the problem setters; if it is a Python one, what it prints is to come
            // when it is printed and in that order, not when its buffer is full
            command.current_dir(directory).env("PYTHONUNBUFFERED", "1");
        }
        command.stdin(match input {
            Stream::File(path) => Stdio::from(File::open(path)?),
            Stream::Pipe => Stdio::piped(),
            Stream::Null => Stdio::null(),
            _ => Stdio::inherit(),
        });
        let mut written = None;
        command.stdout(match output {
            Stream::File(path) => {
                let file = File::create(path)?;
                written = Some(file.try_clone()?);
                Stdio::from(file)
            }
            Stream::Pipe => Stdio::piped(),
            Stream::Null => Stdio::null(),
            _ => Stdio::inherit(),
        });
        command.stderr(match (errors, written) {
            (Stream::File(path), _) => Stdio::from(File::create(path)?),
            (Stream::ToOutput, Some(file)) => Stdio::from(file),
            (Stream::Pipe, _) => Stdio::piped(),
            (Stream::Null, _) => Stdio::null(),
            _ => Stdio::inherit(),
        });
        command.spawn()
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
            Ok(None) => false,
            Ok(Some(status)) => {
                self.finished = true;
                (self.exit_code, self.description) = describe(status);
                true
            }
            Err(_) => {
                self.finished = true;
                self.description = "it was lost".to_string();
                true
            }
        }
    }

    pub fn kill(&mut self) {
        if !self.finished {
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

/// The exit code of a program that has ended and, unless it ended well, how it ended.
fn describe(status: ExitStatus) -> (i32, String) {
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
        Some(101) => (101, "exit code 101, a panic".to_string()),
        Some(code) => (code, format!("exit code {code}")),
        None => (-1, "it was stopped".to_string()),
    }
}
