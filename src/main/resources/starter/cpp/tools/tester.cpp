// The tester of the tasks: runs the solution of a task on its tests, each in a process of its own,
// the way a judge does, and says which passed.
//
//     chelper_tester <directory of the built programs> <directory of the task> [<program>]
//
// The programs of a task are <program> itself, the solution, called as the directory of the task
// unless it is said otherwise, and its optional parts: <program>_checker, <program>_interactor,
// <program>_stress (prints a test to look for a failing one), <program>_extra_tests (prints tests
// that are run every time) and <program>_brute (a slow solution that is right). The tests are
// tests/<name>.in with the answer in tests/<name>.ans if it is known; what the solution printed is
// left in tests/<name>.out. The tester ends with 0 if every test passed.
//
// What the IDE asks for comes through the environment:
//     CHELPER_TEAMCITY    tests are also reported as TeamCity service messages (a test tree)
//     CHELPER_TESTS       the names of the tests to run, comma separated; all without it
//     CHELPER_SKIP_TESTS  the names of the tests that are switched off
//     CHELPER_STRESS      generate tests until one fails, and keep that one as a test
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
#include <iostream>
#include <mutex>
#include <optional>
#include <set>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

#ifdef _WIN32
#define NOMINMAX
#include <windows.h>
#else
#include <fcntl.h>
#include <signal.h>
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

#ifdef _WIN32

using Handle = HANDLE;
static const Handle NO_HANDLE = nullptr;

static void close_handle(Handle& handle) {
    if (handle != NO_HANDLE) {
        CloseHandle(handle);
        handle = NO_HANDLE;
    }
}

static long read_handle(Handle handle, char* buffer, size_t size) {
    DWORD done = 0;
    if (!ReadFile(handle, buffer, (DWORD) size, &done, nullptr)) {
        return 0;
    }
    return (long) done;
}

