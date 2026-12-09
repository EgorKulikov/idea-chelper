use crate::print::print_interacting;
use crate::{process_error, Io, Outcome, Solution, Tester};
use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::mpsc::{Receiver, Sender};
use std::thread;
use std::thread::JoinHandle;
use std::time::Instant;

/// Starts the solution for an interactor, and knows the test it is started on.
pub struct SolutionRunner<I: Io> {
    handle: Option<JoinHandle<()>>,
    print_limit: usize,
    solution: Solution<I>,
    task_dir: PathBuf,
    test: Vec<u8>,
}

impl<I: Io> SolutionRunner<I> {
    /// Directory of the task being tested (`<workspace>/tasks/<task>`), where
    /// setters' interactor scripts and binaries are expected to live.
    pub fn task_dir(&self) -> &Path {
        &self.task_dir
    }

    /// Runs the solution against an external interactor supplied by the
    /// problem setters: `command` is its command line (`["python3",
    /// "interactor.py", "input.txt"]`, `["./interactor", "input.txt",
    /// "answer.txt"]`, ...) and `input_file` the file it reads the test from,
    /// where the test is put. Relative paths resolve against
    /// [`Self::task_dir`], which is also the interactor's working directory.
    /// See [`external_interactor`] for the wiring and the verdict rules.
    pub fn external(
        &mut self,
        command: &[&str],
        input_file: &str,
    ) -> Result<Option<i64>, String> {
        let dir = self.task_dir.clone();
        let (sol, out) = self.run_raw();
        external_interactor(&dir, command, input_file, &self.test, sol, out)
    }

    /// Runs the solution under a setters' *testing tool* of the Code Jam /
    /// Kattis kind, i.e. a script that starts the solution itself
    /// (`python3 testing_tool.py -f input.txt <program>`). Put the token
    /// `{solution}` where the tool expects the program to run (it is appended
    /// when absent); the test is written to `input_file`, which is also fed to
    /// the tool's stdin for tools that read the test from there. See
    /// [`external_testing_tool`] for the mechanism and the verdict rules.
    pub fn external_tool(
        &mut self,
        command: &[&str],
        input_file: &str,
    ) -> Result<Option<i64>, String> {
        let dir = self.task_dir.clone();
        let (sol, out) = self.run_raw();
        external_testing_tool(&dir, command, input_file, &self.test, sol, out)
    }

    /// Starts the solution, after waiting for the one started before to finish, and returns what
    /// it prints, to be read, and what it reads, to be printed to.
    pub fn run(&mut self) -> (I::Input<'static>, I::Output<'static>) {
        let (sol, out) = self.run_raw();
        (
            I::input_from_read(Box::new(sol)),
            I::output_to_write(Box::new(out)),
        )
    }

    /// As [`Self::run`], with what the solution prints and reads as plain streams. Every `write`
    /// reaches the solution at once.
    pub fn run_raw(&mut self) -> (impl Read + Send + 'static, impl Write + Send + 'static) {
        self.join();
        let (snd1, rcv1) = std::sync::mpsc::channel();
        let (snd2, rcv2) = std::sync::mpsc::channel();
        let pl = self.print_limit;
        let sol = self.solution;
        self.handle = Some(thread::spawn(move || {
            let read_delegate = ReadDelegate::new(rcv2);
            let write_delegate = WriteDelegate::new(snd1, "> ", pl);
            sol(
                I::input_from_read(Box::new(read_delegate)),
                I::output_to_write(Box::new(write_delegate)),
            );
        }));
        let read_delegate = ReadDelegate::new(rcv1);
        let write_delegate = WriteDelegate::new(snd2, "< ", self.print_limit);
        (read_delegate, write_delegate)
    }

    /// The test the solution is being run on.
    pub fn test(&self) -> &[u8] {
        &self.test
    }

    pub fn join(&mut self) {
        if let Some(handle) = self.handle.take() {
            let _ = handle.join();
        }
    }

    pub fn is_finished(&self) -> bool {
        self.handle.as_ref().is_none_or(|h| h.is_finished())
    }
}

