pub(crate) struct StressTest;

impl GeneratedTestSet for StressTest {
    type TestId = usize;

    fn input(&self, test: &Self::TestId, out: &mut Output) {
        let mut r = Random::new();
    }

    fn output(&self, test: &Self::TestId, input: &mut Input, out: &mut Output) -> bool {
        false
    }
}
