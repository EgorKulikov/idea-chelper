// The checker of $TASK: says whether what the solution printed is right. It is started as
//
//     $TASK_checker <the test> <what the solution printed> <the answer of the test>
//
// and accepts by ending with 0; anything else is a wrong answer, and what it printed is the reason.
#![allow(unused_variables, unused_mut)]

use algo_lib::io::input::Input;
use std::fs::File;
use std::process::exit;

fn main() {
    let arguments: Vec<String> = std::env::args().collect();
    if arguments.len() < 4 {
        eprintln!("usage: $TASK_checker <input> <output> <answer>");
        exit(3);
    }
    let open = |path: &str| Input::new(Box::new(File::open(path).unwrap()));
    let mut input = open(&arguments[1]);
    let mut output = open(&arguments[2]);
    let mut answer = open(&arguments[3]);
    if answer.is_exhausted() {
        // a test with no answer: there is nothing to compare with
        return;
    }
    let mut token = 1;
    while !answer.is_exhausted() {
        let expected: String = answer.read();
        if output.is_exhausted() {
            println!("the output ends before token #{token}");
            exit(1);
        }
        let found: String = output.read();
        if expected != found {
            println!("token #{token}: expected {expected}, found {found}");
            exit(1);
        }
        token += 1;
    }
    if !output.is_exhausted() {
        println!("the output goes on after the answer ends");
        exit(1);
    }
}
