#![allow(unused_variables)]
#![allow(unused_mut)]
#![allow(unused_imports)]

use algo_lib::io::input::Input;
use algo_lib::io::output::Output;
use crate::TaskIo;
use tester::interactive::SolutionRunner;

/// The interactor of the task: `input` is the test, `expected` the answer stored with it if there
/// is one. `runner.run()` starts the solution (it can be called again to start it anew) and gives
/// what the solution prints, to read, and what it reads, to print to and flush. `Ok(None)` accepts,
/// `Err(message)` is a wrong answer.
pub(crate) fn interact(
    mut input: Input,
    expected: Option<Input>,
    mut runner: SolutionRunner<TaskIo>,
) -> Result<Option<i64>, String> {
    // Setters' interactor talking over its stdin/stdout (testlib style; reads the test from the given file):
    // return runner.external(&["python3", "interactor.py", "input.txt"], "input.txt");
    // Setters' testing tool that starts the solution itself (Kattis/Code Jam `testing_tool.py`):
    // return runner.external_tool(&["python3", "testing_tool.py", "-f", "input.txt", "{solution}"], "input.txt");
    let (mut sol, mut out): (Input, Output) = runner.run();
    Ok(None)
}
