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
///
/// An IDE that has built the same already, and shown that build in a window of its own, says so with
/// CHELPER_BUILT: cargo finds nothing to do then, and what it would say once more, the warnings among
/// it, is left out. Should there be something to build after all, it is built without a word if it
/// can be; if it cannot, the build is done again in the open.
pub fn build(root: &Path, arguments: &[OsString], kind: &str) -> Option<HashMap<String, PathBuf>> {
    if std::env::var_os("CHELPER_BUILT").is_some() {
        match build_saying(root, arguments, kind, false) {
            Ok(built) => return Some(built),
            // cargo itself is not there: it is not there the next time either
            Err(false) => return None,
            Err(true) => {}
        }
    }
    build_saying(root, arguments, kind, true).ok()
}

/// The programs an IDE has built and names in CHELPER_PROGRAMS, `<name>=<file>` separated by commas,
/// if it names any and each of them is there: nothing is built here then.
pub fn built_by_the_ide() -> Option<HashMap<String, PathBuf>> {
    let named = std::env::var("CHELPER_PROGRAMS").ok()?;
    let mut programs = HashMap::new();
    for one in named.split(',').filter(|one| !one.is_empty()) {
        let (name, file) = one.split_once('=')?;
        let file = PathBuf::from(file);
        if !file.is_file() {
            return None;
        }
        programs.insert(name.to_string(), file);
    }
    (!programs.is_empty()).then_some(programs)
}

/// The error is whether cargo was started.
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
        Err(true)
    }
}
