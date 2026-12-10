// Makes the single file that is submitted: the source of a task with the files of the library it
// includes put in place.
//
//     chelper_inliner <source> -o <submission> [-I <directory>]... [-U <macro>]... [--keep-unused]
//
// - `#include "file"` is replaced by that file, once: it is looked for next to the file that
//   includes it and then in the -I directories. A file that is not found stays an #include.
// - `#include <file>` stays; a second one of the same file is dropped.
// - `#pragma once` goes, and so does an include guard (#ifndef X, #define X, ... #endif around
//   the whole file).
// - What is under `#ifdef M` for a macro named by -U goes, with the directives; what is under
//   `#ifndef M` or after the `#else` stays, without them. The same for `#if defined(M)` and
//   `#if !defined(M)`. This is how the code that is only for running locally (LOCAL) is left out.
// - What the solution does not use of the included files is left out, unless --keep-unused says
//   otherwise. This is done by name, with no compiler at hand, and on the safe side:
//     - what can go is a whole declaration of a namespace: a function, a class, an alias, a
//       variable, a macro. Nothing is taken out of a class or of a function, and nothing out of
//       the file of the solution itself.
//     - a declaration stays if its name is found anywhere in what stays, whatever that name means
//       there; overloads stay or go together.
//     - an operator, a specialization, a member defined outside its class and a using-declaration
//       stay when a name of their heading is one that stays.
//     - a variable whose making may do something stays whatever happens: one initialized by a
//       call, or of a type that has a constructor or a destructor of its own.
//     - what is not understood stays: a declaration of an unusual shape, anything between a
//       conditional directive and its #endif.
//   A file with the line `// chelper: keep` is put in whole. What cannot be seen by name, such
//   as a function that is found only by a macro that pastes its name together, needs that line.
//
// This file belongs to the project: change it as you like.

#include <algorithm>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <map>
#include <set>
#include <sstream>
#include <string>
#include <vector>

namespace fs = std::filesystem;

/// A line of the submission, and whether it is one of an included file that things can be left out of.
struct Line {
    std::string text;
    bool prunable;
};

static std::vector<fs::path> include_directories;
static std::set<std::string> undefined;
static std::set<std::string> inlined;
static std::set<std::string> system_includes;
static std::vector<Line> result;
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

/// The lines of an include guard around the whole file: its #ifndef, #define and #endif.
static std::set<size_t> include_guard(const std::vector<std::string>& lines) {
    std::vector<size_t> directives;
    for (size_t i = 0; i < lines.size(); i++) {
        std::string name, rest;
        if (directive(lines[i], name, rest)) {
            directives.push_back(i);
        } else {
            // before the guard there is nothing but comments, as far as this can tell
            std::string text = strip(lines[i]);
            if (directives.empty() && !text.empty() && text.rfind("//", 0) != 0 && text.rfind("/*", 0) != 0 &&
                text.rfind("*", 0) != 0) {
                return {};
            }
        }
    }
    if (directives.size() < 3) {
        return {};
    }
    std::string name, macro, second, defined;
    directive(lines[directives[0]], name, macro);
    directive(lines[directives[1]], second, defined);
    // `#define X` or `#define X 1`
    size_t word = 0;
    while (word < defined.size() && (std::isalnum((unsigned char) defined[word]) || defined[word] == '_')) {
        word++;
    }
    bool valued = word < defined.size() && defined[word] != ' ' && defined[word] != '\t';
    defined = defined.substr(0, word);
    if (name != "ifndef" || second != "define" || macro.empty() || macro != defined || valued ||
        undefined.count(macro) != 0) {
        return {};
    }
    // its #endif is the last directive, and nothing comes after it
    int depth = 0;
    for (size_t i = 0; i < directives.size(); i++) {
        std::string rest;
        directive(lines[directives[i]], name, rest);
        if (name == "if" || name == "ifdef" || name == "ifndef") {
            depth++;
        } else if (name == "endif") {
            depth--;
            if (depth == 0 && i + 1 != directives.size()) {
                return {};
            }
        }
    }
    if (depth != 0) {
        return {};
    }
    for (size_t i = directives.back() + 1; i < lines.size(); i++) {
        std::string text = strip(lines[i]);
        if (!text.empty() && text.rfind("//", 0) != 0) {
            return {};
        }
    }
    return {directives[0], directives[1], directives.back()};
}

