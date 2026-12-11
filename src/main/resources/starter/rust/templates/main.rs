use algo_lib::io::input::Input;
use algo_lib::io::output::Output;
use algo_lib::misc::test_type::TaskType;
$SOLVE

/// Built here the solution reads its test from the standard input and prints to the standard
/// output, whatever the task says of files: that is where the tester gives it a test. A test that
/// was not read to the end is a failed one. None of this is in the submission.
#[cfg(feature = "local")]
fn main() {
    let input = Input::new(Box::new(std::io::stdin()));
    let output = Output::new(Box::new(std::io::stdout()));
    if !run(input, output) {
        eprintln!("\x1B[31mThe input was not read to the end\x1B[0m");
        std::process::exit(1);
    }
}

#[cfg(not(feature = "local"))]
fn main() {
$INPUT
$OUTPUT
    run(input, output);
}
