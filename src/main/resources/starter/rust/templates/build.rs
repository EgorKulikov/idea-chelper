fn main() {
    // writes the submission, the solution with what it uses of the library put in, to main/src/main.rs
    rust_competitive_helper_util::build::build_new(true);
    // Every task writes that one file, and cargo does not run this again for a task nothing of
    // which has changed: built after another task, this one would leave the other's submission
    // there. With the file itself among what is looked at, the task that is built is the one whose
    // submission it holds.
    println!("cargo:rerun-if-changed=../../main/src/main.rs");
}
