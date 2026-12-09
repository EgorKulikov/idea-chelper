#![allow(unused_variables)]
#![allow(unused_mut)]
#![allow(unused_imports)]

use crate::TaskIo;
use algo_lib::io::input::Input;
use algo_lib::io::output::Output;
use rand::rngs::StdRng;
use rand::{Rng, SeedableRng};
use tester::test_set::GeneratedTestSet;

/// Generated tests that are run after the sample tests every time: a maximal test, say.
pub(crate) struct ExtraTests;

impl GeneratedTestSet<TaskIo> for ExtraTests {
    type TestId = usize;

    fn tests(&self) -> impl Iterator<Item = Self::TestId> {
        1..=1
    }

    /// Prints the test.
    fn input(&self, test: &Self::TestId, out: &mut Output) {
        // the same test every time
        let mut r = StdRng::seed_from_u64(239);
        // let n = r.random_range(1..=10);
    }

    /// Prints the answer to the test and returns true; returns false when there is no answer to
    /// compare with, and only crashes and the checker count.
    fn output(&self, test: &Self::TestId, input: &mut Input, out: &mut Output) -> bool {
        false
    }
}