static void process(const fs::path& file, bool library) {
    std::ifstream stream(file);
    if (!stream) {
        std::cerr << "chelper_inliner: cannot read " << file.string() << std::endl;
        failed = true;
        return;
    }
    std::vector<std::string> lines;
    bool prunable = library;
    {
        std::string line;
        while (std::getline(stream, line)) {
            if (!line.empty() && line.back() == '\r') {
                line.pop_back();
            }
            std::string text = strip(line);
            if (text == "// chelper: keep" || text == "// chelper:keep") {
                prunable = false;
            }
            lines.push_back(line);
        }
    }
    std::set<size_t> guard = library ? include_guard(lines) : std::set<size_t>();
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
    for (size_t number = 0; number < lines.size(); number++) {
        const std::string& line = lines[number];
        if (guard.count(number) != 0) {
            continue;
        }
        std::string name, rest;
        if (!directive(line, name, rest)) {
            if (kept()) {
                result.push_back({line, prunable});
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
                        process(candidate, true);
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
        result.push_back({line, prunable});
    }
}

// ---------------------------------------------------------------------------------------------
// leaving out what is not used

static bool keep_unused = false;

static std::vector<std::string> all_lines() {
    std::vector<std::string> lines;
    for (const Line& line : result) {
        lines.push_back(line.text);
    }
    return lines;
}

struct Token {
    enum Kind { IDENTIFIER, PUNCTUATION, LITERAL, DIRECTIVE } kind;
    size_t begin, end;
    std::string text;
};

static bool identifier_start(char c) {
    return std::isalpha((unsigned char) c) || c == '_' || c == '$';
}

static bool identifier_part(char c) {
    return std::isalnum((unsigned char) c) || c == '_' || c == '$';
}

/// The tokens of a source text; comments are none. A directive is one token, with its line.
static std::vector<Token> tokenize(const std::string& text) {
    std::vector<Token> tokens;
    size_t at = 0, size = text.size();
    bool line_start = true;
    auto quoted = [&](char quote) {
        at++;
        while (at < size && text[at] != quote && text[at] != '\n') {
            at += text[at] == '\\' ? 2 : 1;
        }
        at = std::min(size, at + 1);
    };
    while (at < size) {
        char c = text[at];
        if (c == '\n') {
            line_start = true;
            at++;
        } else if (c == ' ' || c == '\t' || c == '\r' || c == '\f' || c == '\v') {
            at++;
        } else if (c == '/' && at + 1 < size && text[at + 1] == '/') {
            while (at < size && text[at] != '\n') {
                at++;
            }
        } else if (c == '/' && at + 1 < size && text[at + 1] == '*') {
            size_t end = text.find("*/", at + 2);
            at = end == std::string::npos ? size : end + 2;
        } else if (c == '#' && line_start) {
            size_t begin = at;
            while (at < size && text[at] != '\n') {
                // a line that ends with a backslash goes on
                if (text[at] == '\\' && at + 1 < size && text[at + 1] == '\n') {
                    at++;
                } else if (text[at] == '\\' && at + 2 < size && text[at + 1] == '\r' && text[at + 2] == '\n') {
                    at += 2;
                }
                at++;
            }
            tokens.push_back({Token::DIRECTIVE, begin, at, text.substr(begin, at - begin)});
        } else if (identifier_start(c)) {
            size_t begin = at;
            while (at < size && identifier_part(text[at])) {
                at++;
            }
            std::string word = text.substr(begin, at - begin);
            bool raw = word == "R" || word == "LR" || word == "uR" || word == "UR" || word == "u8R";
            bool prefix = word == "L" || word == "u" || word == "U" || word == "u8";
            if (raw && at < size && text[at] == '"') {
                size_t open = text.find('(', at);
                if (open == std::string::npos) {
                    at = size;
                } else {
                    std::string closing = ")" + text.substr(at + 1, open - at - 1) + "\"";
                    size_t end = text.find(closing, open);
                    at = end == std::string::npos ? size : end + closing.size();
                }
                tokens.push_back({Token::LITERAL, begin, at, ""});
            } else if (prefix && at < size && (text[at] == '"' || text[at] == '\'')) {
                quoted(text[at]);
                tokens.push_back({Token::LITERAL, begin, at, ""});
            } else {
                tokens.push_back({Token::IDENTIFIER, begin, at, word});
            }
            line_start = false;
        } else if (std::isdigit((unsigned char) c) || (c == '.' && at + 1 < size && std::isdigit((unsigned char) text[at + 1]))) {
            // a number, with its digit separators, exponent and suffix
            size_t begin = at;
            while (at < size) {
                char d = text[at];
                if ((d == '+' || d == '-') && at > begin &&
                    (text[at - 1] == 'e' || text[at - 1] == 'E' || text[at - 1] == 'p' || text[at - 1] == 'P')) {
                    at++;
                } else if (identifier_part(d) || d == '.' ||
                           (d == '\'' && at + 1 < size && identifier_part(text[at + 1]))) {
                    at++;
                } else {
                    break;
                }
            }
            tokens.push_back({Token::LITERAL, begin, at, ""});
            line_start = false;
        } else if (c == '"' || c == '\'') {
            size_t begin = at;
            quoted(c);
            tokens.push_back({Token::LITERAL, begin, at, ""});
            line_start = false;
        } else if (c == ':' && at + 1 < size && text[at + 1] == ':') {
            tokens.push_back({Token::PUNCTUATION, at, at + 2, "::"});
            at += 2;
            line_start = false;
        } else {
            tokens.push_back({Token::PUNCTUATION, at, at + 1, std::string(1, c)});
            at++;
            line_start = false;
        }
    }
    return tokens;
}

/// Words that are no names of declarations.
static const std::set<std::string> KEYWORDS = {
    "alignas", "alignof", "asm", "auto", "bool", "break", "case", "catch", "char", "char8_t", "char16_t",
    "char32_t", "class", "concept", "const", "consteval", "constexpr", "constinit", "const_cast", "continue",
    "decltype", "default", "delete", "do", "double", "dynamic_cast", "else", "enum", "explicit", "export",
    "extern", "false", "final", "float", "for", "friend", "goto", "if", "inline", "int", "long", "mutable",
    "namespace", "new", "noexcept", "nullptr", "operator", "override", "private", "protected", "public",
    "register", "reinterpret_cast", "requires", "return", "short", "signed", "sizeof", "static",
    "static_assert", "static_cast", "struct", "switch", "template", "this", "thread_local", "throw", "true",
    "try", "typedef", "typeid", "typename", "union", "unsigned", "using", "virtual", "void", "volatile",
    "wchar_t", "while", "__attribute__", "__declspec", "__extension__", "__int128", "__inline", "__inline__",
    "__restrict", "__int128_t", "__uint128_t", "__float128", "defined", "define", "include", "pragma",
};

/// A declaration of a namespace, with what it takes to say whether it stays.
struct Entity {
    enum Kind {
        /// stays whatever happens
        ROOT,
        /// stays if one of its names is named by what stays
        NAMED,
        /// stays if it has no triggers, or one of them is named by what stays
        TRIGGERED,
        /// stays if something in it stays
        NAMESPACE,
        /// `using namespace X;`: stays if X does, or is not a namespace of these files
        USING_NAMESPACE,
    } kind = ROOT;
    /// its tokens: [first, last)
    size_t first = 0, last = 0;
    std::vector<std::string> names;
    std::vector<std::string> triggers;
    /// the entities of a namespace
    std::vector<size_t> children;
    /// the name of a namespace, or of the one that is used
    std::string space;
    /// a class or an alias: a type, whose name in a declaration of a variable matters
    bool type = false;
    std::string type_name;
    /// a class with a constructor or a destructor of its own
    bool constructed = false;
    /// a variable, or what may be one
    bool variable = false;
    /// a variable whose initializer calls something
    bool calls = false;
    bool kept = false;
};

class Pruner {
public:
    explicit Pruner(const std::string& text) : text(text), tokens(tokenize(text)) {}

    /// Parses the text; false if it is not what this understands, and all of it has to stay.
    bool parse() {
        size_t at = 0;
        top = scope(at, false);
        return !broken && at == tokens.size();
    }

    std::vector<Entity> entities;
    std::vector<size_t> top;
    const std::string& text;
    std::vector<Token> tokens;

private:
    bool broken = false;

    bool is(size_t at, const char* value) const {
        return at < tokens.size() && tokens[at].kind != Token::LITERAL && tokens[at].kind != Token::DIRECTIVE &&
               tokens[at].text == value;
    }

    bool name_at(size_t at) const {
        return at < tokens.size() && tokens[at].kind == Token::IDENTIFIER && KEYWORDS.count(tokens[at].text) == 0;
    }

    static std::string directive_name(const Token& token, std::string* rest = nullptr) {
        std::string name, after;
        directive(token.text, name, after);
        if (rest != nullptr) {
            *rest = after;
        }
        return name;
    }

    /// The token after the bracket that closes the one at `at`; the end if there is none.
    size_t matching(size_t at) const {
        int depth = 0;
        for (size_t i = at; i < tokens.size(); i++) {
            if (tokens[i].kind != Token::PUNCTUATION) {
                continue;
            }
            char c = tokens[i].text[0];
            if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
                if (depth == 0) {
                    return i + 1;
                }
            }
        }
        return tokens.size();
    }

    /// The token after the `>` that closes the `<` at `at`, as in a template heading.
    size_t matching_angle(size_t at) const {
        int depth = 0;
        for (size_t i = at; i < tokens.size();) {
            if (tokens[i].kind == Token::PUNCTUATION) {
                char c = tokens[i].text[0];
                if (c == '(' || c == '[' || c == '{') {
                    i = matching(i);
                    continue;
                }
                if (c == '<') {
                    depth++;
                } else if (c == '>') {
                    depth--;
                    if (depth == 0) {
                        return i + 1;
                    }
                } else if (c == ';' || c == ')' || c == ']' || c == '}') {
                    break;
                }
            }
            i++;
        }
        return tokens.size();
    }

    size_t add(const Entity& entity) {
        entities.push_back(entity);
        return entities.size() - 1;
    }

    /// The entities from `at` to the end of the scope: the `}` that closes it, or the end of the text.
    std::vector<size_t> scope(size_t& at, bool nested) {
        std::vector<size_t> found;
        while (at < tokens.size() && !broken) {
            if (is(at, "}")) {
                if (!nested) {
                    // a brace that closes nothing: this is not read right
                    broken = true;
                }
                break;
            }
            found.push_back(entity(at));
        }
        return found;
    }

    size_t entity(size_t& at) {
        Entity made;
        made.first = at;
        if (tokens[at].kind == Token::DIRECTIVE) {
            std::string rest;
            std::string name = directive_name(tokens[at], &rest);
            if (name == "define") {
                size_t end = 0;
                while (end < rest.size() && identifier_part(rest[end])) {
                    end++;
                }
                made.kind = Entity::NAMED;
                made.names.push_back(rest.substr(0, end));
                at++;
            } else if (name == "if" || name == "ifdef" || name == "ifndef") {
                // what is under a condition is left alone, to its #endif
                int depth = 0;
                // the braces its first branch opens and does not close: a heading that has two forms
                int open = 0;
                bool first_branch = true;
                while (at < tokens.size()) {
                    if (tokens[at].kind == Token::DIRECTIVE) {
                        std::string inner = directive_name(tokens[at]);
                        if (inner == "if" || inner == "ifdef" || inner == "ifndef") {
                            depth++;
                        } else if (inner == "endif") {
                            depth--;
                        } else if (depth == 1) {
                            first_branch = false;
                        }
                    } else if (first_branch && is(at, "{")) {
                        open++;
                    } else if (first_branch && is(at, "}")) {
                        open--;
                    }
                    at++;
                    if (depth == 0) {
                        break;
                    }
                }
                if (open < 0) {
                    broken = true;
                }
                // then what it opened goes with it, to where that is closed
                while (open > 0 && at < tokens.size()) {
                    if (is(at, "{")) {
                        open++;
                    } else if (is(at, "}")) {
                        open--;
                    }
                    at++;
                }
                if (is(at, ";")) {
                    at++;
                }
            } else {
                at++;
            }
            made.last = at;
            return add(made);
        }
        // what comes before the declaration itself: template headings, attributes
        size_t start = at;
        bool templated = false;
        while (true) {
            if (is(start, "template") && is(start + 1, "<")) {
                size_t after = matching_angle(start + 1);
                if (after >= tokens.size()) {
                    // a heading that does not end: what follows is taken as it comes, and stays
                    return declaration(at, start, true, true);
                }
                start = after;
                templated = true;
            } else if (is(start, "[") && is(start + 1, "[")) {
                start = matching(start);
            } else if (is(start, "inline") || is(start, "static") || is(start, "constexpr") || is(start, "extern") ||
                       is(start, "__extension__")) {
                if (is(start, "extern") && start + 1 < tokens.size() && tokens[start + 1].kind == Token::LITERAL) {
                    if (is(start + 2, "{")) {
                        // extern "C" { ... }: left alone
                        at = matching(start + 2);
                        made.last = at;
                        return add(made);
                    }
                    start++;
                }
                start++;
            } else {
                break;
            }
        }
        if (is(start, "namespace")) {
            size_t open = start + 1;
            std::string name;
            while (open < tokens.size() && (name_at(open) || is(open, "::") || is(open, "inline"))) {
                if (name_at(open)) {
                    name = tokens[open].text;
                }
                open++;
            }
            if (is(open, "[") && is(open + 1, "[")) {
                open = matching(open);
            }
            if (is(open, "{")) {
                made.kind = Entity::NAMESPACE;
                made.space = name;
                at = open + 1;
                size_t index = add(made);
                std::vector<size_t> children = scope(at, true);
                entities[index].children = children;
                if (is(at, "}")) {
                    at++;
                } else {
                    broken = true;
                }
                entities[index].last = at;
                return index;
            }
        }
        if (is(start, "using") && is(start + 1, "namespace")) {
            size_t end = start + 2;
            std::string name;
            while (end < tokens.size() && (name_at(end) || is(end, "::"))) {
                if (name_at(end)) {
                    name = tokens[end].text;
                }
                end++;
            }
            if (is(end, ";") && !name.empty()) {
                made.kind = Entity::USING_NAMESPACE;
                made.space = name;
                at = end + 1;
                made.last = at;
                return add(made);
            }
        }
        return declaration(at, start, templated, false);
    }

    /// Whether the `(` at `at` is the one of a call: it comes after a name or after something that ends.
    bool call(size_t at) const {
        if (at == 0) {
            return false;
        }
        const Token& before = tokens[at - 1];
        if (before.kind == Token::IDENTIFIER) {
            return KEYWORDS.count(before.text) == 0;
        }
        return before.kind == Token::PUNCTUATION &&
               (before.text == ")" || before.text == "]" || before.text == "}" || before.text == ">");
    }

    /// Whether something is called between the two tokens: a function, or a constructor with braces.
    bool calls(size_t from, size_t to) const {
        for (size_t i = from; i < to && i < tokens.size(); i++) {
            if (is(i, "(") && call(i)) {
                return true;
            }
            if (is(i, "{") && i > 0 && name_at(i - 1)) {
                return true;
            }
        }
        return false;
    }

    size_t declaration(size_t& at, size_t start, bool templated, bool unsure) {
        Entity made;
        made.first = at;
        size_t i = start;
        // a class, an enumeration: its name is what it is called by
        bool class_head = false, specialized = false, qualified = false, has_operator = false;
        bool enumeration = is(i, "enum");
        std::string class_name;
        if (is(i, "struct") || is(i, "class") || is(i, "union") || is(i, "enum")) {
            size_t name = i + 1;
            if (enumeration && (is(name, "class") || is(name, "struct"))) {
                name++;
            }
            while (true) {
                if (is(name, "[") && is(name + 1, "[")) {
                    name = matching(name);
                } else if ((is(name, "alignas") || is(name, "__attribute__") || is(name, "__declspec")) && is(name + 1, "(")) {
                    name = matching(name + 1);
                } else {
                    break;
                }
            }
            if (is(name, "{")) {
                // one with no name
                class_head = true;
            } else if (name_at(name)) {
                size_t after = name + 1;
                if (is(after, "{") || is(after, ":") || is(after, ";") || is(after, "final")) {
                    class_head = true;
                    class_name = tokens[name].text;
                } else if (is(after, "<") || is(after, "::")) {
                    class_head = true;
                    specialized = true;
                }
            }
        }
        bool typedefed = is(i, "typedef");
        bool alias = is(i, "using");
        bool asserted = is(i, "static_assert");
        bool concept_ = is(i, "concept");
        if (!class_name.empty()) {
            made.names.push_back(class_name);
        }
        int depth = 0;
        bool seen_group = false, seen_assign = false, function_body = false, has_body = false, after_assign = false;
        bool ended = false, declarators = false;
        size_t head_end = std::string::npos, body_begin = 0, body_end = 0;
        size_t assign_at = std::string::npos, group_begin = std::string::npos, group_end = 0;
        for (; i < tokens.size() && !ended; i++) {
            const Token& token = tokens[i];
            if (token.kind == Token::DIRECTIVE) {
                if (depth == 0) {
                    // a directive in the middle of a declaration: not something to take apart
                    unsure = true;
                }
                continue;
            }
            if (token.kind == Token::LITERAL) {
                continue;
            }
            if (token.kind == Token::IDENTIFIER) {
                if (depth != 0) {
                    continue;
                }
                if (token.text == "operator") {
                    has_operator = true;
                    // what the operator is: up to the parenthesis of its parameters
                    size_t next = i + 1;
                    if (is(next, "(") && is(next + 1, ")")) {
                        next += 2;
                    }
                    while (next < tokens.size() && !is(next, "(") && !is(next, ";") && !is(next, "{")) {
                        next++;
                    }
                    i = next - 1;
                    continue;
                }
                if (KEYWORDS.count(token.text) != 0 || after_assign || (class_head && !has_body)) {
                    // the heading of a class names what it is made from, and nothing new
                    continue;
                }
                const char* follows[] = {"(", "=", ",", ";", "[", "{"};
                bool named = false;
                for (const char* follow : follows) {
                    named = named || is(i + 1, follow);
                }
                if (named) {
                    if (i > 0 && is(i - 1, "::")) {
                        qualified = true;
                    } else {
                        made.names.push_back(token.text);
                        if (has_body && class_head) {
                            declarators = true;
                        }
                    }
                }
                continue;
            }
            char c = token.text[0];
            if (c == '(' || c == '[' || c == '{') {
                if (depth == 0 && c == '(' && !seen_group) {
                    seen_group = true;
                    group_begin = i;
                    group_end = matching(i);
                }
                if (depth == 0 && c == '{' && !has_body) {
                    has_body = true;
                    head_end = i;
                    body_begin = i + 1;
                    body_end = matching(i) - 1;
                    function_body = seen_group && !seen_assign && !class_head;
                }
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                if (depth == 0) {
                    // the scope ends in the middle of a declaration
                    unsure = true;
                    break;
                }
                depth--;
                if (depth == 0 && c == '}' && function_body) {
                    // the body of a function, unless it was an initializer of a constructor
                    if (is(i + 1, ",") || is(i + 1, "{")) {
                        continue;
                    }
                    if (is(i + 1, ";")) {
                        i++;
                    }
                    ended = true;
                }
            } else if (depth == 0) {
                if (c == ';') {
                    ended = true;
                } else if (c == '=') {
                    if (!seen_assign) {
                        seen_assign = true;
                        assign_at = i;
                    }
                    after_assign = true;
                } else if (c == ',') {
                    after_assign = false;
                }
            }
        }
        if (!ended) {
            unsure = true;
        }
        at = std::max(i, at + 1);
        made.last = at;
        if (head_end == std::string::npos) {
            head_end = made.last;
        }
        if (enumeration && class_head && has_body) {
            // the constants of an enumeration are found by their own names
            for (size_t j = body_begin; j < body_end; j++) {
                if (name_at(j)) {
                    made.names.push_back(tokens[j].text);
                }
            }
        }
        if (class_head && has_body && !class_name.empty()) {
            // a constructor or a destructor: the name of the class with a parenthesis after it
            int inner = 0;
            for (size_t j = body_begin; j < body_end; j++) {
                if (tokens[j].kind == Token::PUNCTUATION) {
                    char c = tokens[j].text[0];
                    if (c == '(' || c == '[' || c == '{') {
                        inner++;
                    } else if (c == ')' || c == ']' || c == '}') {
                        inner--;
                    }
                } else if (inner == 0 && tokens[j].kind == Token::IDENTIFIER && tokens[j].text == class_name &&
                           is(j + 1, "(")) {
                    made.constructed = true;
                }
            }
        }
        made.type = !made.names.empty() && ((class_head && !specialized) || typedefed || alias);
        if (made.type) {
            // an alias made by typedef is the last of what the declaration names
            made.type_name = typedefed ? made.names.back() : made.names[0];
        }
        if (unsure) {
            made.kind = Entity::ROOT;
        } else if (has_operator || qualified || specialized || asserted) {
            made.kind = Entity::TRIGGERED;
            for (size_t j = made.first; j < head_end; j++) {
                if (name_at(j)) {
                    made.triggers.push_back(tokens[j].text);
                }
            }
        } else if (made.names.empty()) {
            made.kind = Entity::ROOT;
        } else {
            made.kind = Entity::NAMED;
            bool function = function_body || concept_ || typedefed || alias;
            if (class_head) {
                // an object declared with its class: made when the program starts
                made.variable = declarators;
                made.calls = declarators;
            } else if (!function) {
                made.variable = true;
                if (seen_assign) {
                    made.calls = calls(assign_at, made.last);
                }
                if (seen_group && group_begin < assign_at) {
                    // a prototype has types between its parentheses, an object what it is made of
                    made.calls = made.calls || calls(group_begin + 1, group_end);
                }
                if (templated) {
                    // a template of a variable is made only where it is used
                    made.variable = false;
                }
            }
        }
        return add(made);
    }
};

/// The lines of the submission without what nothing that stays names.
static std::vector<std::string> without_unused() {
    bool any = false;
    for (const Line& line : result) {
        any = any || line.prunable;
    }
    if (!any) {
        return all_lines();
    }
    std::string text;
    std::vector<size_t> line_begin;
    for (const Line& line : result) {
        line_begin.push_back(text.size());
        text += line.text + "\n";
    }
    auto line_of = [&](size_t position) {
        return (size_t) (std::upper_bound(line_begin.begin(), line_begin.end(), position) - line_begin.begin()) - 1;
    };
    Pruner pruner(text);
    if (!pruner.parse()) {
        std::cerr << "chelper_inliner: the source is not understood well enough to leave out what is not used:"
                  << " everything stays" << std::endl;
        return all_lines();
    }
    std::vector<Entity>& entities = pruner.entities;
    const std::vector<Token>& tokens = pruner.tokens;
    // what is not wholly of an included file stays
    for (Entity& entity : entities) {
        if (entity.kind == Entity::NAMESPACE || entity.last == entity.first) {
            continue;
        }
        size_t from = line_of(tokens[entity.first].begin), to = line_of(tokens[entity.last - 1].end - 1);
        for (size_t line = from; line <= to; line++) {
            if (!result[line].prunable) {
                entity.kind = Entity::ROOT;
            }
        }
    }
    std::map<size_t, std::set<std::string>> identifiers_of;
    auto identifiers = [&](const Entity& entity) -> const std::set<std::string>& {
        auto known = identifiers_of.find(entity.first);
        if (known != identifiers_of.end() && entity.kind != Entity::NAMESPACE) {
            return known->second;
        }
        std::set<std::string>& found = identifiers_of[entity.first];
        found.clear();
        for (size_t i = entity.first; i < entity.last; i++) {
            if (tokens[i].kind == Token::IDENTIFIER) {
                found.insert(tokens[i].text);
            } else if (tokens[i].kind == Token::DIRECTIVE) {
                // the names in a directive: what a macro is made of
                for (const Token& inner : tokenize(tokens[i].text.substr(tokens[i].text.find('#') + 1))) {
                    if (inner.kind == Token::IDENTIFIER) {
                        found.insert(inner.text);
                    }
                }
            }
        }
        return found;
    };
    // types whose objects do something when they are made: a class with a constructor or a
    // destructor of its own, and what is made of such a class
    std::set<std::string> constructed;
    for (bool changed = true; changed;) {
        changed = false;
        for (Entity& entity : entities) {
            if (!entity.type || constructed.count(entity.type_name) != 0) {
                continue;
            }
            bool is_one = entity.constructed;
            if (!is_one) {
                for (const std::string& name : identifiers(entity)) {
                    is_one = is_one || constructed.count(name) != 0;
                }
            }
            if (is_one) {
                constructed.insert(entity.type_name);
                changed = true;
            }
        }
    }
    for (Entity& entity : entities) {
        if (entity.kind != Entity::NAMED || !entity.variable) {
            continue;
        }
        bool made_by_code = entity.calls;
        for (const std::string& name : identifiers(entity)) {
            made_by_code = made_by_code || constructed.count(name) != 0;
        }
        if (made_by_code) {
            entity.kind = Entity::ROOT;
        }
    }
    std::map<std::string, std::vector<size_t>> named, triggered;
    for (size_t i = 0; i < entities.size(); i++) {
        if (entities[i].kind == Entity::NAMED) {
            for (const std::string& name : entities[i].names) {
                named[name].push_back(i);
            }
        }
    }
    std::vector<size_t> queue;
    auto keep = [&](size_t index) {
        if (!entities[index].kept) {
            entities[index].kept = true;
            queue.push_back(index);
        }
    };
    for (size_t i = 0; i < entities.size(); i++) {
        Entity& entity = entities[i];
        if (entity.kind == Entity::TRIGGERED) {
            std::vector<std::string> triggers;
            for (const std::string& name : entity.triggers) {
                if (named.count(name) != 0) {
                    triggers.push_back(name);
                    triggered[name].push_back(i);
                }
            }
            if (triggers.empty()) {
                entity.kind = Entity::ROOT;
            }
        }
        if (entity.kind == Entity::ROOT) {
            keep(i);
        }
    }
    std::set<std::string> referenced;
    while (!queue.empty()) {
        size_t index = queue.back();
        queue.pop_back();
        for (const std::string& name : identifiers(entities[index])) {
            if (!referenced.insert(name).second) {
                continue;
            }
            for (const auto* group : {&named, &triggered}) {
                auto found = group->find(name);
                if (found != group->end()) {
                    for (size_t other : found->second) {
                        keep(other);
                    }
                }
            }
        }
    }
    // a namespace stays if something in it does; `using namespace` of one that is gone goes too
    std::set<std::string> spaces, kept_spaces;
    for (const Entity& entity : entities) {
        if (entity.kind == Entity::NAMESPACE && !entity.space.empty()) {
            spaces.insert(entity.space);
        }
    }
    auto settle = [&](auto&& self, size_t index, bool using_known) -> bool {
        Entity& entity = entities[index];
        if (entity.kind == Entity::NAMESPACE) {
            bool any_kept = false;
            for (size_t child : entity.children) {
                any_kept = self(self, child, using_known) || any_kept;
            }
            entity.kept = any_kept;
            if (any_kept && !entity.space.empty()) {
                kept_spaces.insert(entity.space);
            }
        } else if (entity.kind == Entity::USING_NAMESPACE) {
            entity.kept = spaces.count(entity.space) == 0 || (using_known && kept_spaces.count(entity.space) != 0);
            // one that only may stay does not make its namespace stay
            return spaces.count(entity.space) == 0;
        }
        return entity.kept;
    };
    for (int pass = 0; pass < 2; pass++) {
        for (size_t index : pruner.top) {
            settle(settle, index, pass == 1);
        }
    }
    // what goes is taken out of the text, with the comment before it and the rest of its last line
    std::vector<bool> removed(text.size(), false);
    bool anything = false;
    auto drop = [&](auto&& self, const std::vector<size_t>& siblings, size_t from) -> void {
        for (size_t index : siblings) {
            const Entity& entity = entities[index];
            if (entity.last == entity.first) {
                continue;
            }
            size_t end = tokens[entity.last - 1].end;
            // the rest of the line, if nothing else begins on it
            size_t line_end = text.find('\n', end);
            size_t next = entity.last < tokens.size() ? tokens[entity.last].begin : text.size();
            if (line_end != std::string::npos && next > line_end) {
                end = line_end;
            }
            if (entity.kind == Entity::NAMESPACE && entity.kept) {
                // from after its brace, and what is left of that line
                size_t open = entity.first;
                while (!(tokens[open].kind == Token::PUNCTUATION && tokens[open].text == "{")) {
                    open++;
                }
                size_t inner = tokens[open].end;
                size_t inner_line = text.find('\n', inner);
                size_t first_child = open + 1 < tokens.size() ? tokens[open + 1].begin : text.size();
                if (inner_line != std::string::npos && first_child > inner_line) {
                    inner = inner_line;
                }
                self(self, entity.children, inner);
            } else if (!entity.kept) {
                // the lines before it that are not of an included file are not its own
                size_t begin = from, first = tokens[entity.first].begin;
                while (begin < first && !result[line_of(begin)].prunable) {
                    size_t following = text.find('\n', begin);
                    begin = following == std::string::npos || following + 1 > first ? first : following + 1;
                }
                for (size_t position = begin; position < end; position++) {
                    removed[position] = true;
                }
                anything = true;
            }
            from = end;
        }
    };
    drop(drop, pruner.top, 0);
    if (!anything) {
        return all_lines();
    }
    std::vector<std::string> lines;
    for (size_t line = 0; line < result.size(); line++) {
        std::string left;
        bool touched = false;
        for (size_t position = line_begin[line]; position < line_begin[line] + result[line].text.size(); position++) {
            if (removed[position]) {
                touched = true;
            } else {
                left += text[position];
            }
        }
        // a line whose break went with what was before it is one with what comes after
        if (touched && strip(left).empty()) {
            continue;
        }
        lines.push_back(left);
    }
    return lines;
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
        } else if (argument == "--keep-unused") {
            keep_unused = true;
        } else if (argument.rfind("-o", 0) == 0) {
            target = value("-o");
        } else {
            source = argument;
        }
    }
    if (source.empty() || target.empty()) {
        std::cerr << "usage: chelper_inliner <source> -o <submission> [-I <directory>]... [-U <macro>]..."
                  << " [--keep-unused]" << std::endl;
        return 2;
    }
    inlined.insert(fs::weakly_canonical(source).string());
    process(source, false);
    if (failed) {
        return 1;
    }
    std::vector<std::string> lines = keep_unused ? all_lines() : without_unused();
    // no more than one empty line in a row, none at the start or the end
    std::string text;
    bool blank = true;
    for (const std::string& line : lines) {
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
