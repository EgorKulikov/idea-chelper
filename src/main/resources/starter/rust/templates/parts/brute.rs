// A solution of $TASK that is slow and right: it reads a test and prints its answer. Stress Test
// compares the solution with it on the tests $TASK_stress.rs prints.
#![allow(unused_variables, unused_mut)]

use algo_lib::io::input::Input;
use algo_lib::io::output::Output;

fn main() {
    let mut input = Input::new(Box::new(std::io::stdin()));
    let mut out = Output::new(Box::new(std::io::stdout()));

    out.flush();
}
