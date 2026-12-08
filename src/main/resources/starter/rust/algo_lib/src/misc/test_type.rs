/// How the tests of a task are laid out in its input.
pub enum TestType {
    /// One test.
    Single,
    /// The number of tests, then the tests.
    MultiNumber,
    /// Tests until the input ends.
    MultiEof,
    /// The solution is run twice, the second run reads what the first one printed.
    RunTwiceSingle,
    RunTwiceMultiNumber,
}

pub enum TaskType {
    Classic,
    Interactive,
}
