// The tester of the tasks: runs the solution of a task on its tests, each in a process of its own,
// the way a judge does, and says which passed.
//
//     chelper_tester <directory of the built programs> <directory of the task> [<program>]
//
// The programs of a task are <program> itself, the solution, called as the directory of the task
// unless it is said otherwise, and its optional parts: <program>_checker, <program>_interactor,
// <program>_run_twice, <program>_stress (prints a test to look for a failing one),
// <program>_extra_tests (prints tests that are run every time) and <program>_brute (a slow solution
// that is right). The tests are tests/<name>.in with the answer in tests/<name>.ans if it is known;
// what the solution printed is left in tests/<name>.out. The tester ends with 0 if every test passed.
//
// A run is not stopped for taking longer than the time limit: it is let run to its end, and is a
// Time Limit then. The runs nobody watches are stopped, at twice the time limit, or two seconds
// over it if that is later: the runs of a task kept as a test (CHELPER_KEPT) and the runs of the
// generated tests of a stress run. A run that holds more memory than "memoryLimit" of
// chelper.properties says (megabytes; 16384 without, none at 0) is stopped wherever it is run, and
// is a Runtime Error. A tester that is stopped (SIGINT, SIGTERM, SIGHUP), or whose launcher is
// gone, stops what it has started.
//
// How the solution is talked to, the first of these that the task has:
//
//   1. "externalInteractor" of task.json, the command line of a program of the problem setters, run
//      in the directory of the task. With {solution} in it, it is a testing tool that starts the
//      solution itself ({solution} is the command that runs it; the test is its standard input, and
//      what it prints is shown, and the last of it is the reason of a wrong answer; it may run for
//      ten times the time limit and ten seconds more).
//      Without, it is an interactor as the part below is. {input}, {output} and {answer} are the test,
//      a file it may write to and the answer of the test; an interactor whose command has none of
//      them gets the three at its end. A program named with a path is looked for in the directory
//      of the task, and PYTHONUNBUFFERED=1 is set for it, and for it only.
//   2. run_twice.cpp, an interactor (below) for a task whose solution is run several times. When it
//      accepts, what the last run of the solution printed is the output of the test: it is checked by
//      the checker, or against the answer, and left in tests/<name>.out.
//   3. interactor.cpp: started as <interactor> <the test> <a file it may write to> <the answer>, it
//      reads what the solution prints and the solution reads what it prints. Ending with 0 accepts,
//      anything else is a wrong answer, and what it said on the standard error is the reason.
//   4. "interactive": true of task.json: what is typed in the console, @@@ ends it. A solution that
//      ends with an error is a Runtime Error; nothing is checked otherwise.
//   5. Otherwise the test is the standard input of the solution, and what it prints is checked.
//
// Every interactor can have the solution ended and started again. It prints the line
//
//     ##chelper next
//
// (and flushes). The solution is then given the end of its input and waited for, the interactor is
// sent the rest of what that run printed and the line "##chelper end", and a new solution is
// started that reads what the interactor prints from then on. The time limit is for every run by
// itself, the time shown is the sum of the runs. A solution may end by itself before the interactor
// asks: the input of the interactor then stays open for one time limit more, and ends after it (at
// once, if the solution ended with an error); asking for the next run after that is a wrong answer.
//
// What the IDE asks for comes through the environment:
//     CHELPER_TEAMCITY    tests are also reported as TeamCity service messages (a test tree)
//     CHELPER_TESTS       the names of the tests to run, comma separated; all without it (and
//                         without CHELPER_EXTRA_TESTS)
//     CHELPER_SKIP_TESTS  the names of the tests that are switched off
//     CHELPER_EXTRA_TESTS the numbers of the generated tests to run, comma separated, and no others:
//                         the stored tests are then only those CHELPER_TESTS names, and a number
//                         there is no test of is a test that failed. A debugger is
//                         given a generated test so: with CHELPER_RUN_INPUTS the test is left in
//                         that directory as extra.in, with its answer, if it has one, as extra.ans
//     CHELPER_RUN_INPUTS  a directory, from where the tester is started: what an interactor sent
//                         every run of the solution on a test is left there, as <test>.<run>.in. A debugger, which starts the solution
//                         by itself, gives it that: Debug of a run twice task runs the test this
//                         way first, and then debugs one run after the other. Such a run is stopped
//                         as one nobody watches is, and what the solution printed is left there too,
//                         as <test>.out, and not by the test; nothing is left of a stress run
//     CHELPER_STRESS      generate tests until one fails, and keep that one as a test. Several are
//                         run at the same time, ten (fewer on a machine with fewer cores)
//                         unless CHELPER_STRESS_WORKERS says how many
//                         (1 to 32), each by a worker with files of its own, so the test that
//                         fails need not be the one with the smallest number. (One at a time
//                         for a task with an interactor.) Where a program can be copied as it
//                         runs (fork: Linux, macOS), the programs of the task are not started
//                         for every test: each is started once and asked for one test after
//                         another, see tools/serve.cpp, which is linked into them. A test that
//                         does not pass that way is run once more, each program started for it
//                         alone, and it is that run that is shown and kept.
//                         CHELPER_STRESS_SERVE=0 has every program started for every test.
//     CHELPER_KEPT        the task is run as a test of the project, by ctest: nobody types, so a
//                         task that is talked to in the console is skipped (the tester ends with 77),
//                         and the tests that "disabledTests" of its task.json names are not run
//
// This file belongs to the project: change it as you like.

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <filesystem>
#include <fstream>
#include <functional>
#include <iostream>
#include <memory>
#include <mutex>
#include <optional>
#include <random>
#include <set>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

#ifdef _WIN32
#define NOMINMAX
#include <windows.h>
#include <tlhelp32.h>
#ifndef PSAPI_VERSION
#define PSAPI_VERSION 2
#endif
#include <psapi.h>
#include <fcntl.h>
#include <io.h>
#else
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#ifdef __linux__
#include <sys/prctl.h>
#endif
#ifdef __APPLE__
#include <libproc.h>
#endif
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>
#endif

namespace fs = std::filesystem;

// ---------------------------------------------------------------------------------------------
// processes

/// Where a standard stream of a started program goes.
struct Stream {
    enum Kind { INHERIT, FILE, PIPE, TO_OUTPUT } kind = INHERIT;
    std::string path;

    static Stream inherit() { return {INHERIT, ""}; }
    static Stream file(const fs::path& path) { return {FILE, path.string()}; }
    static Stream pipe() { return {PIPE, ""}; }
    /// For the error stream: the same place the output goes.
    static Stream to_output() { return {TO_OUTPUT, ""}; }
};

/// Set in a thread whose work is over once it is true: a worker of a stress run, when another has
/// found the test of the run. A program the thread waits for then is stopped, see
/// Process::wait_for, and what is made of how it ended is not looked at, see run_stress.
static thread_local const std::atomic<bool>* run_over = nullptr;

#ifdef _WIN32

/// What the system said of what went wrong last.
static std::string system_error() {
    DWORD code = GetLastError();
    char text[256];
    DWORD length = FormatMessageA(FORMAT_MESSAGE_FROM_SYSTEM | FORMAT_MESSAGE_IGNORE_INSERTS, nullptr, code, 0, text,
                                  sizeof(text), nullptr);
    while (length > 0 && (text[length - 1] == '\n' || text[length - 1] == '\r' || text[length - 1] == ' ' ||
                          text[length - 1] == '.')) {
        length--;
    }
    return length > 0 ? std::string(text, length) : "error " + std::to_string(code);
}

using Handle = HANDLE;
static const Handle NO_HANDLE = nullptr;

static void close_handle(Handle& handle) {
    if (handle != NO_HANDLE) {
        CloseHandle(handle);
        handle = NO_HANDLE;
    }
}

/// Reads from a pipe; 0 at its end. A thread that is to end, see Pump, reads nothing more: its
/// waiting is ended from outside with CancelIoEx.
static long read_handle(Handle handle, char* buffer, size_t size, const std::atomic<bool>* stop = nullptr) {
    DWORD done = 0;
    if ((stop != nullptr && *stop) || !ReadFile(handle, buffer, (DWORD) size, &done, nullptr)) {
        return 0;
    }
    return (long) done;
}

static bool write_handle(Handle handle, const char* data, size_t size, const std::atomic<bool>* stop = nullptr) {
    while (size > 0) {
        DWORD done = 0;
        if ((stop != nullptr && *stop) || !WriteFile(handle, data, (DWORD) size, &done, nullptr) || done == 0) {
            return false;
        }
        data += done;
        size -= done;
    }
    return true;
}

static std::string quoted(const std::string& argument) {
    if (!argument.empty() && argument.find_first_of(" \t\"") == std::string::npos) {
        return argument;
    }
    std::string result = "\"";
    size_t backslashes = 0;
    for (char c : argument) {
        if (c == '\\') {
            backslashes++;
        } else if (c == '"') {
            result.append(backslashes * 2 + 1, '\\');
            backslashes = 0;
            result += '"';
            continue;
        } else {
            result.append(backslashes, '\\');
            backslashes = 0;
            result += c;
            continue;
        }
    }
    result.append(backslashes * 2, '\\');
    return result + "\"";
}

class Process {
public:
    /// The ends of the pipes on this side; NO_HANDLE for a stream that is not a pipe.
    Handle to_input = NO_HANDLE;
    Handle from_output = NO_HANDLE;
    Handle from_error = NO_HANDLE;

