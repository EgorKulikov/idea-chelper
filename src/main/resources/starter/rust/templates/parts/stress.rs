// The stress set of $TASK: prints a test. Stress Test starts it with the number of the test, 1, 2,
// 3, ..., and runs the solution on what it printed until a test fails; that test is then kept with
// the tests of the task. The answers come from $TASK_brute.rs, if the task has one; without it a
// test fails if the solution crashes, runs out of time, or its checker says so.
#![allow(unused_variables, unused_mut, unused_imports)]

use algo_lib::io::output::Output;
use rand::rngs::StdRng;
use rand::{Rng, SeedableRng};

fn main() {
    let number: u64 = std::env::args().nth(1).map_or(1, |number| number.parse().unwrap());
    let mut random = StdRng::seed_from_u64(number);
    let mut out = Output::new(Box::new(std::io::stdout()));
    // let n = random.random_range(1..=10);
    // out.println(n);

    out.flush();
}
