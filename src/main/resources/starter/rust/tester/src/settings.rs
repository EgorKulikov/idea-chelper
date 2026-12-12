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
    /// How much memory a solution may use here, in megabytes: one that uses more is stopped. It is
    /// no limit of a task: it keeps a solution that goes wrong from taking all the memory there is.
    /// 0 is no limit.
    pub memory_limit: u64,
}

/// 16 GB, where chelper.properties has no `memoryLimit`.
pub const DEFAULT_MEMORY_LIMIT: u64 = 16384;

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
            memory_limit: memory_limit(&value("memoryLimit", "")),
            root,
        }
    }
}

/// `memoryLimit` as it is written, by the one rule every reader of chelper.properties has: with the
/// ASCII white space around it gone it is one to eight ASCII digits, and anything else (no value,
/// a sign, a separator between the digits, more digits) is the default.
fn memory_limit(written: &str) -> u64 {
    let digits = written.trim_matches([' ', '\t', '\n', '\r', '\u{b}', '\u{c}']);
    if (1..=8).contains(&digits.len()) && digits.bytes().all(|digit| digit.is_ascii_digit()) {
        digits.parse().unwrap_or(DEFAULT_MEMORY_LIMIT)
    } else {
        DEFAULT_MEMORY_LIMIT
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

/// What a .properties file says, as far as the IDE writes one: `key=value` lines, the value written
/// the way Java writes it, see `unescaped`.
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
        result.insert(line[..at].trim().to_string(), unescaped(line[at + 1..].trim()));
    }
    result
}

/// A value of a .properties file as it is meant. Java writes every character that is not an ASCII
/// one as `\uXXXX`, a UTF-16 unit (a character outside the basic plane is two of them), the tab,
/// the line ends and the form feed as `\t`, `\n`, `\r`, `\f`, and puts a backslash before a few
/// others (`\\`, `\:`, `\=`, `\#`, `\!`, a leading space), which stand for themselves. A
/// backslash that ends the value is dropped.
fn unescaped(written: &str) -> String {
    let mut units: Vec<u16> = Vec::new();
    let mut characters = written.chars();
    while let Some(c) = characters.next() {
        let c = match c {
            '\\' => match characters.next() {
                None => break,
                Some('t') => '\t',
                Some('n') => '\n',
                Some('r') => '\r',
                Some('f') => '\u{c}',
                Some('u') => {
                    let digits: String = characters.clone().take(4).collect();
                    match u16::from_str_radix(&digits, 16) {
                        Ok(unit) if digits.len() == 4 && digits.bytes().all(|digit| digit.is_ascii_hexdigit()) => {
                            characters.nth(3);
                            units.push(unit);
                            continue;
                        }
                        // not the four digits of a unit: a `u`, as any other character would be
                        _ => 'u',
                    }
                }
                Some(other) => other,
            },
            c => c,
        };
        units.extend_from_slice(c.encode_utf16(&mut [0; 2]));
    }
    String::from_utf16_lossy(&units)
}