impl<I: Io> Drop for SolutionRunner<I> {
    fn drop(&mut self) {
        self.join();
    }
}

pub(crate) fn run_single_test_interactive<I: Io>(
    tester: &Tester<I>,
    interactor: impl Fn(&[u8], Option<&[u8]>, SolutionRunner<I>) -> Result<Option<i64>, String>
        + std::panic::RefUnwindSafe,
    input: &[u8],
    expected: Option<&[u8]>,
    print_details: bool,
) -> Outcome {
    print_interacting(print_details);

    let start = Instant::now();
    let solution = tester.solution;
    let print_limit = if print_details { tester.print_limit } else { 0 };
    match std::panic::catch_unwind(|| {
        let runner = SolutionRunner {
            handle: None,
            print_limit,
            solution,
            task_dir: PathBuf::from(crate::task_directory(&tester.task_folder)),
            test: input.to_vec(),
        };
        interactor(input, expected, runner)
    }) {
        Ok(res) => match res {
            Ok(score) => {
                let duration = start.elapsed();
                if duration.as_millis() as u64 > tester.time_limit {
                    Outcome::TimeLimit {
                        duration,
                        input_exhausted: true,
                    }
                } else {
                    Outcome::OK {
                        duration,
                        input_exhausted: true,
                        score,
                    }
                }
            }
            Err(err) => Outcome::WrongAnswer {
                checker_output: err,
                input_exhausted: false,
            },
        },
        Err(err) => process_error(err),
    }
}

/// The interactor of a task that has none: what is typed in the console goes to the solution,
/// and the line `@@@` starts the solution anew.
pub(crate) fn std_interactor<I: Io>(mut runner: SolutionRunner<I>) -> Result<Option<i64>, String> {
    let (mut _sol, mut out) = runner.run_raw();
    for line in std::io::stdin().lock().split(b'\n') {
        let Ok(line) = line else { break };
        let mut line = line.trim_ascii_start().to_vec();
        if line.last() == Some(&b'\r') {
            line.pop();
        }
        if line.is_empty() {
            continue;
        }
        if runner.is_finished() {
            break;
        }
        if line.as_slice() == b"@@@" {
            (_sol, out) = runner.run_raw();
        }
        line.push(b'\n');
        if out.write_all(&line).is_err() {
            break;
        }
    }
    Ok(None)
}

/// Runs an external interactor process and connects it with the solution.
///
/// 1. `test` is written to `input_file` (the test the interactor works from).
/// 2. `command[0]` is spawned with `command[1..]` as arguments and `dir` as the
///    working directory; relative paths in `command[0]` and `input_file` are
///    resolved against `dir`.
/// 3. Everything the solution prints (`sol`) is piped line by line to the
///    interactor's stdin, and every line the interactor prints goes to the
///    solution's stdin (`out`); both directions are flushed per line, so the
///    usual request/response protocols work without extra buffering rules.
/// 4. The interactor's exit status is the verdict, as testlib does it:
///    status 0 is accepted (`Ok(None)`), anything else is reported as a
///    wrong answer with the interactor's stderr as the message. Its stderr is
///    echoed on success too, since testlib prints the "ok" comment there.
///
/// `sol` and `out` are the pair returned by [`SolutionRunner::run_raw`]; use
/// [`SolutionRunner::external`] unless you need to build the streams yourself
/// (for example to run the solution several times against one interactor).
pub fn external_interactor(
    dir: &Path,
    command: &[&str],
    input_file: &str,
    test: &[u8],
    sol: impl Read + Send + 'static,
    out: impl Write,
) -> Result<Option<i64>, String> {
    let (program, args) = command
        .split_first()
        .ok_or_else(|| "external interactor: empty command line".to_string())?;
    write_test_file(dir, input_file, test)?;
    let program_path = resolve_program(dir, program);
    let mut child = Command::new(&program_path)
        .args(args)
        .current_dir(dir)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|e| {
            format!(
                "external interactor: cannot start {}: {e}",
                program_path.display()
            )
        })?;
    let child_stdin = child.stdin.take().unwrap();
    let child_stdout = child.stdout.take().unwrap();
    let stderr_reader = collect(child.stderr.take().unwrap());
    // solution -> interactor (dropping the pipe at the end gives it EOF)
    let to_interactor = pump_solution(sol, child_stdin, |_| {});
    // interactor -> solution, on this thread
    pump_to_solution(child_stdout, out);
    // the solution has its EOF now; once it finishes, its side of the pipe is
    // dropped and the interactor sees EOF too (needed before waiting on it)
    let _ = to_interactor.join();
    let status = wait_child(&mut child);
    let stderr = stderr_reader.join().unwrap_or_default();
    verdict("interactor", status?, "", &stderr)
}

