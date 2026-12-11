// The interactor of $TASK: talks to the solution. It is started as
//
//     $TASK_interactor <the test> <a file it may write to> <the answer of the test>
//
// What it prints the solution reads, and what the solution prints it reads: flush after every
// message. It accepts by ending with 0; anything else, exit(1) say, is a wrong answer, and what
// it said to eprintln! is the reason.
//
// It can have the solution ended and started anew: it prints the line "##chelper next", and the
// tester ends the input of the solution, waits for it to end, sends the rest of what that run
// printed and then the line "##chelper end". What is printed from then on the new run reads.
#![allow(unused_variables, unused_mut)]

use algo_lib::io::input::Input;
use algo_lib::io::output::Output;
use std::fs::File;
use std::process::exit;

fn main() {
    let arguments: Vec<String> = std::env::args().collect();
    if arguments.len() < 2 {
        eprintln!("usage: $TASK_interactor <input> [<output> [<answer>]]");
        exit(3);
    }
    let mut input = Input::new(Box::new(File::open(&arguments[1]).unwrap()));
    // what the solution prints, and what it reads
    let mut solution = Input::new(Box::new(std::io::stdin()));
    let mut out = Output::new(Box::new(std::io::stdout()));

    out.flush();
}
