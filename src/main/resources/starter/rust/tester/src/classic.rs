use crate::print::{print_diff, print_output};
use crate::test_set::TestSet;
use crate::{process_error, Checker, Io, Outcome, Tester};
use std::cell::RefCell;

pub(crate) fn run_single_test_classic<I: Io, T: TestSet>(
    tester: &Tester<I>,
    checker: Option<Checker<I>>,
    input: &[u8],
    expected: Option<&[u8]>,
    test_set: &T,
    test_id: &T::TestId,
) -> Outcome {
    let input = &input;
    let (outcome, output) = match std::panic::catch_unwind(|| {
        let input = *input;
        let started = std::time::Instant::now();
        let mut output = Vec::new();
        let is_exhausted =
            (tester.solution)(I::input_from_slice(input), I::output_to_vec(&mut output));
        let res = started.elapsed();
        (output, res, is_exhausted)
    }) {
        Ok((output, duration, is_exhausted)) => {
            test_set.save_output(test_id, &output);
            let checker_result = check(checker, input, expected, &output);
            if let Err(checker_output) = checker_result {
                (
                    Outcome::WrongAnswer {
                        input_exhausted: is_exhausted,
                        checker_output,
                    },
                    output,
                )
            } else if duration.as_millis() as u64 > tester.time_limit {
                (
                    Outcome::TimeLimit {
                        duration,
                        input_exhausted: is_exhausted,
                    },
                    output,
                )
            } else {
                let score = checker_result.unwrap();
                (
                    Outcome::OK {
                        duration,
                        input_exhausted: is_exhausted,
                        score,
                    },
                    output,
                )
            }
        }
        Err(err) => (process_error(err), Vec::new()),
    };
    if test_set.print_details() || !matches!(outcome, Outcome::OK { .. }) {
        print_output(tester.trim(&output), true);
    }
    if test_set.print_details() && matches!(outcome, Outcome::WrongAnswer { .. }) {
        print_diff(test_set, test_id);
    }
    outcome
}

thread_local! {
    /// The answer and the output of the test being checked, for the checkers below.
    static CHECKED: RefCell<Option<(Option<Vec<u8>>, Vec<u8>)>> = const { RefCell::new(None) };
}

/// Runs the checker of the task on a test, or compares the tokens when the task has none.
pub(crate) fn check<I: Io>(
    checker: Option<Checker<I>>,
    input: &[u8],
    expected: Option<&[u8]>,
    output: &[u8],
) -> Result<Option<i64>, String> {
    let Some(checker) = checker else {
        return compare(expected, output, |_, _| false);
    };
    CHECKED.with(|checked| {
        *checked.borrow_mut() = Some((expected.map(|e| e.to_vec()), output.to_vec()));
    });
    checker(
        I::input_from_slice(input),
        expected.map(I::input_from_slice),
        I::input_from_slice(output),
    )
}

fn compare_checked(same_real: impl Fn(f64, f64) -> bool) -> Result<Option<i64>, String> {
    CHECKED.with(|checked| match checked.borrow().as_ref() {
        Some((expected, output)) => compare(expected.as_deref(), output, same_real),
        None => Err("No test is being checked".to_string()),
    })
}

/// For a checker to return: compares what the solution printed on the test being checked with the
/// answer of the test token by token, as is done for a task without a checker. A test without an
/// answer passes.
pub fn check_tokens() -> Result<Option<i64>, String> {
    compare_checked(|_, _| false)
}

/// As [`check_tokens`], but tokens that are numbers may differ by `eps`.
pub fn check_eps_abs(eps: f64) -> Result<Option<i64>, String> {
    compare_checked(|expected, actual| (expected - actual).abs() < eps)
}

/// As [`check_tokens`], but tokens that are numbers may differ by `eps`, relative to the expected
/// number when that is more than 1.
pub fn check_eps_rel(eps: f64) -> Result<Option<i64>, String> {
    compare_checked(|expected, actual| (expected - actual).abs() < eps * expected.abs().max(1.))
}

fn tokens(data: &[u8]) -> impl Iterator<Item = &[u8]> {
    data.split(|c| c.is_ascii_whitespace())
        .filter(|token| !token.is_empty())
}

fn compare(
    expected: Option<&[u8]>,
    actual: &[u8],
    same_real: impl Fn(f64, f64) -> bool,
) -> Result<Option<i64>, String> {
    let Some(expected) = expected else {
        return Ok(None);
    };
    let mut expected = tokens(expected);
    let mut actual = tokens(actual);
    let mut token_num = 0;
    loop {
        match (expected.next(), actual.next()) {
            (None, None) => return Ok(None),
            (None, Some(_)) => return Err(format!("Expected has only {} tokens", token_num)),
            (Some(_), None) => return Err(format!("Actual has only {} tokens", token_num)),
            (Some(expected), Some(actual)) => {
                if expected != actual {
                    let expected = String::from_utf8_lossy(expected);
                    let actual = String::from_utf8_lossy(actual);
                    let same = match (expected.parse::<f64>(), actual.parse::<f64>()) {
                        (Ok(expected), Ok(actual)) => same_real(expected, actual),
                        _ => false,
                    };
                    if !same {
                        return Err(format!(
                            "Token #{} differs, expected {}, actual {}",
                            token_num, expected, actual
                        ));
                    }
                }
            }
        }
        token_num += 1;
    }
}

#[cfg(test)]
mod tests {
    use super::compare;

    #[test]
    fn tokens_are_compared() {
        assert_eq!(compare(None, b"1", |_, _| false), Ok(None));
        assert_eq!(compare(Some(b"1 2\n"), b" 1\r\n2", |_, _| false), Ok(None));
        assert!(compare(Some(b"1 2"), b"1", |_, _| false).unwrap_err().contains("Actual has only 1"));
        assert!(compare(Some(b"1"), b"1 2", |_, _| false).unwrap_err().contains("Expected has only 1"));
        assert!(compare(Some(b"1 x"), b"1 y", |_, _| false).unwrap_err().contains("Token #1"));
        let close = |a: f64, b: f64| (a - b).abs() < 1e-6;
        assert_eq!(compare(Some(b"0.5"), b"0.5000001", close), Ok(None));
        assert!(compare(Some(b"0.5"), b"0.6", close).is_err());
    }
}
