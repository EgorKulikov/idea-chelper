//! Where things are: the root of the cargo workspace and what its chelper.properties says.

use std::collections::HashMap;
use std::path::{Path, PathBuf};

pub struct Settings {
    /// The root of the workspace.
    pub root: PathBuf,
    /// Where the tasks are, each a package in a directory of its own.
    pub tasks: PathBuf,
    /// Where the tasks kept as tests of the library are, if the project keeps any.
    pub kept_tests: Option<PathBuf>,
    pub input_extension: String,
    pub answer_extension: String,
}

impl Settings {
    pub fn read() -> Settings {
        let root = workspace_root();
        let properties = read_properties(&root.join("chelper.properties"));
        let value = |key: &str, default: &str| match properties.get(key) {
            Some(value) if !value.is_empty() => value.clone(),
            _ => default.to_string(),
        };
        let kept = value("testDirectory", "");
        let kept_tests = (!kept.is_empty() && value("enableUnitTests", "false") == "true").then(|| root.join(kept));
        Settings {
            tasks: root.join(value("defaultDirectory", "tasks")),
            kept_tests,
            input_extension: value("inputExtension", ".in"),
            answer_extension: value("answerExtension", ".ans"),
            root,
        }
    }
}

/// The directory the tester is started in or the nearest one above it whose Cargo.toml is that of
/// a workspace.
fn workspace_root() -> PathBuf {
    let current = std::env::current_dir().unwrap_or_else(|_| PathBuf::from("."));
    let mut directory = current.as_path();
    loop {
        let manifest = std::fs::read_to_string(directory.join("Cargo.toml")).unwrap_or_default();
        if manifest.lines().any(|line| line.trim() == "[workspace]") {
            return directory.to_path_buf();
        }
        match directory.parent() {
            Some(parent) => directory = parent,
            None => return current,
        }
    }
}

/// What a .properties file says, as far as the IDE writes one.
fn read_properties(path: &Path) -> HashMap<String, String> {
    let mut result = HashMap::new();
    let text = std::fs::read_to_string(path).unwrap_or_default();
    for line in text.lines() {
        let line = line.trim();
        if line.is_empty() || line.starts_with(['#', '!']) {
            continue;
        }
        let Some(at) = line.find(['=', ':']) else {
            continue;
        };
        // the file escapes a few characters with a backslash
        let mut value = String::new();
        let mut characters = line[at + 1..].trim().chars();
        while let Some(c) = characters.next() {
            value.push(if c == '\\' { characters.next().unwrap_or(c) } else { c });
        }
        result.insert(line[..at].trim().to_string(), value);
    }
    result
}
