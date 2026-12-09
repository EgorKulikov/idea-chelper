#![allow(unused_variables)]
#![allow(unused_mut)]
#![allow(unused_imports)]

use algo_lib::io::input::Input;

/// The checker of the task: `input` is the test, `expected` the answer stored with it if there is
/// one, `output` what the solution printed. `Ok(None)` accepts, `Ok(Some(score))` accepts with a
/// score, `Err(message)` is a wrong answer.
pub(crate) fn check(
    mut input: Input,
    expected: Option<Input>,
    mut output: Input,
) -> Result<Option<i64>, String> {
    // The output against the answer token by token, numbers within 1e-6 of each other (or check_eps_rel,
    // or check_tokens for equal tokens):
    // return tester::classic::check_eps_abs(1e-6);
    Ok(None)
}