    /// With a directory the program is started there. A group is a program that is stopped together
    /// with the programs it has started itself: when it is stopped, and when it ends by itself.
    Process(const std::vector<std::string>& command, const Stream& in, const Stream& out,
            const Stream& err = Stream::inherit(), const std::string& directory = "", bool group = false,
            bool serve = false) {
        (void) serve;
        // One at a time: the ends of the files and pipes of a program are open for whatever is
        // started while they are, and a program started by another thread meanwhile would hold
        // them for as long as it runs
        static std::mutex starting;
        std::lock_guard<std::mutex> alone(starting);
        SECURITY_ATTRIBUTES inherited{sizeof(SECURITY_ATTRIBUTES), nullptr, TRUE};
        Handle child_in = GetStdHandle(STD_INPUT_HANDLE);
        Handle child_out = GetStdHandle(STD_OUTPUT_HANDLE);
        Handle child_err = GetStdHandle(STD_ERROR_HANDLE);
        std::vector<Handle> opened;
        if (in.kind == Stream::FILE) {
            child_in = CreateFileA(in.path.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE, &inherited,
                                   OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
            opened.push_back(child_in);
        } else if (in.kind == Stream::PIPE) {
            CreatePipe(&child_in, &to_input, &inherited, 0);
            SetHandleInformation(to_input, HANDLE_FLAG_INHERIT, 0);
            opened.push_back(child_in);
        }
        if (out.kind == Stream::FILE) {
            child_out = CreateFileA(out.path.c_str(), GENERIC_WRITE, FILE_SHARE_READ, &inherited, CREATE_ALWAYS,
                                    FILE_ATTRIBUTE_NORMAL, nullptr);
            opened.push_back(child_out);
        } else if (out.kind == Stream::PIPE) {
            CreatePipe(&from_output, &child_out, &inherited, 0);
            SetHandleInformation(from_output, HANDLE_FLAG_INHERIT, 0);
            opened.push_back(child_out);
        }
        if (err.kind == Stream::FILE) {
            child_err = CreateFileA(err.path.c_str(), GENERIC_WRITE, FILE_SHARE_READ, &inherited, CREATE_ALWAYS,
                                    FILE_ATTRIBUTE_NORMAL, nullptr);
            opened.push_back(child_err);
        } else if (err.kind == Stream::PIPE) {
            CreatePipe(&from_error, &child_err, &inherited, 0);
            SetHandleInformation(from_error, HANDLE_FLAG_INHERIT, 0);
            opened.push_back(child_err);
        } else if (err.kind == Stream::TO_OUTPUT) {
            child_err = child_out;
        }
        // why it could not be started, if it could not
        std::string why;
        for (Handle handle : opened) {
            if (handle == INVALID_HANDLE_VALUE && why.empty()) {
                why = "a file of its streams could not be opened: " + system_error();
            }
        }
        // Its three streams are all of the tester that is open in the program. The other threads
        // of a stress run have files open meanwhile, and those would be open in it too for as
        // long as it runs: a file of theirs could then not be written anew. Where the streams
        // cannot be named so (one the tester was started with that is not handed on), it is
        // started as ever.
#ifdef PROC_THREAD_ATTRIBUTE_HANDLE_LIST
        STARTUPINFOEXA extended{};
        STARTUPINFOA& startup = extended.StartupInfo;
        std::vector<Handle> streams;
        bool named = true;
        for (Handle handle : {child_in, child_out, child_err}) {
            DWORD flags = 0;
            if (handle == NO_HANDLE || handle == INVALID_HANDLE_VALUE || !GetHandleInformation(handle, &flags) ||
                (flags & HANDLE_FLAG_INHERIT) == 0) {
                named = false;
            } else if (std::find(streams.begin(), streams.end(), handle) == streams.end()) {
                streams.push_back(handle);
            }
        }
        std::vector<char> room;
        // the list was made, and is to be let go of
        bool listed = false;
        if (named) {
            SIZE_T size = 0;
            InitializeProcThreadAttributeList(nullptr, 1, 0, &size);
            room.resize(size);
            extended.lpAttributeList = (LPPROC_THREAD_ATTRIBUTE_LIST) room.data();
            listed = InitializeProcThreadAttributeList(extended.lpAttributeList, 1, 0, &size) != 0;
            named = listed && UpdateProcThreadAttribute(extended.lpAttributeList, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST,
                                                        streams.data(), streams.size() * sizeof(Handle), nullptr,
                                                        nullptr) != 0;
        }
        startup.cb = named ? sizeof(extended) : sizeof(startup);
#else
        STARTUPINFOA startup{};
        bool named = false;
        startup.cb = sizeof(startup);
#endif
        startup.dwFlags = STARTF_USESTDHANDLES;
        startup.hStdInput = child_in;
        startup.hStdOutput = child_out;
        startup.hStdError = child_err;
        std::string line;
        for (const std::string& argument : command) {
            line += (line.empty() ? "" : " ") + quoted(argument);
        }
        PROCESS_INFORMATION information{};
        // a program of the problem setters: if it is a Python one, what it prints is to come when it
        // is printed and in that order. It alone is told so, not what the tester starts otherwise
        std::string environment;
        if (group) {
            char* inherited_environment = GetEnvironmentStringsA();
            for (const char* entry = inherited_environment; entry != nullptr && *entry != 0;
                 entry += std::strlen(entry) + 1) {
                if (_strnicmp(entry, "PYTHONUNBUFFERED=", 17) != 0) {
                    environment.append(entry, std::strlen(entry) + 1);
                }
            }
            if (inherited_environment != nullptr) {
                FreeEnvironmentStringsA(inherited_environment);
            }
            environment += "PYTHONUNBUFFERED=1";
            environment.append(2, '\0');
            // what is in a job ends with it, and the job ends with the tester
            job = CreateJobObjectA(nullptr, nullptr);
            if (job != NO_HANDLE) {
                JOBOBJECT_EXTENDED_LIMIT_INFORMATION limits{};
                limits.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
                SetInformationJobObject(job, JobObjectExtendedLimitInformation, &limits, sizeof(limits));
            } else {
                why = "no job for it: " + system_error();
            }
        }
        if (why.empty()) {
            for (int attempt = 0; attempt < 2 && !started; attempt++) {
                DWORD flags = group ? CREATE_SUSPENDED : 0;
#ifdef PROC_THREAD_ATTRIBUTE_HANDLE_LIST
                if (named) {
                    flags |= EXTENDED_STARTUPINFO_PRESENT;
                }
#endif
                std::string asked = line;
                started = CreateProcessA(nullptr, asked.data(), nullptr, nullptr, TRUE, flags,
                                         group ? environment.data() : nullptr,
                                         directory.empty() ? nullptr : directory.c_str(), &startup, &information) != 0;
                if (!started) {
                    why = system_error();
                    if (!named) {
                        break;
                    }
                    // once more as ever: it may be the naming of the streams that was refused
                    named = false;
                    startup.cb = sizeof(startup);
                }
            }
            if (started) {
                why.clear();
            }
        }
#ifdef PROC_THREAD_ATTRIBUTE_HANDLE_LIST
        if (listed) {
            DeleteProcThreadAttributeList(extended.lpAttributeList);
        }
#endif
        if (started && group) {
            // a program that is not in its job would not be stopped with what it starts: it is not run
            if (AssignProcessToJobObject(job, information.hProcess)) {
                ResumeThread(information.hThread);
            } else {
                why = "it was not put into its job: " + system_error();
                TerminateProcess(information.hProcess, 1);
                WaitForSingleObject(information.hProcess, INFINITE);
                CloseHandle(information.hProcess);
                CloseHandle(information.hThread);
                started = false;
            }
        }
        for (Handle handle : opened) {
            if (handle != INVALID_HANDLE_VALUE && handle != NO_HANDLE) {
                CloseHandle(handle);
            }
        }
        if (started) {
            process = information.hProcess;
            CloseHandle(information.hThread);
        } else {
            not_started = why;
            description = "it could not be started: " + command[0] + " (" + why + ")";
            finished = true;
        }
    }

    Process(const Process&) = delete;

    ~Process() {
        if (!finished) {
            kill();
            wait_for(-1);
        }
        close_handle(to_input);
        close_handle(from_output);
        close_handle(from_error);
        close_handle(process);
        close_handle(job);
    }

    /// How much memory the program holds now, in bytes: the larger of what of it is in memory and
    /// what it has committed. -1 for one that has ended, and where it cannot be told.
    long long memory() const {
        if (!started || finished) {
            return -1;
        }
        PROCESS_MEMORY_COUNTERS counters;
        counters.cb = sizeof(counters);
        if (!GetProcessMemoryInfo(process, &counters, sizeof(counters))) {
            return -1;
        }
        return (long long) std::max(counters.WorkingSetSize, counters.PagefileUsage);
    }

    /// Waits for the program to finish, at most that many milliseconds; forever if negative.
    bool wait_for(long long milliseconds) {
        if (finished) {
            return true;
        }
        if (run_over == nullptr) {
            if (WaitForSingleObject(process, milliseconds < 0 ? INFINITE : (DWORD) milliseconds) != WAIT_OBJECT_0) {
                return false;
            }
        } else {
            // in short waits: the run may be over before the program is, see run_over
            auto until = std::chrono::steady_clock::now() + std::chrono::milliseconds(milliseconds);
            bool told = false;
            while (true) {
                long long left = milliseconds < 0 ? 20 : std::chrono::duration_cast<std::chrono::milliseconds>(
                    until - std::chrono::steady_clock::now()).count();
                if (WaitForSingleObject(process, (DWORD) std::max(0LL, std::min(left, 20LL))) == WAIT_OBJECT_0) {
                    break;
                }
                if (*run_over && !told) {
                    told = true;
                    kill();
                }
                if (milliseconds >= 0 && left <= 20) {
                    return false;
                }
            }
        }
        DWORD code = 0;
        GetExitCodeProcess(process, &code);
        finished = true;
        if (job != NO_HANDLE) {
            // what it has started and left behind goes with it: none of it holds a pipe open
            TerminateJobObject(job, 1);
        }
        if (code != 0) {
            char text[64];
            if (code >= 0x80000000u) {
                std::snprintf(text, sizeof(text), "exit code 0x%08lX", (unsigned long) code);
            } else {
                std::snprintf(text, sizeof(text), "exit code %lu", (unsigned long) code);
            }
            description = text;
        }
        exit_code = (int) code;
        return true;
    }

    void kill() {
        if (!finished && process != NO_HANDLE) {
            if (job != NO_HANDLE) {
                stop_started();
                TerminateJobObject(job, 1);
            }
            TerminateProcess(process, 1);
        }
    }

    bool started = false;
    bool finished = false;
    int exit_code = -1;
    /// Empty for a program that ended well, otherwise how it ended.
    std::string description;
    /// For a program that could not be started: what the system said.
    std::string not_started;

private:
    Handle process = NO_HANDLE;
    Handle job = NO_HANDLE;

    /// When a program was started, in the units of FILETIME; 0 if that is not known.
    static unsigned long long created_at(HANDLE of) {
        FILETIME created{}, exited{}, kernel{}, user{};
        if (!GetProcessTimes(of, &created, &exited, &kernel, &user)) {
            return 0;
        }
        return ((unsigned long long) created.dwHighDateTime << 32) | created.dwLowDateTime;
    }

    /// Stops the programs the program has started, and the ones those have: not every program
    /// leaves what it starts in its job (the Python of the Microsoft Store does not). Windows
    /// keeps the number of the parent of a program for ever, also when the parent is long gone and
    /// its number is given to another program: one is taken for started by another only if it
    /// was started after it.
    void stop_started() {
        struct Member {
            DWORD id;
            unsigned long long created;
            HANDLE handle;
        };
        std::vector<Member> family{{GetProcessId(process), created_at(process), nullptr}};
        if (family[0].created == 0) {
            return;
        }
        HANDLE snapshot = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
        if (snapshot == INVALID_HANDLE_VALUE) {
            return;
        }
        for (bool grown = true; grown;) {
            grown = false;
            PROCESSENTRY32 entry{};
            entry.dwSize = sizeof(entry);
            for (BOOL more = Process32First(snapshot, &entry); more; more = Process32Next(snapshot, &entry)) {
                auto is = [&](DWORD id) { return [id](const Member& member) { return member.id == id; }; };
                auto parent = std::find_if(family.begin(), family.end(), is(entry.th32ParentProcessID));
                if (parent == family.end() ||
                    std::find_if(family.begin(), family.end(), is(entry.th32ProcessID)) != family.end()) {
                    continue;
                }
                HANDLE handle = OpenProcess(PROCESS_TERMINATE | PROCESS_QUERY_LIMITED_INFORMATION, FALSE,
                                            entry.th32ProcessID);
                if (handle == nullptr) {
                    continue;
                }
                unsigned long long created = created_at(handle);
                if (created == 0 || created < parent->created) {
                    // older than the program whose number its parent had: no child of it
                    CloseHandle(handle);
                    continue;
                }
                family.push_back({entry.th32ProcessID, created, handle});
                grown = true;
            }
        }
        CloseHandle(snapshot);
        for (size_t i = 1; i < family.size(); i++) {
            TerminateProcess(family[i].handle, 1);
            CloseHandle(family[i].handle);
        }
    }
};

#else

using Handle = int;
static const Handle NO_HANDLE = -1;

static void close_handle(Handle& handle) {
    if (handle != NO_HANDLE) {
        close(handle);
        handle = NO_HANDLE;
    }
}

/// Reads from a pipe; 0 at its end. A thread that is to end, see Pump, does not wait for what
/// may never come: it looks at `stop` every now and then.
static long read_handle(Handle handle, char* buffer, size_t size, const std::atomic<bool>* stop = nullptr) {
    while (handle != NO_HANDLE) {
        if (stop != nullptr) {
            if (*stop) {
                return 0;
            }
            struct pollfd waited{handle, POLLIN, 0};
            if (poll(&waited, 1, 20) <= 0) {
                continue;
            }
        }
        ssize_t done = read(handle, buffer, size);
        if (done < 0 && errno == EINTR) {
            continue;
        }
        return done < 0 ? 0 : (long) done;
    }
    return 0;
}

/// Writes to a pipe, whose end on this side does not block: it is waited for here, see read_handle.
static bool write_handle(Handle handle, const char* data, size_t size, const std::atomic<bool>* stop = nullptr) {
    while (size > 0) {
        if (stop != nullptr && *stop) {
            return false;
        }
        ssize_t done = write(handle, data, size);
        if (done < 0 && errno == EINTR) {
            continue;
        }
        if (done < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
            struct pollfd waited{handle, POLLOUT, 0};
            poll(&waited, 1, 20);
            continue;
        }
        if (done <= 0) {
            return false;
        }
        data += done;
        size -= (size_t) done;
    }
    return true;
}

/// What the tester has started and is still running, which is stopped if the tester itself is, see
/// Process: the solution, the parts of the task and the group of a program of the setters, each as
/// kill(2) names it (the number of a program, the negative of the number of a group). A run is not
/// stopped for the time it takes, so what is left behind may run for ever. One is taken out once
/// its program has ended, when its number may be the number of something else. Looked at and
/// changed under running_mutex only: a program is started and written down here in one step, and
/// so is it waited for, its group stopped and it forgotten. The tester is never stopped in between,
/// with a program that nothing knows of or one whose number is no longer its own.
static std::vector<pid_t> running_programs;
static std::mutex running_mutex;

/// The signals that stop the tester, and the signals that were blocked when the tester was started:
/// what a program it starts is given back.
static sigset_t stop_signals, inherited_signals;

/// The tester is being stopped and is killing what it started, see await_stop: set before the first
/// of them is killed. The thread that looks after the programs goes on for a moment more, and
/// would take a program the tester has just killed for one that failed, and a stress run would
/// keep the generated test for it: it is held where it sees a program end, see Process::wait_for.
static std::atomic<bool> halting{false};

/// The directory the tester made for the files of its runs, see Task::make_scratch: a tester that
/// is stopped, which is how a stress run that finds nothing ends, takes it along. Written and read
/// with running_mutex held: the tester may be stopped as it is written.
static std::string made_scratch;

extern char** environ;

/// How a program that a signal ended is told of.
static std::string signal_told(int number) {
    const char* name = number == SIGSEGV ? " (segmentation fault)"
                       : number == SIGABRT ? " (aborted)"
                       : number == SIGFPE ? " (arithmetic error)"
                       : number == SIGKILL ? " (killed)" : "";
    return "signal " + std::to_string(number) + name;
}

/// The signals that stop the tester are blocked in every thread of it and taken by a thread that
/// does nothing else, see main: that one can wait for a program that is being started to be
/// written down, which a signal handler, run in whatever thread at whatever moment, cannot.
static void await_stop() {
    int number = 0;
    while (sigwait(&stop_signals, &number) != 0) {
    }
    halting = true;
    std::string scratch;
    {
        // no program is started after this, see Process
        std::lock_guard<std::mutex> lock(running_mutex);
        for (pid_t target : running_programs) {
            ::kill(target, SIGKILL);
        }
        scratch = made_scratch;
    }
    // twice: a thread that was writing a file there may have put it back
    for (int attempt = 0; attempt < 2 && !scratch.empty(); attempt++) {
        std::error_code ignored;
        std::filesystem::remove_all(scratch, ignored);
    }
    // and the tester ends the way the signal ends a program
    signal(number, SIG_DFL);
    sigset_t one;
    sigemptyset(&one);
    sigaddset(&one, number);
    pthread_sigmask(SIG_UNBLOCK, &one, nullptr);
    raise(number);
    _exit(128 + number);
}

/// Nothing tells a program that the one that started it is gone, and no run is stopped for its
/// time: a tester left behind by `cmake -P` or ctest that was killed, or by an IDE that crashed,
/// would run a solution that loops for ever. So a thread looks, four times a second, whether the
/// tester still has the parent it was started with, and has the tester stopped the way SIGTERM
/// stops it if not, see await_stop. A tester that was started with no parent of its own (1: it is
/// run by init, or is the first program of a container) is not looked after. The system is not
/// asked to send a signal at the death of the parent, as it is for the programs the tester starts:
/// that goes by the thread of the parent that started the tester, which in an IDE may end long
/// before the IDE does. Nothing of the kind is done on Windows, where the IDE and the extension
/// stop the whole tree of the tester.
static void watch_launcher() {
    pid_t launcher = getppid();
    if (launcher <= 1) {
        return;
    }
    std::thread([launcher] {
        while (getppid() == launcher) {
            std::this_thread::sleep_for(std::chrono::milliseconds(250));
        }
        // to the tester and not to this thread, which keeps the signal from itself as every
        // thread but the one that waits for it does
        ::kill(getpid(), SIGTERM);
    }).detach();
}

/// How much memory a running program holds, in bytes: what of it is in memory and, on Linux, what
/// of it was swapped out. -1 where it cannot be told.
struct Held {
    long long of(pid_t process) {
#ifdef __linux__
        // and what of it was swapped out: a machine with little memory does not let a solution
        // grow past the limit unseen. A program that is ending has neither line any more
        std::ifstream status("/proc/" + std::to_string(process) + "/status");
        std::string line;
        long long resident = -1, swapped = 0;
        while (std::getline(status, line)) {
            if (line.compare(0, 6, "VmRSS:") == 0) {
                resident = std::atoll(line.c_str() + 6);
            } else if (line.compare(0, 7, "VmSwap:") == 0) {
                swapped = std::atoll(line.c_str() + 7);
            }
        }
        return resident < 0 ? -1 : (resident + swapped) * 1024;
#elif defined(__APPLE__)
        // asked of the system itself: no program is started for it
        struct rusage_info_v2 usage{};
        if (proc_pid_rusage(process, RUSAGE_INFO_V2, (rusage_info_t*) &usage) != 0) {
            return -1;
        }
        return (long long) usage.ri_resident_size;
#else
        // no /proc: ps is asked, which takes its time, so not more often than four times a second
        auto now = std::chrono::steady_clock::now();
        if (process == asked_of && now - asked < std::chrono::milliseconds(250)) {
            return told;
        }
        asked = now;
        asked_of = process;
        told = -1;
        std::string command = "ps -o rss= -p " + std::to_string(process) + " 2>/dev/null";
        // no program is started while ps is asked: the pipe it answers through would be left
        // open in that program, see closing_pipe
        std::lock_guard<std::mutex> lock(running_mutex);
        if (FILE* answered = popen(command.c_str(), "r")) {
            char text[64] = {0};
            if (fgets(text, sizeof(text), answered) != nullptr && std::atoll(text) > 0) {
                told = std::atoll(text) * 1024;
            }
            pclose(answered);
        }
        return told;
#endif
    }

#if !defined(__linux__) && !defined(__APPLE__)
private:
    std::chrono::steady_clock::time_point asked;
    pid_t asked_of = -1;
    long long told = -1;
#endif
};

/// A pipe neither end of which is left open in a program the tester starts. In one step: programs are
/// started by several threads at once (see run_stress), and an end that is open for a moment without
/// being marked so is left open in a program another thread starts in that moment. That program may
/// run for as long as the tester does, and the reader of the pipe never sees its end.
static bool closing_pipe(int ends[2]) {
#ifdef __linux__
    return pipe2(ends, O_CLOEXEC) == 0;
#else
    // no program is started with this held, see Process
    std::lock_guard<std::mutex> lock(running_mutex);
    if (pipe(ends) != 0) {
        return false;
    }
    fcntl(ends[0], F_SETFD, FD_CLOEXEC);
    fcntl(ends[1], F_SETFD, FD_CLOEXEC);
    return true;
#endif
}

class Process {
public:
    /// The ends of the pipes on this side; NO_HANDLE for a stream that is not a pipe.
    Handle to_input = NO_HANDLE;
    Handle from_output = NO_HANDLE;
    Handle from_error = NO_HANDLE;

    /// With a directory the program is started there. A group is a program that is stopped together
    /// with the programs it has started itself: when it is stopped, and when it ends by itself. One
    /// that is to serve is told so, see Server.
    Process(const std::vector<std::string>& command, const Stream& in, const Stream& out,
            const Stream& err = Stream::inherit(), const std::string& directory = "", bool group = false,
            bool serve = false)
        : group(group) {
        int child_in = -1, child_out = -1, child_err = -1;
        // a stream that cannot be made: the program is not started with what the tester has in its place
        std::string unmade;
        auto made = [&](int descriptor, const std::string& what) {
            if (descriptor < 0 && unmade.empty()) {
                unmade = what + ": " + std::strerror(errno);
            }
            return descriptor;
        };
        // every descriptor is closed in the programs started: an end of a pipe left open in another
        // program would keep its reader from ever seeing the end
        if (in.kind == Stream::FILE) {
            child_in = made(open(in.path.c_str(), O_RDONLY | O_CLOEXEC), in.path);
        } else if (in.kind == Stream::PIPE) {
            int ends[2];
            if (made(closing_pipe(ends) ? 0 : -1, "a pipe") == 0) {
                // this end only: the program reads its input as ever
                fcntl(ends[1], F_SETFL, fcntl(ends[1], F_GETFL) | O_NONBLOCK);
                child_in = ends[0];
                to_input = ends[1];
            }
        }
        if (out.kind == Stream::FILE) {
            child_out = made(open(out.path.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644), out.path);
        } else if (out.kind == Stream::PIPE) {
            int ends[2];
            if (made(closing_pipe(ends) ? 0 : -1, "a pipe") == 0) {
                from_output = ends[0];
                child_out = ends[1];
            }
        }
        if (err.kind == Stream::FILE) {
            child_err = made(open(err.path.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644), err.path);
        } else if (err.kind == Stream::PIPE) {
            int ends[2];
            if (made(closing_pipe(ends) ? 0 : -1, "a pipe") == 0) {
                from_error = ends[0];
                child_err = ends[1];
            }
        }
        if (!unmade.empty()) {
            for (int descriptor : {child_in, child_out, child_err}) {
                if (descriptor != -1) {
                    close(descriptor);
                }
            }
            close_handle(to_input);
            close_handle(from_output);
            close_handle(from_error);
            not_started = unmade;
            description = "it could not be started: " + command[0] + " (" + unmade + ")";
            finished = true;
            return;
        }
        std::vector<char*> arguments;
        for (const std::string& argument : command) {
            arguments.push_back(const_cast<char*>(argument.c_str()));
        }
        arguments.push_back(nullptr);
        // a program of the problem setters: if it is a Python one, what it prints is to come when it
        // is printed and in that order. It alone is told so, not what the tester starts otherwise.
        // Made here: between fork and exec nothing is allocated
        std::vector<std::string> entries;
        std::vector<char*> environment;
        if (group || serve) {
            for (char** entry = environ; entry != nullptr && *entry != nullptr; entry++) {
                if (std::strncmp(*entry, "PYTHONUNBUFFERED=", 17) != 0 || serve) {
                    entries.push_back(*entry);
                }
            }
            entries.push_back(serve ? "CHELPER_SERVE=1" : "PYTHONUNBUFFERED=1");
            for (std::string& entry : entries) {
                environment.push_back(entry.data());
            }
            environment.push_back(nullptr);
        }
        // A program that cannot be started says so through this pipe, which is closed by a program
        // that was: one that ends with 127 by itself is not taken for one that was never there.
        int failure[2] = {-1, -1};
        if (!closing_pipe(failure)) {
            failure[0] = failure[1] = -1;
        }
        std::fflush(stdout);
        std::fflush(stderr);
        // the program is written down before the tester can be stopped, see running_programs
        std::unique_lock<std::mutex> registering(running_mutex);
        if (halting) {
            // The tester is being stopped and has killed what it had started: a program started now
            // would be left behind. The thread that stops the tester ends it in a moment
            registering.unlock();
            while (true) {
                std::this_thread::sleep_for(std::chrono::milliseconds(10));
            }
        }
#ifdef __linux__
        pid_t tester = getpid();
#endif
        process = fork();
        int fork_error = errno;
        if (process == 0) {
#ifdef __linux__
            // It ends when the tester does, however the tester ends: one that is killed outright
            // gets to stop nothing itself, so the system is asked to. (It is the thread that
            // started the program whose end counts: a thread of the tester that starts a program
            // lives for as long as the program does.) Where that cannot be asked for, it runs as before
            if (prctl(PR_SET_PDEATHSIG, SIGKILL) == 0 && getppid() != tester) {
                // the tester ended before it was asked for: nothing would tell of it later
                _exit(127);
            }
#endif
            // the tester keeps the signals that stop it from its threads: its programs get them as ever
            sigprocmask(SIG_SETMASK, &inherited_signals, nullptr);
            if (child_in != -1) {
                dup2(child_in, 0);
            }
            if (child_out != -1) {
                dup2(child_out, 1);
            }
            if (child_err != -1) {
                dup2(child_err, 2);
            } else if (err.kind == Stream::TO_OUTPUT) {
                dup2(1, 2);
            }
            signal(SIGPIPE, SIG_DFL);
            signal(SIGINT, SIG_DFL);
            signal(SIGTERM, SIG_DFL);
            signal(SIGHUP, SIG_DFL);
            if (group) {
                setpgid(0, 0);
            }
            if (directory.empty() || chdir(directory.c_str()) == 0) {
                if (!environment.empty()) {
                    environ = environment.data();
                }
                // A program that is not a path is looked for where the shell would. One that is a
                // path is not: looking takes a lock of the C library on some systems, which another
                // thread of the tester may have held when this copy of it was made
                if (std::strchr(arguments[0], '/') != nullptr) {
                    execv(arguments[0], arguments.data());
                    if (errno == ENOEXEC) {
                        // a script with no line that says what runs it: the shell does, as ever
                        execvp(arguments[0], arguments.data());
                    }
                } else {
                    execvp(arguments[0], arguments.data());
                }
            }
            int error = errno;
            if (failure[1] != -1) {
                (void) !write(failure[1], &error, sizeof(error));
            }
            _exit(127);
        }
        if (process > 0) {
            if (group) {
                setpgid(process, process);
            }
            running_programs.push_back(group ? -process : process);
        }
        registering.unlock();
        for (int descriptor : {child_in, child_out, child_err, failure[1]}) {
            if (descriptor != -1) {
                close(descriptor);
            }
        }
        // the end of the pipe with nothing in it: the program is running
        int error = 0;
        bool failed = process < 0;
        if (failed) {
            error = fork_error;
        } else if (failure[0] != -1) {
            ssize_t got;
            do {
                got = read(failure[0], &error, sizeof(error));
            } while (got < 0 && errno == EINTR);
            failed = got == (ssize_t) sizeof(error);
        }
        if (failure[0] != -1) {
            close(failure[0]);
        }
        if (failed) {
            if (process > 0) {
                int status = 0;
                // it is on its way out by itself, and is not waited for long
                std::lock_guard<std::mutex> forgetting(running_mutex);
                while (waitpid(process, &status, 0) < 0 && errno == EINTR) {
                }
                forget();
            }
            close_handle(to_input);
            close_handle(from_output);
            close_handle(from_error);
            not_started = std::strerror(error);
            description = "it could not be started: " + command[0] + " (" + not_started + ")";
            finished = true;
        } else {
            started = true;
        }
    }

    Process(const Process&) = delete;

    ~Process() {
        if (!finished) {
            kill();
            wait_for(-1);
        }
        close_handle(to_input);
        close_handle(from_output);
        close_handle(from_error);
    }

    /// How much memory the program holds now, see Held. -1 for one that has ended, and where it
    /// cannot be told.
    long long memory() {
        if (!started || finished || process <= 0) {
            return -1;
        }
        return held.of(process);
    }

