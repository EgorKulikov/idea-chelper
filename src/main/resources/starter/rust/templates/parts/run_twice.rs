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

use std::io::{BufRead, Write};
use std::process::exit;

/// Whether the test starts with the number of test cases: the second run is then given that
/// number too, after "second".
const MULTI_TEST: bool = false;

/// A line without its end, as it is otherwise: the spaces of a line and the empty lines are kept.
fn without_end(line: &[u8]) -> &[u8] {
    let line = line.strip_suffix(b"\n").unwrap_or(line);
    line.strip_suffix(b"\r").unwrap_or(line)
}

/// Whether the line is "first" with nothing but white space around it: spaces, tabs, `\r`, form
/// feeds and vertical tabs.
fn is_first(line: &[u8]) -> bool {
    let blank = |c: &u8| matches!(c, b' ' | b'\t' | b'\r' | 0x0C | 0x0B);
    let line = &line[line.iter().take_while(|c| blank(c)).count()..];
    &line[..line.len() - line.iter().rev().take_while(|c| blank(c)).count()] == b"first"
}

fn main() {
    let arguments: Vec<String> = std::env::args().collect();
    if arguments.len() < 2 {
        eprintln!("usage: $TASK_run_twice <input> [<output> [<answer>]]");
        exit(3);
    }
    // what the solution prints, and what it reads
    let mut solution = std::io::stdin().lock();
    let mut out = std::io::stdout().lock();
    // a solution that has ended does not read: that is for the tester to say
    let mut send = |line: &[u8]| {
        let _ = out.write_all(line).and_then(|_| out.write_all(b"\n")).and_then(|_| out.flush());
    };

    // The test, its bytes as they are, line by line: only "\n" ends a line, and the "\r" a line may
    // have before it is not of it. A test copied from the statement may start with the line "first".
    let text = std::fs::read(&arguments[1]).unwrap();
    let mut test: Vec<&[u8]> = text.split_inclusive(|&c| c == b'\n').map(without_end).collect();
    if test.first().is_some_and(|line| is_first(line)) {
        test.remove(0);
    }

    // the first run
    send(b"first");
    for line in &test {
        send(line);
    }
    send(b"##chelper next");
    let mut printed: Vec<Vec<u8>> = Vec::new();
    loop {
        let mut line = Vec::new();
        if solution.read_until(b'\n', &mut line).unwrap_or(0) == 0 {
            eprintln!("the first run was not ended with ##chelper end");
            exit(1);
        }
        let line = without_end(&line);
        if line == b"##chelper end" {
            break;
        }
        printed.push(line.to_vec());
    }

    // the second run
    send(b"second");
    if MULTI_TEST {
        // the first token of the test; a test with nothing in it has none, and none is sent
        let mut tokens = test.iter().flat_map(|line| line.split(u8::is_ascii_whitespace));
        if let Some(count) = tokens.find(|token| !token.is_empty()) {
            send(count);
        }
    }
    for line in &printed {
        send(line);
    }
}