/// Writes the test to `dir/input_file` and returns the path.
fn write_test_file(dir: &Path, input_file: &str, test: &[u8]) -> Result<PathBuf, String> {
    let input_path = dir.join(input_file);
    std::fs::write(&input_path, test).map_err(|e| {
        format!(
            "external interactor: cannot write {}: {e}",
            input_path.display()
        )
    })?;
    Ok(input_path)
}

/// "./interactor" and "bin/interactor" live in the task folder; a bare name
/// like "python3" is looked up in PATH by the OS.
fn resolve_program(dir: &Path, program: &str) -> PathBuf {
    let p = Path::new(program);
    if p.components().count() > 1 && !p.is_absolute() {
        dir.join(p)
    } else {
        p.to_path_buf()
    }
}

/// Forwards the solution's output, as it is flushed, into `sink` until the solution
/// finishes or the sink is closed, then calls `finish` (e.g. to half-close a
/// socket so the other side sees EOF) and returns the sink.
fn pump_solution<W: Write + Send + 'static>(
    mut sol: impl Read + Send + 'static,
    mut sink: W,
    finish: fn(&mut W),
) -> JoinHandle<W> {
    thread::spawn(move || {
        let mut buf = [0u8; 1 << 12];
        loop {
            match sol.read(&mut buf) {
                Ok(0) | Err(_) => break,
                Ok(len) => {
                    if sink.write_all(&buf[..len]).is_err() || sink.flush().is_err() {
                        break;
                    }
                }
            }
        }
        finish(&mut sink);
        sink
    })
}

/// Forwards lines from `source` to the solution's input, then closes it.
fn pump_to_solution<R: Read>(source: R, mut out: impl Write) {
    for line in BufReader::new(source).split(b'\n') {
        let Ok(mut line) = line else { break };
        if line.last() == Some(&b'\r') {
            line.pop();
        }
        line.push(b'\n');
        if out.write_all(&line).is_err() {
            break;
        }
    }
    drop(out);
}

fn collect<R: Read + Send + 'static>(mut source: R) -> JoinHandle<String> {
    thread::spawn(move || {
        let mut buf = Vec::new();
        let _ = source.read_to_end(&mut buf);
        String::from_utf8_lossy(&buf).into_owned()
    })
}

/// Exit status 0 is accepted (stderr echoed, as testlib puts its "ok" there);
/// anything else is a wrong answer carrying the tool's output.
fn verdict(
    what: &str,
    status: std::process::ExitStatus,
    stdout: &str,
    stderr: &str,
) -> Result<Option<i64>, String> {
    let stderr = stderr.trim();
    // Some tools (Kattis's testing_tool.py among them) catch their own
    // assertion failures, print the traceback and still exit with 0.
    let crashed = stderr.contains("Traceback (most recent call last)");
    if status.success() && !crashed {
        if !stderr.is_empty() {
            println!("{what}: {stderr}");
        }
        if let Some(last) = stdout.trim().lines().last() {
            println!("{what}: {last}");
        }
        return Ok(None);
    }
    let mut msg = if crashed {
        format!("{what} failed (python traceback), {status}")
    } else {
        format!("{what} exited with {status}")
    };
    for text in [stderr, stdout.trim()] {
        if !text.is_empty() {
            // keep the tail: that is where tools print the verdict
            let tail: Vec<&str> = text.lines().rev().take(12).collect();
            msg.push_str(":\n");
            msg.push_str(&tail.into_iter().rev().collect::<Vec<_>>().join("\n"));
        }
    }
    Err(msg)
}

