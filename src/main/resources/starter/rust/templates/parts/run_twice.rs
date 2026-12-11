// The interactor of $TASK, a task whose solution is run twice: the second run is given what the
// first one printed. It is started as
//
//     $TASK_run_twice <the test> <a file it may write to> <the answer of the test>
//
// What it prints the solution reads, and what the solution prints it reads: flush after every
// message. The line "##chelper next" has the tester end the solution and start it anew: the
// tester then sends the rest of what that run printed and the line "##chelper end", and what is
// printed from then on the new run reads. It accepts by ending with 0, and what the last run
// printed is then checked as the output of the test; anything else, exit(1) say, is a wrong
// answer, and what it said to eprintln! is the reason.
//
// As it is it does the usual thing: the first run reads "first" and the test, the second one
// "second" and what the first run printed.
#![allow(unused_variables, unused_mut)]

use algo_lib::io::input::Input;
use algo_lib::io::output::Output;
use std::fs::File;
use std::process::exit;

/// Whether the test starts with the number of test cases: the second run is then given that
/// number too, after "second".
const MULTI_TEST: bool = false;

fn main() {
    let arguments: Vec<String> = std::env::args().collect();
    if arguments.len() < 2 {
        eprintln!("usage: $TASK_run_twice <input> [<output> [<answer>]]");
        exit(3);
    }
    let mut input = Input::new(Box::new(File::open(&arguments[1]).unwrap()));
    // what the solution prints, and what it reads
    let mut solution = Input::new(Box::new(std::io::stdin()));
    let mut out = Output::new(Box::new(std::io::stdout()));

    // the test; a test copied from the statement may start with the line "first"
    let mut test = Vec::new();
    while !input.is_exhausted() {
        test.push(input.read_line());
    }
    if test.first().is_some_and(|line| line.trim() == "first") {
        test.remove(0);
    }

    // the first run
    out.println("first");
    for line in &test {
        out.println(line);
    }
    out.println("##chelper next");
    out.flush();
    let mut printed = Vec::new();
    loop {
        let line = solution.read_line();
        if line == "##chelper end" {
            break;
        }
        if line.is_empty() && solution.is_exhausted() {
            eprintln!("the first run was not ended with ##chelper end");
            exit(1);
        }
        printed.push(line);
    }

    // the second run
    out.println("second");
    if MULTI_TEST {
        if let Some(count) = test.first() {
            out.println(count.trim());
        }
    }
    for line in &printed {
        out.println(line);
    }
    out.flush();
}
