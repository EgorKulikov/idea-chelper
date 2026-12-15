// The stress set of $TASK: prints a test. Stress Test starts it with the number of the test, 1, 2,
// 3, ..., and runs the solution on what it printed until a test fails; that test is then kept with
// the tests of the task. The answers come from $TASK_brute.rs, if the task has one; without it a
// test fails if the solution crashes, runs out of time, or its checker says so.
#![allow(unused_variables, unused_mut, unused_imports)]

use algo_lib::io::output::Output;
use rand::rngs::StdRng;
use rand::{Rng, SeedableRng};

fn generate(number: u64, mut out: Output) {
    let mut random = StdRng::seed_from_u64(number);
    // let n = random.random_range(1..=10);
    // out.println(n);

    out.flush();
}

fn main() {
    // A stress run starts this once and asks it for one test after another, see tester/src/serve.rs:
    // a line of the input names the files of a test. Without the text CHELPER_SERVE in this file
    // it is started for every test instead.
    if std::env::var_os("CHELPER_SERVE").is_some() {
        for line in std::io::stdin().lines() {
            let line = line.unwrap();
            let (number, file) = line.split_once('\t').unwrap();
            let file = std::fs::File::create(file).unwrap();
            generate(number.parse().unwrap(), Output::new(Box::new(file)));
            println!("##chelper ok");
        }
        return;
    }
    let number: u64 = std::env::args().nth(1).map_or(1, |number| number.parse().unwrap());
    generate(number, Output::new(Box::new(std::io::stdout())));
}