const BRIDGE_FILE: &str = ".tester_bridge.py";

struct RemoveOnDrop(PathBuf);

impl Drop for RemoveOnDrop {
    fn drop(&mut self) {
        let _ = std::fs::remove_file(&self.0);
    }
}

/// Python bridge used with spawning testing tools: whatever the tool writes to
/// the "solution" goes to the tester's socket and vice versa.
const BRIDGE: &str = r#"
import os, socket, sys, threading
s = socket.create_connection(("127.0.0.1", int(sys.argv[1])))
def up():
    try:
        while True:
            d = os.read(0, 65536)
            if not d:
                break
            s.sendall(d)
    except Exception:
        pass
    try:
        s.shutdown(socket.SHUT_WR)
    except Exception:
        pass
threading.Thread(target=up, daemon=True).start()
while True:
    d = s.recv(65536)
    if not d:
        break
    os.write(1, d)
"#;

/// Runs a testing tool that spawns the solution itself (Code Jam / Kattis
/// `testing_tool.py` style) and connects the spawned "solution" to the real one.
///
/// 1. `input` is written to `input_file`; the tool is started in `dir` with that
///    file as its stdin, so both `-f input.txt` tools and `< input.txt` tools
///    work.
/// 2. The `{solution}` token in `command` (appended if missing) is replaced by
///    `python3 .tester_bridge.py <port>` (`python` on Windows; the tools are
///    Python scripts, so an interpreter is at hand), a small bridge script
///    written to the task folder for the run. The bridge connects to a
///    localhost socket opened by the tester; what the tool writes to the
///    solution arrives at `out`, and what the solution prints to `sol` is sent
///    back, line by line.
/// 3. The verdict is the tool's exit status (a Python traceback on stderr also
///    counts as a failure, since some tools swallow their own assertions);
///    on success only the tool's last stdout line is echoed, since the tester
///    already prints the interaction, on failure the tails of both streams.
pub fn external_testing_tool(
    dir: &Path,
    command: &[&str],
    input_file: &str,
    test: &[u8],
    sol: impl Read + Send + 'static,
    out: impl Write,
) -> Result<Option<i64>, String> {
    let (program, args) = command
        .split_first()
        .ok_or_else(|| "testing tool: empty command line".to_string())?;
    let input_path = write_test_file(dir, input_file, test)?;
    let listener = TcpListener::bind("127.0.0.1:0")
        .map_err(|e| format!("testing tool: cannot open a local socket: {e}"))?;
    let port = listener.local_addr().unwrap().port().to_string();
    // Tools often run the program through a shell after joining the arguments
    // with spaces (Kattis does), so the bridge must be plain tokens: a script
    // file in the task folder, not inline code.
    let bridge_file = dir.join(BRIDGE_FILE);
    std::fs::write(&bridge_file, BRIDGE)
        .map_err(|e| format!("testing tool: cannot write {}: {e}", bridge_file.display()))?;
    let _cleanup = RemoveOnDrop(bridge_file);
    let python = if cfg!(windows) { "python" } else { "python3" };
    let bridge = [python, BRIDGE_FILE, port.as_str()];
    let mut argv: Vec<&str> = Vec::new();
    let mut placed = false;
    for a in args {
        if *a == "{solution}" {
            argv.extend(bridge);
            placed = true;
        } else {
            argv.push(a);
        }
    }
    if !placed {
        argv.extend(bridge);
    }
    let program_path = resolve_program(dir, program);
    let test_file = std::fs::File::open(&input_path)
        .map_err(|e| format!("testing tool: cannot reopen {}: {e}", input_path.display()))?;
    let mut child = Command::new(&program_path)
        .args(&argv)
        .current_dir(dir)
        .stdin(Stdio::from(test_file))
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|e| format!("testing tool: cannot start {}: {e}", program_path.display()))?;
    let tool_stdout = collect(child.stdout.take().unwrap());
    let tool_stderr = collect(child.stderr.take().unwrap());

    // wait for the bridge to call back, unless the tool dies first
    listener
        .set_nonblocking(true)
        .map_err(|e| format!("testing tool: socket error: {e}"))?;
    let stream: TcpStream = loop {
        match listener.accept() {
            Ok((stream, _)) => break stream,
            Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                if let Ok(Some(status)) = child.try_wait() {
                    drop(out);
                    let stdout = tool_stdout.join().unwrap_or_default();
                    let stderr = tool_stderr.join().unwrap_or_default();
                    return verdict(
                        "testing tool (before running the solution)",
                        status,
                        &stdout,
                        &stderr,
                    )
                    .and_then(|_| {
                        Err("testing tool exited without running the solution".to_string())
                    });
                }
                thread::sleep(std::time::Duration::from_millis(2));
            }
            Err(e) => return Err(format!("testing tool: accept failed: {e}")),
        }
    };
    stream
        .set_nonblocking(false)
        .map_err(|e| format!("testing tool: socket error: {e}"))?;
    let reader = stream
        .try_clone()
        .map_err(|e| format!("testing tool: socket error: {e}"))?;
    let to_tool = pump_solution(sol, stream, |s| {
        // the bridge exits on EOF, which lets tools that wait for their
        // "solution" to terminate finish
        let _ = s.shutdown(std::net::Shutdown::Write);
    });
    pump_to_solution(reader, out);
    // close the socket once the solution is done, so the bridge exits and the
    // tool (which waits for its "solution") can finish
    if let Ok(stream) = to_tool.join() {
        let _ = stream.shutdown(std::net::Shutdown::Both);
    }
    let status = wait_child(&mut child);
    let stdout = tool_stdout.join().unwrap_or_default();
    let stderr = tool_stderr.join().unwrap_or_default();
    verdict("testing tool", status?, &stdout, &stderr)
}

