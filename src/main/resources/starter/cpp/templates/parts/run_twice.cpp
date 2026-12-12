// The run twice part of $TASK, a task whose solution is run two times, the second run reading what
// the first one printed. It is an interactor (see interactor.cpp), started as
//
//     run_twice <the test> <a file it may write to> <the answer of the test>
//
// and it has the solution ended and started again by printing the line "##chelper next": what the
// run that ended printed then comes up to the line "##chelper end", and what is printed after it the
// new run reads. As it is, it does the usual thing: the first run is sent "first" and the test, the
// second one "second" and what the first one printed. When it accepts, by ending with 0, what the
// second run printed is checked as the output of the test: by checker.cpp, or against the answer.
#include <fstream>
#include <iostream>
#include <string>
#ifdef _WIN32
#include <fcntl.h>
#include <io.h>
#endif

using namespace std;

// true if the test starts with the number of test cases: the second run is given it too, after "second"
const bool TEST_CASES = false;

int main(int argc, char** argv) {
    if (argc < 2) {
        cerr << "usage: run_twice <input> [<output> [<answer>]]" << endl;
        return 3;
    }
#ifdef _WIN32
    // the bytes as they are, here too: no "\r" is added to a line end, and none is taken away
    _setmode(_fileno(stdin), _O_BINARY);
    _setmode(_fileno(stdout), _O_BINARY);
#endif
    // the test, its bytes as they are: a line ends at "\n" and nowhere else, and the "\r" it may have
    // before that is not of it
    ifstream input(argv[1], ios::binary);
    string line, test, count;
    bool start = true;
    while (getline(input, line)) {
        if (!line.empty() && line.back() == '\r') {
            line.pop_back();
        }
        if (start) {
            start = false;
            size_t from = line.find_first_not_of(" \t\r\f\v"), to = line.find_last_not_of(" \t\r\f\v");
            if (from != string::npos && line.substr(from, to - from + 1) == "first") {
                // statements show the test as the first run gets it
                continue;
            }
        }
        test += line + "\n";
    }
    // the first token of the test; a test with nothing in it has none, and none is sent
    const char* blank = " \t\n\r\f";
    size_t from = test.find_first_not_of(blank);
    if (from != string::npos) {
        count = test.substr(from, test.find_first_of(blank, from) - from);
    }

    cout << "first\n" << test << "##chelper next" << endl;
    string printed;
    bool ended = false;
    while (!ended && getline(cin, line)) {
        if (!line.empty() && line.back() == '\r') {
            line.pop_back();
        }
        if (line == "##chelper end") {
            ended = true;
        } else {
            printed += line + "\n";
        }
    }
    if (!ended) {
        cerr << "the first run was not ended with ##chelper end" << endl;
        return 1;
    }

    cout << "second\n";
    if (TEST_CASES && !count.empty()) {
        cout << count << "\n";
    }
    cout << printed << flush;
    return 0;
}