    /// Waits for the program to finish, at most that many milliseconds; forever if negative.
    bool wait_for(long long milliseconds) {
        if (finished) {
            return true;
        }
        auto until = std::chrono::steady_clock::now() + std::chrono::milliseconds(milliseconds);
        long long pause = 50;
        bool told_over = false;
        while (true) {
            int status = 0;
            // The status of a program is taken, its group stopped and the program forgotten in one
            // step, see running_programs. So it is not waited for with the lock held: it is waited
            // for without its status being taken, and that is taken then
            std::unique_lock<std::mutex> taking(running_mutex, std::defer_lock);
            if (milliseconds < 0) {
                siginfo_t information{};
                while (waitid(P_PID, (id_t) process, &information, WEXITED | WNOWAIT) < 0 && errno == EINTR) {
                }
            }
            taking.lock();
            pid_t result = waitpid(process, &status, WNOHANG);
            if (result == process && halting) {
                // The tester is being stopped and has killed what it started: a program that ended
                // by that did nothing wrong, and no verdict is made of it, no test kept for it.
                // The thread that stops the tester ends it in a moment
                taking.unlock();
                while (true) {
                    std::this_thread::sleep_for(std::chrono::milliseconds(10));
                }
            }
            if (result == process) {
                finished = true;
                if (group) {
                    // What it has started and left behind goes with it: none of it holds a pipe open.
                    // Now, and never later: once the program is gone its number, which is the
                    // number of the group, may be given to something else
                    ::kill(-process, SIGKILL);
                }
                forget();
                if (WIFSIGNALED(status)) {
                    int number = WTERMSIG(status);
                    description = signal_told(number);
                    exit_code = 128 + number;
                } else {
                    exit_code = WEXITSTATUS(status);
                    if (exit_code != 0) {
                        description = "exit code " + std::to_string(exit_code);
                    }
                }
                return true;
            }
            if (result < 0 && errno != EINTR) {
                finished = true;
                forget();
                description = "it was lost";
                return true;
            }
            taking.unlock();
            if (milliseconds < 0) {
                continue;
            }
            if (run_over != nullptr && *run_over && !told_over) {
                // the run is over before the program is: it ends in a moment
                told_over = true;
                kill();
            }
            if (std::chrono::steady_clock::now() >= until) {
                return false;
            }
            std::this_thread::sleep_for(std::chrono::microseconds(pause));
            pause = std::min(pause * 2, 2000LL);
        }
    }

    void kill() {
        if (!finished && process > 0) {
            ::kill(group ? -process : process, SIGKILL);
        }
    }

    bool started = false;
    bool finished = false;
    int exit_code = -1;
    /// Empty for a program that ended well, otherwise how it ended.
    std::string description;
    /// For a program that could not be started: what the system said.
    std::string not_started;

private:
    pid_t process = -1;
    bool group = false;
    Held held;

    /// The program has ended: there is nothing to stop any more, here or when the tester is stopped.
    /// Called with running_mutex held.
    void forget() {
        for (pid_t target : {process, (pid_t) -process}) {
            auto written = std::find(running_programs.begin(), running_programs.end(), target);
            if (written != running_programs.end()) {
                running_programs.erase(written);
            }
        }
        group = false;
    }
};

#endif

// ---------------------------------------------------------------------------------------------
// printing

static const char* BLUE = "\x1B[36m";
static const char* RED = "\x1B[31m";
static const char* GREEN = "\x1B[32m";
static const char* DEF = "\x1B[0m";
static const char* LINE = "=====================================================";

static std::mutex print_mutex;

/// Set while generated tests are run: what the solution says on the way is not shown.
static bool quiet = false;

/// Set while generated tests are run, see run_stress: nobody watches a single one of them, so a run
/// is stopped for taking too long there too.
static bool stopping = false;

static bool has_environment(const char* name) {
    return std::getenv(name) != nullptr;
}

static std::vector<std::string> names_from(const char* variable) {
    std::vector<std::string> names;
    const char* value = std::getenv(variable);
    if (value == nullptr) {
        return names;
    }
    std::stringstream stream(value);
    std::string name;
    while (std::getline(stream, name, ',')) {
        size_t from = name.find_first_not_of(" \t");
        size_t to = name.find_last_not_of(" \t");
        if (from != std::string::npos) {
            names.push_back(name.substr(from, to - from + 1));
        }
    }
    return names;
}

static bool ide() {
    static bool value = has_environment("CHELPER_TEAMCITY");
    return value;
}

/// Prints a TeamCity service message; does nothing outside the IDE.
static void ide_message(const std::string& message,
                        const std::vector<std::pair<std::string, std::string>>& attributes) {
    if (!ide()) {
        return;
    }
    std::string line = "##teamcity[" + message;
    for (const auto& [key, value] : attributes) {
        line += " " + key + "='";
        for (char c : value) {
            switch (c) {
                case '|': line += "||"; break;
                case '\'': line += "|'"; break;
                case '\n': line += "|n"; break;
                case '\r': line += "|r"; break;
                case '[': line += "|["; break;
                case ']': line += "|]"; break;
                default: line += c;
            }
        }
        line += "'";
    }
    std::lock_guard<std::mutex> lock(print_mutex);
    std::cout << line << "]" << std::endl;
}

/// At most this much of an input, an answer or an output is printed.
static const size_t PRINT_LIMIT = 2000;

/// The first PRINT_LIMIT characters of a text, with "..." after them if there are more. Characters
/// are counted, not bytes: one of UTF-8 that takes several bytes is never cut in two.
static std::string trimmed(const std::string& text) {
    if (text.size() <= PRINT_LIMIT) {
        return text;
    }
    size_t characters = 0;
    for (size_t at = 0; at < text.size(); at++) {
        // a byte that goes on with a character does not start one
        if (((unsigned char) text[at] & 0xC0) != 0x80 && characters++ == PRINT_LIMIT) {
            return text.substr(0, at) + "...";
        }
    }
    return text;
}

static std::string seconds(long long milliseconds) {
    char text[32];
    std::snprintf(text, sizeof(text), "%.3f", (double) milliseconds / 1000.0);
    return text;
}

// ---------------------------------------------------------------------------------------------
// files

static std::optional<std::string> read_file(const fs::path& path) {
    std::ifstream stream(path, std::ios::binary);
    if (!stream) {
        return std::nullopt;
    }
    std::stringstream content;
    content << stream.rdbuf();
    // a program on Windows ends its lines with a carriage return too: what is shown and compared has none
    std::string text = content.str();
    std::string unified;
    unified.reserve(text.size());
    for (size_t at = 0; at < text.size(); at++) {
        if (text[at] != '\r' || at + 1 >= text.size() || text[at + 1] != '\n') {
            unified.push_back(text[at]);
        }
    }
    return unified;
}

/// Writes a file. Returns what went wrong, as "<the file> could not be written: <why>"; empty if
/// nothing did.
static std::string write_file(const fs::path& path, const std::string& content) {
    errno = 0;
    std::ofstream stream(path, std::ios::binary);
    if (stream) {
        stream << content;
        stream.close();
    }
    if (!stream) {
        return path.string() + " could not be written: " + (errno != 0 ? std::strerror(errno) : "it cannot be opened");
    }
    return "";
}

/// A code point as UTF-8.
static void append_utf8(std::string& to, unsigned long code) {
    if (code < 0x80) {
        to += (char) code;
    } else if (code < 0x800) {
        to += (char) (0xC0 | (code >> 6));
        to += (char) (0x80 | (code & 0x3F));
    } else if (code < 0x10000) {
        to += (char) (0xE0 | (code >> 12));
        to += (char) (0x80 | ((code >> 6) & 0x3F));
        to += (char) (0x80 | (code & 0x3F));
    } else {
        to += (char) (0xF0 | (code >> 18));
        to += (char) (0x80 | ((code >> 12) & 0x3F));
        to += (char) (0x80 | ((code >> 6) & 0x3F));
        to += (char) (0x80 | (code & 0x3F));
    }
}

/// The four hexadecimal digits at `at` of a text as a number; false if they are not there.
static bool hex4(const std::string& text, size_t at, unsigned long& code) {
    if (at + 4 > text.size()) {
        return false;
    }
    code = 0;
    for (size_t i = at; i < at + 4; i++) {
        char c = text[i];
        int digit = c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10
                    : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
        if (digit < 0) {
            return false;
        }
        code = code * 16 + (unsigned long) digit;
    }
    return true;
}

/// A \uXXXX whose u is at `at`, as UTF-8, the two halves of a pair put together; `at` is left on
/// the last character that was read. False if it is none.
static bool unicode_escape(const std::string& text, size_t& at, std::string& to) {
    unsigned long code = 0, low = 0;
    if (!hex4(text, at + 1, code)) {
        return false;
    }
    at += 4;
    if (code >= 0xD800 && code < 0xDC00 && text.compare(at + 1, 2, "\\u") == 0 && hex4(text, at + 3, low) &&
        low >= 0xDC00 && low < 0xE000) {
        code = 0x10000 + ((code - 0xD800) << 10) + (low - 0xDC00);
        at += 6;
    }
    append_utf8(to, code);
    return true;
}

/// As much of JSON as the tester reads: task.json, the description of a task.
struct Json {
    enum Kind { OTHER, BOOLEAN, NUMBER, STRING, ARRAY, OBJECT } kind = OTHER;
    bool boolean = false;
    double number = 0;
    std::string text;
    std::vector<Json> items;
    std::vector<std::pair<std::string, Json>> members;

    /// The value of a key of an object, the first if there are several; null if there is none.
    const Json* get(const std::string& key) const {
        for (const auto& [name, value] : members) {
            if (name == key) {
                return &value;
            }
        }
        return nullptr;
    }

    /// The value a text is, if it is one and nothing else.
    static std::optional<Json> parse(const std::string& text) {
        size_t at = text.compare(0, 3, "\xEF\xBB\xBF") == 0 ? 3 : 0;
        Json result;
        if (!value(text, at, result, 0)) {
            return std::nullopt;
        }
        blank(text, at);
        return at == text.size() ? std::optional<Json>(result) : std::nullopt;
    }

private:
    static void blank(const std::string& text, size_t& at) {
        while (at < text.size() && (text[at] == ' ' || text[at] == '\t' || text[at] == '\r' || text[at] == '\n')) {
            at++;
        }
    }

    static bool string(const std::string& text, size_t& at, std::string& result) {
        if (at >= text.size() || text[at] != '"') {
            return false;
        }
        for (at++; at < text.size() && text[at] != '"'; at++) {
            if ((unsigned char) text[at] < 0x20) {
                return false;
            }
            if (text[at] != '\\') {
                result += text[at];
                continue;
            }
            if (++at == text.size()) {
                return false;
            }
            switch (text[at]) {
                case 'n': result += '\n'; break;
                case 't': result += '\t'; break;
                case 'r': result += '\r'; break;
                case 'b': result += '\b'; break;
                case 'f': result += '\f'; break;
                case '"': case '\\': case '/': result += text[at]; break;
                case 'u':
                    if (!unicode_escape(text, at, result)) {
                        return false;
                    }
                    break;
                default: return false;
            }
        }
        return at++ < text.size();
    }

    static bool value(const std::string& text, size_t& at, Json& result, int depth) {
        blank(text, at);
        if (at >= text.size() || depth > 200) {
            return false;
        }
        char c = text[at];
        if (c == '"') {
            result.kind = STRING;
            return string(text, at, result.text);
        }
        if (c == '{' || c == '[') {
            result.kind = c == '{' ? OBJECT : ARRAY;
            char close = c == '{' ? '}' : ']';
            at++;
            blank(text, at);
            if (at < text.size() && text[at] == close) {
                at++;
                return true;
            }
            while (true) {
                Json item;
                std::string key;
                if (c == '{') {
                    blank(text, at);
                    if (!string(text, at, key)) {
                        return false;
                    }
                    blank(text, at);
                    if (at >= text.size() || text[at++] != ':') {
                        return false;
                    }
                }
                if (!value(text, at, item, depth + 1)) {
                    return false;
                }
                if (c == '{') {
                    result.members.emplace_back(std::move(key), std::move(item));
                } else {
                    result.items.push_back(std::move(item));
                }
                blank(text, at);
                if (at < text.size() && text[at] == close) {
                    at++;
                    return true;
                }
                if (at >= text.size() || text[at++] != ',') {
                    return false;
                }
            }
        }
        for (const char* word : {"true", "false", "null"}) {
            if (text.compare(at, std::strlen(word), word) == 0) {
                at += std::strlen(word);
                result.kind = word[0] == 'n' ? OTHER : BOOLEAN;
                result.boolean = word[0] == 't';
                return true;
            }
        }
        size_t end = text.find_first_not_of("+-0123456789.eE", at);
        std::string digits = text.substr(at, end == std::string::npos ? end : end - at);
        char* stopped = nullptr;
        result.number = std::strtod(digits.c_str(), &stopped);
        if (digits.empty() || !(c == '-' || (c >= '0' && c <= '9')) || *stopped != 0) {
            return false;
        }
        result.kind = NUMBER;
        at += digits.size();
        return true;
    }
};

/// A text of a file of the project, which is UTF-8, as the names of files are here: on Windows the
/// tester has them in the code page of the system, as it is given them.
static std::string native(const std::string& text) {
#ifdef _WIN32
    if (GetACP() != CP_UTF8 && !text.empty()) {
        std::wstring wide(text.size(), L'\0');
        int length = MultiByteToWideChar(CP_UTF8, 0, text.data(), (int) text.size(), wide.data(), (int) wide.size());
        std::string result((size_t) length * 4 + 1, '\0');
        int size = WideCharToMultiByte(CP_ACP, 0, wide.data(), length, result.data(), (int) result.size(), nullptr,
                                       nullptr);
        if (length > 0 && size > 0) {
            result.resize((size_t) size);
            return result;
        }
    }
#endif
    return text;
}

/// The value of a line of a .properties file, as Java writes one and reads it: the white space
/// before it is not of it, nor is the white space after it that no backslash stands before; then
/// \uXXXX is the character with that number (two of them a pair, if they are the halves of one),
/// \t, \n, \r and \f are what they are in Java, and a backslash before anything else is dropped.
static std::string properties_value(std::string raw) {
    // the end of a line that ends with \r\n is not of the value, whatever stands before it
    if (!raw.empty() && raw.back() == '\r') {
        raw.pop_back();
    }
    const char* blank = " \t\r\f";
    size_t from = raw.find_first_not_of(blank), to = raw.find_last_not_of(blank);
    if (from == std::string::npos) {
        return "";
    }
    // a blank that a backslash stands before, one that is not itself escaped, is of the value
    size_t backslashes = 0;
    while (to + 1 - backslashes > from && raw[to - backslashes] == '\\') {
        backslashes++;
    }
    if (backslashes % 2 == 1 && to + 1 < raw.size()) {
        to++;
    }
    std::string text = raw.substr(from, to - from + 1), result;
    for (size_t at = 0; at < text.size(); at++) {
        if (text[at] != '\\') {
            result += text[at];
            continue;
        }
        if (++at == text.size()) {
            break;
        }
        switch (text[at]) {
            case 't': result += '\t'; break;
            case 'n': result += '\n'; break;
            case 'r': result += '\r'; break;
            case 'f': result += '\f'; break;
            case 'u':
                if (unicode_escape(text, at, result)) {
                    break;
                }
                [[fallthrough]];
            default: result += text[at];
        }
    }
    return result;
}

/// The arguments of a command line, split the way a POSIX shell splits it: at the spaces and tabs
/// (and at nothing else: a line end is a character of an argument) that are not between quotes. Between single quotes everything is as it is written; between double
/// quotes a backslash takes the " or \ after it as it is and is itself kept before anything else;
/// outside quotes it takes the character after it, whatever that is. On Windows, where it is a part
/// of every path, a backslash is an ordinary character except before a ". A quote that is not
/// closed is an error: false is returned, and `problem` says so.
static bool split_command(const std::string& line, std::vector<std::string>& arguments, std::string& problem) {
    std::string argument;
    bool any = false;
    char quote = 0;
    for (size_t i = 0; i < line.size(); i++) {
        char c = line[i];
        char next = i + 1 < line.size() ? line[i + 1] : 0;
#ifdef _WIN32
        bool escapes = c == '\\' && next == '"' && quote != '\'';
#else
        bool escapes = c == '\\' && next != 0 && (quote == 0 || (quote == '"' && (next == '"' || next == '\\')));
#endif
        if (escapes) {
            argument += next;
            any = true;
            i++;
        } else if (quote != 0) {
            if (c == quote) {
                quote = 0;
            } else {
                argument += c;
            }
        } else if (c == '"' || c == '\'') {
            quote = c;
            any = true;
        } else if (c == ' ' || c == '\t') {
            if (any) {
                arguments.push_back(argument);
            }
            argument.clear();
            any = false;
        } else {
            argument += c;
            any = true;
        }
    }
    if (quote != 0) {
        arguments.clear();
        problem = "no closing quotation";
        return false;
    }
    if (any) {
        arguments.push_back(argument);
    }
    return true;
}

/// The extensions of the files of a test and the memory limit, from the chelper.properties of the
/// project.
struct Layout {
    std::string input = ".in";
    std::string answer = ".ans";
    /// How much memory a solution may use here, in megabytes, "memoryLimit": one that uses more is
    /// stopped. No limit of a task: it keeps a solution that goes wrong from taking all the memory
    /// there is. 0 is no limit.
    long long memory_limit = 16384;

    /// The chelper.properties of the project the task is in: the first one found on the way up from
    /// the directory the task is in to the root, however far that is. Not one in the directory of
    /// the task itself: a file of a task, restored from an archive say, does not set up the tester.
    explicit Layout(const fs::path& task) {
        fs::path directory = fs::absolute(task).lexically_normal();
        if (!directory.has_filename()) {
            // the path ended with a separator: this is the directory of the task, named plainly
            directory = directory.parent_path();
        }
        while (directory.has_parent_path() && directory.parent_path() != directory) {
            directory = directory.parent_path();
            std::optional<std::string> properties = read_file(directory / "chelper.properties");
            if (properties) {
                std::stringstream lines(*properties);
                std::string line;
                while (std::getline(lines, line)) {
                    size_t at = line.find_first_of("=:");
                    if (at == std::string::npos || line[0] == '#' || line[0] == '!') {
                        continue;
                    }
                    auto strip = [](std::string text) {
                        size_t from = text.find_first_not_of(" \t\r");
                        size_t to = text.find_last_not_of(" \t\r");
                        return from == std::string::npos ? std::string() : text.substr(from, to - from + 1);
                    };
                    std::string key = strip(line.substr(0, at));
                    std::string value = native(properties_value(line.substr(at + 1)));
                    if (key == "memoryLimit") {
                        // The one rule every reader of chelper.properties has: with the ASCII white
                        // space around it gone it is one to eight ASCII digits, and anything else
                        // (no value, a sign, a separator between the digits, more digits) is the
                        // default
                        const char* blank = " \t\n\r\v\f";
                        size_t from = value.find_first_not_of(blank), to = value.find_last_not_of(blank);
                        std::string digits = from == std::string::npos ? "" : value.substr(from, to - from + 1);
                        bool number = !digits.empty() && digits.size() <= 8 &&
                                      digits.find_first_not_of("0123456789") == std::string::npos;
                        memory_limit = number ? std::stoll(digits) : 16384;
                        continue;
                    }
                    if (value.empty()) {
                        continue;
                    }
                    if (key == "inputExtension") {
                        input = value;
                    } else if (key == "answerExtension") {
                        answer = value;
                    }
                }
                return;
            }
        }
    }
};

/// Numbered tests by number, then the rest by name with the numbers in them compared as numbers.
static bool test_order(const std::string& a, const std::string& b) {
    auto number = [](const std::string& name) {
        return !name.empty() && std::all_of(name.begin(), name.end(), [](char c) { return c >= '0' && c <= '9'; });
    };
    if (number(a) != number(b)) {
        return number(a);
    }
    size_t i = 0, j = 0;
    while (i < a.size() && j < b.size()) {
        if (std::isdigit((unsigned char) a[i]) && std::isdigit((unsigned char) b[j])) {
            size_t start_a = i, start_b = j;
            while (i < a.size() && std::isdigit((unsigned char) a[i])) i++;
            while (j < b.size() && std::isdigit((unsigned char) b[j])) j++;
            std::string value_a = a.substr(start_a, i - start_a), value_b = b.substr(start_b, j - start_b);
            value_a.erase(0, std::min(value_a.find_first_not_of('0'), value_a.size() - 1));
            value_b.erase(0, std::min(value_b.find_first_not_of('0'), value_b.size() - 1));
            if (value_a.size() != value_b.size()) {
                return value_a.size() < value_b.size();
            }
            if (value_a != value_b) {
                return value_a < value_b;
            }
        } else {
            if (a[i] != b[j]) {
                return a[i] < b[j];
            }
            i++;
            j++;
        }
    }
    return a.size() - i < b.size() - j;
}

// ---------------------------------------------------------------------------------------------
// the task

struct Verdict {
    enum Kind { OK, WRONG_ANSWER, TIME_LIMIT, RUNTIME_ERROR } kind = OK;
    std::string message;
    long long milliseconds = 0;
    /// What the solution printed, if that is the output of the test: what is checked.
    std::optional<std::string> output;
};

struct Task {
    std::string name;
    fs::path directory;
    fs::path tests;
    Layout layout;
    long long time_limit = 2000;
    /// How the solution is talked to, see the top of the file.
    enum Interaction { CLASSIC, CONSOLE, INTERACTOR, RUN_TWICE, EXTERNAL, TOOL, BROKEN } interaction = CLASSIC;
    std::string solution, checker, interactor, run_twice, stress, extra_tests, brute;
    /// The arguments of the externalInteractor of task.json, the placeholders still in them.
    std::vector<std::string> external;
    /// For BROKEN, an externalInteractor that is no command: what every test says, a wrong answer.
    std::string external_problem;
    /// The tests task.json says are switched off, "disabledTests": what a task that is kept as a
    /// test of the project goes by, see run_stored.
    std::vector<std::string> disabled;
    /// Why task.json could not be read, if it is there and could not: nothing of it is used then.
    std::string description_problem;
    /// A directory for the files of a run, gone when the task is; and whether the tester made it
    /// itself, see make_scratch: only then is it its to remove.
    fs::path scratch;
    bool scratch_made = false;

