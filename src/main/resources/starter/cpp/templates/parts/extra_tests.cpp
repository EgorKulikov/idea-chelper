// More tests of $TASK, made by a program instead of kept in files: a maximal test, say. They are
// run after the tests of the task every time. Started with no arguments it prints how many tests
// it has; started with the number of one, 1, 2, 3, ..., it prints that test. The answers come from
// brute.cpp, if the task has one; without it a test fails if the solution crashes, runs out of
// time, or its checker says so.
#include <iostream>
#include <random>
#include <string>

using namespace std;

const int TESTS = 1;

int main(int argc, char** argv) {
    if (argc < 2) {
        cout << TESTS << endl;
        return 0;
    }
    int number = stoi(argv[1]);
    // the same test every time
    mt19937_64 random(239 + number);
    auto next = [&](long long from, long long to) {
        return uniform_int_distribution<long long>(from, to)(random);
    };

    return 0;
}
