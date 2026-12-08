#![allow(unexpected_cfgs)]
#![allow(dead_code)]
$MAIN

#[test]
fn $TASK() {
    let mut tester = tester();
    tester.time_limit($TIME_LIMIT);
    assert!(tester.run());
}
