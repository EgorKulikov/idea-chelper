// The interactor of $TASK: talks to the solution. It is started as
//
//     interactor <the test> <a file it may write to> <the answer of the test>
//
// What it prints the solution reads, and what the solution prints it reads: flush after every
// message (endl does). It accepts by ending with 0; anything else is a wrong answer. What it wants
// to say to you goes to cerr, and is the reason of a wrong answer. An interactor written with
// testlib.h works as it is.
//
// To have the solution ended and started again, print the line "##chelper next": the solution gets
// the end of its input, the rest of what it printed comes followed by the line "##chelper end", and
// what is printed from then on a new run of the solution reads.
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
