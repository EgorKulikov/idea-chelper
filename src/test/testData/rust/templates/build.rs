fn main() {
    rust_competitive_helper_util::build::build_new(true);
    // The parts a task may have are the files of templates/parts: a part is used if the task has a
    // file of that name in src/. main.rs refers to them as #[cfg(checker)], #[cfg(stress)] and so on.
    println!("cargo:rerun-if-changed=../../templates/parts");
    if let Ok(parts) = std::fs::read_dir("../../templates/parts") {
        for part in parts.flatten() {
            let path = part.path();
            if path.extension().and_then(|e| e.to_str()) != Some("rs") {
                continue;
            }
            let Some(name) = path.file_stem().and_then(|s| s.to_str()) else {
                continue;
            };
            // a part is a condition of the build by its name: one that is no identifier, or that the
            // compiler sets itself, cannot be one
            let identifier = name.chars().all(|c| c.is_ascii_alphanumeric() || c == '_')
                && !name.starts_with(|c: char| c.is_ascii_digit());
            let taken = [
                "test", "doc", "doctest", "miri", "unix", "windows", "feature", "panic", "proc_macro",
                "debug_assertions", "overflow_checks", "ub_checks", "sanitize", "relocation_model",
            ];
            if !identifier || taken.contains(&name) || name.starts_with("target_") {
                println!("cargo:warning=templates/parts/{name}.rs cannot be a part: rename it");
                continue;
            }
            println!("cargo:rustc-check-cfg=cfg({name})");
            if std::path::Path::new(&format!("src/{name}.rs")).exists() {
                println!("cargo:rustc-cfg={name}");
            }
        }
    }
}
