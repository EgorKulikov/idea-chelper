// Linked into the programs of a task that are built here, and never into a submission.
//
// A stress run does not start the programs of a task for every generated test: starting a program
// takes far longer than a small test does. It starts each of them once, with CHELPER_SERVE set, and
// then asks it for one test after another. The program itself is not changed for this: before its
// main is called, what is here takes over. It reads a request, a line of the standard input, makes
// a copy of the program as it is at that moment (fork), and lets the copy go on to main, where it
// runs the test and ends as it would have. So every test is run by a program that has run no other:
// what it has in its globals is not there for the next one.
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
bool chelper_request(char* line, size_t size) {
    size_t length = 0;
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
/// and the one of macOS).
__attribute__((constructor)) void chelper_serve(int argc, char** argv) {
    if (std::getenv("CHELPER_SERVE") == nullptr) {
        return;
    }
    // nothing a copy starts is to serve in its turn
    unsetenv("CHELPER_SERVE");
#ifdef __linux__
    pid_t server = getpid();
#endif
    // room for three paths
    static char line[3 * 4096 + 64];
    while (chelper_request(line, sizeof(line))) {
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
            chelper_say("##chelper failed no copy of the program could be made\n");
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
        while (waitpid(copy, &status, 0) < 0 && errno == EINTR) {
        }
        if (WIFEXITED(status) && WEXITSTATUS(status) == 0) {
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
