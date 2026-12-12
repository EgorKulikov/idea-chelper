//! The tasks that are kept as tests of the library, see tester/src/main.rs: `cargo test` runs them
//! with this, the same way `cargo run --package tester -- tests` does.

use std::path::Path;
use std::process::{Command, Stdio};

#[test]
fn kept_tasks() {
    // the tester is a package of the workspace, and is started in its root
    let root = Path::new(env!("CARGO_MANIFEST_DIR"))
        .ancestors()
        .find(|directory| {
            let manifest = std::fs::read_to_string(directory.join("Cargo.toml")).unwrap_or_default();
            manifest.lines().any(|line| line.trim() == "[workspace]")
        })
        .expect("the crate is in no cargo workspace");
    // Where the kept tasks are is what chelper.properties of the project says, and the tester reads
    // it: this only looks whether the project keeps tasks as tests at all, since the tester ends with
    // an error for a project that does not.
    let settings = std::fs::read_to_string(root.join("chelper.properties")).unwrap_or_default();
    let says = |key: &str, wanted: &dyn Fn(&str) -> bool| {
        settings.lines().any(|line| {
            let mut sides = line.splitn(2, ['=', ':']);
            sides.next().is_some_and(|name| name.trim() == key) && sides.next().is_some_and(|value| wanted(value.trim()))
        })
    };
    let keeps = says("enableUnitTests", &|value| value == "true") && says("testDirectory", &|value| !value.is_empty());
    if !keeps {
        return;
    }
    let status = Command::new(std::env::var_os("CARGO").unwrap_or_else(|| "cargo".into()))
        .args(["run", "--quiet", "--package", "tester", "--", "tests"])
        .current_dir(root)
        .stdin(Stdio::null())
        .status()
        .expect("cargo could not be started");
    assert!(status.success(), "some of the tasks kept as tests failed, see above");
}
