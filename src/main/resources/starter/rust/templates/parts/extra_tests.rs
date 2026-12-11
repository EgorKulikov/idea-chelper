// More tests of $TASK, made by a program instead of kept in files: a maximal test, say. They are
// run after the tests of the task every time. Started with no arguments it prints how many tests
// it has; started with the number of one, 1, 2, 3, ..., it prints that test. The answers come from
// $TASK_brute.rs, if the task has one; without it a test fails if the solution crashes, runs out
// of time, or its checker says so.
#![allow(unused_variables, unused_mut, unused_imports)]

use algo_lib::io::output::Output;
use rand::rngs::StdRng;
use rand::{Rng, SeedableRng};

const TESTS: u64 = 1;

fn main() {
    let mut out = Output::new(Box::new(std::io::stdout()));
    let Some(number) = std::env::args().nth(1) else {
        out.println(TESTS);
        out.flush();
        return;
    };
    let number: u64 = number.parse().unwrap();
    // the same test every time
    let mut random = StdRng::seed_from_u64(239 + number);
    // let n = random.random_range(1..=10);
    // out.println(n);

    out.flush();
}
