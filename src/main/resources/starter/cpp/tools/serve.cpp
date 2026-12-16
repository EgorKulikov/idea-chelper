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
// (A seed taken from an address, of a variable or of what was allocated, is the same in every copy
// of one program: they are copies. The number of the test or the clock is a seed that differs.)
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
// A program whose requests have ended (the other end of its standard input is closed) stops the copy
// it is waiting for and ends: who tries this by hand keeps the input open until the last answer.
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
#include <poll.h>
#include <signal.h>
#ifdef __linux__
#include <sys/prctl.h>
#endif
#include <sys/ioctl.h>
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

/// Something is written here when a copy has ended, see chelper_ended: -1 if there is no such pipe.
int chelper_told[2] = {-1, -1};

void chelper_ended(int) {
    int kept = errno;
    char mark = 0;
    (void) !write(chelper_told[1], &mark, 1);
    errno = kept;
}

/// Waits for the copy to end; false if how it ended cannot be told. A program that is no longer
/// asked anything, the tester being gone without having stopped it, stops its copy and ends: the
/// copy may be at a test that never ends. (On Linux the system does that by itself, see below.)
bool chelper_await(pid_t copy, int* status) {
    while (true) {
        pid_t ended = waitpid(copy, status, chelper_told[0] < 0 ? 0 : WNOHANG);
        if (ended == copy) {
            // what it has started and left behind goes with it, see chelper_serve
            kill(-copy, SIGKILL);
            return true;
        }
        if (ended < 0 && errno != EINTR) {
            return false;
        }
        if (ended < 0 || chelper_told[0] < 0) {
            continue;
        }
        // Until the copy ends or the other end of the standard input is closed: the input can
        // be read then, and there is nothing to read. (Asked for as something to read, not as a
        // closed end alone, which not every system tells of by itself.)
        struct pollfd waited[2] = {{0, POLLIN, 0}, {chelper_told[0], POLLIN, 0}};
        if (poll(waited, 2, 1000) <= 0) {
            continue;
        }
        if (waited[1].revents != 0) {
            char marks[16];
            (void) !read(chelper_told[0], marks, sizeof(marks));
        }
        if (waited[0].revents != 0) {
            int unread = 0;
            if (ioctl(0, FIONREAD, &unread) == 0 && unread > 0) {
                // a request that came before its turn: the tester sends none, somebody who tries
                // this by hand does. It is read once the copy has ended, which is waited for plainly
                while ((ended = waitpid(copy, status, 0)) < 0 && errno == EINTR) {
                }
                kill(-copy, SIGKILL);
                return ended == copy;
            }
            kill(-copy, SIGKILL);
            while (waitpid(copy, status, 0) < 0 && errno == EINTR) {
            }
            _exit(0);
        }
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
    // the end of a copy is waited for together with the end of the requests, see chelper_await
    struct sigaction told{}, before{};
    if (pipe(chelper_told) == 0) {
        for (int end : chelper_told) {
            fcntl(end, F_SETFD, FD_CLOEXEC);
            fcntl(end, F_SETFL, fcntl(end, F_GETFL) | O_NONBLOCK);
        }
        told.sa_handler = chelper_ended;
        sigemptyset(&told.sa_mask);
        told.sa_flags = SA_RESTART;
        sigaction(SIGCHLD, &told, &before);
    } else {
        chelper_told[0] = chelper_told[1] = -1;
    }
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
        // The files of the copy are opened here, and the argument looked at: what goes wrong before
        // the program has run a step is not the program failing
        char answer[4096 + 128];
        if (fields[2] != nullptr && fields[2][0] != 0 && (argc < 2 || std::strlen(fields[2]) > std::strlen(argv[1]))) {
            chelper_say("##chelper lost the argument does not fit\n");
            continue;
        }
        const char* reads = fields[0][0] != 0 ? fields[0] : "/dev/null";
        const char* prints = fields[1] != nullptr && fields[1][0] != 0 ? fields[1] : "/dev/null";
        int input = open(reads, O_RDONLY | O_CLOEXEC);
        int output = input < 0 ? -1 : open(prints, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
        if (output < 0) {
            std::snprintf(answer, sizeof(answer), "##chelper lost %.4000s could not be opened: %s\n",
                          input < 0 ? reads : prints, std::strerror(errno));
            if (input >= 0) {
                close(input);
            }
            chelper_say(answer);
            continue;
        }
        pid_t copy = fork();
        if (copy != 0) {
            close(input);
            close(output);
        }
        // The copy is a group of its own, with what it starts: stopped as one, by the tester when
        // the test takes too long or too much, and here once the copy has ended. Said by both: the
        // one that comes first to it counts
        if (copy >= 0) {
            setpgid(copy, copy);
        }
        if (copy < 0) {
            chelper_say("##chelper lost no copy of the program could be made\n");
            continue;
        }
        if (copy == 0) {
            if (chelper_told[0] >= 0) {
                // the copy is the program as it would have been started
                sigaction(SIGCHLD, &before, nullptr);
                close(chelper_told[0]);
                close(chelper_told[1]);
            }
#ifdef __linux__
            // it does not outlive the program it is a copy of
            if (prctl(PR_SET_PDEATHSIG, SIGKILL) == 0 && getppid() != server) {
                _exit(127);
            }
#endif
            // dup2 leaves what it makes open in the programs the copy starts
            if (dup2(input, 0) < 0 || dup2(output, 1) < 0) {
                _exit(126);
            }
            close(input);
            close(output);
            if (fields[2] != nullptr && fields[2][0] != 0) {
                std::strcpy(argv[1], fields[2]);
            }
            // on to main
            return;
        }
        std::snprintf(answer, sizeof(answer), "##chelper pid %ld\n", (long) copy);
        chelper_say(answer);
        int status = 0;
        if (!chelper_await(copy, &status)) {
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
