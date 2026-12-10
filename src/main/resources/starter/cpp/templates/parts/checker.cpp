// The checker of $TASK: says whether what the solution printed is right. It is started as
//
//     checker <the test> <what the solution printed> <the answer of the test>
//
// and accepts by ending with 0; anything else is a wrong answer, and what it printed is the reason.
// A checker written with testlib.h works as it is.
#include <fstream>
#include <iostream>
#include <string>

using namespace std;

int main(int argc, char** argv) {
    if (argc < 4) {
        cerr << "usage: checker <input> <output> <answer>" << endl;
        return 3;
    }
    ifstream input(argv[1]), output(argv[2]), answer(argv[3]);
    string expected, found;
    if (answer.peek() == EOF) {
        // a test with no answer: there is nothing to compare with
        return 0;
    }
    for (int token = 1; answer >> expected; token++) {
        if (!(output >> found)) {
            cout << "the output ends before token #" << token << endl;
            return 1;
        }
        if (expected != found) {
            cout << "token #" << token << ": expected " << expected << ", found " << found << endl;
            return 1;
        }
    }
    if (output >> found) {
        cout << "the output goes on after the answer ends" << endl;
        return 1;
    }
    return 0;
}