static bool write_handle(Handle handle, const char* data, size_t size) {
    while (size > 0) {
        DWORD done = 0;
        if (!WriteFile(handle, data, (DWORD) size, &done, nullptr) || done == 0) {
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

    Process(const std::vector<std::string>& command, const Stream& in, const Stream& out,
            const Stream& err = Stream::inherit()) {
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
        } else if (err.kind == Stream::TO_OUTPUT) {
            child_err = child_out;
        }
        STARTUPINFOA startup{};
        startup.cb = sizeof(startup);
        startup.dwFlags = STARTF_USESTDHANDLES;
        startup.hStdInput = child_in;
        startup.hStdOutput = child_out;
        startup.hStdError = child_err;
        std::string line;
        for (const std::string& argument : command) {
            line += (line.empty() ? "" : " ") + quoted(argument);
        }
        PROCESS_INFORMATION information{};
        started = CreateProcessA(nullptr, line.data(), nullptr, nullptr, TRUE, 0, nullptr, nullptr, &startup,
                                 &information) != 0;
        for (Handle handle : opened) {
            if (handle != INVALID_HANDLE_VALUE && handle != NO_HANDLE) {
                CloseHandle(handle);
            }
        }
        if (started) {
            process = information.hProcess;
            CloseHandle(information.hThread);
        } else {
            description = "it could not be started: " + command[0];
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
        close_handle(process);
    }

    /// Waits for the program to finish, at most that many milliseconds; forever if negative.
    bool wait_for(long long milliseconds) {
        if (finished) {
            return true;
        }
        if (WaitForSingleObject(process, milliseconds < 0 ? INFINITE : (DWORD) milliseconds) != WAIT_OBJECT_0) {
            return false;
        }
        DWORD code = 0;
        GetExitCodeProcess(process, &code);
        finished = true;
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
            TerminateProcess(process, 1);
        }
    }

    bool started = false;
    bool finished = false;
    int exit_code = -1;
    /// Empty for a program that ended well, otherwise how it ended.
    std::string description;

private:
    Handle process = NO_HANDLE;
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

static long read_handle(Handle handle, char* buffer, size_t size) {
    while (true) {
        ssize_t done = read(handle, buffer, size);
        if (done < 0 && errno == EINTR) {
            continue;
        }
        return done < 0 ? 0 : (long) done;
    }
}

static bool write_handle(Handle handle, const char* data, size_t size) {
    while (size > 0) {
        ssize_t done = write(handle, data, size);
        if (done < 0 && errno == EINTR) {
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

class Process {
public:
    /// The ends of the pipes on this side; NO_HANDLE for a stream that is not a pipe.
    Handle to_input = NO_HANDLE;
    Handle from_output = NO_HANDLE;

    Process(const std::vector<std::string>& command, const Stream& in, const Stream& out,
            const Stream& err = Stream::inherit()) {
        int child_in = -1, child_out = -1, child_err = -1;
        // every descriptor is closed in the programs started: an end of a pipe left open in another
        // program would keep its reader from ever seeing the end
        if (in.kind == Stream::FILE) {
            child_in = open(in.path.c_str(), O_RDONLY | O_CLOEXEC);
        } else if (in.kind == Stream::PIPE) {
            int ends[2];
            if (pipe(ends) == 0) {
                fcntl(ends[0], F_SETFD, FD_CLOEXEC);
                fcntl(ends[1], F_SETFD, FD_CLOEXEC);
                child_in = ends[0];
                to_input = ends[1];
            }
        }
        if (out.kind == Stream::FILE) {
            child_out = open(out.path.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
        } else if (out.kind == Stream::PIPE) {
            int ends[2];
            if (pipe(ends) == 0) {
                fcntl(ends[0], F_SETFD, FD_CLOEXEC);
                fcntl(ends[1], F_SETFD, FD_CLOEXEC);
                from_output = ends[0];
                child_out = ends[1];
            }
        }
        if (err.kind == Stream::FILE) {
            child_err = open(err.path.c_str(), O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
        }
        std::vector<char*> arguments;
        for (const std::string& argument : command) {
            arguments.push_back(const_cast<char*>(argument.c_str()));
        }
        arguments.push_back(nullptr);
        std::fflush(stdout);
        std::fflush(stderr);
        process = fork();
        if (process == 0) {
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
            execv(arguments[0], arguments.data());
            _exit(127);
        }
        for (int descriptor : {child_in, child_out, child_err}) {
            if (descriptor != -1) {
                close(descriptor);
            }
        }
        if (process < 0) {
            description = "it could not be started: " + command[0];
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
    }

    /// Waits for the program to finish, at most that many milliseconds; forever if negative.
    bool wait_for(long long milliseconds) {
        if (finished) {
            return true;
        }
        auto until = std::chrono::steady_clock::now() + std::chrono::milliseconds(milliseconds);
        long long pause = 50;
        while (true) {
            int status = 0;
            pid_t result = waitpid(process, &status, milliseconds < 0 ? 0 : WNOHANG);
            if (result == process) {
                finished = true;
                if (WIFSIGNALED(status)) {
                    int number = WTERMSIG(status);
                    const char* name = number == SIGSEGV ? " (segmentation fault)"
                                       : number == SIGABRT ? " (aborted)"
                                       : number == SIGFPE ? " (arithmetic error)"
                                       : number == SIGKILL ? " (killed)" : "";
                    description = "signal " + std::to_string(number) + name;
                    exit_code = 128 + number;
                } else {
                    exit_code = WEXITSTATUS(status);
                    if (exit_code == 127) {
                        description = "exit code 127 (was it started?)";
                    } else if (exit_code != 0) {
                        description = "exit code " + std::to_string(exit_code);
                    }
                }
                return true;
            }
            if (result < 0 && errno != EINTR) {
                finished = true;
                description = "it was lost";
                return true;
            }
            if (milliseconds < 0) {
                continue;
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
            ::kill(process, SIGKILL);
        }
    }

    bool started = false;
    bool finished = false;
    int exit_code = -1;
    /// Empty for a program that ended well, otherwise how it ended.
    std::string description;

private:
    pid_t process = -1;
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

static std::string trimmed(const std::string& text) {
    if (text.size() <= PRINT_LIMIT) {
        return text;
    }
    return text.substr(0, PRINT_LIMIT) + "...";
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
    return content.str();
}

static void write_file(const fs::path& path, const std::string& content) {
    std::ofstream stream(path, std::ios::binary);
    stream << content;
}

/// The value of a key of task.json that is a number or true/false, as it is written there.
static std::string json_value(const std::string& json, const std::string& key) {
    // a quote inside a string is escaped, so this is the key itself
    size_t at = json.find("\"" + key + "\"");
    if (at == std::string::npos) {
        return "";
    }
    at = json.find(':', at);
    if (at == std::string::npos) {
        return "";
    }
    at = json.find_first_not_of(" \t\r\n", at + 1);
    size_t end = json.find_first_of(",}\r\n \t", at);
    return at == std::string::npos ? "" : json.substr(at, end == std::string::npos ? end : end - at);
}

/// The extensions of the files of a test, from the chelper.properties of the project.
struct Layout {
    std::string input = ".in";
    std::string answer = ".ans";

    explicit Layout(const fs::path& task) {
        fs::path directory = fs::absolute(task);
        for (int level = 0; level < 4; level++) {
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
                    std::string value = strip(line.substr(at + 1));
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
            if (!directory.has_parent_path() || directory.parent_path() == directory) {
                return;
            }
            directory = directory.parent_path();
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
};

struct Task {
    std::string name;
    fs::path directory;
    fs::path tests;
    Layout layout;
    long long time_limit = 2000;
    bool interactive = false;
    std::string solution, checker, interactor, stress, extra_tests, brute;
    fs::path scratch;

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
        stress = program("stress", false);
        extra_tests = program("extra_tests", false);
        brute = program("brute", false);
        std::string json = read_file(directory / "task.json").value_or("");
        std::string limit = json_value(json, "timeLimit");
        if (!limit.empty()) {
            try {
                time_limit = std::max(1LL, (long long) std::stod(limit));
            } catch (...) {
            }
        }
        interactive = json_value(json, "interactive") == "true";
        scratch = fs::temp_directory_path() / ("chelper_" + name + "_" + std::to_string(
            std::chrono::steady_clock::now().time_since_epoch().count() % 1000000007));
        fs::create_directories(scratch);
    }

    ~Task() {
        std::error_code ignored;
        fs::remove_all(scratch, ignored);
    }

    /// A solution that runs longer than this is stopped.
    long long kill_limit() const {
        return std::max(2 * time_limit, time_limit + 2000);
    }

    fs::path input_file(const std::string& test) const { return tests / (test + layout.input); }
    fs::path answer_file(const std::string& test) const { return tests / (test + layout.answer); }
    fs::path output_file(const std::string& test) const { return tests / (test + ".out"); }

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
        fs::path answer_given = answer;
        if (!fs::exists(answer_given)) {
            answer_given = task.scratch / "no.ans";
            write_file(answer_given, "");
        }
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

/// Runs the solution on a test that is a file, its output going to a file.
static Verdict run_classic(const Task& task, const fs::path& input, const fs::path& answer, const fs::path& output) {
    Verdict verdict;
    auto started = std::chrono::steady_clock::now();
    Process solution({task.solution}, Stream::file(input), Stream::file(output),
                     quiet ? Stream::file(task.scratch / "solution.err") : Stream::inherit());
    bool finished = solution.wait_for(task.kill_limit());
    if (!finished) {
        solution.kill();
        solution.wait_for(-1);
    }
    verdict.milliseconds = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - started).count();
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

/// Copies what comes from one program to another, showing it; closes the other's input at the end.
static void pump(Handle from, Handle* to, const char* mark) {
    Echo echo(mark);
    char buffer[4096];
    while (true) {
        long size = read_handle(from, buffer, sizeof(buffer));
        if (size <= 0) {
            break;
        }
        echo.add(buffer, (size_t) size);
        if (to != nullptr && *to != NO_HANDLE && !write_handle(*to, buffer, (size_t) size)) {
            break;
        }
    }
    echo.finish();
    if (to != nullptr) {
        close_handle(*to);
    }
}

/// The lines typed in the console, read by a thread of their own so that waiting for one can end.
class Console {
public:
    static Console& instance() {
        static Console* console = new Console();
        return *console;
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

/// Runs the solution against the interactor of the task; with none, against what is typed in the console.
static Verdict run_interactive(const Task& task, const fs::path& input, const fs::path& answer) {
    Verdict verdict;
    auto started = std::chrono::steady_clock::now();
    auto elapsed = [&] {
        return (long long) std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now() - started).count();
    };
    Stream errors = quiet ? Stream::file(task.scratch / "solution.err") : Stream::inherit();
    Process solution({task.solution}, Stream::pipe(), Stream::pipe(), errors);
    if (task.interactor.empty()) {
        {
            std::lock_guard<std::mutex> lock(print_mutex);
            std::cout << BLUE << "The task has no interactor: type what the solution is to read; @@@ ends it" << DEF
                      << std::endl;
        }
        std::thread shown(pump, solution.from_output, nullptr, "> ");
        Console& console = Console::instance();
        while (!solution.wait_for(0)) {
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
            if (!write_handle(solution.to_input, line->data(), line->size())) {
                break;
            }
        }
        close_handle(solution.to_input);
        if (!solution.wait_for(2000)) {
            solution.kill();
            solution.wait_for(-1);
        }
        shown.join();
        verdict.milliseconds = elapsed();
        return verdict;
    }
    fs::path answer_given = answer;
    if (!fs::exists(answer_given)) {
        answer_given = task.scratch / "no.ans";
        write_file(answer_given, "");
    }
    // as testlib has it: the test, a file for what the interactor wants to keep, the answer
    Process interactor({task.interactor, input.string(), (task.scratch / "interactor.out").string(),
                        answer_given.string()}, Stream::pipe(), Stream::pipe(),
                       quiet ? Stream::file(task.scratch / "interactor.err") : Stream::inherit());
    std::thread to_interactor(pump, solution.from_output, &interactor.to_input, "> ");
    std::thread to_solution(pump, interactor.from_output, &solution.to_input, "< ");
    bool in_time = true;
    while (!(solution.wait_for(0) && interactor.wait_for(0))) {
        if (elapsed() > task.kill_limit()) {
            in_time = false;
            solution.kill();
            interactor.kill();
            break;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    solution.wait_for(-1);
    interactor.wait_for(-1);
    to_interactor.join();
    to_solution.join();
    verdict.milliseconds = elapsed();
    if (!in_time) {
        verdict.kind = Verdict::TIME_LIMIT;
        verdict.message = "stopped after " + seconds(verdict.milliseconds) + "s";
    } else if (interactor.exit_code != 0) {
        // the interactor knows best: a solution it has stopped talking to may well have crashed after
        verdict.kind = Verdict::WRONG_ANSWER;
        verdict.message = "interactor: " + interactor.description;
    } else if (!solution.description.empty()) {
        verdict.kind = Verdict::RUNTIME_ERROR;
        verdict.message = solution.description;
    } else if (verdict.milliseconds > task.time_limit) {
        verdict.kind = Verdict::TIME_LIMIT;
    }
    return verdict;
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
        Verdict verdict;
        std::optional<std::string> printed;
        if (task.interactive) {
            {
                std::lock_guard<std::mutex> lock(print_mutex);
                std::cout << BLUE << "Interacting" << DEF << std::endl;
            }
            verdict = run_interactive(task, input, answer);
        } else {
            verdict = run_classic(task, input, answer, output);
            printed = read_file(output);
        }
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

/// Generated tests, until one fails: that one is kept as a test of the task. Returns false then.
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
    if (task.interactive && task.interactor.empty()) {
        return fail("An interactive task needs an interactor to be stress tested");
    }
    fs::path input = task.scratch / "stress.in", answer = task.scratch / "stress.ans",
             output = task.scratch / "stress.out";
    quiet = true;
    auto started = std::chrono::steady_clock::now();
    auto reported = started;
    for (long long number = 1;; number++) {
        std::error_code ignored;
        fs::remove(answer, ignored);
        std::string problem = produce({task.stress, std::to_string(number)}, Stream::inherit(), input, 60000);
        if (!problem.empty()) {
            return fail("The generator failed on test " + std::to_string(number) + ": " + problem);
        }
        if (!task.brute.empty()) {
            problem = produce({task.brute}, Stream::file(input), answer, 600000);
            if (!problem.empty()) {
                return fail("brute.cpp failed on test " + std::to_string(number) + ": " + problem);
            }
        }
        Verdict verdict = task.interactive ? run_interactive(task, input, answer)
                                           : run_classic(task, input, answer, output);
        if (verdict.kind != Verdict::OK) {
            // kept as a test of the task: _1, _2, ...
            std::vector<std::string> taken = task.test_names();
            int free = 1;
            while (std::find(taken.begin(), taken.end(), "_" + std::to_string(free)) != taken.end()) {
                free++;
            }
            std::string kept = "_" + std::to_string(free);
            fs::create_directories(task.tests);
            fs::copy_file(input, task.input_file(kept), fs::copy_options::overwrite_existing, ignored);
            if (fs::exists(answer)) {
                fs::copy_file(answer, task.answer_file(kept), fs::copy_options::overwrite_existing, ignored);
            }
            std::optional<std::string> printed = task.interactive ? std::nullopt : read_file(output);
            print_test(std::to_string(number), read_file(input), read_file(answer));
            print_verdict(verdict, printed);
            return fail("Generated test " + std::to_string(number) + " failed and is now test " + kept + ": " +
                        verdict_name(verdict) + (verdict.message.empty() ? "" : " (" + verdict.message + ")"));
        }
        auto now = std::chrono::steady_clock::now();
        if (now - reported >= std::chrono::seconds(1)) {
            reported = now;
            std::lock_guard<std::mutex> lock(print_mutex);
            std::cout << number << " tests passed in "
                      << std::chrono::duration_cast<std::chrono::seconds>(now - started).count() << " s." << std::endl;
        }
    }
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
    auto broken = [&](const std::string& name, const std::string& problem) {
        ide_message("testStarted", {{"name", name}});
        ide_message("testFailed", {{"name", name}, {"message", problem}});
        ide_message("testFinished", {{"name", name}});
        finish(problem);
        ide_message("testSuiteFinished", {{"name", set}});
        return false;
    };
    if (task.interactive && task.interactor.empty()) {
        return broken("Extra tests", "An interactive task needs an interactor for its generated tests");
    }
    fs::path input = task.scratch / "extra.in", answer = task.scratch / "extra.ans",
             output = task.scratch / "extra.out", count_file = task.scratch / "extra.count";
    std::string problem = produce({task.extra_tests}, Stream::inherit(), count_file, 60000);
    long long count = 0;
    if (problem.empty()) {
        try {
            count = std::stoll(read_file(count_file).value_or(""));
        } catch (...) {
            problem = "it did not print a number";
        }
    }
    if (!problem.empty()) {
        return broken("Extra tests", "extra_tests.cpp, asked how many tests it has: " + problem);
    }
    bool was_quiet = quiet;
    for (long long number = 1; number <= count; number++) {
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
        ide_message("testStarted", {{"name", ide_name}});
        std::optional<std::string> expected = read_file(answer);
        print_test("extra " + std::to_string(number), read_file(input), expected);
        Verdict verdict;
        std::optional<std::string> printed;
        if (!problem.empty()) {
            verdict.kind = Verdict::RUNTIME_ERROR;
            verdict.message = problem;
        } else if (task.interactive) {
            // what a generated test says on the way is not shown: there may be a lot of it
            quiet = true;
            verdict = run_interactive(task, input, answer);
            quiet = was_quiet;
        } else {
            verdict = run_classic(task, input, answer, output);
            printed = read_file(output);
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

int main(int argc, char** argv) {
    if (argc != 3 && argc != 4) {
        std::cerr << "usage: chelper_tester <directory of the built programs> <directory of the task> [<program>]"
                  << std::endl;
        return 2;
    }
#ifndef _WIN32
    // a program that has ended does not read what is written to it
    signal(SIGPIPE, SIG_IGN);
#endif
    Task task(argv[1], argv[2], argc > 3 ? argv[3] : "");
    if (task.solution.empty()) {
        std::cerr << "the solution of " << task.name << " is not built in " << argv[1] << std::endl;
        return 2;
    }
    if (has_environment("CHELPER_STRESS")) {
        return run_stress(task) ? 0 : 1;
    }
    bool passed = run_stored(task);
    // the generated tests are not among the ones that can be chosen: they are run with all of them
    if (!has_environment("CHELPER_TESTS") && !task.extra_tests.empty()) {
        passed = run_extra(task) && passed;
    }
    return passed ? 0 : 1;
}
