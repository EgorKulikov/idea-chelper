// The short pieces the templates are filled with. Each starts at its "//=== name" line and runs to the
// next one; blank lines at its end are dropped. A file of that name next to this one (single.rs,
// main/stdin.rs) is used instead of the piece if it is there.
//
// single, multi_number, multi_eof: $INVOKE, by how the tests of the task are read
// classic, interactive: $INTERACTIVE
// main/stdin, main/file_in, main/regex: $INPUT, by where the input of the task comes from
// main/stdout, main/file_out: $OUTPUT
//
// $INPUT and $OUTPUT are what the solution does on the judge. Built here, where the feature `local`
// of the task is on, it uses the standard streams as every other task does, which is where the
// tester gives it a test: see main.rs.

//=== single
Single

//=== multi_number
MultiNumber

//=== multi_eof
MultiEof

//=== classic
Classic

//=== interactive
Interactive

//=== main/stdin
    let input = algo_lib::io::input::Input::new(Box::new(std::io::stdin()));

//=== main/stdout
    let output = algo_lib::io::output::Output::new(Box::new(std::io::stdout()));

//=== main/file_in
    let in_file = std::fs::File::open("$IN_FILE").unwrap();
    let input = algo_lib::io::input::Input::new(Box::new(in_file));

//=== main/file_out
    let out_file = std::fs::File::create("$OUT_FILE").unwrap();
    let output = algo_lib::io::output::Output::new(Box::new(out_file));

//=== main/regex
    let paths = std::fs::read_dir(".").unwrap();
    let mut result = None;
    let mut last_accessed = None;
    let re = regex::Regex::new("$PATTERN").unwrap();
    for path in paths {
        let path = path.unwrap();
        let cur_accessed = path.metadata().unwrap().accessed().unwrap();
        let path = path.path();
        let cur_name = path.file_name().unwrap().to_str().unwrap();
        if re.is_match(cur_name) {
            if last_accessed.is_none() || cur_accessed > last_accessed.unwrap() {
                result = Some(cur_name.to_string());
                last_accessed = Some(cur_accessed);
            }
        }
    }
    let in_file = std::fs::File::open(result.unwrap()).unwrap();
    let input = algo_lib::io::input::Input::new(Box::new(in_file));
