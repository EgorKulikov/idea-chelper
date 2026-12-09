#![allow(unused_variables)]
#![allow(unused_mut)]
#![allow(unused_imports)]

use crate::TaskIo;
use algo_lib::io::input::Input;
use algo_lib::io::output::Output;
use rand::Rng;
use tester::test_set::GeneratedTestSet;

/// The stress set of the task: tests are generated one after another until the solution fails on
/// one, and that one is kept with the tests of the task.
pub(crate) struct StressTest;

impl GeneratedTestSet<TaskIo> for StressTest {
    type TestId = usize;

    fn tests(&self) -> impl Iterator<Item = Self::TestId> {
        1..
    }

    /// Prints the test.
    fn input(&self, test: &Self::TestId, out: &mut Output) {
        let mut r = rand::rng();
        // let n = r.random_range(1..=10);
    }

    /// Prints the answer to the test and returns true; returns false when there is no answer to
    /// compare with, and only crashes and the checker count.
    fn output(&self, test: &Self::TestId, input: &mut Input, out: &mut Output) -> bool {
        false
    }
}
