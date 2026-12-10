// The stress set of $TASK: prints a test. Stress Test starts it with the number of the test, 1, 2,
// 3, ..., and runs the solution on what it printed until a test fails; that test is then kept with
// the tests of the task. The answers come from brute.cpp, if the task has one; without it a test
// fails if the solution crashes, runs out of time, or its checker says so.
#include <iostream>
#include <random>
#include <string>

using namespace std;

int main(int argc, char** argv) {
    int number = argc > 1 ? stoi(argv[1]) : 1;
    mt19937_64 random(number);
    auto next = [&](long long from, long long to) {
        return uniform_int_distribution<long long>(from, to)(random);
    };

    return 0;
}
