//! What the tester prints: the colours, the lines for you and the TeamCity service messages for the IDE.

use std::io::Write;
use std::sync::Mutex;

pub const BLUE: &str = "\x1B[36m";
pub const RED: &str = "\x1B[31m";
pub const GREEN: &str = "\x1B[32m";
pub const DEF: &str = "\x1B[0m";
pub const LINE: &str = "=====================================================";

/// At most this much of an input, an answer or an output is printed.
pub const PRINT_LIMIT: usize = 2000;

/// What is printed while it is kept instead of shown: see `keep`.
static KEPT: Mutex<Option<String>> = Mutex::new(None);

/// Prints a line. Everything the tester says goes through here, so that lines of different
/// threads do not mix and a line is seen as soon as it is printed.
pub fn say(text: impl AsRef<str>) {
    let mut kept = KEPT.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    match kept.as_mut() {
        Some(kept) => {
            kept.push_str(text.as_ref());
            kept.push('\n');
        }
        None => {
            // a console that is gone is no reason to stop
            let mut out = std::io::stdout().lock();
            let _ = writeln!(out, "{}", text.as_ref());
            let _ = out.flush();
        }
    }
}

/// From now on what is printed is kept, until `kept` takes it.
pub fn keep() {
    *KEPT.lock().unwrap_or_else(|poisoned| poisoned.into_inner()) = Some(String::new());
}

/// What was printed since `keep`; printing is shown again.
pub fn kept() -> String {
    KEPT.lock().unwrap_or_else(|poisoned| poisoned.into_inner()).take().unwrap_or_default()
}

/// Whether the run is driven by an IDE: tests are then also reported as TeamCity service messages.
pub fn ide() -> bool {
    std::env::var_os("CHELPER_TEAMCITY").is_some()
}

/// Prints a TeamCity service message; does nothing outside the IDE.
pub fn ide_message(message: &str, attributes: &[(&str, &str)]) {
    if !ide() {
        return;
    }
    let mut line = format!("##teamcity[{message}");
    for (key, value) in attributes {
        line.push_str(&format!(" {key}='"));
        for c in value.chars() {
            match c {
                '|' => line.push_str("||"),
                '\'' => line.push_str("|'"),
                '\n' => line.push_str("|n"),
                '\r' => line.push_str("|r"),
                '[' => line.push_str("|["),
                ']' => line.push_str("|]"),
                _ => line.push(c),
            }
        }
        line.push('\'');
    }
    line.push(']');
    say(line);
}

/// The names of an environment variable that holds a comma separated list of them.
pub fn names_from(variable: &str) -> Vec<String> {
    std::env::var(variable)
        .unwrap_or_default()
        .split(',')
        .map(|name| name.trim().to_string())
        .filter(|name| !name.is_empty())
        .collect()
}

/// A text no longer than is printed: its first `PRINT_LIMIT` characters, counted as characters and
/// not as bytes, and "..." if that is not all of it.
pub fn trimmed(text: &str) -> String {
    match text.char_indices().nth(PRINT_LIMIT) {
        Some((end, _)) => format!("{}...", &text[..end]),
        None => text.to_string(),
    }
}

/// The start of a text, without the line ends at its end.
pub fn first_lines(text: &str) -> String {
    trimmed(text).trim_end_matches(['\n', '\r']).to_string()
}

pub fn seconds(milliseconds: u64) -> String {
    format!("{:.3}", milliseconds as f64 / 1000.0)
}