fn wait_child(child: &mut Child) -> Result<std::process::ExitStatus, String> {
    child
        .wait()
        .map_err(|e| format!("external interactor: wait failed: {e}"))
}

struct ReadDelegate {
    rcv: Receiver<Vec<u8>>,
    cur_buf: Vec<u8>,
    cur_at: usize,
}

impl ReadDelegate {
    fn new(rcv: Receiver<Vec<u8>>) -> Self {
        Self {
            rcv,
            cur_buf: Vec::new(),
            cur_at: 0,
        }
    }
}

impl Read for ReadDelegate {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        if self.cur_at == self.cur_buf.len() {
            self.cur_buf = match self.rcv.recv() {
                Ok(v) => v,
                Err(_) => return Ok(0),
            };
            self.cur_at = 0;
        }
        let to_read = std::cmp::min(buf.len(), self.cur_buf.len() - self.cur_at);
        buf[..to_read].copy_from_slice(&self.cur_buf[self.cur_at..self.cur_at + to_read]);
        self.cur_at += to_read;
        Ok(to_read)
    }
}

struct WriteDelegate {
    snd: Sender<Vec<u8>>,
    prefix: &'static str,
    need_show: bool,
    remaining_show: usize,
}

impl WriteDelegate {
    fn new(snd: Sender<Vec<u8>>, prefix: &'static str, print_limit: usize) -> Self {
        Self {
            snd,
            prefix,
            need_show: true,
            remaining_show: print_limit,
        }
    }
}

impl Write for WriteDelegate {
    fn write(&mut self, buf: &[u8]) -> std::io::Result<usize> {
        if self.remaining_show != 0 {
            for c in buf {
                if self.need_show {
                    print!("{}", self.prefix);
                    self.need_show = false;
                }
                if *c == b'\n' {
                    self.need_show = true;
                }
                print!("{}", *c as char);
                self.remaining_show -= 1;
                if self.remaining_show == 0 {
                    println!("...");
                    break;
                }
            }
        }
        // the other side may be gone: a solution that finished reads nothing more
        if self.snd.send(buf.to_vec()).is_err() {
            return Err(std::io::ErrorKind::BrokenPipe.into());
        }
        Ok(buf.len())
    }

