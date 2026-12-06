$SOLVE

#[cfg(feature = "local")]
// The optional parts of the task, each a file in src/ that is used if it is there.
#[cfg(checker)]
mod checker;
#[cfg(feature = "local")]
#[cfg(interactor)]
mod interactor;
#[cfg(feature = "local")]
#[cfg(stress)]
mod stress;
#[cfg(feature = "local")]
#[cfg(extra_tests)]
mod extra_tests;

#[cfg(feature = "local")]
fn main() {
    #[allow(unused_mut)]
    let mut tester = tester::Task::new("$TASK", run, &TEST_TYPE, &TASK_TYPE);
    #[cfg(checker)]
    tester.checker(checker::check);
    #[cfg(interactor)]
    tester.interactor(interactor::interact);
    #[cfg(stress)]
    tester.stress(stress::StressTest);
    #[cfg(extra_tests)]
    tester.extra_tests("Extra tests", extra_tests::ExtraTests);
    tester.run();
}

#[cfg(not(feature = "local"))]
fn main() {
$INPUT
$OUTPUT
    run(input, output);
}