    Task(const fs::path& programs, const fs::path& directory, const std::string& program_name)
        : name(fs::absolute(directory).lexically_normal().filename().string()), directory(directory),
          tests(directory / "tests"), layout(directory) {
        if (name.empty()) {
            name = fs::absolute(directory).lexically_normal().parent_path().filename().string();
        }
        const std::string base = program_name.empty() ? name : program_name;
#ifdef _WIN32
        const std::string suffix = ".exe";
#else
        const std::string suffix;
#endif
        auto program = [&](const std::string& part, bool required) {
            fs::path path = programs / (base + (part.empty() ? "" : "_" + part) + suffix);
            // a part whose source is gone is not a part, whatever is left of an earlier build
            bool there = fs::exists(path) && (required || fs::exists(directory / (part + ".cpp")));
            return there ? fs::absolute(path).string() : std::string();
        };
        solution = program("", true);
        checker = program("checker", false);
        interactor = program("interactor", false);
        run_twice = program("run_twice", false);
        stress = program("stress", false);
        extra_tests = program("extra_tests", false);
        brute = program("brute", false);
        // The description of the task. One that is not there says nothing; one that is there and
        // cannot be read says nothing either, none of it, and that is said, see main
        Json described;
        described.kind = Json::OBJECT;
        std::error_code missing;
        if (fs::symlink_status(directory / "task.json", missing).type() != fs::file_type::not_found && !missing) {
            errno = 0;
            std::ifstream stream(directory / "task.json", std::ios::binary);
            int error = errno;
            std::stringstream content;
            if (stream) {
                content << stream.rdbuf();
            }
            std::optional<Json> parsed = stream ? Json::parse(content.str()) : std::nullopt;
            if (!stream) {
                description_problem = error != 0 ? std::strerror(error) : "it cannot be opened";
            } else if (!parsed || parsed->kind != Json::OBJECT) {
                description_problem = "it is not a JSON object";
            } else {
                described = *parsed;
            }
        }
        const Json* limit = described.get("timeLimit");
        if (limit != nullptr && limit->kind == Json::NUMBER && limit->number < 1e15) {
            time_limit = std::max(1LL, (long long) limit->number);
        }
        const Json* off = described.get("disabledTests");
        if (off != nullptr && off->kind == Json::ARRAY) {
            for (const Json& test : off->items) {
                if (test.kind == Json::STRING) {
                    disabled.push_back(native(test.text));
                }
            }
        }
        const Json* command = described.get("externalInteractor");
        const Json* console = described.get("interactive");
        if (!split_command(command != nullptr && command->kind == Json::STRING ? command->text : "", external,
                           external_problem)) {
            interaction = BROKEN;
            external_problem = "externalInteractor of task.json is not a command: " + external_problem;
        } else if (!external.empty()) {
            interaction = EXTERNAL;
            for (const std::string& argument : external) {
                if (argument.find("{solution}") != std::string::npos) {
                    interaction = TOOL;
                }
            }
        } else if (!run_twice.empty()) {
            interaction = RUN_TWICE;
        } else if (!interactor.empty()) {
            interaction = INTERACTOR;
        } else if (console != nullptr && console->kind == Json::BOOLEAN && console->boolean) {
            interaction = CONSOLE;
        }
        make_scratch();
    }

    Task(const Task&) = default;

    /// The task as a worker of a stress run has it: with a directory of its own for the files of
    /// its runs, in the one of the task and gone with it.
    Task worker(int number) const {
        Task copy(*this);
        copy.scratch = scratch / ("worker" + std::to_string(number));
        copy.scratch_made = false;
        std::error_code ignored;
        fs::create_directories(copy.scratch, ignored);
        return copy;
    }

    ~Task() {
        if (scratch_made) {
            std::error_code ignored;
            fs::remove_all(scratch, ignored);
        }
    }

    /// Makes the directory for the files of a run. It is a new one under the directory for
    /// temporary files, which every user of the machine may share: it is made, never taken over, so
    /// a directory or a link that somebody else put there under the name is not written into, and
    /// another name is tried; where there are such rights it is for its owner alone. The name ends
    /// with a number that is not known beforehand.
    void make_scratch() {
        std::random_device random;
        std::string problem;
        for (int attempt = 0; attempt < 100 && !scratch_made; attempt++) {
            char number[32];
            std::snprintf(number, sizeof(number), "%08x%08x", (unsigned) random(), (unsigned) random());
#ifdef _WIN32
            std::string process = std::to_string(GetCurrentProcessId());
#else
            std::string process = std::to_string(getpid());
#endif
            scratch = fs::temp_directory_path() / ("chelper_" + name + "_" + process + "_" + number);
#ifdef _WIN32
            // false with no error for a name that is taken
            std::error_code error;
            scratch_made = fs::create_directory(scratch, error);
            if (error) {
                problem = error.message();
                break;
            }
            problem = "there is one of that name";
#else
            scratch_made = mkdir(scratch.c_str(), 0700) == 0;
            problem = scratch_made ? "" : std::strerror(errno);
            if (scratch_made) {
                std::lock_guard<std::mutex> lock(running_mutex);
                made_scratch = scratch.string();
            }
            if (!scratch_made && errno != EEXIST) {
                break;
            }
#endif
        }
        if (!scratch_made) {
            // the files of a run have no place then, and the runs that need one say so
            std::cout << BLUE << "No directory for the files of a run could be made: " << scratch.string() << " ("
                      << problem << ")" << DEF << std::endl;
        }
    }

    /// Whether the program uses more memory than a solution may here, see Layout.
    template <class Program> bool over_memory(Program& program) const {
        return layout.memory_limit > 0 && program.memory() > layout.memory_limit * 1024 * 1024;
    }

    /// The reason of a run that was stopped for the memory it used.
    std::string used_too_much() const {
        return "the solution used more than " + std::to_string(layout.memory_limit) + " MB of memory and was stopped";
    }

    /// Whether the runs of the task are stopped for taking too long: nobody watches them. Those of
    /// a task that is kept as a test, and the generated tests of a stress run.
    bool stops_runs() const {
        // (a run that is to leave what it was sent is one before a debugger: it is to end)
        const char* recording = std::getenv("CHELPER_RUN_INPUTS");
        return stopping || std::getenv("CHELPER_KEPT") != nullptr || (recording != nullptr && *recording != 0);
    }

    /// A solution that runs longer than this is stopped, where runs are stopped at all: those of a
    /// task that is kept as a test (CHELPER_KEPT), with nobody there to stop one that never ends, and
    /// those of a stress run, where a generated test on which the solution never ends is the failing
    /// test that is looked for. Another run of a task one is working on is let run to its end, and is
    /// a Time Limit then if it took too long.
    long long kill_limit() const {
        if (!stops_runs()) {
            return (long long) 1e15;
        }
        return std::max(2 * time_limit, time_limit + 2000);
    }

    /// The command of the externalInteractor, the placeholders filled. It is run in the directory of
    /// the task, so the files are full paths. `written` is its program as the command names it,
    /// which is what a message says.
    std::vector<std::string> external_command(const fs::path& input, const fs::path& kept, const fs::path& answer,
                                              std::string& written) const {
        const std::vector<std::pair<std::string, std::string>> values = {
            {"{solution}", solution},
            {"{input}", fs::absolute(input).string()},
            {"{output}", fs::absolute(kept).string()},
            {"{answer}", fs::absolute(answer).string()},
        };
        std::vector<std::string> command;
        bool files = false;
        for (const std::string& argument : external) {
            // in one pass: a path that looks like a placeholder is not filled itself
            std::string filled;
            for (size_t at = 0; at < argument.size();) {
                bool found = false;
                for (const auto& [placeholder, value] : values) {
                    if (argument.compare(at, placeholder.size(), placeholder) == 0) {
                        filled += value;
                        at += placeholder.size();
                        files = files || placeholder != "{solution}";
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    filled += argument[at++];
                }
            }
            command.push_back(filled);
        }
        if (interaction == EXTERNAL && !files) {
            for (size_t i = 1; i < values.size(); i++) {
                command.push_back(values[i].second);
            }
        }
        // a program named with a path is looked for in the directory of the task, whatever the system
        // makes of a relative name; a bare name is looked for where programs are
        written = command[0];
        if (fs::path(command[0]).has_parent_path() && fs::path(command[0]).is_relative()) {
            command[0] = (fs::absolute(directory) / command[0]).lexically_normal().string();
        }
        return command;
    }

    /// The answer of a test as a program is given it: an empty file if there is none.
    fs::path answer_given(const fs::path& answer) const {
        if (fs::exists(answer)) {
            return answer;
        }
        write_file(scratch / "no.ans", "");
        return scratch / "no.ans";
    }

    fs::path input_file(const std::string& test) const { return tests / (test + layout.input); }
    fs::path answer_file(const std::string& test) const { return tests / (test + layout.answer); }
    fs::path output_file(const std::string& test) const {
        // A run that is to leave what it was sent, one before a debugger, leaves what the solution
        // printed there as well, where it can: the file by the test is that of the run of the one who
        // works on the task, which may be going on.
        if (const char* directory = std::getenv("CHELPER_RUN_INPUTS");
                directory != nullptr && *directory != 0 && std::getenv("CHELPER_STRESS") == nullptr) {
            std::error_code failed;
            fs::create_directories(fs::path(directory), failed);
            if (!failed) {
                return fs::path(directory) / (test + ".out");
            }
            // (nor where it cannot: with what the tester keeps for itself then)
            return scratch / (test + ".out");
        }
        return tests / (test + ".out");
    }

    std::vector<std::string> test_names() const {
        std::vector<std::string> names;
        std::error_code error;
        for (const auto& entry : fs::directory_iterator(tests, error)) {
            std::string file = entry.path().filename().string();
            if (entry.is_regular_file() && file.size() > layout.input.size() && file[0] != '.' &&
                file.compare(file.size() - layout.input.size(), std::string::npos, layout.input) == 0) {
                names.push_back(file.substr(0, file.size() - layout.input.size()));
            }
        }
        std::sort(names.begin(), names.end(), test_order);
        return names;
    }
};

/// The words of a text: what an answer is compared by.
static std::vector<std::string> tokens(const std::string& text) {
    std::vector<std::string> result;
    std::stringstream stream(text);
    std::string token;
    while (stream >> token) {
        result.push_back(token);
    }
    return result;
}

/// Compares the output with the answer word by word; the message says where they differ.
static std::optional<std::string> compare_tokens(const std::string& answer, const std::string& output) {
    std::vector<std::string> expected = tokens(answer), actual = tokens(output);
    for (size_t i = 0; i < expected.size() && i < actual.size(); i++) {
        if (expected[i] != actual[i]) {
            return "token #" + std::to_string(i + 1) + ": expected '" + trimmed(expected[i]) + "', found '" +
                   trimmed(actual[i]) + "'";
        }
    }
    if (expected.size() != actual.size()) {
        return "expected " + std::to_string(expected.size()) + " tokens, found " + std::to_string(actual.size());
    }
    return std::nullopt;
}

static std::string first_lines(const std::string& text) {
    std::string result = trimmed(text);
    while (!result.empty() && (result.back() == '\n' || result.back() == '\r')) {
        result.pop_back();
    }
    return result;
}

/// Has the output checked: by the checker of the task if it has one, otherwise against the answer.
static Verdict check(const Task& task, const fs::path& input, const fs::path& answer, const fs::path& output) {
    Verdict verdict;
    if (!task.checker.empty()) {
        // as testlib has it: the test, the output, the answer; the exit code is the verdict
        fs::path answer_given = task.answer_given(answer);
        fs::path said = task.scratch / "checker.txt";
        Process checker({task.checker, input.string(), output.string(), answer_given.string()}, Stream::inherit(),
                        Stream::file(said), Stream::to_output());
        if (!checker.wait_for(60000)) {
            checker.kill();
            checker.wait_for(-1);
            verdict.kind = Verdict::WRONG_ANSWER;
            verdict.message = "the checker did not finish in a minute";
            return verdict;
        }
        std::string message = first_lines(read_file(said).value_or(""));
        if (checker.exit_code != 0) {
            verdict.kind = Verdict::WRONG_ANSWER;
            verdict.message = message.empty() ? "checker: " + checker.description : message;
        } else {
            verdict.message = message;
        }
        return verdict;
    }
    std::optional<std::string> expected = read_file(answer);
    if (expected) {
        std::optional<std::string> difference = compare_tokens(*expected, read_file(output).value_or(""));
        if (difference) {
            verdict.kind = Verdict::WRONG_ANSWER;
            verdict.message = *difference;
        }
    }
    return verdict;
}

/// A solution may print this much that nobody has taken yet, or that is all kept, see Run and
/// run_classic: one that prints for ever is stopped before the memory or the disk is full.
static const size_t OUTPUT_LIMIT = 64u << 20;
static const char* OUTPUT_OVER = "the solution printed more than 64 MiB";

/// Runs the solution on a test that is a file, its output going to a file.
static Verdict run_classic(const Task& task, const fs::path& input, const fs::path& answer, const fs::path& output) {
    Verdict verdict;
    // an output that cannot be written is not one the solution is run for
    std::string unwritten = write_file(output, "");
    if (!unwritten.empty()) {
        verdict.kind = Verdict::RUNTIME_ERROR;
        verdict.message = unwritten;
        return verdict;
    }
    auto started = std::chrono::steady_clock::now();
    Process solution({task.solution}, Stream::file(input), Stream::file(output),
                     quiet ? Stream::file(task.scratch / "solution.err") : Stream::inherit());
    // it is looked at every now and then while it runs: one that prints for ever is stopped before
    // the disk is full
    bool finished = false, flooded = false, bloated = false;
    while (!finished && !flooded && !bloated) {
        long long left = task.kill_limit() - std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - started).count();
        if (left <= 0) {
            break;
        }
        finished = solution.wait_for(std::min(left, 20LL));
        std::error_code unknown;
        std::uintmax_t size = fs::file_size(output, unknown);
        flooded = !unknown && size > OUTPUT_LIMIT;
        // looked at as often: a solution that goes wrong does not get to take all the memory there is
        bloated = !finished && task.over_memory(solution);
    }
    if (!finished) {
        solution.kill();
        solution.wait_for(-1);
    }
    verdict.milliseconds = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - started).count();
    if (bloated) {
        verdict.kind = Verdict::RUNTIME_ERROR;
        verdict.message = task.used_too_much();
        return verdict;
    }
    if (flooded) {
        verdict.kind = Verdict::RUNTIME_ERROR;
        verdict.message = OUTPUT_OVER;
        return verdict;
    }
    if (!finished) {
        verdict.kind = Verdict::TIME_LIMIT;
        verdict.message = "stopped after " + seconds(verdict.milliseconds) + "s";
        return verdict;
    }
    if (!solution.description.empty()) {
        verdict.kind = Verdict::RUNTIME_ERROR;
        verdict.message = solution.description;
        return verdict;
    }
    if (verdict.milliseconds > task.time_limit) {
        verdict.kind = Verdict::TIME_LIMIT;
        return verdict;
    }
    Verdict checked = check(task, input, answer, output);
    checked.milliseconds = verdict.milliseconds;
    return checked;
}

// ---------------------------------------------------------------------------------------------
// interaction

/// Prints what goes one way of an interaction, line by line, each line marked.
class Echo {
public:
    explicit Echo(const char* mark) : mark(mark) {}

    void add(const char* data, size_t size) {
        for (size_t i = 0; i < size; i++) {
            if (data[i] == '\n') {
                flush();
            } else if (data[i] != '\r') {
                line += data[i];
            }
        }
    }

    void flush() {
        if (!quiet && printed < PRINT_LIMIT * 20) {
            std::lock_guard<std::mutex> lock(print_mutex);
            std::cout << mark << trimmed(line) << std::endl;
            printed += std::min(line.size(), PRINT_LIMIT) + 1;
            if (printed >= PRINT_LIMIT * 20) {
                std::cout << mark << "... (the rest is not shown)" << std::endl;
            }
        }
        line.clear();
    }

    void finish() {
        if (!line.empty()) {
            flush();
        }
    }

private:
    const char* mark;
    std::string line;
    size_t printed = 0;
};

/// The lines typed in the console, read by a thread of their own so that waiting for one can end.
class Console {
public:
    static Console& instance() {
        static Console* console = new Console();
        return *console;
    }

    /// Whether anything was read from the console: a thread is waiting for a line then, see main.
    static std::atomic<bool>& used() {
        static std::atomic<bool> value{false};
        return value;
    }

    /// The next line, or nothing if there is none after that many milliseconds or ever.
    std::optional<std::string> line(long long milliseconds) {
        std::unique_lock<std::mutex> lock(mutex);
        arrived.wait_for(lock, std::chrono::milliseconds(milliseconds), [&] { return !lines.empty() || ended; });
        if (lines.empty()) {
            return std::nullopt;
        }
        std::string result = lines.front();
        lines.pop_front();
        return result;
    }

    bool at_end() {
        std::lock_guard<std::mutex> lock(mutex);
        return ended && lines.empty();
    }

private:
    Console() {
        used() = true;
        std::thread([this] {
            std::string text;
            while (std::getline(std::cin, text)) {
                std::lock_guard<std::mutex> lock(mutex);
                lines.push_back(text);
                arrived.notify_all();
            }
            std::lock_guard<std::mutex> lock(mutex);
            ended = true;
            arrived.notify_all();
        }).detach();
    }

    std::mutex mutex;
    std::condition_variable arrived;
    std::deque<std::string> lines;
    bool ended = false;
};

/// A program that has ended is read to the end of what it said, but not waited for longer than
/// this many milliseconds: a program it started may hold the other end of the pipe for as long as
/// it likes.
static const long long DRAIN = 1000;

/// A thread that reads a pipe, writes to one or both. It ends by itself at the end of what it
/// reads, and that may never come; `finish` has it end all the same, so that waiting for it does.
/// What the thread does is given `stop`, which it hands to read_handle and write_handle.
struct Pump {
    std::thread thread;
    std::atomic<bool> stop{false};
    std::atomic<bool> done{false};
    /// Wakes the thread where it waits for something other than a pipe, if it does.
    std::function<void()> wake;

    template <class Work>
    void start(Work work) {
        thread = std::thread([this, work] {
            work(&stop);
            done = true;
        });
    }

    /// Waits for the thread to end by itself, at most that many milliseconds, then makes it end.
    /// The pipes are the ones it may be waiting at.
    void finish(long long milliseconds, const std::vector<Handle>& pipes) {
        if (!thread.joinable()) {
            return;
        }
        auto until = std::chrono::steady_clock::now() + std::chrono::milliseconds(milliseconds);
        while (!done && std::chrono::steady_clock::now() < until) {
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        }
        stop = true;
        while (!done) {
#ifdef _WIN32
            for (Handle pipe : pipes) {
                if (pipe != NO_HANDLE) {
                    CancelIoEx(pipe, nullptr);
                }
            }
#else
            (void) pipes;
#endif
            if (wake) {
                wake();
            }
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        }
        thread.join();
    }
};