    fn flush(&mut self) -> std::io::Result<()> {
        Ok(())
    }
}

#[cfg(all(test, unix))]
mod tests {
    use super::*;

    /// The least there can be of an input and an output: the tests need no more.
    struct Input(Box<dyn Read + Send>);
    struct Output(Box<dyn Write>);
    struct TestIo;

    impl Io for TestIo {
        type Input<'a> = Input;
        type Output<'a> = Output;

        fn input_from_slice(data: &[u8]) -> Input {
            Input(Box::new(std::io::Cursor::new(data.to_vec())))
        }

        fn input_from_read(read: Box<dyn Read + Send>) -> Input {
            Input(read)
        }

        fn output_to_vec(_buf: &mut Vec<u8>) -> Output {
            unreachable!()
        }

        fn output_to_write(write: Box<dyn Write>) -> Output {
            Output(write)
        }

        fn flush(_output: &mut Output) {}
    }

    impl Input {
        /// The next number: digits up to the end of the line.
        fn read(&mut self) -> i64 {
            let mut number = String::new();
            let mut c = [0u8];
            while self.0.read(&mut c).unwrap() == 1 && c[0] != b'\n' {
                number.push(c[0] as char);
            }
            number.trim().parse().unwrap()
        }
    }

    impl Output {
        fn print_line(&mut self, line: String) {
            let _ = self.0.write_all(format!("{line}\n").as_bytes());
        }
    }

    /// Reads `n` from the interactor and answers `2n`.
    fn doubler(mut input: Input, mut out: Output) -> bool {
        let n = input.read();
        out.print_line((2 * n).to_string());
        true
    }

    /// Answers `n + 1` instead.
    fn off_by_one(mut input: Input, mut out: Output) -> bool {
        let n = input.read();
        out.print_line((n + 1).to_string());
        true
    }

    /// A shell interactor: reads `n` from the test file given as `$1`, sends it
    /// to the solution, and accepts exactly `2n` back.
    const TEST: &[u8] = b"21\n";

    const INTERACTOR: &str = r#"read n < "$1"; echo "$n"; read ans; if [ "$ans" = "$((n * 2))" ]; then echo "ok $ans" >&2; exit 0; fi; echo "wrong answer: expected $((n * 2)), got $ans" >&2; exit 1"#;

    fn runner(solution: Solution<TestIo>, name: &str, test: &[u8]) -> SolutionRunner<TestIo> {
        // one directory per test: they run in parallel and all write input.txt
        let dir =
            std::env::temp_dir().join(format!("tester_external_{}_{name}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        SolutionRunner {
            handle: None,
            print_limit: 0,
            solution,
            task_dir: dir,
            test: test.to_vec(),
        }
    }

    #[test]
    fn external_interactor_accepts_correct_solution() {
        let mut runner = runner(doubler, "external_interactor_accepts_correct_solution", TEST);
        let res = runner.external(
            &["sh", "-c", INTERACTOR, "sh", "input.txt"],
            "input.txt");
        assert_eq!(res, Ok(None));
        assert_eq!(
            std::fs::read_to_string(runner.task_dir().join("input.txt")).unwrap(),
            "21\n"
        );
    }

    #[test]
    fn external_interactor_reports_wrong_answer() {
        let mut runner = runner(off_by_one, "external_interactor_reports_wrong_answer", TEST);
        let res = runner.external(
            &["sh", "-c", INTERACTOR, "sh", "input.txt"],
            "input.txt");
        let err = res.unwrap_err();
        assert!(err.contains("expected 42, got 22"), "{err}");
    }

    /// A Kattis/Code Jam style tool: spawns the program given on its command
    /// line, reads the test from `-f file`, and judges the dialogue itself.
    const TOOL: &str = r#"
import subprocess, sys
args = sys.argv[1:]
with open(args[1]) as f:
    n = int(f.read().split()[0])
p = subprocess.Popen(args[2:], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
p.stdin.write(f"{n}\n"); p.stdin.flush()
ans = p.stdout.readline().strip()
p.stdin.close(); p.wait()
if ans == str(2 * n):
    print("accepted"); sys.exit(0)
print(f"wrong answer: expected {2 * n}, got {ans}"); sys.exit(1)
"#;

    fn tool_cmd<'a>(tool_file: &'a str) -> Vec<&'a str> {
        vec!["python3", tool_file, "-f", "input.txt", "{solution}"]
    }

