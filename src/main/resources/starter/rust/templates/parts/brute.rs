// A solution of $TASK that is slow and right: it reads a test and prints its answer. Stress Test
// compares the solution with it on the tests $TASK_stress.rs prints.
#![allow(unused_variables, unused_mut)]

use algo_lib::io::input::Input;
use algo_lib::io::output::Output;

fn solve(mut input: Input, mut out: Output) {

    out.flush();
}

fn main() {
    // A stress run starts this once and asks it for one test after another, see tester/src/serve.rs:
    // a line of the input names the files of a test. Without the text CHELPER_SERVE in this file
    // it is started for every test instead.
    if std::env::var_os("CHELPER_SERVE").is_some() {
        for line in std::io::stdin().lines() {
            let line = line.unwrap();
            let (test, file) = line.split_once('\t').unwrap();
            let test = std::fs::File::open(test).unwrap();
            let file = std::fs::File::create(file).unwrap();
            solve(Input::new(Box::new(test)), Output::new(Box::new(file)));
            println!("##chelper ok");
        }
        return;
    }
    solve(Input::new(Box::new(std::io::stdin())), Output::new(Box::new(std::io::stdout())));
}
