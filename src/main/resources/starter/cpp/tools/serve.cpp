// Linked into the programs of a task that are built here, and never into a submission.
//
// A stress run does not start the programs of a task for every generated test: starting a program
// takes far longer than a small test does. It starts each of them once, with CHELPER_SERVE set, and
// then asks it for one test after another. The program itself is not changed for this: before its
// main is called, and before anything of its own is (what its globals are made with), what is here
// takes over. It reads a request, a line of the standard input, makes a copy of the program as it
// is at that moment (fork), and lets the copy go on: its globals are made, its main is called, it
// runs the test and ends as it would have. So every test is run by a program that has run no
// other, from its first step: a generator of random numbers that is a global and takes its seed
// from the clock has another seed in every test, and nothing is left in a global for the next one.
// A copy has CHELPER_SERVED in its environment, should it ever need to know.
//
// The fields of a request are separated by tabs:
//
//     <the file to read as the standard input> <the file to print to> <the first argument>
//
// An empty first field is no input, an empty third leaves the arguments as the program was started
// with them (the first argument given in its place may not be longer than the one it was started
// with: it is written over it). The answers are lines of the standard output:
//
//     ##chelper pid <the number of the copy>    it is running the test
//     ##chelper ok                              it ended with 0
//     ##chelper failed <how>                    it ended otherwise
//     ##chelper lost <why>                      the test was not run
//
// Without CHELPER_SERVE nothing here does anything. Not for Windows, which has no fork: there, and
// where this file is not linked in, the tester starts the programs for every test.
#include <cstdlib>
// the libraries that give what is called before main the arguments of the program
#if !defined(_WIN32) && (defined(__GLIBC__) || defined(__APPLE__))
#include <cerrno>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <signal.h>
#ifdef __linux__
#include <sys/prctl.h>
#endif
#include <sys/wait.h>
#include <unistd.h>

namespace {

void chelper_say(const char* text) {
    size_t left = std::strlen(text);
    while (left > 0) {
        ssize_t done = write(1, text, left);
        if (done < 0 && errno == EINTR) {
            continue;
        }
        if (done <= 0) {
            // nobody listens: the tester is gone
            _exit(0);
        }
        text += done;
        left -= (size_t) done;
    }
}

/// A line of the standard input, without its end; false at the end of the input. Read a character
/// at a time, so that nothing of what comes after the line is taken: the copy reads from there.
bool chelper_request(char* line, size_t size, bool* whole) {
    size_t length = 0;
    *whole = true;
    while (true) {
        char next = 0;
        ssize_t done = read(0, &next, 1);
        if (done < 0 && errno == EINTR) {
            continue;
        }
        if (done <= 0) {
            return false;
        }
        if (next == '\n') {
            line[length] = 0;
            return true;
        }
        if (length + 1 < size) {
            line[length++] = next;
        } else {
            *whole = false;
        }
    }
}

/// Has the descriptor `standard` be the file; ends the copy if it cannot.
void chelper_point(int standard, const char* path, int flags) {
    int file = open(path, flags, 0644);
    if (file < 0 || dup2(file, standard) < 0) {
        _exit(126);
    }
    if (file != standard) {
        close(file);
    }
}

/// Called before main, with the arguments of the program: where the C library does that (glibc,
/// and the one of macOS). And before what the globals of the program are made with: by its
/// number where the order goes by that (ELF), and by being the first file the program is linked of
/// where it goes by the files (macOS), see CMakeLists.txt.
__attribute__((constructor(101))) void chelper_serve(int argc, char** argv) {
    if (std::getenv("CHELPER_SERVE") == nullptr) {
        return;
    }
    // nothing a copy starts is to serve in its turn
    unsetenv("CHELPER_SERVE");
    setenv("CHELPER_SERVED", "1", 1);
#ifdef __linux__
    pid_t server = getpid();
#endif
    // room for three paths
    static char line[3 * 4096 + 64];
    bool whole = true;
    while (chelper_request(line, sizeof(line), &whole)) {
        if (!whole) {
            chelper_say("##chelper lost the request is too long\n");
            continue;
        }
        char* fields[3] = {line, nullptr, nullptr};
        for (int field = 1; field < 3; field++) {
            char* tab = fields[field - 1] == nullptr ? nullptr : std::strchr(fields[field - 1], '\t');
            if (tab != nullptr) {
                *tab = 0;
                fields[field] = tab + 1;
            }
        }
        pid_t copy = fork();
        if (copy < 0) {
            chelper_say("##chelper lost no copy of the program could be made\n");
            continue;
        }
        if (copy == 0) {
#ifdef __linux__
            // it does not outlive the program it is a copy of
            if (prctl(PR_SET_PDEATHSIG, SIGKILL) == 0 && getppid() != server) {
                _exit(127);
            }
#endif
            chelper_point(0, fields[0][0] != 0 ? fields[0] : "/dev/null", O_RDONLY);
            chelper_point(1, fields[1] != nullptr && fields[1][0] != 0 ? fields[1] : "/dev/null",
                          O_WRONLY | O_CREAT | O_TRUNC);
            if (fields[2] != nullptr && fields[2][0] != 0) {
                if (argc < 2 || std::strlen(fields[2]) > std::strlen(argv[1])) {
                    _exit(126);
                }
                std::strcpy(argv[1], fields[2]);
            }
            // on to main
            return;
        }
        char answer[64];
        std::snprintf(answer, sizeof(answer), "##chelper pid %ld\n", (long) copy);
        chelper_say(answer);
        int status = 0;
        pid_t ended;
        while ((ended = waitpid(copy, &status, 0)) < 0 && errno == EINTR) {
        }
        if (ended != copy) {
            // how it ended is not known: it is not taken to have ended well
            chelper_say("##chelper lost how the copy ended could not be told\n");
        } else if (WIFEXITED(status) && WEXITSTATUS(status) == 0) {
            chelper_say("##chelper ok\n");
        } else if (WIFSIGNALED(status)) {
            std::snprintf(answer, sizeof(answer), "##chelper failed signal %d\n", WTERMSIG(status));
            chelper_say(answer);
        } else {
            std::snprintf(answer, sizeof(answer), "##chelper failed exit code %d\n", WEXITSTATUS(status));
            chelper_say(answer);
        }
    }
    _exit(0);
}

}  // namespace
#endif
