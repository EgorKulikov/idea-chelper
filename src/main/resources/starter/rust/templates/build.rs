fn main() {
    // writes the submission, the solution with what it uses of the library put in, to main/src/main.rs
    rust_competitive_helper_util::build::build_new(true);
    // Every task writes that one file, and cargo does not run this again for a task nothing of
    // which has changed: built after another task, this one would leave the other's submission
    // there. With the file itself among what is looked at, the task that is built is the one whose
    // submission it holds.
    println!("cargo:rerun-if-changed=../../main/src/main.rs");
    // Submit and Copy Source name a file of their own, CHELPER_SUBMISSION, and read that one: the
    // file above may be another task's by the time it is read, if that task was built meanwhile.
    // The name is new every time, so asking for a submission always runs this.
    println!("cargo:rerun-if-env-changed=CHELPER_SUBMISSION");
    if let Some(own) = std::env::var_os("CHELPER_SUBMISSION").filter(|own| !own.is_empty()) {
        // a task is two levels below the root of the project, which a relative name is from;
        // joining an absolute one gives that name itself
        let task = std::env::var_os("CARGO_MANIFEST_DIR").expect("cargo names the directory of the task");
        let root = std::path::Path::new(&task).join("..").join("..");
        let written = root.join("main").join("src").join("main.rs");
        let own = root.join(own);
        let copied = match own.parent() {
            Some(directory) => std::fs::create_dir_all(directory),
            None => Ok(()),
        }
        .and_then(|_| std::fs::copy(&written, &own));
        if let Err(error) = copied {
            // a submission that is not where it was asked for must not pass for one that is
            eprintln!(
                "could not copy the submission {} to {} (CHELPER_SUBMISSION): {}",
                written.display(),
                own.display(),
                error
            );
            std::process::exit(1);
        }
    }
}
