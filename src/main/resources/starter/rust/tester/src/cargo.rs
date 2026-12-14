//! Building with cargo, and learning from cargo itself where the executables it built are: that
//! depends on the profile, the target and the target directory, none of which is guessed here.

use crate::json::Json;
use crate::print::say;
use std::collections::HashMap;
use crate::process::Process;
use std::ffi::{OsStr, OsString};
use std::io::{BufRead, BufReader};
use std::path::{Path, PathBuf};

/// Runs `cargo build` with the arguments in the root of the workspace. What cargo says to you, its
/// progress and the errors of the compiler, goes to the console as always; what it says to tools
/// is read here. Returns the executables of that kind ("bin" or "example") by the name of their
/// target, or nothing if the build failed.
pub fn build(root: &Path, arguments: &[OsString], kind: &str) -> Option<HashMap<String, PathBuf>> {
    build_saying(root, arguments, kind, true).ok()
}

/// The programs of a task for a run of it, `program` being the one of its solution.
///
/// An IDE that has built them already, and shown that build in a window of its own, names them in
/// CHELPER_PROGRAMS, `<name>=<file>` separated by commas: if the solution is among them and each of
/// them is there, they are run as they are and nothing is built here. Every build of a task has
/// something to do, its build script writes the submission anew, so that is a build saved.
///
/// An IDE that only says that it has built, with CHELPER_BUILT, or names programs that cannot be
/// taken, has the task built here without a word: what cargo would say was said in that window.
/// If it cannot be built so, the build is done again in the open.
pub fn build_for_run(root: &Path, arguments: &[OsString], program: &str) -> Option<HashMap<String, PathBuf>> {
    if let Some(programs) = built_by_the_ide(program) {
        return Some(programs);
    }
    // (a variable that is there and empty is one that is not there)
    if std::env::var_os("CHELPER_BUILT").is_some_and(|built| !built.is_empty()) {
        match build_saying(root, arguments, "bin", false) {
            Ok(built) => {
                // why this run took the time of a build more
                say("(the task was built once more: the programs the IDE built were not named, or are not there)");
                return Some(built);
            }
            // cargo is not there, or was stopped with the tester: the same is true the next time
            Err(false) => return None,
            Err(true) => {}
        }
    }
    build(root, arguments, "bin")
}

fn built_by_the_ide(program: &str) -> Option<HashMap<String, PathBuf>> {
    let named = std::env::var("CHELPER_PROGRAMS").ok().filter(|named| !named.is_empty())?;
    let mut programs = HashMap::new();
    for one in named.split(',').filter(|one| !one.is_empty()) {
        let (name, file) = one.split_once('=')?;
        let file = PathBuf::from(file);
        if !file.is_file() {
            return None;
        }
        programs.insert(name.to_string(), file);
    }
    programs.contains_key(program).then_some(programs)
}

/// The error is whether cargo was started and ended by itself, with a build that failed.
fn build_saying(root: &Path, arguments: &[OsString], kind: &str, aloud: bool) -> Result<HashMap<String, PathBuf>, bool> {
    let cargo = std::env::var_os("CARGO").unwrap_or_else(|| OsString::from("cargo"));
    let mut all: Vec<&OsStr> = vec![OsStr::new("build")];
    all.extend(arguments.iter().map(|argument| argument.as_os_str()));
    if aloud {
        all.push(OsStr::new("--message-format=json-render-diagnostics"));
    } else {
        // nothing of what cargo says is shown: not its own errors either, which the build in the open repeats
        all.push(OsStr::new("--message-format=json"));
        all.push(OsStr::new("--quiet"));
    }
    // started as every program of the tester is: a tester that is stopped stops it too
    let mut child = Process::start_cargo(root, Path::new(&cargo), &all, aloud);
    if let Some(error) = &child.not_started {
        eprintln!("cargo could not be started: {error}");
        return Err(false);
    }
    let mut executables = HashMap::new();
    let messages = BufReader::new(child.take_output().expect("the output of cargo is a pipe"));
    for line in messages.split(b'\n').map_while(Result::ok) {
        let line = String::from_utf8_lossy(&line);
        let Some(message) = Json::parse(&line) else {
            // not a message for tools: for you, then
            if aloud {
                say(line.trim_end());
            }
            continue;
        };
        if message.get("reason").and_then(Json::as_str) != Some("compiler-artifact") {
            continue;
        }
        let Some(target) = message.get("target") else {
            continue;
        };
        let of_kind = target.get("kind").is_some_and(|kinds| kinds.as_array().iter().any(|k| k.as_str() == Some(kind)));
        let name = target.get("name").and_then(Json::as_str);
        let executable = message.get("executable").and_then(Json::as_str);
        if let (true, Some(name), Some(executable)) = (of_kind, name, executable) {
            executables.insert(name.to_string(), PathBuf::from(executable));
        }
    }
    child.wait_for(None);
    if child.exit_code == 0 && child.description.is_empty() {
        Ok(executables)
    } else {
        // ended by itself, with an exit code: a build that failed. Ended by a signal: it was stopped
        Err(child.description.starts_with("exit code"))
    }
}