/// Shows what the solution prints for as long as it prints.
static void show(Handle from, const char* mark, const std::atomic<bool>* stop) {
    Echo echo(mark);
    char buffer[4096];
    while (true) {
        long size = read_handle(from, buffer, sizeof(buffer), stop);
        if (size <= 0) {
            break;
        }
        echo.add(buffer, (size_t) size);
    }
    echo.finish();
}

/// Runs the solution against what is typed in the console.
static Verdict run_console(const Task& task) {
    Verdict verdict;
    auto started = std::chrono::steady_clock::now();
    Process solution({task.solution}, Stream::pipe(), Stream::pipe(),
                     quiet ? Stream::file(task.scratch / "solution.err") : Stream::inherit());
    {
        std::lock_guard<std::mutex> lock(print_mutex);
        std::cout << BLUE << "The task has no interactor: type what the solution is to read; @@@ ends it" << DEF
                  << std::endl;
    }
    Pump shown;
    shown.start([&](const std::atomic<bool>* stop) { show(solution.from_output, "> ", stop); });
    // What is typed is written to the solution by a thread of its own: a solution that has stopped
    // reading holds up that thread and nothing else, so @@@ and the end of what is typed are seen
    // when they come
    struct {
        std::mutex mutex;
        std::condition_variable changed;
        std::deque<std::string> lines;
        bool all = false;
        std::atomic<bool> refused{false};
    } typed;
    Handle to = solution.to_input;
    Pump writer;
    writer.wake = [&] {
        std::lock_guard<std::mutex> lock(typed.mutex);
        typed.changed.notify_all();
    };
    writer.start([&](const std::atomic<bool>* stop) {
        while (true) {
            std::string line;
            {
                std::unique_lock<std::mutex> lock(typed.mutex);
                typed.changed.wait(lock, [&] { return !typed.lines.empty() || typed.all || *stop; });
                if (typed.lines.empty() || *stop) {
                    break;
                }
                line = std::move(typed.lines.front());
                typed.lines.pop_front();
            }
            if (!write_handle(to, line.data(), line.size(), stop)) {
                typed.refused = true;
                break;
            }
        }
        // the end of the input, once all that was typed is written; at once if it is not taken
        if (!*stop) {
            close_handle(solution.to_input);
        }
    });
    Console& console = Console::instance();
    // it takes more memory than a solution may here: looked for every 20 ms, between the looks at
    // what was typed, and while it is waited for after that
    bool bloated = false;
    while (!solution.wait_for(0) && !typed.refused) {
        bloated = task.over_memory(solution);
        if (bloated) {
            break;
        }
        std::optional<std::string> line = console.line(20);
        if (!line) {
            if (console.at_end()) {
                break;
            }
            continue;
        }
        while (!line->empty() && (line->back() == '\r' || line->back() == ' ')) {
            line->pop_back();
        }
        if (*line == "@@@") {
            break;
        }
        *line += "\n";
        std::lock_guard<std::mutex> lock(typed.mutex);
        typed.lines.push_back(std::move(*line));
        typed.changed.notify_all();
    }
    {
        std::lock_guard<std::mutex> lock(typed.mutex);
        typed.all = true;
        typed.changed.notify_all();
    }
    // The input of the solution ends, once what was typed is written. The solution is then waited
    // for, for as long as it takes: the one who typed is there and stops the tester if it never
    // ends, as with every run that is watched. Where runs are stopped for their time, with nobody
    // there, it has two seconds from now, whether or not it has taken all that was typed (a task
    // that is talked to in the console is not run as a kept one or in a stress run as things are,
    // see main and run_stress).
    bool ended = false;
    auto closed = std::chrono::steady_clock::now();
    while (!bloated && !ended &&
           !(task.stops_runs() && std::chrono::steady_clock::now() - closed >= std::chrono::milliseconds(2000))) {
        ended = solution.wait_for(20);
        bloated = !ended && task.over_memory(solution);
    }
    if (!ended) {
        solution.kill();
        solution.wait_for(-1);
    }
    // it is not waited for: what it has not written by now nobody reads
    writer.finish(0, {to});
    close_handle(solution.to_input);
    shown.finish(DRAIN, {solution.from_output});
    verdict.milliseconds = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - started).count();
    // nothing is checked, but a solution that crashed did not pass
    if (bloated) {
        verdict.kind = Verdict::RUNTIME_ERROR;
        verdict.message = task.used_too_much();
    } else if (!ended) {
        verdict.kind = Verdict::RUNTIME_ERROR;
        verdict.message = "the solution did not end after its input had, and was stopped";
    } else if (!solution.description.empty()) {
        verdict.kind = Verdict::RUNTIME_ERROR;
        verdict.message = solution.description;
    }
    return verdict;
}

/// The line an interactor prints to have the solution ended and started again, and the line it is
/// sent after what the run that ended printed.
static const std::string NEXT_RUN = "##chelper next";
static const std::string END_OF_RUN = "##chelper end";

/// How much of what an interactor says on the standard error is kept for the verdict: its start.
static const size_t KEPT = 1 << 16;

/// An interactor that has been shown the end of its input has this many milliseconds to end.
static const long long AFTER_END = 2000;

/// The last lines of what a program prints that are not empty, each cut to PRINT_LIMIT characters:
/// kept as it comes, so that a line of any length takes the place of no other.
class LastLines {
public:
    void add(const char* data, size_t size) {
        for (size_t i = 0; i < size; i++) {
            char c = data[i];
            if (c == '\n') {
                end_line();
            } else if (c == '\r' || c == ' ' || c == '\t') {
                // of the line only if something follows it
                if (blanks.size() < ROOM) {
                    blanks += c;
                }
            } else {
                if (line.size() < ROOM) {
                    line.append(blanks, 0, ROOM - line.size());
                    line += c;
                }
                blanks.clear();
            }
        }
    }

    /// The lines, the one that no line end followed too.
    std::vector<std::string> lines() {
        end_line();
        return std::vector<std::string>(last.begin(), last.end());
    }

private:
    /// More bytes than PRINT_LIMIT characters take, and one more: what is cut is seen to be cut.
    static const size_t ROOM = 4 * PRINT_LIMIT + 8;
    static const size_t COUNT = 3;
    std::deque<std::string> last;
    std::string line, blanks;

    void end_line() {
        if (!line.empty()) {
            last.push_back(trimmed(line));
            if (last.size() > COUNT) {
                last.pop_front();
            }
        }
        line.clear();
        blanks.clear();
    }
};

/// Reads what a program says to its end. The errors of an interactor go on to the errors of the
/// tester as they come, and their start is kept; what a testing tool prints is shown line by line,
/// and its last lines are kept.
static void collect(Handle from, std::string* kept, LastLines* last, const std::atomic<bool>* stop) {
    Echo echo("");
    char buffer[4096];
    while (true) {
        long size = read_handle(from, buffer, sizeof(buffer), stop);
        if (size <= 0) {
            break;
        }
        if (last != nullptr) {
            echo.add(buffer, (size_t) size);
            last->add(buffer, (size_t) size);
            continue;
        }
        if (!quiet) {
            std::lock_guard<std::mutex> lock(print_mutex);
            std::cerr.write(buffer, size);
            std::cerr.flush();
        }
        if (kept->size() < KEPT) {
            kept->append(buffer, (size_t) size);
        }
    }
    echo.finish();
}

/// What the threads of an interaction share with the one that looks after the programs.
struct Dialogue {
    std::mutex mutex;
    std::condition_variable changed;
    /// The solution that is running: replaced only while the interactor waits for the next one.
    Process* solution = nullptr;
    /// The interactor has asked for the next run and waits for it.
    bool next_asked = false;
    /// The interactor has nothing more to say.
    bool interactor_silent = false;
    /// The interactor was seen to have ended.
    bool interactor_exited = false;
    /// The test is over, whatever the interactor waits for.
    bool stopped = false;
    /// What the interactor printed and nobody has looked at yet, and whether that is all it will
    /// print: it is read as it comes, always, whatever is being done with what came before.
    std::mutex heard_mutex;
    std::condition_variable heard_changed;
    std::deque<std::string> heard;
    bool heard_all = false;
    /// Where what every run is sent is left, if it is, and the name of the test: the file of a
    /// run is <test>.<run>.in there, see CHELPER_RUN_INPUTS.
    fs::path record;
    std::string recorded_test;
};


/// One run of the solution. What it prints is read by one thread and delivered to the interactor
/// by another: the solution is never kept waiting by an interactor that is slow to read, the
/// reading can be given up (a program the solution started may hold its output open for ever)
/// while what was read still goes to the interactor, all of it, however long that takes it.
struct Run {
    std::mutex mutex;
    /// Told when more was read, and when the reader is done.
    std::condition_variable changed;
    /// What was read: all the run printed once the reader is done, if all of it is kept (the output
    /// of a run twice task); otherwise what the interactor has yet to take, and maybe some of what
    /// it has taken, `dropped` bytes before it being gone.
    std::string printed;
    bool keep = false;
    size_t dropped = 0;
    /// How much of what was read went to the interactor, or was not taken by it.
    size_t taken = 0;
    /// The reader has read all it will.
    bool read = false;
    /// The last character that was read; 0 if nothing was.
    char last = 0;
    /// More than OUTPUT_LIMIT is waiting or kept: nothing more is read, and the run is over.
    std::atomic<bool> flooded{false};
    Pump reader;
    Pump deliverer;
    /// All that was read is with the interactor, or the interactor does not take any more.
    std::atomic<bool> delivered{false};
};

/// Reads what a run of the solution prints, showing and keeping it.
static void from_solution(Handle from, Run* run, const std::atomic<bool>* stop) {
    Echo echo("> ");
    char buffer[4096];
    while (true) {
        long size = read_handle(from, buffer, sizeof(buffer), stop);
        if (size <= 0) {
            break;
        }
        echo.add(buffer, (size_t) size);
        std::lock_guard<std::mutex> lock(run->mutex);
        run->printed.append(buffer, (size_t) size);
        run->last = buffer[size - 1];
        run->changed.notify_all();
        if (run->printed.size() - (run->keep ? 0 : run->taken - run->dropped) > OUTPUT_LIMIT) {
            run->flooded = true;
            break;
        }
    }
    echo.finish();
    std::lock_guard<std::mutex> lock(run->mutex);
    run->read = true;
    run->changed.notify_all();
}

/// Writes what was read of a run to the interactor, until the reader is done and all of it is
/// written. The input of the interactor stays open: there may be another run.
static void to_interactor(Handle to, Run* run, const std::atomic<bool>* stop) {
    // an interactor that has ended takes nothing: what the solution prints is read all the same
    bool taken = to != NO_HANDLE;
    while (!*stop) {
        std::string piece;
        {
            std::unique_lock<std::mutex> lock(run->mutex);
            // woken by the reader, and by the one that has this thread end, see Pump::wake
            run->changed.wait(lock, [&] {
                return run->taken - run->dropped < run->printed.size() || run->read || *stop;
            });
            if (*stop) {
                return;
            }
            piece = run->printed.substr(run->taken - run->dropped, 1 << 16);
            if (piece.empty()) {
                // the reader is done: what was there is all there will be
                run->delivered = true;
                return;
            }
        }
        taken = taken && write_handle(to, piece.data(), piece.size(), stop);
        std::lock_guard<std::mutex> lock(run->mutex);
        run->taken += piece.size();
        if (!run->keep && run->taken - run->dropped >= (1u << 20) &&
            run->taken - run->dropped >= run->printed.size() / 2) {
            // what the interactor has is not kept, a good piece at a time
            run->printed.erase(0, run->taken - run->dropped);
            run->dropped = run->taken;
        }
    }
}

/// Reads what the interactor prints, as it comes and to its end: an interactor that prints for the
/// next run before it has read the last of this one is never kept waiting by a pipe that is full.
static void hear_interactor(Handle from, Dialogue* dialogue, const std::atomic<bool>* stop) {
    char buffer[4096];
    while (true) {
        long size = read_handle(from, buffer, sizeof(buffer), stop);
        if (size <= 0) {
            break;
        }
        std::lock_guard<std::mutex> lock(dialogue->heard_mutex);
        dialogue->heard.emplace_back(buffer, (size_t) size);
        dialogue->heard_changed.notify_all();
    }
    std::lock_guard<std::mutex> lock(dialogue->heard_mutex);
    dialogue->heard_all = true;
    dialogue->heard_changed.notify_all();
}

/// How long the end of the input of the solution waits for the interactor, whose output has ended,
/// to be seen ended too, milliseconds.
static const long long END_LINGER = 100;

/// Copies what the interactor printed to the solution that is running, showing it, and asks for the
/// next run of the solution when the interactor does: what the interactor printed after that waits
/// for the run to be started. Closes the input of the solution at the end.
static void from_interactor(Dialogue* dialogue, const std::atomic<bool>* stop) {
    Echo echo("< ");
    // the start of a line that may yet be the line asking for the next run, and what is to be sent
    std::string held, sent;
    bool line_start = true;
    // what the run is sent is kept, if that was asked for: a run that is sent nothing has a file too
    int number = 1;
    std::ofstream recorded;
    fs::path recorded_file;
    auto record = [&] {
        if (!dialogue->record.empty()) {
            recorded.close();
            recorded.clear();
            recorded_file = dialogue->record / (dialogue->recorded_test + "." + std::to_string(number) + ".in");
            recorded.open(recorded_file, std::ios::binary | std::ios::trunc);
            if (!recorded) {
                std::cerr << "What run " << number << " is sent could not be kept in " << recorded_file.string() << std::endl;
                dialogue->record.clear();
            }
        }
    };
    record();
    auto send = [&] {
        if (sent.empty()) {
            return;
        }
        echo.add(sent.data(), sent.size());
        if (recorded.is_open()) {
            recorded.write(sent.data(), static_cast<std::streamsize>(sent.size()));
            recorded.flush();
            if (!recorded) {
                // one that could not be written is not left half written: no run after it is kept either
                std::error_code ignored;
                recorded.close();
                fs::remove(recorded_file, ignored);
                dialogue->record.clear();
                std::cerr << "What run " << number << " is sent could not be kept in " << recorded_file.string() << std::endl;
            }
        }
        Handle to;
        {
            std::lock_guard<std::mutex> lock(dialogue->mutex);
            to = dialogue->solution->to_input;
        }
        // a solution that has ended reads nothing: the interactor is listened to all the same
        if (to != NO_HANDLE) {
            write_handle(to, sent.data(), sent.size(), stop);
        }
        sent.clear();
    };
    while (true) {
        std::string buffer;
        {
            // woken by the one that listens to the interactor, and by the one that has this thread
            // end, see Pump::wake
            std::unique_lock<std::mutex> lock(dialogue->heard_mutex);
            dialogue->heard_changed.wait(lock, [&] {
                return !dialogue->heard.empty() || dialogue->heard_all || *stop;
            });
            if (!*stop && !dialogue->heard.empty()) {
                buffer = std::move(dialogue->heard.front());
                dialogue->heard.pop_front();
            }
        }
        if (buffer.empty()) {
            break;
        }
        for (size_t i = 0; i < buffer.size(); i++) {
            char c = buffer[i];
            if (!line_start && held.empty()) {
                sent += c;
                line_start = c == '\n';
                continue;
            }
            line_start = false;
            if (c != '\n') {
                held += c;
                bool possible = held.size() <= NEXT_RUN.size() ? NEXT_RUN.compare(0, held.size(), held) == 0
                                                               : held == NEXT_RUN + "\r";
                if (!possible) {
                    sent += held;
                    held.clear();
                }
                continue;
            }
            line_start = true;
            if (!held.empty() && held.back() == '\r') {
                held.pop_back();
                if (held != NEXT_RUN) {
                    held += '\r';
                }
            }
            if (held != NEXT_RUN) {
                sent += held + c;
                held.clear();
                continue;
            }
            held.clear();
            send();
            echo.finish();
            std::unique_lock<std::mutex> lock(dialogue->mutex);
            close_handle(dialogue->solution->to_input);
            dialogue->next_asked = true;
            dialogue->changed.notify_all();
            dialogue->changed.wait(lock, [&] { return !dialogue->next_asked || dialogue->stopped; });
            // the next run was started, and has a file whatever became of it since
            const bool next = !dialogue->next_asked, stopped = dialogue->stopped;
            if (stopped) {
                dialogue->interactor_silent = true;
            }
            lock.unlock();
            if (next) {
                number++;
                record();
            }
            if (stopped) {
                return;
            }
        }
        send();
    }
    sent += held;
    send();
    echo.finish();
    // The interactor has nothing more to say, and the solution is given the end of its input: once
    // the interactor is seen to have ended, or a little later if it has not. An interactor that
    // says no closes its output a moment before it is gone; a solution that fails on the end of its
    // input then is not to be seen ended in the same look as the interactor, which would be taken
    // for a solution that failed first
    std::unique_lock<std::mutex> lock(dialogue->mutex);
    dialogue->changed.wait_for(lock, std::chrono::milliseconds(END_LINGER),
                               [&] { return dialogue->interactor_exited || dialogue->stopped; });
    close_handle(dialogue->solution->to_input);
    dialogue->interactor_silent = true;
    dialogue->changed.notify_all();
}

