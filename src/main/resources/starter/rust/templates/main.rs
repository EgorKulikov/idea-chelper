use algo_lib::io::input::Input;
use algo_lib::io::output::Output;
use algo_lib::misc::test_type::TaskType;
$SOLVE

#[cfg(feature = "local")]
// The optional parts of the task, each a file in src/ made from templates/parts and used if it is there:
// checker.rs, interactor.rs, stress.rs (the stress set) and extra_tests.rs (generated tests run every time).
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

/// The input and the output of the solutions, as the tester is to make them: change it here when
/// the library changes. The tester knows nothing else about them.
#[cfg(feature = "local")]
pub(crate) struct TaskIo;

#[cfg(feature = "local")]
impl tester::Io for TaskIo {
    type Input<'a> = Input;
    type Output<'a> = Output<'a>;

    fn input_from_slice(data: &[u8]) -> Input {
        Input::new(Box::new(std::io::Cursor::new(data.to_vec())))
    }

    fn input_from_read(read: Box<dyn std::io::Read + Send>) -> Input {
        Input::new(read)
    }

    fn output_to_vec(buf: &mut Vec<u8>) -> Output<'_> {
        Output::new(Box::new(buf))
    }

    fn output_to_write(write: Box<dyn std::io::Write>) -> Output<'static> {
        Output::new(write)
    }

    fn flush(output: &mut Output) {
        output.flush();
    }
}

/// The tester of the task, with the parts the task has.
#[cfg(feature = "local")]
fn tester() -> tester::Task<TaskIo> {
    #[allow(unused_mut)]
    let mut tester = tester::Task::<TaskIo>::new("$TASK", run);
    if matches!(TASK_TYPE, TaskType::Interactive) {
        tester.interactive();
    }
    match TEST_TYPE {
        TestType::RunTwiceSingle => tester.run_twice(false),
        TestType::RunTwiceMultiNumber => tester.run_twice(true),
        _ => {}
    }
    #[cfg(checker)]
    tester.checker(checker::check);
    #[cfg(interactor)]
    tester.interactor(interactor::interact);
    #[cfg(stress)]
    tester.stress(stress::StressTest);
    #[cfg(extra_tests)]
    tester.extra_tests("Extra tests", extra_tests::ExtraTests);
    tester
}

#[cfg(feature = "local")]
fn main() {
    tester().run();
}

#[cfg(not(feature = "local"))]
fn main() {
$INPUT
$OUTPUT
    run(input, output);
}
