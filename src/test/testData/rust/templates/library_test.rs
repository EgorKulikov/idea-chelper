#![allow(unexpected_cfgs)]
$MAIN

#[test]
fn $TASK() {
    let mut tester = tester();
    tester.time_limit($TIME_LIMIT);
    assert!(tester.run());
}