/// Runs the solution against an interactor: the interactor or the run_twice part of the task, or
/// the external one. The interactor can have the solution started again, see the top of the file.
static Verdict run_interactor(const Task& task, const fs::path& input, const fs::path& answer,
                              const fs::path& output) {
    using Clock = std::chrono::steady_clock;
    Verdict verdict;
    fs::path answer_given = task.answer_given(answer), kept = task.scratch / "interactor.out";
    // as testlib has it: the test, a file for what the interactor wants to keep, the answer
    std::vector<std::string> command;
    std::string directory, written;
    if (task.interaction == Task::EXTERNAL) {
        command = task.external_command(input, kept, answer_given, written);
        directory = fs::absolute(task.directory).string();
    } else {
        command = {task.interaction == Task::RUN_TWICE ? task.run_twice : task.interactor, input.string(),
                   kept.string(), answer_given.string()};
        written = command[0];
    }
    // a program of the setters and what it starts are stopped together
    Process interactor(command, Stream::pipe(), Stream::pipe(), Stream::pipe(), directory,
                       task.interaction == Task::EXTERNAL);
    if (!interactor.started) {
        verdict.kind = Verdict::WRONG_ANSWER;
        verdict.message = "the interactor could not be started: " + written + " (" + interactor.not_started + ")";
        return verdict;
    }
    std::string said;
    Pump errors;
    errors.start([&](const std::atomic<bool>* stop) { collect(interactor.from_error, &said, nullptr, stop); });

    Dialogue dialogue;
    if (const char* directory = std::getenv("CHELPER_RUN_INPUTS");
            directory != nullptr && *directory != 0 && !has_environment("CHELPER_STRESS")) {
        std::error_code failed;
        dialogue.record = fs::path(directory);
        fs::create_directories(dialogue.record, failed);
        if (failed) {
            std::cerr << "What the runs are sent could not be kept in " << directory << ": " << failed.message() << std::endl;
            dialogue.record.clear();
        }
        // the test is named as its file is, less the extension of an input
        const std::string file = input.filename().string(), &extension = task.layout.input;
        dialogue.recorded_test = file.size() > extension.size() && !extension.empty() &&
                file.compare(file.size() - extension.size(), extension.size(), extension) == 0
            ? file.substr(0, file.size() - extension.size()) : input.stem().string();
    }
    std::unique_ptr<Process> solution;
    std::unique_ptr<Run> run;
    Clock::time_point run_started, run_ended, input_closed, interactor_gone, cut_off, ending_since;
    // The interactor has ended and did not accept: its wrong answer is the verdict, whatever the
    // solution does from then on. A run that is seen to end after that has not failed, whatever it
    // ended with (after_rejection); one that goes on has AFTER_END from the end of its input
    // (cutting, since cut_off), is stopped then, and nothing is made of that.
    bool after_rejection = false, cutting = false;
    auto since = [](Clock::time_point from) {
        return (long long) std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - from).count();
    };
    auto start = [&] {
        solution = std::make_unique<Process>(
            std::vector<std::string>{task.solution}, Stream::pipe(), Stream::pipe(),
            quiet ? Stream::file(task.scratch / "solution.err") : Stream::inherit());
        run = std::make_unique<Run>();
        // what the last run printed is the output of the test of a run twice task: all of it is kept
        run->keep = task.interaction == Task::RUN_TWICE;
        Handle from = solution->from_output, to = interactor.to_input;
        Run* reading = run.get();
        run->deliverer.wake = [reading] {
            std::lock_guard<std::mutex> lock(reading->mutex);
            reading->changed.notify_all();
        };
        run->reader.start([=](const std::atomic<bool>* stop) { from_solution(from, reading, stop); });
        run->deliverer.start([=](const std::atomic<bool>* stop) { to_interactor(to, reading, stop); });
        run_started = Clock::now();
        after_rejection = cutting = false;
    };
    start();
    dialogue.solution = solution.get();
    Pump listening, to_solution;
    to_solution.wake = [&] {
        std::lock_guard<std::mutex> lock(dialogue.heard_mutex);
        dialogue.heard_changed.notify_all();
    };
    listening.start([&](const std::atomic<bool>* stop) { hear_interactor(interactor.from_output, &dialogue, stop); });
    to_solution.start([&](const std::atomic<bool>* stop) { from_interactor(&dialogue, stop); });
    // The line that ends a run is written to the interactor by a thread of its own: an interactor
    // that does not read holds up nothing here, and the limits go on being watched.
    std::unique_ptr<Pump> ending;

    // The number of the run, the time of the run and of the runs before it. The time of a run is
    // taken when the solution ends. The run is over when, after that, all it printed is read (which
    // is waited for for DRAIN) and what was read is with the interactor (which the interactor has
    // its own time for, see INTERACTOR_NOT_ENDED below; one that has ended takes nothing).
    int number = 1;
    long long run_time = 0, earlier = 0;
    bool solution_ended = false, interactor_ended = false, interactor_at_end = false;
    enum { NOTHING, NOT_ENDED, SLOW, FAILED, LATE, INTERACTOR_NOT_ENDED, FLOODED, BLOATED } problem = NOTHING;
    {
        std::unique_lock<std::mutex> lock(dialogue.mutex);
        auto memory_seen = Clock::now();
        while (true) {
            dialogue.changed.wait_for(lock, std::chrono::milliseconds(1));
            // How the two have ended is looked at first, the run and then the interactor, and what
            // is made of the run after that goes by both: an interactor that has just rejected is
            // the verdict, and the memory the run holds or what it printed at that moment is not.
            // A run that is seen to end in the same look as the interactor is taken to have ended
            // first: that goes by what was known before this look
            bool rejected_before = interactor_ended && interactor.exit_code != 0;
            if (!solution_ended && solution->wait_for(0)) {
                solution_ended = true;
                run_time = since(run_started);
                run_ended = Clock::now();
                after_rejection = rejected_before;
            }
            if (!interactor_ended && interactor.wait_for(0)) {
                interactor_ended = true;
                interactor_gone = Clock::now();
                dialogue.interactor_exited = true;
                dialogue.changed.notify_all();
            }
            bool rejected = interactor_ended && interactor.exit_code != 0;
            if (solution_ended && !run->reader.done && since(run_ended) > DRAIN) {
                // a program the solution started still holds its output: what there is, is all
                run->reader.finish(0, {solution->from_output});
            }
            if (interactor_ended && !listening.done && since(interactor_gone) > DRAIN) {
                // An interactor that has ended says nothing more, but the end of what it printed
                // never comes if something it started still holds its output: that is not waited
                // for long. What was heard is passed on, and the solution gets the end of its
                // input, see from_interactor; without that one that reads to the end never ends
                // after an interactor that accepted, and no run is stopped for its time.
                listening.finish(0, {interactor.from_output});
            }
            if (!solution_ended && !rejected && since(memory_seen) >= 20) {
                // it takes more memory than a solution may here: stopped before it is all there is
                memory_seen = Clock::now();
                if (task.over_memory(*solution)) {
                    // Asking how much it holds can take a while (ps, where there is no /proc), and
                    // the run may have ended by itself meanwhile, or the interactor rejected: the
                    // two are looked at again, the run first, and either comes before the memory.
                    // The end of the run is made of in the next look, as every end is, with what
                    // was known of the interactor before this one
                    if (solution->wait_for(0)) {
                        continue;
                    }
                    if (!interactor_ended && interactor.wait_for(0)) {
                        interactor_ended = true;
                        interactor_gone = Clock::now();
                        dialogue.interactor_exited = true;
                        dialogue.changed.notify_all();
                    }
                    if (interactor_ended && interactor.exit_code != 0) {
                        continue;
                    }
                    run_time = since(run_started);
                    problem = BLOATED;
                    break;
                }
            }
            if (run->flooded && !rejected) {
                // it prints and prints, and nothing more of it is read
                if (!solution_ended) {
                    run_time = since(run_started);
                }
                problem = FLOODED;
                break;
            }
            bool failed = solution_ended && !solution->description.empty() && !after_rejection;
            bool over = solution_ended && run->reader.done && (run->delivered || interactor_ended);
            if (failed && dialogue.next_asked) {
                // the interactor was done with the run: how it ended is for the tester to say
                problem = FAILED;
                break;
            }
            if (solution_ended && dialogue.next_asked && !ending && run_time > task.time_limit && !after_rejection) {
                // nor is there a next run after one that took too long
                problem = SLOW;
                break;
            }
            if (dialogue.next_asked && interactor_at_end && run_time <= task.time_limit) {
                problem = LATE;
                break;
            }
            // After a run that ended by itself the interactor may yet ask for the next one, having
            // read the last of this one: its input stays open for one time limit more. Then, and at
            // once after a run that ended with an error or took longer than the time limit (there is
            // no next run after it, and asking for one is its Time Limit), it is shown that nothing
            // more comes.
            if (over && !dialogue.next_asked && !interactor_at_end &&
                (failed || run_time > task.time_limit || since(run_ended) > task.time_limit)) {
                // nothing writes to it any more
                run->deliverer.finish(0, {interactor.to_input});
                close_handle(interactor.to_input);
                interactor_at_end = true;
                input_closed = Clock::now();
            }
            if (over && dialogue.next_asked && !ending) {
                run->reader.finish(0, {});
                run->deliverer.finish(0, {interactor.to_input});
                std::string end = END_OF_RUN + "\n";
                if (run->last != 0 && run->last != '\n') {
                    end = "\n" + end;
                }
                Handle to = interactor.to_input;
                ending = std::make_unique<Pump>();
                ending->start([=](const std::atomic<bool>* stop) { write_handle(to, end.data(), end.size(), stop); });
                ending_since = Clock::now();
            }
            if (ending && !ending->done && interactor_ended && since(ending_since) > DRAIN &&
                since(interactor_gone) > DRAIN) {
                // An interactor that has ended takes nothing, and writing to it fails at once. But
                // something it started may still hold what it read from, and then what is written
                // there is not refused: it fills the pipe, and stays. That is not waited for long:
                // the line is dropped, nothing more is written there, and the run that was asked
                // for is started all the same (just below)
                ending->finish(0, {interactor.to_input});
                close_handle(interactor.to_input);
            }
            if (ending && ending->done) {
                // the next run, also for an interactor that has ended since it asked: what it
                // printed after asking is still to be read by that run
                ending->finish(0, {});
                ending.reset();
                earlier += run_time;
                number++;
                if (!quiet) {
                    std::lock_guard<std::mutex> print_lock(print_mutex);
                    std::cout << "--- run " << number << " ---" << std::endl;
                }
                solution_ended = false;
                start();
                dialogue.solution = solution.get();
                dialogue.next_asked = false;
                dialogue.changed.notify_all();
                continue;
            }
            // what the interactor printed last is read before it is over; not waited for long if a
            // program it started still holds its output
            if (over && !dialogue.next_asked && interactor_ended &&
                (dialogue.interactor_silent || since(interactor_gone) > DRAIN)) {
                break;
            }
            if (!solution_ended && rejected) {
                // The run goes on after the interactor said no. What the interactor printed last is
                // passed on and the input of the run ends; that is not waited for long if something
                // the interactor started still holds its output. Then the run has AFTER_END, and is
                // no Time Limit: the usual solution reads until nothing comes and never looks
                if (!cutting && (solution->to_input == NO_HANDLE || since(interactor_gone) > DRAIN)) {
                    cutting = true;
                    cut_off = Clock::now();
                }
                if (cutting && since(cut_off) > AFTER_END) {
                    run_time = since(run_started);
                    break;
                }
            } else if (!solution_ended && since(run_started) > task.kill_limit()) {
                run_time = since(run_started);
                problem = NOT_ENDED;
                break;
            }
            // An interactor that was shown the end of its input has a little time to say what it
            // thinks. One that was not has a time limit and as much again, counted from the end of
            // the solution, to take what the run printed and the line that ends it: one that
            // does not read is not waited for, whatever is on its way to it
            if (solution_ended && (interactor_at_end ? since(input_closed) > AFTER_END
                                                     : since(run_ended) > task.time_limit + AFTER_END)) {
                problem = INTERACTOR_NOT_ENDED;
                break;
            }
        }
        dialogue.stopped = true;
        dialogue.changed.notify_all();
    }
    solution->kill();
    interactor.kill();
    solution->wait_for(-1);
    interactor.wait_for(-1);
    // the programs are gone: the threads have what was left to read, and are not waited for longer
    if (ending) {
        ending->finish(0, {interactor.to_input});
    }
    Handle to_run;
    {
        std::lock_guard<std::mutex> lock(dialogue.mutex);
        to_run = solution->to_input;
    }
    listening.finish(DRAIN, {interactor.from_output});
    to_solution.finish(DRAIN, {to_run});
    run->reader.finish(DRAIN, {solution->from_output});
    run->deliverer.finish(0, {interactor.to_input});
    errors.finish(DRAIN, {interactor.from_error});

    verdict.milliseconds = earlier + run_time;
    auto of_run = [&](const std::string& message) {
        // a test of one run is not said to have runs, unless the task is one of several
        if (task.interaction != Task::RUN_TWICE && number == 1) {
            return message;
        }
        return "run " + std::to_string(number) + (message.empty() ? "" : ": " + message);
    };
    bool failed = solution_ended && !solution->description.empty() && !after_rejection;
    if (problem == INTERACTOR_NOT_ENDED && failed) {
        // what the solution did wrong comes first: an interactor may well wait for ever for one that crashed
        problem = FAILED;
    } else if (problem == INTERACTOR_NOT_ENDED && run_time > task.time_limit) {
        problem = SLOW;
    }
    if (problem == BLOATED) {
        verdict.kind = Verdict::RUNTIME_ERROR;
        verdict.message = of_run(task.used_too_much());
    } else if (problem == FLOODED) {
        verdict.kind = Verdict::RUNTIME_ERROR;
        verdict.message = of_run(OUTPUT_OVER);
    } else if (problem == NOT_ENDED) {
        verdict.kind = Verdict::TIME_LIMIT;
        verdict.message = of_run("stopped after " + seconds(run_time) + "s");
    } else if (problem == SLOW) {
        verdict.kind = Verdict::TIME_LIMIT;
        verdict.message = of_run("");
    } else if (problem == FAILED) {
        verdict.kind = Verdict::RUNTIME_ERROR;
        verdict.message = of_run(solution->description);
    } else if (problem == LATE) {
        verdict.kind = Verdict::WRONG_ANSWER;
        verdict.message = NEXT_RUN + " came too late: run " + std::to_string(number) + " had ended more than a "
                          "time limit before, and the interactor was given the end of its input";
    } else if (problem == INTERACTOR_NOT_ENDED) {
        verdict.kind = Verdict::WRONG_ANSWER;
        verdict.message = "the interactor did not end after the solution had";
    } else if (failed) {
        // What counts is which of the two ended first. A solution that had ended with an error, or
        // had taken too long, when the interactor ended: the interactor that then says no, to an
        // input that ended on it, says nothing of the answer (`failed` and the time are of a run
        // that was not seen to end after the interactor had said no, see after_rejection)
        verdict.kind = Verdict::RUNTIME_ERROR;
        verdict.message = of_run(solution->description);
    } else if (solution_ended && !after_rejection && run_time > task.time_limit) {
        verdict.kind = Verdict::TIME_LIMIT;
        verdict.message = of_run("");
    } else if (interactor.exit_code != 0) {
        // the interactor said no while the run was going on: a solution it has stopped talking to
        // may well have crashed after
        verdict.kind = Verdict::WRONG_ANSWER;
        // what it said, and how it ended if that is nothing or blank
        size_t from = said.find_first_not_of(" \t\r\n\f\v"), to = said.find_last_not_of(" \t\r\n\f\v");
        verdict.message = from == std::string::npos ? "" : trimmed(said.substr(from, to - from + 1));
        if (verdict.message.empty()) {
            verdict.message = "interactor: " + interactor.description;
        }
    } else if (task.interaction == Task::RUN_TWICE) {
        // what the last run printed is the output of the test, and is kept only now
        std::string unwritten = write_file(output, run->printed);
        if (!unwritten.empty()) {
            verdict.kind = Verdict::RUNTIME_ERROR;
            verdict.message = unwritten;
            return verdict;
        }
        Verdict checked = check(task, input, answer, output);
        checked.milliseconds = verdict.milliseconds;
        checked.output = run->printed;
        return checked;
    }
    return verdict;
}

/// Has the testing tool of the task run the solution on a test: the tool starts the solution and
/// talks to it, the tester only sees what the tool prints and how it ends.
static Verdict run_tool(const Task& task, const fs::path& input, const fs::path& answer) {
    Verdict verdict;
    auto started = std::chrono::steady_clock::now();
    std::string written;
    std::vector<std::string> command = task.external_command(input, task.scratch / "tool.out",
                                                             task.answer_given(answer), written);
    Process tool(command, Stream::file(input), Stream::pipe(), Stream::to_output(),
                 fs::absolute(task.directory).string(), true);
    if (!tool.started) {
        verdict.kind = Verdict::WRONG_ANSWER;
        verdict.message = "the testing tool could not be started: " + written + " (" + tool.not_started + ")";
        return verdict;
    }
    LastLines printed;
    Pump shown;
    shown.start([&](const std::atomic<bool>* stop) { collect(tool.from_output, nullptr, &printed, stop); });
    long long limit = 10 * task.time_limit + 10000;
    bool finished = tool.wait_for(limit);
    if (!finished) {
        tool.kill();
        tool.wait_for(-1);
    }
    // The tool has ended, and what it started ended with it, see Process. A program that got away
    // all the same may still hold the other end of the pipe: it is not waited for.
    shown.finish(DRAIN, {tool.from_output});
    verdict.milliseconds = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - started).count();
    if (!finished) {
        verdict.kind = Verdict::TIME_LIMIT;
        verdict.message = "the testing tool was stopped after " + seconds(verdict.milliseconds) + "s";
    } else if (tool.exit_code != 0) {
        // the end of what it printed is the reason: its last three lines that say something
        verdict.kind = Verdict::WRONG_ANSWER;
        std::vector<std::string> last = printed.lines();
        for (const std::string& line : last) {
            verdict.message += (verdict.message.empty() ? "" : "\n") + line;
        }
        if (last.empty()) {
            verdict.message = "testing tool: " + tool.description;
        }
    }
    return verdict;
}

/// Runs the solution on a test, the way the task is interacted with.
static Verdict run_test(const Task& task, const fs::path& input, const fs::path& answer, const fs::path& output) {
    // The output of an earlier run of the test is gone, whatever the task is. A new one is left by a
    // classic task, and by a run twice task whose interactor accepted.
    // A file is: a directory in its place stays, and is why the output cannot be written.
    std::error_code ignored;
    if (!fs::is_directory(output, ignored)) {
        fs::remove(output, ignored);
    }
    switch (task.interaction) {
        case Task::CLASSIC: {
            Verdict verdict = run_classic(task, input, answer, output);
            verdict.output = read_file(output);
            return verdict;
        }
        case Task::CONSOLE: return run_console(task);
        case Task::TOOL: return run_tool(task, input, answer);
        case Task::BROKEN: {
            Verdict verdict;
            verdict.kind = Verdict::WRONG_ANSWER;
            verdict.message = task.external_problem;
            return verdict;
        }
        default: return run_interactor(task, input, answer, output);
    }
}

// ---------------------------------------------------------------------------------------------
// test sets

static std::string verdict_name(const Verdict& verdict) {
    switch (verdict.kind) {
        case Verdict::OK: return "OK";
        case Verdict::WRONG_ANSWER: return "Wrong Answer";
        case Verdict::TIME_LIMIT: return "Time Limit";
        default: return "Runtime Error";
    }
}

static void print_test(const std::string& name, const std::optional<std::string>& input,
                       const std::optional<std::string>& answer) {
    std::lock_guard<std::mutex> lock(print_mutex);
    std::cout << LINE << "\n" << BLUE << "Test " << name << DEF << "\n";
    std::cout << BLUE << "Input:" << DEF << "\n" << trimmed(input.value_or("")) << "\n";
    if (answer) {
        std::cout << BLUE << "Expected:" << DEF << "\n" << trimmed(*answer) << "\n";
    }
    std::cout.flush();
}

static void print_verdict(const Verdict& verdict, const std::optional<std::string>& output) {
    std::lock_guard<std::mutex> lock(print_mutex);
    if (output && !output->empty()) {
        std::cout << BLUE << "Output:" << DEF << "\n" << trimmed(*output) << "\n";
    }
    std::cout << BLUE << "Time elapsed: " << seconds(verdict.milliseconds) << "s" << DEF << "\n";
    std::cout << BLUE << "Verdict: " << (verdict.kind == Verdict::OK ? GREEN : RED) << verdict_name(verdict);
    if (!verdict.message.empty()) {
        std::cout << " (" << verdict.message << ")";
    }
    std::cout << DEF << std::endl;
}

/// The stored tests of the task. Returns whether all of them passed.
static bool run_stored(const Task& task) {
    const char* set = "Sample tests";
    std::vector<std::string> selected = names_from("CHELPER_TESTS");
    bool all = !has_environment("CHELPER_TESTS");
    std::vector<std::string> skipped = names_from("CHELPER_SKIP_TESTS");
    if (has_environment("CHELPER_KEPT")) {
        // a task kept as a test is run with nobody there to say which tests are switched off: its
        // description says it
        skipped.insert(skipped.end(), task.disabled.begin(), task.disabled.end());
    }
    {
        std::lock_guard<std::mutex> lock(print_mutex);
        std::cout << LINE << "\n" << BLUE << "Test set: " << set << DEF << std::endl;
    }
    ide_message("testSuiteStarted", {{"name", set}});
    int total = 0, failed = 0;
    long long max_time = 0;
    for (const std::string& test : task.test_names()) {
        if (!all && std::find(selected.begin(), selected.end(), test) == selected.end()) {
            continue;
        }
        std::string ide_name = "Test " + test;
        if (all && std::find(skipped.begin(), skipped.end(), test) != skipped.end()) {
            ide_message("testIgnored", {{"name", ide_name}, {"message", "Test is switched off"}});
            continue;
        }
        total++;
        fs::path input = task.input_file(test), answer = task.answer_file(test), output = task.output_file(test);
        std::optional<std::string> expected = read_file(answer);
        ide_message("testStarted", {{"name", ide_name}, {"locationHint", "chelper-rust://" + task.name + "/" + test}});
        print_test(test, read_file(input), expected);
        if (task.interaction != Task::CLASSIC && task.interaction != Task::BROKEN) {
            std::lock_guard<std::mutex> lock(print_mutex);
            std::cout << BLUE << (task.interaction == Task::TOOL ? "The testing tool" : "Interacting") << DEF
                      << std::endl;
        }
        Verdict verdict = run_test(task, input, answer, output);
        std::optional<std::string> printed = verdict.output;
        print_verdict(verdict, printed);
        max_time = std::max(max_time, verdict.milliseconds);
        if (verdict.kind != Verdict::OK) {
            failed++;
            std::string message = verdict_name(verdict) + (verdict.message.empty() ? "" : " (" + verdict.message + ")");
            if (verdict.kind == Verdict::WRONG_ANSWER && expected && printed) {
                ide_message("testFailed", {{"name", ide_name}, {"message", message}, {"type", "comparisonFailure"},
                                           {"expected", *expected}, {"actual", *printed}});
            } else {
                ide_message("testFailed", {{"name", ide_name}, {"message", message}});
            }
        }
        ide_message("testFinished", {{"name", ide_name}, {"duration", std::to_string(verdict.milliseconds)}});
    }
    {
        std::lock_guard<std::mutex> lock(print_mutex);
        if (failed == 0) {
            std::cout << BLUE << "All " << GREEN << total << BLUE << " tests passed, max time elapsed: "
                      << seconds(max_time) << "s" << DEF << std::endl;
        } else {
            std::cout << RED << failed << "/" << total << BLUE << " tests failed" << DEF << std::endl;
        }
    }
    ide_message("testSuiteFinished", {{"name", set}});
    return failed == 0;
}

