#![allow(unused_variables)]
#![allow(unused_mut)]
#![allow(unused_imports)]

use algo_lib::io::input::Input;
use tester::classic::EPS;

/// The checker of the task: `input` is the test, `expected` the answer stored with it if there is
/// one, `output` what the solution printed. `Ok(None)` accepts, `Ok(Some(score))` accepts with a
/// score, `Err(message)` is a wrong answer.
pub(crate) fn check(
    mut input: Input,
    expected: Option<Input>,
    mut output: Input,
) -> Result<Option<i64>, String> {
    // EPS.set(1e-6); return tester::classic::default_checker(input, expected, output);
    Ok(None)
}
