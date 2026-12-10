// The interactor of $TASK: talks to the solution. It is started as
//
//     interactor <the test> <a file it may write to> <the answer of the test>
//
// What it prints the solution reads, and what the solution prints it reads: flush after every
// message (endl does). It accepts by ending with 0; anything else is a wrong answer. What it wants
// to say to you goes to cerr. An interactor written with testlib.h works as it is.
#include <fstream>
#include <iostream>
#include <string>

using namespace std;

int main(int argc, char** argv) {
    if (argc < 2) {
        cerr << "usage: interactor <input> [<output> [<answer>]]" << endl;
        return 3;
    }
    ifstream input(argv[1]);

    return 0;
}