/// Runs a program of the task that prints to a file; says how it failed, if it did.
static std::string produce(const std::vector<std::string>& command, const Stream& in, const fs::path& output,
                           long long limit) {
    Process process(command, in, Stream::file(output));
    if (!process.wait_for(limit)) {
        process.kill();
        process.wait_for(-1);
        return "did not finish in " + seconds(limit) + "s";
    }
    return process.description;
}

/// How a generated test failed: it could not be made, and `problem` says why, or the solution did
/// not pass it, and that is the verdict.
struct Failed {
    bool unmade = false;
    std::string problem;
    Verdict verdict;

    static Failed not_made(const std::string& problem) {
        Failed failed;
        failed.unmade = true;
        failed.problem = problem;
        return failed;
    }

    static Failed run(const Verdict& verdict) {
        Failed failed;
        failed.verdict = verdict;
        return failed;
    }
};

/// Makes the generated test of that number in the directory of the worker and runs the solution on
/// it, each program started for it. Returns how it failed, if it did.
static std::optional<Failed> stress_test(const Task& worker, long long number) {
    fs::path input = worker.scratch / "stress.in", answer = worker.scratch / "stress.ans",
             output = worker.scratch / "stress.out";
    std::error_code ignored;
    fs::remove(answer, ignored);
    std::string problem = produce({worker.stress, std::to_string(number)}, Stream::inherit(), input, 60000);
    if (!problem.empty()) {
        return Failed::not_made("The generator failed on test " + std::to_string(number) + ": " + problem);
    }
    if (!worker.brute.empty()) {
        problem = produce({worker.brute}, Stream::file(input), answer, 600000);
        if (!problem.empty()) {
            return Failed::not_made("brute.cpp failed on test " + std::to_string(number) + ": " + problem);
        }
    }
    Verdict verdict = run_test(worker, input, answer, output);
    if (verdict.kind != Verdict::OK) {
        return Failed::run(verdict);
    }
    return std::nullopt;
}

/// The workers of a stress run each run a test at a time, and one of them at times runs a test
/// alone: with nothing else of the run going on, so that the time it takes is its own and not that
/// of a machine with ten other things to do. That is how a test the solution was too slow for is
/// run again. The others end the test they are at and wait. One that waits to be alone is let in
/// before any new test is begun.
class Calm {
public:
    explicit Calm(int workers) : workers(workers) {}

    /// Whether there is more than one worker: whether a test may have been run among others.
    bool many() const { return workers > 1; }

    /// Around a test of a worker.
    void enter() {
        std::unique_lock<std::mutex> lock(mutex);
        changed.wait(lock, [&] { return !alone && waiting == 0; });
        running++;
    }

    void leave() {
        {
            std::lock_guard<std::mutex> lock(mutex);
            running--;
        }
        changed.notify_all();
    }

    /// Around what a worker that is at a test runs alone.
    class Alone {
    public:
        explicit Alone(Calm* calm) : calm(calm) {
            if (calm == nullptr) {
                return;
            }
            std::unique_lock<std::mutex> lock(calm->mutex);
            calm->running--;
            calm->waiting++;
            calm->changed.notify_all();
            calm->changed.wait(lock, [&] { return !calm->alone && calm->running == 0; });
            calm->waiting--;
            calm->alone = true;
        }

        ~Alone() {
            if (calm == nullptr) {
                return;
            }
            {
                std::lock_guard<std::mutex> lock(calm->mutex);
                calm->alone = false;
                calm->running++;
            }
            calm->changed.notify_all();
        }

        Alone(const Alone&) = delete;

    private:
        Calm* calm;
    };

private:
    int workers;
    std::mutex mutex;
    std::condition_variable changed;
    int running = 0, waiting = 0;
    bool alone = false;
};

/// As stress_test by a worker among others: a test the solution was too slow for is run once more
/// alone, and has passed if it is in time then.
static std::optional<Failed> stress_among(const Task& worker, Calm* calm, long long number) {
    std::optional<Failed> failed = stress_test(worker, number);
    if (failed && !failed->unmade && failed->verdict.kind == Verdict::TIME_LIMIT && calm != nullptr && calm->many()) {
        Calm::Alone alone(calm);
        Verdict again = run_test(worker, worker.scratch / "stress.in", worker.scratch / "stress.ans",
                                 worker.scratch / "stress.out");
        if (again.kind == Verdict::OK) {
            return std::nullopt;
        }
        return Failed::run(again);
    }
    return failed;
}

#if defined(CHELPER_SERVES) && !defined(_WIN32) && (defined(__GLIBC__) || defined(__APPLE__))

/// A program of the task that is started once for a stress run and asked for one test after
/// another, see tools/serve.cpp, which is linked into it and does the answering: for every request
/// it makes a copy of the program, and the copy runs the test. It is started when it is first
/// asked, and anew after a request it did not get through.
class Server {
public:
    /// LOST is a test that was not run: the program could not be started or asked, or was gone
    /// before it answered. That says nothing of the test.
    enum Answer { OK, FAILED, TIME, MEMORY, PRINTED, STOPPED, LOST };

    /// `stop` is set when the run is over, another worker having found its test: a run that is
    /// waited for then is stopped.
    Server(std::vector<std::string> command, const std::atomic<bool>* stop)
        : command(std::move(command)), stop(stop) {}

    /// Has the program run a test: with that file as its standard input (none if empty), printing
    /// to that file, with that first argument (its own if empty). The run may take `limit`
    /// milliseconds, and hold `memory` bytes if that is not 0; if `watched`, what it prints may not
    /// be longer than a solution may print. One that goes over any of them is stopped. `how` is
    /// how a run that failed ended.
    Answer ask(const std::string& input, const std::string& output, const std::string& argument, long long limit,
               long long memory, bool watched, std::string* how = nullptr) {
        if (!program) {
            unread.clear();
            // what it says of itself is not shown: a test that fails is run again, each program
            // started for it, and what is said then is
            program = std::make_unique<Process>(command, Stream::pipe(), Stream::pipe(), Stream::file("/dev/null"),
                                                "", true, true);
            if (!program->started) {
                program.reset();
                return LOST;
            }
        }
        std::string request = input + "\t" + output + "\t" + argument + "\n";
        if (!write_handle(program->to_input, request.data(), request.size(), stop)) {
            drop();
            return *stop ? STOPPED : LOST;
        }
        auto started = std::chrono::steady_clock::now();
        pid_t copy = -1;
        while (true) {
            for (size_t end; (end = unread.find('\n')) != std::string::npos;) {
                std::string said = unread.substr(0, end);
                unread.erase(0, end + 1);
                if (said.compare(0, MARK.size(), MARK) != 0) {
                    continue;
                }
                said.erase(0, MARK.size());
                if (said.compare(0, 4, "pid ") == 0) {
                    copy = (pid_t) std::atol(said.c_str() + 4);
                    know(copy);
                } else if (said == "ok") {
                    know(-1);
                    return OK;
                } else if (said.compare(0, 5, "lost ") == 0) {
                    know(-1);
                    return LOST;
                } else {
                    know(-1);
                    if (how != nullptr) {
                        *how = said.compare(0, 7, "failed ") == 0 ? said.substr(7) : said;
                        if (how->compare(0, 7, "signal ") == 0 && std::atoi(how->c_str() + 7) > 0) {
                            // named as that of a program started for the test is
                            *how = signal_told(std::atoi(how->c_str() + 7));
                        }
                    }
                    return FAILED;
                }
            }
            long long left = limit - std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::steady_clock::now() - started).count();
            if (left <= 0) {
                drop();
                return TIME;
            }
            struct pollfd waited{program->from_output, POLLIN, 0};
            if (poll(&waited, 1, (int) std::min(left, 20LL)) > 0) {
                char buffer[4096];
                ssize_t done = read(program->from_output, buffer, sizeof(buffer));
                if (done < 0 && errno == EINTR) {
                    continue;
                }
                if (done <= 0) {
                    // it is gone: the tester is being stopped, or something stopped the program
                    drop();
                    return LOST;
                }
                unread.append(buffer, (size_t) done);
                continue;
            }
            // It has not answered for a while, and is looked at: one that prints for ever is
            // stopped before the disk is full, one that goes wrong before it has all the memory
            if (*stop) {
                drop();
                return STOPPED;
            }
            std::error_code unknown;
            if (watched && fs::file_size(output, unknown) > OUTPUT_LIMIT && !unknown) {
                drop();
                return PRINTED;
            }
            if (memory > 0 && copy > 0 && held.of(copy) > memory) {
                drop();
                return MEMORY;
            }
        }
    }

private:
    /// Stops the program with the copy that is running a test. The copy is a group of its own, with
    /// what it has started, see tools/serve.cpp: it is stopped by that. What of it is still there
    /// for a moment after writes to files no test that is run next has: they are made anew.
    void drop() {
        know(-1, true);
        program.reset();
    }

    /// The copy that is running a test is written down with the programs of the tester, to be
    /// stopped with them should the tester be: -1 once it has ended, when its number may be that
    /// of something else. `stopped` has it stopped as it is forgotten.
    void know(pid_t copy, bool stopped = false) {
        std::lock_guard<std::mutex> lock(running_mutex);
        if (known > 0) {
            if (stopped) {
                ::kill(-known, SIGKILL);
            }
            auto written = std::find(running_programs.begin(), running_programs.end(), -known);
            if (written != running_programs.end()) {
                running_programs.erase(written);
            }
        }
        known = copy;
        if (copy > 0) {
            running_programs.push_back(-copy);
            if (halting) {
                // the tester is being stopped, and has stopped what it knew of already: this one
                // came after, and nobody would stop it
                ::kill(-copy, SIGKILL);
            }
        }
    }

public:
    ~Server() { drop(); }

private:
    pid_t known = -1;

    inline static const std::string MARK = "##chelper ";
    std::vector<std::string> command;
    const std::atomic<bool>* stop;
    /// Stopped, with the copy that is running a test, when it is let go of.
    std::unique_ptr<Process> program;
    /// What it has said that is not a whole line yet.
    std::string unread;
    Held held;
};

/// The programs of a worker that are asked for one test after another.
struct Served {
    const std::atomic<bool>* stop = nullptr;
    Calm* calm = nullptr;
    std::unique_ptr<Server> stress, brute, solution, checker;

    std::unique_ptr<Server> server(std::vector<std::string> command) const {
        return std::make_unique<Server>(std::move(command), stop);
    }
};

/// Whether a name can be a field of a request, which is a line with tabs between its fields.
static bool sendable(const std::string& name) {
    return !name.empty() && name.find_first_of("\t\n\r") == std::string::npos;
}

/// What is said of a test that failed when it was run by the programs that are asked for one test
/// after another, and did not when it was run again, each program started for it.
static const char* NOT_AGAIN = "once, and not when it was run again on the same test: it does not do the same "
                               "thing every time";

/// As stress_test, by the programs that are asked for one test after another, where the task can be
/// run that way: one whose solution reads the test and prints. A test that does not pass is run
/// once more, each program started for it, and it is that run that is told of. It is the same
/// test: what the generator printed is kept, and made anew only if the generator is what failed (one
/// that does not go by the number of the test would print another). A run that passes then is a
/// failure only if the program itself had ended badly: one that took too long or too much among
/// the many that run, or was not run at all (Server::LOST), has passed.
static std::optional<Failed> served_test(const Task& worker, Served& served, long long number) {
    const char* off = std::getenv("CHELPER_STRESS_SERVE");
    fs::path input = worker.scratch / "stress.in", answer = worker.scratch / "stress.ans",
             output = worker.scratch / "stress.out", said = worker.scratch / "checker.txt";
    if (worker.interaction != Task::CLASSIC || (off != nullptr && std::string(off) == "0") ||
        !sendable(input.string()) || !sendable(answer.string()) || !sendable(output.string())) {
        return stress_among(worker, served.calm, number);
    }
    // Every file is made anew, not written over: a program of an earlier test that something left
    // running would write to the file it has, not to the one of this test
    std::error_code ignored;
    auto fresh = [&](const fs::path& file) { fs::remove(file, ignored); };
    std::string test = std::to_string(number);
    if (!served.stress) {
        // the number of a test is written over this argument, see tools/serve.cpp
        served.stress = served.server({worker.stress, std::string(20, '0')});
    }
    // a run that was stopped because the stress run is over says nothing of its test
    fresh(input);
    Server::Answer ran = served.stress->ask("", input.string(), test, 60000, 0, false);
    if (ran == Server::STOPPED) {
        return std::nullopt;
    }
    if (ran != Server::OK) {
        fresh(input);
        fresh(answer);
        fresh(output);
        std::optional<Failed> failed = stress_among(worker, served.calm, number);
        if (failed || ran != Server::FAILED) {
            return failed;
        }
        return Failed::not_made("The generator failed on test " + test + " " + NOT_AGAIN);
    }
    // an answer that was left is not the one of this test
    fresh(answer);
    // whether the answer is one a copy of the brute made
    bool asked_brute = false;
    if (!worker.brute.empty()) {
        if (!served.brute) {
            served.brute = served.server({worker.brute});
        }
        ran = served.brute->ask(input.string(), answer.string(), "", 600000, 0, false);
        if (ran == Server::STOPPED) {
            return std::nullopt;
        }
        asked_brute = ran == Server::OK;
        if (ran != Server::OK) {
            fresh(answer);
            std::string problem = produce({worker.brute}, Stream::file(input), answer, 600000);
            if (!problem.empty()) {
                return Failed::not_made("brute.cpp failed on test " + test + ": " + problem);
            }
            if (ran == Server::FAILED) {
                return Failed::not_made("brute.cpp failed on test " + test + " " + NOT_AGAIN);
            }
        }
    }
    if (!served.solution) {
        served.solution = served.server({worker.solution});
    }
    fresh(output);
    auto started = std::chrono::steady_clock::now();
    std::string how;
    ran = served.solution->ask(input.string(), output.string(), "", worker.kill_limit(),
                               worker.layout.memory_limit * 1024 * 1024, true, &how);
    if (ran == Server::STOPPED) {
        return std::nullopt;
    }
    long long milliseconds = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - started).count();
    Verdict found;
    // whether a run that passes when it is run again is a failure all the same
    bool counts = true;
    std::error_code unknown;
    // what it printed is looked at first: a run that printed too much is that, however long it took
    if (ran == Server::PRINTED || (ran != Server::LOST && fs::file_size(output, unknown) > OUTPUT_LIMIT && !unknown)) {
        found.kind = Verdict::RUNTIME_ERROR;
        found.message = OUTPUT_OVER;
    } else if (ran == Server::TIME || (ran == Server::OK && milliseconds > worker.time_limit)) {
        found.kind = Verdict::TIME_LIMIT;
        counts = false;
    } else if (ran == Server::MEMORY) {
        found.kind = Verdict::RUNTIME_ERROR;
        found.message = worker.used_too_much();
        counts = false;
    } else if (ran == Server::LOST) {
        found.kind = Verdict::RUNTIME_ERROR;
        counts = false;
    } else if (ran != Server::OK) {
        found.kind = Verdict::RUNTIME_ERROR;
        found.message = how.empty() ? "it ended" : how;
    } else if (worker.checker.empty()) {
        found = check(worker, input, answer, output);
    } else {
        if (!served.checker) {
            // its arguments are the same for every test of the worker
            served.checker = served.server(
                {worker.checker, input.string(), output.string(), worker.answer_given(answer).string()});
        }
        fresh(said);
        std::string ended;
        Server::Answer checked = served.checker->ask("", said.string(), "", 60000, 0, false, &ended);
        if (checked == Server::STOPPED) {
            return std::nullopt;
        }
        if (checked != Server::OK) {
            // what it said, as it is told when the checker is started for the test, see check
            std::string message = first_lines(read_file(said).value_or(""));
            found.kind = Verdict::WRONG_ANSWER;
            found.message = !message.empty() ? message : "checker: " + (ended.empty() ? "it did not answer" : ended);
            counts = checked == Server::FAILED;
        }
    }
    if (found.kind == Verdict::OK) {
        return std::nullopt;
    }
    fresh(output);
    // With the other workers waiting if it is the time that is in question, see Calm; a run that
    // failed otherwise is run beside them, which is as good and is not held up by a test of theirs
    // that takes long. Should that run be too slow in its turn, it is run once more with them waiting
    Verdict alone;
    if (found.kind != Verdict::TIME_LIMIT) {
        alone = run_test(worker, input, answer, output);
    }
    if (found.kind == Verdict::TIME_LIMIT || alone.kind == Verdict::TIME_LIMIT) {
        fresh(output);
        Calm::Alone nothing_else(served.calm);
        alone = run_test(worker, input, answer, output);
    }
    if (alone.kind != Verdict::OK && asked_brute) {
        // The answer is that of the brute as a copy: it is made once more by the brute started for
        // the test. If it is another, it is the brute that does not do the same thing every time,
        // and what the solution printed is looked at against the answer made now, which is the one
        // that is kept. The solution is not run for it once more: a run that failed otherwise has
        // failed whatever the answer
        std::optional<std::string> before = read_file(answer);
        fresh(answer);
        std::string problem = produce({worker.brute}, Stream::file(input), answer, 600000);
        if (!problem.empty()) {
            return Failed::not_made("brute.cpp failed on test " + test + ": " + problem);
        }
        if (read_file(answer) != before && alone.kind == Verdict::WRONG_ANSWER) {
            Verdict judged = check(worker, input, answer, output);
            if (judged.kind == Verdict::OK) {
                return Failed::not_made("brute.cpp printed another answer on test " + test + " " + NOT_AGAIN);
            }
            alone.kind = judged.kind;
            alone.message = judged.message;
        }
    }
    if (alone.kind != Verdict::OK) {
        return Failed::run(alone);
    }
    // The time and the memory of a run among many others are not those of a run by itself: started
    // for the test alone the solution was in time, and that counts
    if (!counts) {
        return std::nullopt;
    }
    found.message += (found.message.empty() ? "" : ", ") + std::string(NOT_AGAIN);
    found.output = alone.output;
    found.milliseconds = alone.milliseconds;
    return Failed::run(found);
}

#else

struct Served {
    const std::atomic<bool>* stop = nullptr;
    Calm* calm = nullptr;
};

static std::optional<Failed> served_test(const Task& worker, Served& served, long long number) {
    return stress_among(worker, served.calm, number);
}

#endif

/// How many generated tests are run at the same time, unless CHELPER_STRESS_WORKERS says.
static const int STRESS_WORKERS = 10;

