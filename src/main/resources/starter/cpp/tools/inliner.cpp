// Makes the single file that is submitted: the source of a task with the files of the library it
// includes put in place.
//
//     chelper_inliner <source> -o <submission> [-I <directory>]... [-U <macro>]...
//
// - `#include "file"` is replaced by that file, once: it is looked for next to the file that
//   includes it and then in the -I directories. A file that is not found stays an #include.
// - `#include <file>` stays; a second one of the same file is dropped.
// - `#pragma once` goes.
// - What is under `#ifdef M` for a macro named by -U goes, with the directives; what is under
//   `#ifndef M` or after the `#else` stays, without them. The same for `#if defined(M)` and
//   `#if !defined(M)`. This is how the code that is only for running locally (LOCAL) is left out.
//
// Only what a file includes ends up in the submission: keep the library in small files.
//
// This file belongs to the project: change it as you like.

#include <filesystem>
#include <fstream>
#include <iostream>
#include <set>
#include <sstream>
#include <string>
#include <vector>

namespace fs = std::filesystem;

static std::vector<fs::path> include_directories;
static std::set<std::string> undefined;
static std::set<std::string> inlined;
static std::set<std::string> system_includes;
static std::vector<std::string> result;
static bool failed = false;

static std::string strip(const std::string& text) {
    size_t from = text.find_first_not_of(" \t\r");
    size_t to = text.find_last_not_of(" \t\r");
    return from == std::string::npos ? std::string() : text.substr(from, to - from + 1);
}

/// The directive of a line and what follows it: "include" and "<vector>" for `#  include <vector>`.
static bool directive(const std::string& line, std::string& name, std::string& rest) {
    std::string text = strip(line);
    if (text.empty() || text[0] != '#') {
        return false;
    }
    text = strip(text.substr(1));
    size_t end = 0;
    while (end < text.size() && (std::isalnum((unsigned char) text[end]) || text[end] == '_')) {
        end++;
    }
    name = text.substr(0, end);
    rest = strip(text.substr(end));
    // a comment after it is not part of it
    size_t comment = rest.find("//");
    if (comment != std::string::npos) {
        rest = strip(rest.substr(0, comment));
    }
    return !name.empty();
}

/// Whether the condition is one about a macro named by -U, and then whether it holds.
static bool settled(const std::string& name, const std::string& rest, bool& holds) {
    if (name == "ifdef" || name == "ifndef") {
        if (undefined.count(rest) == 0) {
            return false;
        }
        holds = name == "ifndef";
        return true;
    }
    if (name != "if") {
        return false;
    }
    std::string condition;
    for (char c : rest) {
        if (c != ' ' && c != '\t') {
            condition += c;
        }
    }
    bool negated = !condition.empty() && condition[0] == '!';
    if (negated) {
        condition = condition.substr(1);
    }
    for (const std::string& macro : undefined) {
        if (condition == "defined(" + macro + ")" || condition == "defined" + macro ||
            condition == "(defined(" + macro + "))") {
            holds = negated;
            return true;
        }
    }
    return false;
}

