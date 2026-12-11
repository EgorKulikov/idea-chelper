//! The tasks that are kept as tests of the library, see tester/src/main.rs: `cargo test` runs them
//! with this, the same way `cargo run --package tester -- tests` does.

use std::path::Path;
use std::process::{Command, Stdio};

#[test]
fn kept_tasks() {
    // a kept task is a directory next to this file with a task.json
    let tests = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests");
    let kept = std::fs::read_dir(&tests)
        .map(|entries| entries.flatten().any(|entry| entry.path().join("task.json").is_file()))
        .unwrap_or(false);
    if !kept {
        return;
    }
    // the tester is a package of the workspace, and is started in its root
    let root = Path::new(env!("CARGO_MANIFEST_DIR"))
        .ancestors()
        .find(|directory| {
            let manifest = std::fs::read_to_string(directory.join("Cargo.toml")).unwrap_or_default();
            manifest.lines().any(|line| line.trim() == "[workspace]")
        })
        .expect("the crate is in no cargo workspace");
    let status = Command::new(std::env::var_os("CARGO").unwrap_or_else(|| "cargo".into()))
        .args(["run", "--quiet", "--package", "tester", "--", "tests"])
        .current_dir(root)
        .stdin(Stdio::null())
        .status()
        .expect("cargo could not be started");
    assert!(status.success(), "some of the tasks kept as tests failed, see above");
}