/// Generated tests, until one fails: that one is kept as a test of the task. Returns false then.
///
/// Several are run at the same time, each by a worker with files of its own: worker k of n runs
/// the tests k, k + n, k + 2n and so on. The first failure any of them comes to ends the run; it
/// need not be the one with the smallest number.
static bool run_stress(const Task& task) {
    const char* set = "Stress";
    {
        std::lock_guard<std::mutex> lock(print_mutex);
        std::cout << LINE << "\n" << BLUE << "Test set: " << set << DEF << std::endl;
    }
    ide_message("testStarted", {{"name", set}});
    auto fail = [&](const std::string& message) {
        {
            std::lock_guard<std::mutex> lock(print_mutex);
            std::cout << RED << message << DEF << std::endl;
        }
        ide_message("testFailed", {{"name", set}, {"message", message}});
        ide_message("testFinished", {{"name", set}});
        return false;
    };
    if (task.stress.empty()) {
        return fail("The task has no stress.cpp, the program that prints a test");
    }
    if (task.interaction == Task::CONSOLE) {
        return fail("An interactive task needs an interactor to be stress tested");
    }
    quiet = true;
    // Nobody watches a single generated test: a solution that does not end on one is stopped, a
    // Time Limit, and that test is kept as any other that failed.
    stopping = true;
    // A task whose solution is talked to is run one test at a time, with the files of the task
    // itself: what such a run shares is not looked into here
    int count = 1;
    std::vector<Task> copies;
    if (task.interaction == Task::CLASSIC) {
        // not more by itself than the machine can run at a time: the tests would only wait for each other
        count = (int) std::min<unsigned>(STRESS_WORKERS, std::max(1u, std::thread::hardware_concurrency()));
        const char* asked = std::getenv("CHELPER_STRESS_WORKERS");
        if (asked != nullptr && std::strlen(asked) <= 2 && std::strspn(asked, "0123456789") == std::strlen(asked) &&
            std::atoi(asked) >= 1 && std::atoi(asked) <= 32) {
            count = std::atoi(asked);
        } else if (asked != nullptr && asked[0] != 0) {
            std::lock_guard<std::mutex> lock(print_mutex);
            std::cout << BLUE << "CHELPER_STRESS_WORKERS is \"" << asked << "\", which is not a number from 1 to 32: "
                      << count << " tests are run at a time" << DEF << std::endl;
        }
        copies.reserve((size_t) count);
        for (int number = 0; number < count; number++) {
            copies.push_back(task.worker(number));
        }
    }
    auto worker_of = [&](int index) -> const Task& { return copies.empty() ? task : copies[(size_t) index]; };
    auto started = std::chrono::steady_clock::now();
    // the first failure, with the worker it is of and the number of its test; the rest stop for it
    std::mutex found_mutex;
    std::optional<Failed> found;
    int found_by = 0;
    long long found_number = 0;
    std::atomic<bool> stop{false};
    std::atomic<long long> passed{0};
    // the second of the run that was last told of
    std::atomic<long long> reported{0};
    Calm calm(count);
    auto work = [&](int index) {
        const Task& worker = worker_of(index);
        // what this thread waits for is stopped once another has found the test of the run
        run_over = &stop;
        Served served;
        served.stop = &stop;
        served.calm = &calm;
        for (long long number = index + 1; !stop; number += count) {
            std::optional<Failed> failed;
            calm.enter();
            try {
                failed = served_test(worker, served, number);
            } catch (const std::exception& error) {
                // a file that could not be looked at, say: the run ends for it, and says so
                failed = Failed::not_made("Test " + std::to_string(number) + " could not be run: " + error.what());
            }
            calm.leave();
            if (stop && !failed) {
                // it may not have been run to its end
                break;
            }
            if (failed) {
                // a test another worker has failed already is the one of the run
                std::lock_guard<std::mutex> lock(found_mutex);
                if (!found) {
                    found = std::move(failed);
                    found_by = index;
                    found_number = number;
                    stop = true;
                }
                break;
            }
            long long total = ++passed;
            long long second = std::chrono::duration_cast<std::chrono::seconds>(
                std::chrono::steady_clock::now() - started).count();
            long long told = reported.load();
            if (second > told && reported.compare_exchange_strong(told, second)) {
                std::lock_guard<std::mutex> lock(print_mutex);
                std::cout << total << " tests passed in " << second << " s." << std::endl;
            }
        }
    };
    if (count == 1) {
        work(0);
        run_over = nullptr;
    } else {
        std::vector<std::thread> running;
        for (int index = 0; index < count; index++) {
            running.emplace_back(work, index);
        }
        for (std::thread& thread : running) {
            thread.join();
        }
    }
    if (!found) {
        return true;
    }
    if (found->unmade) {
        return fail(found->problem);
    }
    const Task& worker = worker_of(found_by);
    const Verdict& verdict = found->verdict;
    fs::path input = worker.scratch / "stress.in", answer = worker.scratch / "stress.ans";
    // kept as a test of the task: _1, _2, ...
    std::vector<std::string> taken = task.test_names();
    int free = 1;
    while (std::find(taken.begin(), taken.end(), "_" + std::to_string(free)) != taken.end()) {
        free++;
    }
    std::string kept = "_" + std::to_string(free);
    std::error_code ignored, not_kept;
    fs::create_directories(task.tests, ignored);
    fs::copy_file(input, task.input_file(kept), fs::copy_options::overwrite_existing, not_kept);
    if (!not_kept && fs::exists(answer)) {
        fs::copy_file(answer, task.answer_file(kept), fs::copy_options::overwrite_existing, not_kept);
    }
    print_test(std::to_string(found_number), read_file(input), read_file(answer));
    print_verdict(verdict, verdict.output);
    return fail("Generated test " + std::to_string(found_number) + " failed" +
                (not_kept ? " and could not be kept as test " + kept + " (" + not_kept.message() + "): "
                          : " and is now test " + kept + ": ") +
                verdict_name(verdict) + (verdict.message.empty() ? "" : " (" + verdict.message + ")"));
}

/// The tests the extra_tests part of the task prints, each run once. Returns whether all passed.
static bool run_extra(const Task& task) {
    const char* set = "Extra tests";
    {
        std::lock_guard<std::mutex> lock(print_mutex);
        std::cout << LINE << "\n" << BLUE << "Test set: " << set << DEF << std::endl;
    }
    ide_message("testSuiteStarted", {{"name", set}});
    int total = 0, failed = 0;
    long long max_time = 0;
    auto finish = [&](const std::string& problem) {
        std::lock_guard<std::mutex> lock(print_mutex);
        if (!problem.empty()) {
            std::cout << RED << problem << DEF << std::endl;
        } else if (failed == 0) {
            std::cout << BLUE << "All " << GREEN << total << BLUE << " tests passed, max time elapsed: "
                      << seconds(max_time) << "s" << DEF << std::endl;
        } else {
            std::cout << RED << failed << "/" << total << BLUE << " tests failed" << DEF << std::endl;
        }
    };
    // a test that cannot be made is a failed test, so that it is seen
    // (The tests that were asked for by their numbers are the ones that failed then, each where a test of its
    // number would be: they are run again as the ones that failed.)
    std::vector<std::string> asked;
    const auto all_digits = [](const std::string& text) {
        return !text.empty() && std::all_of(text.begin(), text.end(), [](unsigned char digit) { return digit >= '0' && digit <= '9'; });
    };
    for (const std::string& entry : names_from("CHELPER_EXTRA_TESTS")) {
        // (also what was written for a number and is none: it is no test, said without a place)
        std::string plain = entry;
        if (all_digits(entry)) {
            plain = entry.substr(std::min(entry.find_first_not_of('0'), entry.size()));
            if (plain.empty()) {
                plain = "0";
            }
        }
        if (std::find(asked.begin(), asked.end(), plain) == asked.end()) {
            asked.push_back(plain);
        }
    }
    auto broken = [&](const std::string& name, const std::string& problem) {
        if (asked.empty()) {
            ide_message("testStarted", {{"name", name}});
            ide_message("testFailed", {{"name", name}, {"message", problem}});
            ide_message("testFinished", {{"name", name}});
        }
        for (const std::string& number : asked) {
            if (all_digits(number)) {
                ide_message("testStarted", {{"name", "Extra test " + number}, {"locationHint", "chelper-extra://" + task.name + "/" + number}});
            } else {
                ide_message("testStarted", {{"name", "Extra test " + number}});
            }
            ide_message("testFailed", {{"name", "Extra test " + number}, {"message", problem}});
            ide_message("testFinished", {{"name", "Extra test " + number}});
        }
        finish(problem);
        ide_message("testSuiteFinished", {{"name", set}});
        return false;
    };
    if (task.extra_tests.empty()) {
        return broken("Extra tests", "The task has no extra_tests.cpp");
    }
    if (task.interaction == Task::CONSOLE) {
        return broken("Extra tests", "An interactive task needs an interactor for its generated tests");
    }
    fs::path input = task.scratch / "extra.in", answer = task.scratch / "extra.ans",
             output = task.scratch / "extra.out", count_file = task.scratch / "extra.count";
    std::string problem = produce({task.extra_tests}, Stream::inherit(), count_file, 60000);
    long long count = 0;
    if (problem.empty()) {
        try {
            // (a number and nothing else, as the other testers take it)
            std::string said = read_file(count_file).value_or("");
            said.erase(0, said.find_first_not_of(" \t\r\n"));
            said.erase(said.find_last_not_of(" \t\r\n") + 1);
            if (!all_digits(said) || said.size() > 18) {
                throw std::invalid_argument(said);
            }
            count = std::stoll(said);
        } catch (...) {
            problem = "it did not print a number";
        }
    }
    if (!problem.empty()) {
        return broken("Extra tests", "extra_tests.cpp, asked how many tests it has: " + problem);
    }
    bool was_quiet = quiet;
    // The numbers of the ones that are run: all, or the ones that are chosen, each once, in their order. One
    // that is asked for and is not there is a test that failed: it was there when it was chosen. A number is
    // written as it is counted, in digits; what is not one is no test either.
    const bool some = has_environment("CHELPER_EXTRA_TESTS");
    std::vector<long long> numbers;
    if (some) {
        std::vector<std::string> missing;
        for (const std::string& entry : names_from("CHELPER_EXTRA_TESTS")) {
            const bool digits = std::all_of(entry.begin(), entry.end(), [](unsigned char digit) { return digit >= '0' && digit <= '9'; });
            std::string plain = entry;
            if (digits) {
                plain.erase(0, std::min(plain.find_first_not_of('0'), plain.size()));
            }
            long long number = digits && !plain.empty() && plain.size() <= 18 ? std::stoll(plain) : 0;
            if (number >= 1 && number <= count) {
                numbers.push_back(number);
            } else {
                const std::string absent = !digits ? entry : plain.empty() ? std::string("0") : plain;
                if (std::find(missing.begin(), missing.end(), absent) == missing.end()) {
                    missing.push_back(absent);
                }
            }
        }
        std::sort(numbers.begin(), numbers.end());
        numbers.erase(std::unique(numbers.begin(), numbers.end()), numbers.end());
        for (const std::string& entry : missing) {
            std::string ide_name = "Extra test " + entry;
            std::string absent = "there is no generated test " + entry + ": extra_tests.cpp has " + std::to_string(count);
            // (said to be where a test of that number would be, so that it is run again as the one that failed)
            if (std::all_of(entry.begin(), entry.end(), [](unsigned char digit) { return digit >= '0' && digit <= '9'; })) {
                ide_message("testStarted", {{"name", ide_name}, {"locationHint", "chelper-extra://" + task.name + "/" + entry}});
            } else {
                ide_message("testStarted", {{"name", ide_name}});
            }
            ide_message("testFailed", {{"name", ide_name}, {"message", absent}});
            ide_message("testFinished", {{"name", ide_name}});
            {
                std::lock_guard<std::mutex> lock(print_mutex);
                std::cout << RED << absent << DEF << std::endl;
            }
            total++;
            failed++;
        }
    }
    // (the ones that are chosen, and not every number up to the last: there may be a great many)
    for (long long next = 1, at = 0; some ? at < static_cast<long long>(numbers.size()) : next <= count; next++, at++) {
        const long long number = some ? numbers[static_cast<size_t>(at)] : next;
        std::string ide_name = "Extra test " + std::to_string(number);
        std::error_code ignored;
        fs::remove(answer, ignored);
        problem = produce({task.extra_tests, std::to_string(number)}, Stream::inherit(), input, 60000);
        if (problem.empty() && !task.brute.empty()) {
            problem = produce({task.brute}, Stream::file(input), answer, 600000);
            if (!problem.empty()) {
                problem = "brute.cpp failed: " + problem;
            }
        } else if (!problem.empty()) {
            problem = "extra_tests.cpp failed: " + problem;
        }
        total++;
        // (told apart from a stored test by where it is said to be: there is no file of it)
        ide_message("testStarted", {{"name", ide_name}, {"locationHint", "chelper-extra://" + task.name + "/" + std::to_string(number)}});
        std::optional<std::string> expected = read_file(answer);
        if (const char* directory = std::getenv("CHELPER_RUN_INPUTS");
                directory != nullptr && *directory != 0 && !has_environment("CHELPER_STRESS")) {
            // A run that is to leave what it was sent, one before a debugger, leaves the test itself there
            // as well, and its answer if there is one: a generated test is no file otherwise. What a test
            // before this one left there is gone first, and a file is there whole or not at all. (The test
            // is left where it was made, whatever became of its answer.)
            std::error_code failed_to;
            fs::create_directories(fs::path(directory), failed_to);
            const bool made = problem.empty() || problem.rfind("extra_tests.cpp failed", 0) != 0;
            const std::pair<fs::path, std::string> kept[] = {{input, "extra.in"}, {answer, "extra.ans"}};
            for (const auto& [from, name] : kept) {
                failed_to.clear();
                fs::remove(fs::path(directory) / name, failed_to);
                failed_to.clear();
                const bool there = name == "extra.in" ? made : problem.empty() && fs::is_regular_file(from, failed_to);
                if (!there) {
                    continue;
                }
                const fs::path part = fs::path(directory) / (name + ".part");
                failed_to.clear();
                fs::copy_file(from, part, fs::copy_options::overwrite_existing, failed_to);
                if (!failed_to) {
                    fs::rename(part, fs::path(directory) / name, failed_to);
                }
                if (failed_to) {
                    std::cerr << "The generated test could not be kept in " << directory << ": " << failed_to.message() << std::endl;
                    std::error_code ignored_too;
                    fs::remove(part, ignored_too);
                }
            }
        }
        print_test("extra " + std::to_string(number), read_file(input), expected);
        Verdict verdict;
        std::optional<std::string> printed;
        if (!problem.empty()) {
            verdict.kind = Verdict::RUNTIME_ERROR;
            verdict.message = problem;
        } else {
            // what a generated test says on the way is not shown: there may be a lot of it
            quiet = quiet || task.interaction != Task::CLASSIC;
            verdict = run_test(task, input, answer, output);
            quiet = was_quiet;
            printed = verdict.output;
        }
        print_verdict(verdict, printed);
        max_time = std::max(max_time, verdict.milliseconds);
        if (verdict.kind != Verdict::OK) {
            failed++;
            std::string message = verdict_name(verdict) + (verdict.message.empty() ? "" : " (" + verdict.message + ")");
            if (verdict.kind == Verdict::WRONG_ANSWER && expected && printed) {
                ide_message("testFailed", {{"name", ide_name}, {"message", message}, {"type", "comparisonFailure"},
                                           {"expected", trimmed(*expected)}, {"actual", trimmed(*printed)}});
            } else {
                ide_message("testFailed", {{"name", ide_name}, {"message", message}});
            }
        }
        ide_message("testFinished", {{"name", ide_name}, {"duration", std::to_string(verdict.milliseconds)}});
    }
    finish("");
    ide_message("testSuiteFinished", {{"name", set}});
    return failed == 0;
}

/// What the tester ends with when the task is not run: ctest, which runs the tasks kept as tests,
/// is told that this is a test that was skipped, and counts it as one.
static const int SKIPPED = 77;

static int run(int argc, char** argv);

int main(int argc, char** argv) {
#ifdef _WIN32
    // what is printed has the ends of lines it is given, as on every other system, and not one more
    _setmode(_fileno(stdout), _O_BINARY);
    _setmode(_fileno(stderr), _O_BINARY);
#endif
    int result = run(argc, argv);
    if (Console::used()) {
        // The thread that reads the console waits for a line that nobody may type, and has the
        // standard input while it does: ending the usual way would wait for it
        std::cout.flush();
        std::cerr.flush();
        std::fflush(stdout);
        std::fflush(stderr);
        std::_Exit(result);
    }
    return result;
}

static int run(int argc, char** argv) {
    if (argc != 3 && argc != 4) {
        std::cerr << "usage: chelper_tester <directory of the built programs> <directory of the task> [<program>]"
                  << std::endl;
        return 2;
    }
#ifndef _WIN32
    // a program that has ended does not read what is written to it
    signal(SIGPIPE, SIG_IGN);
    // A testing tool and what it has started are not left behind when the tester is stopped. The
    // signals that stop it are blocked here, before there is another thread, so in every thread,
    // and waited for by one, see await_stop
    sigemptyset(&stop_signals);
    sigaddset(&stop_signals, SIGINT);
    sigaddset(&stop_signals, SIGTERM);
    sigaddset(&stop_signals, SIGHUP);
    pthread_sigmask(SIG_BLOCK, &stop_signals, &inherited_signals);
    std::thread(await_stop).detach();
    // and the tester does not outlive the one that started it
    watch_launcher();
#endif
    Task task(argv[1], argv[2], argc > 3 ? argv[3] : "");
    if (task.solution.empty()) {
        std::cerr << "the solution of " << task.name << " is not built in " << argv[1] << std::endl;
        return 2;
    }
    if (task.interaction == Task::CONSOLE && has_environment("CHELPER_KEPT")) {
        // a task kept as a test is run with nobody there to type
        std::cout << BLUE << "skipped" << DEF << " " << task.name
                  << ": the solution is talked to in the console, and nobody types here" << std::endl;
        return SKIPPED;
    }
    if (!task.description_problem.empty()) {
        std::lock_guard<std::mutex> lock(print_mutex);
        std::cout << BLUE << "task.json of " << task.name << " could not be read (" << task.description_problem
                  << "): its defaults are assumed (a time limit of 2000 ms, no externalInteractor, not interactive, "
                  << "no test switched off)" << DEF << std::endl;
    }
    if (task.interaction == Task::RUN_TWICE && !task.interactor.empty()) {
        std::lock_guard<std::mutex> lock(print_mutex);
        std::cout << BLUE << "The task has both run_twice.cpp and interactor.cpp: run_twice.cpp is used, "
                  << "interactor.cpp is not" << DEF << std::endl;
    }
    if (has_environment("CHELPER_STRESS")) {
        return run_stress(task) ? 0 : 1;
    }
    // The generated tests are run with all the stored ones, and not with chosen ones; or it is they that
    // are chosen, by their numbers, and then the stored ones are only those that are named.
    // (none of them where none is chosen; ones that are chosen of a task that has none are tests that failed)
    const bool extra = has_environment("CHELPER_EXTRA_TESTS");
    // (An empty list of names with them is no stored test, and not all of them.)
    bool passed = (extra && names_from("CHELPER_TESTS").empty()) || run_stored(task);
    if (const char* directory = std::getenv("CHELPER_RUN_INPUTS");
            extra && directory != nullptr && *directory != 0 && !has_environment("CHELPER_STRESS")) {
        // (what a run before this one left there of a generated test is not this run's, whatever comes of it)
        std::error_code gone;
        fs::remove(fs::path(directory) / "extra.in", gone);
        fs::remove(fs::path(directory) / "extra.ans", gone);
    }
    if (extra ? !names_from("CHELPER_EXTRA_TESTS").empty() : !has_environment("CHELPER_TESTS") && !task.extra_tests.empty()) {
        passed = run_extra(task) && passed;
    } else if (extra && names_from("CHELPER_TESTS").empty()) {
        std::lock_guard<std::mutex> lock(print_mutex);
        std::cout << BLUE << "No test is chosen: none is run" << DEF << std::endl;
    }
    return passed ? 0 : 1;
}