static void process(const fs::path& file) {
    std::ifstream stream(file);
    if (!stream) {
        std::cerr << "chelper_inliner: cannot read " << file.string() << std::endl;
        failed = true;
        return;
    }
    // one entry per conditional that is open: whether it is one of ours, and whether its lines stay
    struct Conditional {
        bool ours;
        bool keeps;
    };
    std::vector<Conditional> open;
    auto kept = [&] {
        for (const Conditional& conditional : open) {
            if (conditional.ours && !conditional.keeps) {
                return false;
            }
        }
        return true;
    };
    // an include under a condition that is left to the compiler may or may not be there for it
    auto conditional = [&] {
        for (const Conditional& one : open) {
            if (!one.ours) {
                return true;
            }
        }
        return false;
    };
    std::string line;
    while (std::getline(stream, line)) {
        if (!line.empty() && line.back() == '\r') {
            line.pop_back();
        }
        std::string name, rest;
        if (!directive(line, name, rest)) {
            if (kept()) {
                result.push_back(line);
            }
            continue;
        }
        if (name == "if" || name == "ifdef" || name == "ifndef") {
            bool holds = false;
            if (settled(name, rest, holds)) {
                open.push_back({true, holds});
                continue;
            }
            open.push_back({false, true});
        } else if (name == "else" || name == "elif" || name == "elifdef" || name == "elifndef") {
            if (!open.empty() && open.back().ours) {
                if (name != "else") {
                    std::cerr << "chelper_inliner: " << file.string() << ": #" << name
                              << " after a condition on a macro that is not defined in a submission is not"
                              << " understood; use #else" << std::endl;
                    failed = true;
                }
                open.back().keeps = !open.back().keeps;
                continue;
            }
        } else if (name == "endif") {
            if (!open.empty()) {
                bool ours = open.back().ours;
                open.pop_back();
                if (ours) {
                    continue;
                }
            }
        }
        if (!kept()) {
            continue;
        }
        if (name == "pragma" && rest == "once") {
            continue;
        }
        if (name == "include" && rest.size() > 2 && rest[0] == '"' && rest.back() == '"') {
            std::string included = rest.substr(1, rest.size() - 2);
            std::vector<fs::path> places{file.parent_path()};
            places.insert(places.end(), include_directories.begin(), include_directories.end());
            bool found = false;
            for (const fs::path& place : places) {
                fs::path candidate = place / included;
                std::error_code error;
                if (fs::is_regular_file(candidate, error)) {
                    found = true;
                    if (inlined.insert(fs::weakly_canonical(candidate).string()).second) {
                        process(candidate);
                    }
                    break;
                }
            }
            if (found) {
                continue;
            }
        } else if (name == "include" && rest.size() > 2 && rest[0] == '<' && rest.back() == '>') {
            if (system_includes.count(rest) != 0) {
                continue;
            }
            if (!conditional()) {
                system_includes.insert(rest);
            }
        }
        result.push_back(line);
    }
}

int main(int argc, char** argv) {
    std::string source, target;
    for (int i = 1; i < argc; i++) {
        std::string argument = argv[i];
        auto value = [&](const std::string& flag) -> std::string {
            if (argument.size() > flag.size()) {
                return argument.substr(flag.size());
            }
            return i + 1 < argc ? argv[++i] : "";
        };
        if (argument.rfind("-I", 0) == 0) {
            include_directories.push_back(value("-I"));
        } else if (argument.rfind("-U", 0) == 0) {
            undefined.insert(value("-U"));
        } else if (argument.rfind("-o", 0) == 0) {
            target = value("-o");
        } else {
            source = argument;
        }
    }
    if (source.empty() || target.empty()) {
        std::cerr << "usage: chelper_inliner <source> -o <submission> [-I <directory>]... [-U <macro>]..." << std::endl;
        return 2;
    }
    inlined.insert(fs::weakly_canonical(source).string());
    process(source);
    if (failed) {
        return 1;
    }
    // no more than one empty line in a row, none at the start or the end
    std::string text;
    bool blank = true;
    for (const std::string& line : result) {
        bool empty = strip(line).empty();
        if (empty && blank) {
            continue;
        }
        text += line + "\n";
        blank = empty;
    }
    while (text.size() > 1 && text[text.size() - 2] == '\n') {
        text.pop_back();
    }
    // written only if it changed: nothing that depends on it is done again for nothing
    std::ifstream existing(target, std::ios::binary);
    std::stringstream before;
    before << existing.rdbuf();
    if (!existing || before.str() != text) {
        std::error_code error;
        if (fs::path(target).has_parent_path()) {
            fs::create_directories(fs::path(target).parent_path(), error);
        }
        std::ofstream output(target, std::ios::binary);
        output << text;
        if (!output) {
            std::cerr << "chelper_inliner: cannot write " << target << std::endl;
            return 1;
        }
    }
    return 0;
}
