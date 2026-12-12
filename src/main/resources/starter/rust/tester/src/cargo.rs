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
    let cargo = std::env::var_os("CARGO").unwrap_or_else(|| OsString::from("cargo"));
    let mut all: Vec<&OsStr> = vec![OsStr::new("build")];
    all.extend(arguments.iter().map(|argument| argument.as_os_str()));
    all.push(OsStr::new("--message-format=json-render-diagnostics"));
    // started as every program of the tester is: a tester that is stopped stops it too
    let mut child = Process::start_cargo(root, Path::new(&cargo), &all);
    if let Some(error) = &child.not_started {
        eprintln!("cargo could not be started: {error}");
        return None;
    }
    let mut executables = HashMap::new();
    let messages = BufReader::new(child.take_output().expect("the output of cargo is a pipe"));
    for line in messages.split(b'\n').map_while(Result::ok) {
        let line = String::from_utf8_lossy(&line);
        let Some(message) = Json::parse(&line) else {
            // not a message for tools: for you, then
            say(line.trim_end());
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
    (child.exit_code == 0 && child.description.is_empty()).then_some(executables)
}