    fn write_tool(runner: &SolutionRunner<TestIo>) -> String {
        let path = runner.task_dir().join("mock_tool.py");
        std::fs::write(&path, TOOL).unwrap();
        path.to_string_lossy().into_owned()
    }

    #[test]
    fn external_tool_accepts_correct_solution() {
        let mut runner = runner(doubler, "external_tool_accepts_correct_solution", TEST);
        let tool = write_tool(&runner);
        let res = runner.external_tool(&tool_cmd(&tool), "input.txt");
        assert_eq!(res, Ok(None));
    }

    #[test]
    fn external_tool_reports_wrong_answer() {
        let mut runner = runner(off_by_one, "external_tool_reports_wrong_answer", TEST);
        let tool = write_tool(&runner);
        let err = runner
            .external_tool(&tool_cmd(&tool), "input.txt")
            .unwrap_err();
        assert!(err.contains("expected 42, got 22"), "{err}");
    }

    #[test]
    fn external_tool_reports_tool_that_never_starts_the_solution() {
        let mut runner = runner(doubler, "external_tool_reports_tool_that_never_starts_the_solution", TEST);
        let path = runner.task_dir().join("broken_tool.py");
        std::fs::write(
            &path,
            "import sys\nprint('ERROR: bad input')\nsys.exit(1)\n",
        )
        .unwrap();
        let tool = path.to_string_lossy().into_owned();
        let err = runner
            .external_tool(&["python3", &tool, "{solution}"], "input.txt")
            .unwrap_err();
        assert!(err.contains("bad input"), "{err}");
    }

    /// Dragon Balls (open.kattis.com/problems/dragonballs): the tool sends the
    /// number of balls, answers each guess with the squared distance to the
    /// closest remaining ball, and expects the solution to exit once all are found.
    fn dragon_balls_cheater(mut input: Input, mut out: Output) -> bool {
        let n = input.read() as usize;
        let balls = [(10, 20), (100023, 43)];
        for &(x, y) in balls.iter().take(n) {
            out.print_line(format!("{x} {y}"));
            let _d = input.read();
        }
        true
    }

    fn dragon_balls_quitter(mut input: Input, _out: Output) -> bool {
        let _n = input.read();
        true
    }

    /// Runs only when `TESTER_KATTIS_DRAGONBALLS` points at the problem's `testing_tool.py`.
    #[test]
    fn kattis_dragon_balls_tool_end_to_end() {
        let Ok(tool) = std::env::var("TESTER_KATTIS_DRAGONBALLS") else {
            return;
        };
        let cmd = ["python3", tool.as_str(), "-f", "balls.txt", "{solution}"];
        let mut ok = runner(dragon_balls_cheater, "dragonballs_ok", b"2\n10 20\n100023 43\n");
        assert_eq!(ok.external_tool(&cmd, "balls.txt"), Ok(None));
        let mut quit = runner(dragon_balls_quitter, "dragonballs_quit", b"2\n10 20\n100023 43\n");
        let err = quit
            .external_tool(&cmd, "balls.txt")
            .unwrap_err();
        assert!(
            err.contains("closed output pipe") || err.contains("points remaining"),
            "{err}"
        );
    }

    #[test]
    fn external_interactor_reports_missing_program() {
        let mut runner = runner(doubler, "external_interactor_reports_missing_program", b"1\n");
        let err = runner
            .external(
                &["./no_such_interactor", "input.txt"],
                "input.txt")
            .unwrap_err();
        assert!(err.contains("cannot start"), "{err}");
    }
}
