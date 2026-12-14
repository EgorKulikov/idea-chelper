import * as fs from 'fs';
import * as path from 'path';
import { Workspace, isDirectory, isFile, readOrNull } from './workspace';

/**
 * Creating, archiving and restoring tasks, done the way the IntelliJ plugin and the
 * rust-competitive-helper command line tool do it, so that all of them can be used on the same project.
 */

/** A task description in the format Competitive Companion sends, as far as it is used. */
export type Description = Record<string, unknown>;

export interface Created {
    task: string;
    /** Where the caret goes in the main file, both starting at 1. */
    line: number;
    column: number;
    existed: boolean;
    /**
     * What could not be done of the interaction the task was to be given: the task is there all the same,
     * and whoever asked for it is told.
     */
    problems: string[];
}

/** More tests than this in a description is not a task: every test is two files. */
export const MAX_TESTS = 100;

/** A name of a task that comes from outside is not longer than this. */
export const MAX_NAME = 64;

/** The names Windows keeps for its devices: no file or directory can have one, whatever follows a dot. */
const DEVICE = /^(con|prn|aux|nul|com[1-9]|lpt[1-9])$/i;

/**
 * The directory name for a task: lower case letters, digits and underscores, [MAX_NAME] of them at most,
 * and not the name of a device of Windows, which gets `task_` before it.
 */
export function taskName(name: string): string {
    let result = '';
    for (const c of name) {
        if (/[a-zA-Z]/.test(c)) {
            result += c.toLowerCase();
        } else if (/[0-9]/.test(c)) {
            if (result === '') {
                result = 'task_';
            }
            result += c;
        } else if (result !== '' && !result.endsWith('_')) {
            result += '_';
        }
    }
    if (result === '') {
        result = 'task_' + Math.floor(Math.random() * 65536);
    }
    result = result.slice(0, MAX_NAME);
    return DEVICE.test(result) ? 'task_' + result : result;
}

export function manualTask(name: string, testType: string, interactive: boolean, tests: number): Description {
    return {
        name, group: 'Manual', url: '', interactive, timeLimit: 2000,
        tests: Array.from({ length: tests }, () => ({ input: '', output: '' })), testType,
    };
}

/** Anything but a plain value counts as absent: the description comes from outside. */
function text(source: Description | null | undefined, key: string, fallback = ''): string {
    const value = source?.[key];
    return typeof value === 'string' || typeof value === 'number' || typeof value === 'boolean' ? String(value) : fallback;
}

function child(source: Description, key: string): Description | null {
    const value = source[key];
    return typeof value === 'object' && value !== null && !Array.isArray(value) ? value as Description : null;
}

export function isWebAddress(url: string): boolean {
    try {
        const parsed = new URL(url.trim());
        return (parsed.protocol === 'http:' || parsed.protocol === 'https:') && parsed.hostname !== '';
    } catch {
        return false;
    }
}

/**
 * A web address as it is kept and handed on: the way a browser writes it, and with every character but
 * letters, digits and `. _ ~ : / ? # @ % = + , & -` percent-encoded, as UTF-8. An address comes from the
 * browser, and is an argument of the submitter: a submitter that is run through a shell (`wsl submitter`
 * is, wsl.exe hands its command line to one) would have `; $ ( ) ' | { }`, a backtick and the like in a
 * query run as commands. Encoded they are the same address to a site and nothing to a shell. `&` is kept,
 * as queries are made of it: see submitterRefusal of commands.ts. The rule of the plugin, Web.address.
 */
export function webAddress(url: string): string {
    return isWebAddress(url) ? encoded(new URL(url.trim()).href) : '';
}

function encoded(text: string): string {
    // by code points, so that a character outside the basic plane is encoded whole
    return Array.from(text, character => /^[A-Za-z0-9._~:/?#@%=+,&-]$/.test(character) ? character
        : Array.from(Buffer.from(character, 'utf8'), byte => '%' + byte.toString(16).toUpperCase().padStart(2, '0')).join('')).join('');
}

const TOP_LEVEL = new Set(['com', 'org', 'net', 'co', 'ac', 'me', 'ca', 'cn', 'ru', 'jp', 'uz', 'kr']);

/** "https://contest.yandex.com/..." gives "yandex". */
export function site(url: string): string {
    if (!isWebAddress(url)) {
        return '';
    }
    const parts = new URL(url.trim()).hostname.toLowerCase().replace(/^www\./, '').split('.');
    return parts.reverse().find(part => !TOP_LEVEL.has(part)) ?? '';
}

function today(): string {
    const now = new Date();
    const two = (value: number) => String(value).padStart(2, '0');
    return `${now.getFullYear()}-${two(now.getMonth() + 1)}-${two(now.getDate())}`;
}

/**
 * Whether the text is the name of a file and nothing more: no directory in it, no "..", no drive. The name
 * of the file a task reads or writes comes from the browser and ends up in the source of the task.
 */
export function isBareFileName(name: string): boolean {
    return name.trim() !== '' && !name.includes('/') && !name.includes('\\') && !name.includes('..') && name !== '.' &&
        !/^[A-Za-z]:/.test(name);
}

function stream(source: Description | null, fallback: string): Description {
    const plain = (key: string) => {
        const value = source?.[key];
        return typeof value === 'string' || typeof value === 'number' || typeof value === 'boolean' ? value : null;
    };
    const type = text(source, 'type', fallback);
    // a file that is not just a name is not opened: the task reads and writes the standard streams
    const named = type !== 'file' || isBareFileName(text(source, 'fileName'));
    return { type: named ? type : fallback, fileName: named ? plain('fileName') : null, pattern: plain('pattern') };
}

/** Keeps the fields the tooling knows about, in its order. */
export function normalize(source: Description): Description {
    const tests: Description[] = [];
    if (Array.isArray(source.tests)) {
        for (const element of source.tests) {
            if (typeof element === 'object' && element !== null && !Array.isArray(element)) {
                tests.push({ input: text(element, 'input'), output: text(element, 'output') });
            }
        }
    }
    const testType = text(source, 'testType', 'single');
    const limit = Number(text(source, 'timeLimit', '2000'));
    return {
        name: text(source, 'name'),
        group: text(source, 'group'),
        // as an address is written, not as it came: it is handed to the program that submits
        url: webAddress(text(source, 'url')),
        interactive: text(source, 'interactive', 'false') === 'true',
        timeLimit: Number.isFinite(limit) ? Math.trunc(limit) : 2000,
        tests,
        testType: testType === 'multiNumber' || testType === 'multiEof' ? testType : 'single',
        input: stream(child(source, 'input'), 'stdin'),
        output: stream(child(source, 'output'), 'stdout'),
        date: text(source, 'date', today()),
    };
}

export function load(workspace: Workspace, task: string): Description | null {
    const content = readOrNull(path.join(workspace.taskDirectory(task), 'task.json'));
    if (content === null) {
        return null;
    }
    try {
        const parsed = JSON.parse(content);
        return typeof parsed === 'object' && parsed !== null && !Array.isArray(parsed) ? parsed : null;
    } catch {
        return null;
    }
}

/**
 * The description of a task that is about to be changed and saved, null if the task has none. One that is
 * there and cannot be read is not written over, as that would lose what is in it: that is an error.
 */
export function loadToChange(workspace: Workspace, task: string): Description | null {
    const description = load(workspace, task);
    if (description === null && fs.existsSync(path.join(workspace.taskDirectory(task), 'task.json'))) {
        throw new Error(`task.json of ${task} cannot be read: it is not valid JSON. Fix or delete it first`);
    }
    return description;
}

/** Switches a task between its debug and its release build. Returns whether it is the release one now. */
export function toggleRelease(workspace: Workspace, task: string): boolean {
    const description = loadToChange(workspace, task) ?? {};
    description.release = !(description.release === true || description.release === 'true');
    save(workspace, task, description);
    return description.release === true;
}

/**
 * Says where the problem of a task is. It is the description as it is now that is changed, not one that
 * was read a while ago. A task with no description gets one that says this much.
 */
export function setUrl(workspace: Workspace, task: string, url: string): void {
    const description = loadToChange(workspace, task) ?? {};
    description.url = url;
    save(workspace, task, description);
}

export function save(workspace: Workspace, task: string, description: Description): void {
    fs.writeFileSync(path.join(workspace.taskDirectory(task), 'task.json'), JSON.stringify(description, null, 2));
}

/**
 * The pieces of a snippets file by name: a piece starts after its "//=== name" line ("#=== name" where
 * that is what a comment looks like) and runs to the next such line, without the blank lines at its end.
 */
export function snippets(content: string | null): Map<string, string> {
    const result = new Map<string, string>();
    let name: string | null = null;
    let piece: string[] = [];
    const close = () => {
        if (name !== null) {
            while (piece.length > 0 && piece[piece.length - 1].trim() === '') {
                piece.pop();
            }
            result.set(name, piece.join('\n'));
        }
        piece = [];
    };
    for (const line of (content ?? '').split(/\r?\n/)) {
        const start = ['//===', '#==='].find(mark => line.startsWith(mark));
        if (start !== undefined) {
            close();
            name = line.slice(start.length).trim().replace(/^=+|=+$/g, '').trim();
        } else {
            piece.push(line);
        }
    }
    close();
    return result;
}

/** The text as the inside of a string literal of the language. */
export function literal(value: string, languageId: string): string {
    let result = '';
    for (const c of value) {
        const code = c.charCodeAt(0);
        if (c === '\\') {
            result += '\\\\';
        } else if (c === '"') {
            result += '\\"';
        } else if (c === '\n') {
            result += '\\n';
        } else if (c === '\r') {
            result += '\\r';
        } else if (c === '\t') {
            result += '\\t';
        } else if (code >= 0x20) {
            result += c;
        } else if (languageId === 'rust') {
            result += '\\u{' + code.toString(16) + '}';
        } else {
            result += '\\' + code.toString(8).padStart(3, '0');
        }
    }
    return result;
}

function escapeRegExp(value: string): string {
    return value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

/**
 * Puts a piece in the place of its placeholder. A piece that is empty takes the line of a placeholder
 * that is alone on it away, so that it leaves no empty line behind.
 */
function fill(content: string, placeholder: string, piece: string): string {
    if (piece.trim() === '') {
        return content.replace(new RegExp('^[ \\t]*' + escapeRegExp(placeholder) + '[ \\t]*\\r?\\n', 'gm'), '')
            .split(placeholder).join('');
    }
    return content.split(placeholder).join(piece);
}

function lines(file: string): string[] {
    const result = fs.readFileSync(file, 'utf8').split('\n').map(line => line.replace(/\r$/, ''));
    if (result.length > 0 && result[result.length - 1] === '') {
        result.pop();
    }
    return result;
}

function writeLines(file: string, content: string[]): void {
    fs.writeFileSync(file, content.map(line => line + '\n').join(''));
}

/**
 * Whether a C++ task of that name would get in the way: a task is a program of the CMake project, next
 * to the tools of the project, the parts of the other tasks and what cmake itself calls so.
 */
function isTakenTarget(name: string): boolean {
    return ['all', 'clean', 'help', 'install', 'test', 'package', 'tasks', 'chelper_tester', 'chelper_inliner',
        'chelper_tests'].includes(name) ||
        ['_all', '_submission', '_inlined', '_checked', '_checker', '_interactor', '_run_twice', '_stress', '_extra_tests', '_brute']
            .some(suffix => name.endsWith(suffix));
}

/**
 * Whether a task of that name would have the name of a part of another: where the parts of a Rust task
 * are programs, the checker of the task a is the program a_checker.
 */
function isPartName(workspace: Workspace, name: string): boolean {
    return partNamed(workspace, name) !== null;
}

/** The part a name is the name of, and the task it would be the part of: the first of the parts that fits. */
function partNamed(workspace: Workspace, name: string): { part: string; task: string } | null {
    const part = workspace.processTester ? parts(workspace).find(one => name.endsWith('_' + one)) : undefined;
    return part === undefined ? null : { part, task: name.slice(0, -part.length - 1) };
}

/** A line of a manifest less its comment: what follows the first `#` of it, as the plugin reads it. */
function uncommented(line: string): string {
    const at = line.indexOf('#');
    return at === -1 ? line : line.slice(0, at);
}

/** What is quoted in a line of a manifest. */
function quoted(line: string): string[] {
    return [...line.matchAll(/"([^"]*)"/g)].map(found => found[1]);
}

/**
 * The names a Rust task cannot have, as they are those of other packages a build of it knows: the members
 * of the workspace that are no tasks, each by the name of its directory (`main`, `tester`, `algo_lib`),
 * and what the manifest of a task depends on, as the Cargo.toml of the templates names it (`rand`).
 *
 * @param manifest the lines of the Cargo.toml of the workspace
 */
export function workspacePackages(workspace: Workspace, manifest: string[]): Set<string> {
    const result = new Set<string>();
    const plain = manifest.map(uncommented);
    const start = plain.findIndex(line => /^\s*members\s*=\s*\[/.test(line));
    for (let at = start; at !== -1 && at < plain.length; at++) {
        const line = at === start ? plain[at].slice(plain[at].indexOf('[') + 1) : plain[at];
        for (const member of quoted(line.split(']')[0])) {
            const normal = member.replace(/\\/g, '/').replace(/\/+$/, '');
            if (!normal.startsWith(workspace.settings.tasksDirectory + '/') && normal !== '' && normal !== '.') {
                result.add(normal.slice(normal.lastIndexOf('/') + 1));
            }
        }
        if (line.replace(/"[^"]*"/g, '').includes(']')) {
            break;
        }
    }
    // [dependencies], [dev-dependencies], [build-dependencies], of a target too; and [dependencies.<name>]
    let section: 'names' | 'other' = 'other';
    for (const line of (readOrNull(path.join(workspace.templates, 'Cargo.toml')) ?? '').split(/\r?\n/).map(uncommented)) {
        const header = /^\s*\[\s*([^\]]+?)\s*\]/.exec(line);
        if (header !== null) {
            const table = /^(?:.*\.)?(?:dev-|build-)?dependencies(?:\.(.+))?$/.exec(header[1]);
            section = table !== null && table[1] === undefined ? 'names' : 'other';
            if (table !== null && table[1] !== undefined) {
                result.add(table[1].trim().replace(/^["']|["']$/g, ''));
            }
            continue;
        }
        const key = /^\s*(?:"([^"]+)"|'([^']+)'|([A-Za-z0-9_-]+))\s*(?:=|\.)/.exec(line);
        if (section === 'names' && key !== null) {
            result.add(key[1] ?? key[2] ?? key[3]);
        }
    }
    return result;
}

/** The directory of a task as it is shown: its path in the project, with forward slashes. */
function shownPath(workspace: Workspace, file: string): string {
    return path.relative(workspace.root, file).split(path.sep).join('/');
}

/**
 * Whether the directory of the name is what is left of a task that was archived, when its directory could
 * not be deleted: a directory with no description and no solution in it.
 */
function isLeftover(workspace: Workspace, name: string): boolean {
    const directory = workspace.taskDirectory(name);
    return isDirectory(directory) && !isFile(path.join(directory, 'task.json')) && !isFile(workspace.mainFile(name));
}

function leftover(workspace: Workspace, name: string): Error {
    return new Error(`there is a directory ${shownPath(workspace, workspace.taskDirectory(name))} left of a task that was archived: delete it`);
}

function isSameTask(existing: Description, created: Description): boolean {
    // an address is the same however it was written down
    const address = (task: Description) => webAddress(text(task, 'url')) || text(task, 'url');
    if (address(existing) !== '' && address(created) !== '') {
        return address(existing) === address(created);
    }
    return text(existing, 'name') === text(created, 'name') && text(existing, 'group') === text(created, 'group');
}

/**
 * Creates a task from the templates of the project; a Rust one is also added to the members of the cargo
 * workspace. If the task is there already, nothing changes.
 *
 * How the task is interacted with is said by New Task, as `interaction` and `command`: a part to make, or
 * the command of a program. It is no part of the description: a description comes from the browser too,
 * and what a page sends must not become a command that is run. An external interactor with no command is
 * not applied. What could not be done of it does not fail the creation: it is returned as the `problems`
 * of the result.
 */
export function create(workspace: Workspace, source: Description, interaction?: Interaction, command = ''): Created {
    const created = createFiles(workspace, source);
    if (!created.existed && interaction !== undefined && interaction !== 'NONE' && interaction !== 'CONSOLE' &&
        (interaction !== 'EXTERNAL' || command.trim() !== '')) {
        try {
            created.problems.push(...setInteraction(workspace, created.task, interaction, command));
        } catch (error) {
            created.problems.push(error instanceof Error ? error.message : String(error));
        }
    }
    return created;
}

function createFiles(workspace: Workspace, source: Description): Created {
    const task = normalize(source);
    const count = (task.tests as Description[]).length;
    if (count > MAX_TESTS) {
        throw new Error(`it has ${count} tests: more than ${MAX_TESTS} is not a task`);
    }
    const rust = workspace.language.id === 'rust';
    const cpp = workspace.language.id === 'cpp';
    // only a cargo workspace lists its tasks
    const manifestFile = path.join(workspace.root, 'Cargo.toml');
    const manifest = rust ? lines(manifestFile) : [];
    const base = taskName(text(task, 'name'));
    let name = base;
    let suffix = 2;
    const listed = (candidate: string) => manifest.some(line => line.includes(`"${workspace.member(candidate)}"`));
    // a Rust task is a package of the workspace: no two of those have one name, nor one and what they depend on
    const packages = rust ? workspacePackages(workspace, manifest) : new Set<string>();
    while (listed(name) || fs.existsSync(workspace.taskDirectory(name)) || (cpp && isTakenTarget(name)) || isPartName(workspace, name) ||
        packages.has(name)) {
        // a task that is there already is this task only if it says so; a name that is only in the way
        // of the build is no task
        if (listed(name) || fs.existsSync(workspace.taskDirectory(name))) {
            if (!fs.existsSync(workspace.taskDirectory(name))) {
                // nothing of it is there to open, and a task of that name could not be made next to the line
                throw new Error(`Cargo.toml lists the task ${workspace.member(name)}, which has no directory: remove that line`);
            }
            if (isLeftover(workspace, name)) {
                // not a task that is there already: there is nothing of it to open
                throw leftover(workspace, name);
            }
            const existing = load(workspace, name);
            if (existing === null || isSameTask(existing, task)) {
                return { task: name, line: 0, column: 0, existed: true, problems: [] };
            }
        }
        name = base + '_' + suffix++;
    }
    const templates = workspace.templates;
    const extension = workspace.sourceExtension;
    const pieces = snippets(readOrNull(path.join(templates, 'snippets' + extension)));
    // a file of its own first, then the piece of the snippets file
    const template = (piece: string): string | null =>
        readOrNull(path.join(templates, piece + extension)) ?? pieces.get(piece) ?? null;
    const required = (piece: string): string => {
        const found = template(piece);
        if (found === null) {
            throw new Error(`${workspace.settings.templatesDirectory}/${piece}${extension} not found`);
        }
        return found;
    };
    const file = (name: string): string => {
        const found = readOrNull(path.join(templates, name));
        if (found === null) {
            throw new Error(`${workspace.settings.templatesDirectory}/${name} not found`);
        }
        return found;
    };

    const interactive = task.interactive === true;
    const interactiveText = template(interactive ? 'interactive' : 'classic');
    const siteName = text(task, 'group').split(' ')[0].toLowerCase();
    let solve = (/^[a-z0-9_-]+$/.test(siteName) ? template('sites/' + siteName) : null) ?? required('sites/default');
    const invoke = template(({ multiNumber: 'multi_number', multiEof: 'multi_eof' } as Record<string, string>)[text(task, 'testType')] ?? 'single');
    if (invoke !== null) {
        solve = fill(solve, '$INVOKE', invoke);
    }
    if (interactiveText !== null) {
        solve = fill(solve, '$INTERACTIVE', interactiveText);
    }
    const input = task.input as Description;
    const output = task.output as Description;
    let main = required('main');
    main = main.split('$SOLVE').join(solve);
    if (interactiveText !== null) {
        main = fill(main, '$INTERACTIVE', interactiveText);
    }
    main = main.replace(/\/\/\$JSON\r?\n/g, '').split('$JSON').join('');
    let line = 1;
    let column = 1;
    const caret = main.indexOf('$CARET');
    if (caret !== -1) {
        for (const c of main.slice(0, caret)) {
            if (c === '\n') {
                line++;
                column = 0;
            }
            column++;
        }
    }
    main = main.split('$CARET').join('').split('$TASK').join(name);
    const inputType = text(input, 'type');
    main = fill(main, '$INPUT', required(inputType === 'regex' ? 'main/regex' : inputType === 'file' ? 'main/file_in' : 'main/stdin'));
    main = fill(main, '$OUTPUT', required(text(output, 'type') === 'file' ? 'main/file_out' : 'main/stdout'));
    // What comes from the browser goes in last and in one pass, so that a value that looks like a
    // placeholder is never expanded itself.
    const values: Record<string, string> = {
        $IN_FILE: literal(text(input, 'fileName'), workspace.language.id),
        $OUT_FILE: literal(text(output, 'fileName'), workspace.language.id),
    };
    if (text(input, 'pattern') !== '') {
        values.$PATTERN = literal(text(input, 'pattern'), workspace.language.id);
    }
    main = main.replace(/\$(IN_FILE|OUT_FILE|PATTERN)/g, found => values[found] ?? found);
    // every template is read before anything is made: one that is not there leaves nothing behind
    const build = rust ? file('build.rs') : '';
    const cargo = rust ? file('Cargo.toml').split('$TASK').join(name) : '';
    // a project whose templates have a tester file for every task, as the command line tool's do
    const tester = rust ? testerSource(workspace, name, task) : null;
    if (rust) {
        const members = manifest.indexOf('members = [');
        if (members === -1) {
            throw new Error("No 'members = [' line in Cargo.toml");
        }
        manifest.splice(members + 1, 0, `    "${workspace.member(name)}",`);
    }

    const directory = workspace.taskDirectory(name);
    try {
        fs.mkdirSync(workspace.sourceDirectory(name), { recursive: true });
        fs.mkdirSync(path.join(directory, 'tests'), { recursive: true });
        (task.tests as Description[]).forEach((test, index) => {
            fs.writeFileSync(path.join(directory, 'tests', `${index + 1}${workspace.settings.inputExtension}`), text(test, 'input'));
            fs.writeFileSync(path.join(directory, 'tests', `${index + 1}${workspace.settings.answerExtension}`), text(test, 'output'));
        });
        fs.writeFileSync(workspace.mainFile(name), main);
        save(workspace, name, task);
        if (rust) {
            fs.writeFileSync(path.join(directory, 'build.rs'), build);
            if (tester !== null) {
                fs.writeFileSync(path.join(directory, 'src', 'tester.rs'), tester);
            }
            fs.writeFileSync(path.join(directory, 'Cargo.toml'), cargo);
            // the member is listed last: a task that could not be made is not one of the workspace
            writeLines(manifestFile, manifest);
        }
    } catch (error) {
        // the directory was not there before, see the names above: what was made of the task goes again
        fs.rmSync(directory, { recursive: true, force: true });
        throw error;
    }
    return { task: name, line, column, existed: false, problems: [] };
}

/**
 * The tester.rs a Rust task gets where the templates have one, as the projects of the command line tool
 * do: the template filled in for the task as its description is now. Null if there is no such template.
 */
function testerSource(workspace: Workspace, name: string, description: Description | null): string | null {
    const pieces = snippets(readOrNull(path.join(workspace.templates, 'snippets.rs')));
    const template = (piece: string): string | null => readOrNull(path.join(workspace.templates, piece + '.rs')) ?? pieces.get(piece) ?? null;
    const tester = template('tester');
    if (tester === null) {
        return null;
    }
    const filled = tester.split('$TIME_LIMIT').join(String(timeLimit(description))).split('$TASK').join(name);
    const interactive = template(text(description, 'interactive') === 'true' ? 'interactive' : 'classic');
    return interactive === null ? filled : filled.split('$INTERACTIVE').join(interactive);
}

/** "Codeforces - Round 1 (Codeforces)" style groups are reduced to the contest name. */
export function contestName(group: string): string {
    const at = group.indexOf('-');
    if (at === -1) {
        return group;
    }
    const before = group.slice(0, at).trim();
    const after = group.slice(at + 1).trim();
    return before !== '' && after.includes(before) ? after : group;
}

export const NO_CONTEST = '(no contest)';

/** The tasks of the project by contest, contests and tasks in alphabetical order. */
export function contests(workspace: Workspace): Map<string, string[]> {
    const result = new Map<string, string[]>();
    for (const name of workspace.taskNames()) {
        const contest = contestName(text(load(workspace, name), 'group')).trim() || NO_CONTEST;
        result.set(contest, [...(result.get(contest) ?? []), name]);
    }
    return new Map([...result.entries()].sort((a, b) => a[0] < b[0] ? -1 : a[0] > b[0] ? 1 : 0));
}

// ---- parts ----

/** The part that holds the stress set of a task. */
export const STRESS = 'stress';

/** The names of the parts the project has templates for, in alphabetical order. */
export function parts(workspace: Workspace): string[] {
    const directory = path.join(workspace.templates, 'parts');
    if (!isDirectory(directory)) {
        return [];
    }
    const extension = workspace.sourceExtension;
    return fs.readdirSync(directory)
        .filter(name => name.endsWith(extension) && /^[A-Za-z_][A-Za-z0-9_]*$/.test(name.slice(0, -extension.length)) &&
            isFile(path.join(directory, name)))
        .map(name => name.slice(0, -extension.length)).sort();
}

/** "extra_tests" is shown as "Extra tests". */
export function title(part: string): string {
    const spaced = part.replace(/_/g, ' ');
    return spaced.charAt(0).toUpperCase() + spaced.slice(1);
}

/**
 * The file of a part. Where the tester runs programs, a part of a Rust task is a program of its crate,
 * named after the task so that no two programs of the project have one name.
 */
export function partFile(workspace: Workspace, task: string, part: string): string {
    if (workspace.processTester) {
        return path.join(workspace.sourceDirectory(task), 'bin', `${task}_${part}${workspace.sourceExtension}`);
    }
    return path.join(workspace.sourceDirectory(task), part + workspace.sourceExtension);
}

function partTemplate(workspace: Workspace, task: string, part: string): string | null {
    return readOrNull(path.join(workspace.templates, 'parts', part + workspace.sourceExtension))?.split('$TASK').join(task) ?? null;
}

/** Creates a part of the task from its template, if it is not there yet. Returns the file. */
export function createPart(workspace: Workspace, task: string, part: string): string {
    const file = partFile(workspace, task, part);
    if (!isFile(file)) {
        const template = partTemplate(workspace, task, part);
        if (template === null) {
            throw new Error(`${workspace.settings.templatesDirectory}/parts/${part}${workspace.sourceExtension} not found`);
        }
        fs.mkdirSync(path.dirname(file), { recursive: true });
        fs.writeFileSync(file, template);
    }
    return file;
}

/** Whether the part is still what its template gives: created, but not written yet. */
export function isUntouched(workspace: Workspace, task: string, part: string): boolean {
    const mine = readOrNull(partFile(workspace, task, part));
    const template = partTemplate(workspace, task, part);
    // line by line, less what an editor or a checkout changes: the ends of the lines and the end of the file
    const plain = (value: string) => value.split('\n').map(line => line.replace(/\r/g, '').replace(/[ \t]+$/, '')).join('\n')
        .replace(/\n+$/, '');
    return mine !== null && template !== null && plain(mine) === plain(template);
}

// ---- the interaction ----

/** How a task is interacted with; see e2e/INTERACTION.md of the repository for what the testers make of it. */
export type Interaction = 'NONE' | 'CONSOLE' | 'EXTERNAL' | 'CUSTOM' | 'RUN_TWICE';

/**
 * The interactions there are. A custom interactor and a "run twice" one are parts of the task: the second
 * is an interactor that comes written, for the usual way of running a solution twice.
 */
export const INTERACTIONS: readonly { id: Interaction; title: string; part: string | null }[] = [
    { id: 'NONE', title: 'None: the task is not interactive', part: null },
    { id: 'CONSOLE', title: 'Default: you type what the solution reads', part: null },
    { id: 'EXTERNAL', title: 'External: a program of the problem setters', part: null },
    { id: 'CUSTOM', title: 'Custom interactor', part: 'interactor' },
    { id: 'RUN_TWICE', title: 'Run twice', part: 'run_twice' },
];

/** The interactions a task of the project can have: the ones its tester knows and it has templates for. */
export function interactions(workspace: Workspace): Interaction[] {
    const available = parts(workspace);
    return INTERACTIONS.filter(known => known.id === 'EXTERNAL'
        // a tester that is a library of the tasks takes no program
        ? workspace.language.id !== 'rust' || workspace.processTester
        : known.part === null || available.includes(known.part)).map(known => known.id);
}

/** The parts Add Part offers: an interactor is chosen as the interaction of the task. */
export function partsToAdd(workspace: Workspace): string[] {
    const offered = interactions(workspace);
    return parts(workspace).filter(part => !INTERACTIONS.some(known => known.part === part && offered.includes(known.id)));
}

/** How the task is interacted with now, and the command of its external interactor, if it has one. */
export function interaction(workspace: Workspace, task: string): { interaction: Interaction; externalInteractor: string } {
    const description = load(workspace, task);
    const externalInteractor = text(description, 'externalInteractor');
    const has = (part: string) => isFile(partFile(workspace, task, part));
    return {
        interaction: externalInteractor.trim() !== '' ? 'EXTERNAL' : has('run_twice') ? 'RUN_TWICE' : has('interactor') ? 'CUSTOM'
            : text(description, 'interactive') === 'true' ? 'CONSOLE' : 'NONE',
        externalInteractor,
    };
}

/**
 * Makes the task one that is interacted with that way: what its description says, and the part it has.
 * The part of another way goes if it is still what its template gave; one that was written is left, and
 * said to be. Returns what could not be done. The part of the new way is made first: if it cannot be,
 * that is what is returned, and the task is as it was.
 */
export function setInteraction(workspace: Workspace, task: string, interaction: Interaction, command: string): string[] {
    const problems: string[] = [];
    const description = loadToChange(workspace, task);
    const wanted = INTERACTIONS.find(known => known.id === interaction)?.part ?? null;
    const made = wanted !== null && !isFile(partFile(workspace, task, wanted)) ? partFile(workspace, task, wanted) : null;
    if (wanted !== null) {
        try {
            createPart(workspace, task, wanted);
        } catch (error) {
            return [`Could not create ${wanted}${workspace.sourceExtension}: ${(error as Error).message}`];
        }
    }
    const changed: Description = description ?? {};
    if (interaction !== 'RUN_TWICE' || !('interactive' in changed)) {
        // a "run twice" task is as interactive as it was: its solution reads a test either way
        changed.interactive = interaction !== 'NONE' && interaction !== 'RUN_TWICE';
    }
    if (interaction === 'EXTERNAL') {
        changed.externalInteractor = command.trim();
    } else {
        delete changed.externalInteractor;
    }
    try {
        save(workspace, task, changed);
    } catch (error) {
        // the task is as it was: the part that was made for the new way goes again
        if (made !== null) {
            try {
                fs.rmSync(made, { force: true });
            } catch {
                // the error that is reported is the one of the description
            }
        }
        throw error;
    }
    for (const other of INTERACTIONS) {
        const part = other.part;
        if (part === null || other.id === interaction) {
            continue;
        }
        const file = partFile(workspace, task, part);
        if (isFile(file)) {
            const shown = path.relative(workspace.taskDirectory(task), file);
            if (isUntouched(workspace, task, part)) {
                try {
                    fs.rmSync(file);
                } catch (error) {
                    problems.push(`Could not delete ${shown} of ${task}: ${(error as Error).message}`);
                }
            } else {
                problems.push(`${shown} of ${task} was written and is still there: delete it for the task not to use it`);
            }
        }
    }
    return problems;
}

// ---- tests ----

/** Numbered tests by number, then the rest, digits inside names compared as numbers (_2 before _10). */
export function testOrder(a: string, b: string): number {
    const numberA = /^\d+$/.test(a);
    const numberB = /^\d+$/.test(b);
    if (numberA !== numberB) {
        return numberA ? -1 : 1;
    }
    const digit = (c: string) => c >= '0' && c <= '9';
    let i = 0;
    let j = 0;
    while (i < a.length && j < b.length) {
        if (digit(a[i]) && digit(b[j])) {
            const startA = i;
            const startB = j;
            while (i < a.length && digit(a[i])) {
                i++;
            }
            while (j < b.length && digit(b[j])) {
                j++;
            }
            const valueA = BigInt(a.slice(startA, i));
            const valueB = BigInt(b.slice(startB, j));
            if (valueA !== valueB) {
                return valueA < valueB ? -1 : 1;
            }
        } else {
            if (a[i] !== b[j]) {
                return a[i] < b[j] ? -1 : 1;
            }
            i++;
            j++;
        }
    }
    return a.length !== b.length ? a.length - b.length : a < b ? -1 : a > b ? 1 : 0;
}

export function testNames(workspace: Workspace, task: string): string[] {
    const directory = path.join(workspace.taskDirectory(task), 'tests');
    if (!isDirectory(directory)) {
        return [];
    }
    const extension = workspace.settings.inputExtension;
    return fs.readdirSync(directory)
        .filter(name => name.endsWith(extension) && name.length > extension.length && !name.startsWith('.') &&
            isFile(path.join(directory, name)))
        .map(name => name.slice(0, -extension.length)).sort(testOrder);
}

/** A name for a new test: the prefix followed by the first number after those in use. */
export function freeName(taken: Iterable<string>, prefix: string): string {
    let next = 1;
    for (const name of taken) {
        if (name.startsWith(prefix) && /^\d{1,9}$/.test(name.slice(prefix.length))) {
            next = Math.max(next, Number(name.slice(prefix.length)) + 1);
        }
    }
    return prefix + next;
}

/** The names of the tests that are switched off, as task.json lists them. */
export function disabledTests(workspace: Workspace, task: string): string[] {
    const listed = load(workspace, task)?.disabledTests;
    return Array.isArray(listed) ? listed.filter(name => typeof name === 'string') : [];
}

/** Creates an empty test of the task, with the next free number. Returns its input and answer files. */
export function addTest(workspace: Workspace, task: string): { name: string; input: string; answer: string } {
    const directory = path.join(workspace.taskDirectory(task), 'tests');
    fs.mkdirSync(directory, { recursive: true });
    const name = freeName(testNames(workspace, task), '');
    const input = path.join(directory, name + workspace.settings.inputExtension);
    const answer = path.join(directory, name + workspace.settings.answerExtension);
    fs.writeFileSync(input, '');
    fs.writeFileSync(answer, '');
    fs.rmSync(path.join(directory, name + '.out'), { force: true });
    return { name, input, answer };
}

// ---- the archive ----

export type ArchiveMode = 'delete' | 'solution' | 'solutionAndTests';

function libraryTestTemplate(workspace: Workspace): string | null {
    return workspace.libraryTests === null || workspace.language.id !== 'rust' ? null
        : readOrNull(path.join(workspace.templates, 'library_test.rs'));
}

/**
 * Whether the project is set up for tasks to be archived as tests. A Rust one whose tester is a library
 * says how a task becomes a test with a template; in the others the task is kept in the directory of
 * the tests, and the tools of the project run every task there as a test.
 */
export function canArchiveWithTests(workspace: Workspace): boolean {
    return workspace.language.id !== 'rust' || workspace.processTester ? workspace.libraryTests !== null
        : libraryTestTemplate(workspace) !== null;
}

/** Where the sources of the tasks that are kept as tests are: the examples of the crate the tests are of. */
function keptSources(tests: string): string {
    return path.join(path.dirname(path.resolve(tests)), 'examples');
}

const FEATURE = 'feature\\s*=\\s*"[^"]*"';
const MODULE = '^([ \\t]*)((?:pub(?:\\s*\\([^)]*\\))?\\s+)?mod\\s+)([A-Za-z_][A-Za-z0-9_]*)\\s*;';

function attribute(condition: string): string {
    return `#\\s*\\[\\s*cfg\\s*\\(\\s*${condition}\\s*\\)\\s*\\]`;
}

/**
 * A Rust task as one source file that stands on its own outside its crate, to be kept as a test (an
 * example of the library, or what the library_test template is filled with): its main.rs with the modules it keeps in other files of its src directory put in place, and
 * with the conditions that only its own build knows settled. Those are `#[cfg(feature = "...")]`, which
 * holds here, `#[cfg(<part>)]`, which holds if the task has that part, and `#[cfg(not(...))]` of either.
 * A source that uses a feature or a part in another way is refused.
 */
export function standaloneSource(workspace: Workspace, name: string): string {
    const sources = path.join(workspace.taskDirectory(name), 'src');
    if (isFile(path.join(sources, 'tester.rs')) && !isFile(path.join(workspace.templates, 'tester.rs'))) {
        throw new Error('it has a tester.rs of its own, which the templates of the project no longer make; ' +
            'move what it sets up to parts of the task');
    }
    const known = parts(workspace);
    let source = lines(workspace.mainFile(name)).join('\n');
    const problems: string[] = [];
    source = source.replace(new RegExp(MODULE, 'gm'), (whole: string, indent: string, keyword: string, module: string) => {
        const file = path.join(sources, module + '.rs');
        if (!isFile(file)) {
            // a part the task does not have is still named, under a condition that is settled below
            if (!known.includes(module)) {
                problems.push(`the file of its module ${module} is not src/${module}.rs`);
            }
            return whole;
        }
        const content = lines(file).join('\n');
        const inner = new RegExp(MODULE, 'm').exec(content);
        if (inner !== null) {
            problems.push(`its module ${module} has a module in a file of its own, ${inner[3]}`);
        }
        return `${indent}${keyword}${module} {\n${content}\n}`;
    });
    if (problems.length > 0) {
        throw new Error(problems[0]);
    }
    const settle = (condition: string, holds: boolean) => {
        for (const [written, value] of [[condition, holds], [`not\\s*\\(\\s*${condition}\\s*\\)`, !holds]] as [string, boolean][]) {
            if (value) {
                // the attribute goes: alone on its line with the line, otherwise just itself
                source = source.replace(new RegExp(`^[ \\t]*${attribute(written)}[ \\t]*\\r?\\n`, 'gm'), '')
                    .replace(new RegExp(`${attribute(written)}[ \\t]*`, 'g'), '');
            } else {
                source = source.replace(new RegExp(attribute(written), 'g'), '#[cfg(any())]');
            }
        }
    };
    settle(FEATURE, true);
    for (const part of known) {
        settle(escapeRegExp(part), isFile(partFile(workspace, name, part)));
    }
    // what is left of them is written in a way that is not understood
    const word = new RegExp(`\\b(${['feature', ...known].map(escapeRegExp).join('|')})\\b`);
    const use = /\bcfg(?:_attr)?\s*!?\s*\(/g;
    for (let found = use.exec(source); found !== null; found = use.exec(source)) {
        let depth = 1;
        let end = found.index + found[0].length;
        while (end < source.length && depth > 0) {
            if (source[end] === '(') {
                depth++;
            } else if (source[end] === ')') {
                depth--;
            }
            end++;
        }
        const condition = source.slice(found.index, end);
        const odd = word.exec(condition.slice(found[0].length));
        if (odd !== null) {
            const line = source.slice(0, found.index).split('\n').length;
            throw new Error(`${odd[0]} is used in a condition that is not a plain #[cfg(...)] attribute: ` +
                condition.replace(/\s+/g, ' ').slice(0, 80) + ` (line ${line} of the task as one file)`);
        }
    }
    return source;
}

function timeLimit(description: Description | null): number {
    const value = Number(text(description, 'timeLimit', '2000'));
    return Number.isFinite(value) ? Math.trunc(value) : 2000;
}

/** The description of a task as it is archived: its task.json with the tests the task has now. */
function archivedDescription(workspace: Workspace, name: string, task: Description | null): Description {
    const directory = path.join(workspace.taskDirectory(name), 'tests');
    const tests = testNames(workspace, name).map(test => ({
        name: test,
        input: testText(workspace, path.join(directory, test + workspace.settings.inputExtension)) ?? '',
        output: testText(workspace, path.join(directory, test + workspace.settings.answerExtension)),
    }));
    return { ...(task ?? {}), tests };
}

/**
 * A file of a test as the text the archived description has of it, or null if there is no such file. The
 * description is text, and the file is deleted once the task is archived: one that is no UTF-8 text would
 * be archived as something else than it is, so it is an error that names it, and nothing is archived.
 */
function testText(workspace: Workspace, file: string): string | null {
    if (!isFile(file)) {
        return null;
    }
    try {
        // a byte order mark is kept, as it is by every other read here
        return new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(fs.readFileSync(file));
    } catch (error) {
        if (error instanceof TypeError) {
            throw new Error(`${shownPath(workspace, file)} is not UTF-8 text, and the archive keeps the tests as text: ` +
                'make it text, or delete the test');
        }
        throw error;
    }
}

/** Whether a name listed as a file of a task is just the name of a file, and so stays in its directory. */
function isPlainName(name: unknown): name is string {
    return typeof name === 'string' && name !== '' && name !== '.' && name !== '..' && !name.includes('/') && !name.includes('\\');
}

/**
 * Where a name of the `files` of an archived task is of: a plain name is a file of the directory of the
 * task, and `src/<plain name>`, for a Rust task, one of its sources. Anything else is not followed: null.
 */
function listedFile(workspace: Workspace, listed: unknown): { name: string; inSources: boolean } | null {
    if (isPlainName(listed)) {
        return { name: listed, inSources: false };
    }
    if (workspace.language.id === 'rust' && typeof listed === 'string' && listed.startsWith('src/') && isPlainName(listed.slice(4))) {
        return { name: listed.slice(4), inSources: true };
    }
    return null;
}

/** How long the name of a contest may be in the name of its folder, in UTF-16 units. */
const LONGEST_CONTEST = 120;

/**
 * The name of a contest as it is in the name of its folder in the archive. It is what the page of a judge
 * says, so anything may be in it: a character that cannot be in the name of a file, on Windows or
 * anywhere, and a control character become `_`, no more than [LONGEST_CONTEST] of it is taken, never half
 * of a character that is two units, and it does not end with a dot or a space, which Windows drops.
 */
export function contestFolderName(group: string): string {
    let contest = contestName(group).replace(/[:/\\*?"<>|\u0000-\u001f\u007f]/g, '_');
    if (contest.length > LONGEST_CONTEST) {
        const last = contest.charCodeAt(LONGEST_CONTEST - 1);
        contest = contest.slice(0, last >= 0xd800 && last <= 0xdbff ? LONGEST_CONTEST - 1 : LONGEST_CONTEST);
    }
    return contest.replace(/[ .]+$/, '');
}

/** Where the solution of a task is archived: `<archive>/<year>/<month>/<date> - <contest>/`. */
export function archiveFolder(workspace: Workspace, task: Description | null): string {
    const given = /^(\d{4})-(\d{2})-(\d{2})$/.exec(text(task, 'date')) ?? /^(\d{4})-(\d{2})-(\d{2})$/.exec(today())!;
    const folder = `${given[1]}.${given[2]}.${given[3]} - ${contestFolderName(text(task, 'group'))}`.replace(/[ .]+$/, '');
    return path.join(workspace.archive, given[1], given[2], folder);
}

/**
 * The directories a build makes, and the one of a checkout: they are that in the directory of a task
 * itself only. Deeper in it, a directory called so is the user's, and is kept as any other.
 */
const BUILT = new Set(['target', 'build', '.git']);

/**
 * Whether a path of a task, from its directory with forward slashes, is what a build or a run leaves, and
 * no part of the task: the directories of [BUILT] in the directory of the task, a `__pycache__` wherever
 * it is, which nobody makes but Python, and the outputs a run writes next to the tests, see [runOutputs].
 * Any other file ending `.out`, in the directory of the tests too, is a file of the user.
 */
function isLeftByRuns(relative: string, name: string, isDirectory: boolean, outputs: Set<string>): boolean {
    if (isDirectory) {
        return name === '__pycache__' || (relative === name && BUILT.has(name));
    }
    return outputs.has(relative);
}

/**
 * What a run of a task writes next to its tests, by the paths from its directory: `tests/<test>.out` for
 * every test it has. A `.out` there that is of no test was not written by a run: it is kept with the task.
 */
function runOutputs(workspace: Workspace, name: string): Set<string> {
    return new Set(testNames(workspace, name).map(test => `tests/${test}.out`));
}

/** The files of the stored tests of a task, by their paths from its directory: its inputs and its answers. */
function testFiles(workspace: Workspace, name: string): Set<string> {
    return new Set(testNames(workspace, name).flatMap(test =>
        [workspace.settings.inputExtension, workspace.settings.answerExtension].map(extension => `tests/${test}${extension}`)));
}

/**
 * The files under a directory, each as its path from it with forward slashes, in the order of their names.
 * What `skip` says of a file leaves it out, and of a directory all that is in it. A link is followed to a
 * file, and not to a directory.
 */
function tree(directory: string, skip: (relative: string, name: string, isDirectory: boolean) => boolean): string[] {
    const result: string[] = [];
    const walk = (current: string, prefix: string) => {
        const entries = fs.readdirSync(current, { withFileTypes: true }).sort((a, b) => a.name < b.name ? -1 : a.name > b.name ? 1 : 0);
        for (const entry of entries) {
            const relative = prefix + entry.name;
            if (entry.isDirectory()) {
                if (!skip(relative, entry.name, true)) {
                    walk(path.join(current, entry.name), relative + '/');
                }
            } else if ((entry.isFile() || (entry.isSymbolicLink() && isFile(path.join(current, entry.name)))) &&
                !skip(relative, entry.name, false)) {
                result.push(relative);
            }
        }
    };
    walk(directory, '');
    return result;
}

/** A text less what an editor or a checkout changes of it: the `\r` of its line ends, and the blank lines at its end. */
function settled(value: string): string {
    return value.replace(/\r/g, '').replace(/\n+$/, '');
}

/** Whether the file is what the template gives, see [settled]. One that is not there, or has no template, is not. */
function isAsTemplate(file: string, template: string | null): boolean {
    const mine = readOrNull(file);
    return mine !== null && template !== null && settled(mine) === settled(template);
}

/** The solution of a task as a path from its directory, with forward slashes. */
function mainPath(workspace: Workspace): string {
    return (workspace.language.id === 'rust' ? 'src/main' : 'main') + workspace.sourceExtension;
}

/**
 * What of a task goes to the archive next to its solution and its description: every other file of its
 * directory, wherever in it, as its path from there with forward slashes. In the folder of the contest
 * they are under the directory `<task>/`, by those paths.
 *
 * Not among them: `task.json` and the solution, which are `<task>.json` and `<task>.<ext>` of the folder;
 * the inputs and the answers of its stored tests, which are in the description, while whatever else its
 * directory `tests` has, a file the tests read or a directory, is a file as any other; what a build or a
 * run leaves, see [isLeftByRuns]; and for Rust what a new task is given anyway, while it is still what the
 * templates give for this task now, see [settled]: its `Cargo.toml` and `build.rs`, and the
 * `src/tester.rs` of a project whose tester is a library.
 */
function archivedTree(workspace: Workspace, name: string, description: Description | null): string[] {
    const rust = workspace.language.id === 'rust';
    const directory = workspace.taskDirectory(name);
    const main = mainPath(workspace);
    const template = (file: string) => readOrNull(path.join(workspace.templates, file));
    const tests = testFiles(workspace, name);
    const outputs = runOutputs(workspace, name);
    return tree(directory, (relative, file, isDirectory) => {
        if (isLeftByRuns(relative, file, isDirectory, outputs)) {
            return true;
        }
        if (isDirectory) {
            return false;
        }
        if (relative === 'task.json' || relative === main || tests.has(relative)) {
            return true;
        }
        if (rust && relative === 'Cargo.toml') {
            return isAsTemplate(path.join(directory, relative), template('Cargo.toml')?.split('$TASK').join(name) ?? null);
        }
        if (rust && relative === 'build.rs') {
            return isAsTemplate(path.join(directory, relative), template('build.rs'));
        }
        if (rust && !workspace.processTester && relative === 'src/tester.rs') {
            return isAsTemplate(path.join(directory, relative), testerSource(workspace, name, description));
        }
        return false;
    });
}

/**
 * A file of a task is not archived under a name with a `:` in it, in any of the directories it is in:
 * on Windows that is a drive, or no name at all, so the archive could not be read back there, and Restore
 * Task refuses such a path wherever it runs. It is said while the task is still there, with the file named.
 */
function checkArchivable(files: string[]): void {
    const refused = files.find(file => file.includes(':'));
    if (refused !== undefined) {
        throw new Error(`the task has the file ${refused}, and a name with a ':' in it cannot be archived: rename it`);
    }
}

/** What of a C++ or a Python task is kept when it is kept as a test: all of it, less what a build or a run leaves. */
function keptTree(workspace: Workspace, name: string): string[] {
    const outputs = runOutputs(workspace, name);
    return tree(workspace.taskDirectory(name), (relative, file, isDirectory) => isLeftByRuns(relative, file, isDirectory, outputs));
}

/** Copies a file of one tree to its place in another, with the directories it is in. */
function copyInto(from: string, to: string, relative: string): void {
    const target = path.join(to, ...relative.split('/'));
    fs.mkdirSync(path.dirname(target), { recursive: true });
    fs.copyFileSync(path.join(from, ...relative.split('/')), target);
}

/**
 * The one name of the folder of a contest that may be of another task: an archive made before tasks had
 * directories there kept a file `x.<ext>` of a task P flat, as `P_x.<ext>`. A task called `P_x` is not
 * archived over it.
 */
function checkNames(workspace: Workspace, name: string, folder: string): void {
    const extension = workspace.sourceExtension;
    if (isDirectory(folder) && isFile(path.join(folder, name + extension)) && !isFile(path.join(folder, name + '.json'))) {
        // the shortest of them, as the plugin names it
        const owner = fs.readdirSync(folder).filter(file => file.endsWith('.json') && file.length > 5 &&
            name.startsWith(file.slice(0, -5) + '_') && isFile(path.join(folder, file)))
            .sort((a, b) => a.length - b.length || (a < b ? -1 : a > b ? 1 : 0))[0];
        if (owner !== undefined) {
            throw new Error(`the archive ${shownPath(workspace, folder)} has ${name}${extension} as a file of the task ${owner.slice(0, -5)}: rename this task`);
        }
    }
}

/**
 * What an earlier archive of the task has in the folder, by the names there, for the new one to be all
 * there is of it: its solution and its description, its directory `<task>/`, and the flat files an archive
 * made before tasks had directories wrote for it. Those are the `files` of the description that is there,
 * each as `<task>_<name>`, and `<task>_<m>.<ext>` for every module the solution that is there declares and
 * for every part the project has. A flat file that is another task of the folder, one with a description
 * of its own that the old `files` do not name, is none of them.
 */
function earlierArchive(workspace: Workspace, name: string, folder: string): string[] {
    const extension = workspace.sourceExtension;
    const result: string[] = [];
    if (isDirectory(path.join(folder, name))) {
        result.push(name);
    }
    const solution = readOrNull(path.join(folder, name + extension));
    const described = readOrNull(path.join(folder, name + '.json'));
    if (solution !== null || described !== null) {
        const files = new Set<string>();
        try {
            const earlier = JSON.parse(described ?? 'null');
            for (const listed of Array.isArray(earlier?.files) ? earlier.files : []) {
                const file = listedFile(workspace, listed);
                if (file !== null) {
                    files.add(`${name}_${file.name}`);
                }
            }
        } catch {
            // a description that cannot be read lists nothing
        }
        const sources = [...(workspace.language.id === 'rust' ? declaredModules(solution ?? '') : []), ...parts(workspace)]
            .map(module => `${name}_${module}`).filter(module => !isFile(path.join(folder, module + '.json')))
            .map(module => module + extension);
        for (const file of new Set([...files, ...sources])) {
            if (isFile(path.join(folder, file))) {
                result.push(file);
            }
        }
    }
    for (const file of [name + extension, name + '.json']) {
        if (fs.existsSync(path.join(folder, file)) && !result.includes(file)) {
            result.push(file);
        }
    }
    return result;
}

/**
 * Writes the archive of a task to the folder of its contest, in place of an earlier one of it, see
 * [earlierArchive], so that the folder has one of the two whole, whatever fails: a disk that fills up
 * while the new one is copied must not have cost the one that was there.
 *
 * The new one is written next to where it goes first, as `.<name>.new` for each of its three names, the
 * solution, the description and the directory of the files: no task is called so. Only when all of it
 * is there is the earlier one moved aside, to the directory `.<task>.old`, the new one moved in, and the
 * earlier one deleted. If a move fails, what was moved is moved back, and the folder is as it was. A
 * replacement that was stopped between the two moves is undone by the next archive of the task, before it
 * writes anything.
 *
 * @param write writes the new archive: it is given where each of the three goes for now
 */
function replaceArchive(workspace: Workspace, name: string, folder: string,
                        write: (staged: { solution: string; description: string; files: string }) => void): void {
    const names = { solution: name + workspace.sourceExtension, description: name + '.json', files: name };
    const staged = (one: string) => path.join(folder, `.${one}.new`);
    const aside = path.join(folder, `.${name}.old`);
    const clear = () => {
        for (const one of Object.values(names)) {
            fs.rmSync(staged(one), { recursive: true, force: true });
        }
    };
    /** For what is done once there is an error to tell of already: what cannot be done is left. */
    const attempt = (action: () => void) => {
        try {
            action();
        } catch {
            // see above
        }
    };
    fs.mkdirSync(folder, { recursive: true });
    // A replacement that was stopped (the editor was killed) after the earlier archive was moved aside and
    // before the new one was in place left the only copy of the earlier one in `.<task>.old`: what the
    // folder does not have is moved back from there before anything is deleted. If that fails, so does the
    // archive, and the copy stays where it is.
    if (fs.lstatSync(aside, { throwIfNoEntry: false })?.isDirectory()) {
        for (const one of fs.readdirSync(aside).sort()) {
            if (fs.lstatSync(path.join(folder, one), { throwIfNoEntry: false }) === undefined) {
                fs.renameSync(path.join(aside, one), path.join(folder, one));
            }
        }
    }
    // what is left of an archive that was stopped half way: the folder has its archive in place now
    clear();
    fs.rmSync(aside, { recursive: true, force: true });
    try {
        write({ solution: staged(names.solution), description: staged(names.description), files: staged(names.files) });
    } catch (error) {
        attempt(clear);
        throw error;
    }
    const earlier = earlierArchive(workspace, name, folder);
    const movedAside: string[] = [];
    const movedIn: string[] = [];
    try {
        if (earlier.length > 0) {
            fs.mkdirSync(aside);
        }
        for (const one of earlier) {
            fs.renameSync(path.join(folder, one), path.join(aside, one));
            movedAside.push(one);
        }
        for (const one of Object.values(names)) {
            // a task with no other files has no directory in the archive
            if (fs.existsSync(staged(one))) {
                fs.renameSync(staged(one), path.join(folder, one));
                movedIn.push(one);
            }
        }
    } catch (error) {
        for (const one of movedIn.reverse()) {
            attempt(() => fs.rmSync(path.join(folder, one), { recursive: true, force: true }));
        }
        for (const one of movedAside.reverse()) {
            attempt(() => fs.renameSync(path.join(aside, one), path.join(folder, one)));
        }
        // only if it is empty: what could not be moved back stays where it can be found
        attempt(() => fs.rmdirSync(aside));
        attempt(clear);
        throw error;
    }
    // the new archive is in place: an earlier one that cannot be deleted is taken away by the next archive
    attempt(() => fs.rmSync(aside, { recursive: true, force: true }));
}

/**
 * What an archive makes where tasks are kept as tests, so that an archive that does not get through can
 * take it away again: the directories it made, with what is in them, and the files it wrote elsewhere.
 */
class Made {
    private readonly paths: string[] = [];

    /** Makes the directory, with the ones above it that are not there. */
    directory(directory: string): void {
        const first = fs.mkdirSync(directory, { recursive: true });
        if (first !== undefined) {
            this.paths.push(first);
        }
    }

    /** To be called before a file is written: one that is not there yet is a file of this archive. */
    file(file: string): string {
        if (!fs.existsSync(file)) {
            this.paths.push(file);
        }
        return file;
    }

    /** Takes all of it away again, the last first. What cannot be removed is left: there is an error to tell of already. */
    remove(): void {
        for (const made of this.paths.reverse()) {
            try {
                fs.rmSync(made, { recursive: true, force: true });
            } catch {
                // see above
            }
        }
        this.paths.length = 0;
    }
}

/**
 * Removes a task. Unless it is just deleted, it is kept in the archive, in the folder of its contest: its
 * solution as `<task>.<ext>`, its description with its tests as `<task>.json`, and every other file it
 * has under the directory `<task>/`, where it was in the directory of the task, see [archivedTree]. All
 * of them are copied as they are, byte for byte. An earlier archive of the task that is there is replaced,
 * once the new one is written whole, see [replaceArchive]. With tests, the task also becomes a test: a C++ or Python one by being kept as it
 * is in the directory of the tests, a Rust one as an example of the crate that directory is in, with its
 * description, its tests and its files that are no sources in the directory (through the library_test
 * template instead, in a project whose tester is a library).
 *
 * Everything is checked before anything is written; then the archive is written, then what is kept as a
 * test, then the task leaves the cargo workspace, and its directory is deleted last. A directory that
 * cannot be deleted does not undo the archive: that is returned, as a problem to tell of. Of a task that
 * was only to be deleted it is an error, and the task is a member of the workspace again by then, if its
 * own manifest is still there.
 *
 * If it fails once something was written where the task is kept as a test, the task is put back as it
 * was before the error is told: what this archive made there is removed, tests that were moved are moved
 * back, and the cargo workspace has its member again. What was written to the folder of the archive
 * stays. The task can be archived again then.
 */
export function archive(workspace: Workspace, name: string, mode: ArchiveMode): string[] {
    const rust = workspace.language.id === 'rust';
    const directory = workspace.taskDirectory(name);
    // what is moved, not copied, to where the task is kept as a test: after the task has left the workspace
    let move: { from: string; to: string } | null = null;
    // what is written where the task is kept as a test: after the archive is
    let keep: (() => void) | null = null;
    const made = new Made();
    if (mode !== 'delete') {
        // as it is, whatever it is written in
        const main = fs.readFileSync(workspace.mainFile(name));
        const task = load(workspace, name);
        const folder = archiveFolder(workspace, task);
        const extension = workspace.sourceExtension;
        // the parts that are programs, which are examples of the library next to a task that is kept as one
        const programs = workspace.processTester
            ? parts(workspace).map(part => partFile(workspace, name, part)).filter(file => isFile(file)) : [];
        checkNames(workspace, name, folder);
        const written = archivedTree(workspace, name, task);
        checkArchivable(written);
        // the test is made first: a task that cannot become one is left as it is
        let kept: { directory: string; files: string[] } | null = null;
        let test: string | null = null;
        // where the tester runs programs, a Rust task is kept as an example of the library, a program
        // that is built with it, next to its description and its tests
        let example: string | null = null;
        if (mode === 'solutionAndTests') {
            const tests = workspace.libraryTests;
            if (workspace.processTester) {
                if (tests === null) {
                    throw new Error('The project does not say where tasks are kept as tests: enableUnitTests and ' +
                        'testDirectory of chelper.properties');
                }
                // every name that is written there, the parts that are programs too
                if (fs.existsSync(path.join(tests, name)) || fs.existsSync(path.join(keptSources(tests), name + '.rs')) ||
                    programs.some(file => fs.existsSync(path.join(keptSources(tests), path.basename(file))))) {
                    throw new Error(`it cannot be archived with tests: there is a test called ${name} already. ` +
                        'Archive it without them');
                }
                try {
                    example = standaloneSource(workspace, name);
                } catch (error) {
                    throw new Error(`it cannot be archived with tests: ${(error as Error).message}. Archive it without them`);
                }
            } else if (rust) {
                const template = libraryTestTemplate(workspace);
                if (template === null || tests === null) {
                    throw new Error('The project does not say how a task becomes a test: it needs the library_test.rs ' +
                        'template, and enableUnitTests with a testDirectory in chelper.properties');
                }
                if (fs.existsSync(path.join(tests, name + '.rs')) || fs.existsSync(path.join(tests, name))) {
                    throw new Error(`it cannot be archived with tests: there is a test called ${name} already. ` +
                        'Archive it without them');
                }
                try {
                    // the source of the task goes in last: whatever it contains is not a placeholder
                    test = template.split('$TASK').join(name).split('$TIME_LIMIT').join(String(timeLimit(task)))
                        .split('$MAIN').join(standaloneSource(workspace, name));
                } catch (error) {
                    throw new Error(`it cannot be archived with tests: ${(error as Error).message}. Archive it without them`);
                }
            } else {
                if (tests === null) {
                    throw new Error('The project does not say where tasks are kept as tests: enableUnitTests and ' +
                        'testDirectory of chelper.properties');
                }
                if (fs.existsSync(path.join(tests, name))) {
                    throw new Error(`it cannot be archived with tests: there is a test called ${name} already. ` +
                        'Archive it without them');
                }
                kept = { directory: path.join(tests, name), files: keptTree(workspace, name) };
            }
        }
        const description = archivedDescription(workspace, name, task);
        // of an archive made before tasks had directories there
        delete description.files;
        // the archive: every file as it is, and only then does what an earlier one of this task left go
        replaceArchive(workspace, name, folder, staged => {
            fs.writeFileSync(staged.solution, main);
            fs.writeFileSync(staged.description, JSON.stringify(description, null, 2) + '\n');
            for (const file of written) {
                copyInto(directory, staged.files, file);
            }
        });
        // what is kept as a test is written or copied; what is moved there is moved further down
        keep = () => {
            if (example !== null) {
                const tests = workspace.libraryTests!;
                const sources = keptSources(tests);
                made.directory(sources);
                made.directory(path.join(tests, name, 'tests'));
                fs.writeFileSync(made.file(path.join(sources, name + '.rs')), example + '\n');
                for (const file of programs) {
                    fs.copyFileSync(file, made.file(path.join(sources, path.basename(file))), fs.constants.COPYFILE_EXCL);
                }
                fs.writeFileSync(path.join(tests, name, 'task.json'), JSON.stringify(description, null, 2) + '\n');
                // the tester runs the command of an external interactor there: the files of the task that are
                // no sources of its crate, and not what it is built by, go with it, where they were
                for (const file of written) {
                    if (!file.startsWith('src/') && file !== 'Cargo.toml' && file !== 'build.rs') {
                        copyInto(directory, path.join(tests, name), file);
                    }
                }
                // and its tests as the files they are: the rest of the directory of the tests is among the above
                for (const file of testFiles(workspace, name)) {
                    if (isFile(path.join(directory, ...file.split('/')))) {
                        copyInto(directory, path.join(tests, name), file);
                    }
                }
            }
            if (test !== null) {
                const tests = workspace.libraryTests!;
                made.directory(tests);
                fs.writeFileSync(made.file(path.join(tests, name + '.rs')), test);
                move = { from: path.join(directory, 'tests'), to: path.join(tests, name) };
            }
            if (kept !== null) {
                // the task as it is: its sources, its description, its tests and whatever else it has
                made.directory(path.join(kept.directory, 'tests'));
                for (const file of kept.files) {
                    copyInto(directory, kept.directory, file);
                }
            }
        };
    }
    const manifest = path.join(workspace.root, 'Cargo.toml');
    // the manifest as it was, once it is about to be written
    let listing: string | null = null;
    try {
        keep?.();
        if (rust) {
            // before the directory goes, so that one that cannot be deleted does not leave a member without its
            // files; the line of the member is found the way a new task looks for it
            const before = fs.readFileSync(manifest, 'utf8');
            const left = lines(manifest).filter(line => !line.includes(`"${workspace.member(name)}"`));
            listing = before;
            writeLines(manifest, left);
        }
        const moving = move as { from: string; to: string } | null;
        if (moving !== null) {
            fs.renameSync(moving.from, moving.to);
        }
    } catch (error) {
        // the task is put back as it was; what cannot be put back is left, the error to tell of is this one
        const moving = move as { from: string; to: string } | null;
        try {
            if (moving !== null && !fs.existsSync(moving.from) && fs.existsSync(moving.to)) {
                fs.renameSync(moving.to, moving.from);
            }
        } catch {
            // see above
        }
        made.remove();
        if (listing !== null) {
            try {
                fs.writeFileSync(manifest, listing);
            } catch {
                // see above
            }
        }
        throw error;
    }
    try {
        // On Windows a file that something has open for a moment, an editor that is closing or a scanner
        // of what was just written, cannot be deleted: it is tried again for a few seconds
        fs.rmSync(directory, { recursive: true, force: true, maxRetries: 8, retryDelay: 100 });
    } catch (error) {
        if (mode === 'delete') {
            // nothing of the task was kept: that it is still there is what went wrong, and it is a member
            // of the workspace as it was. Not one whose manifest went before the rest could not: a member
            // with none is in the way of every build of the workspace
            if (listing !== null && isFile(path.join(directory, 'Cargo.toml'))) {
                try {
                    fs.writeFileSync(manifest, listing);
                } catch {
                    // the error to tell of is the one of the directory
                }
            }
            throw error;
        }
        return [`the task was archived, but its directory could not be deleted: ${(error as Error).message}; ` +
            `delete ${shownPath(workspace, directory)} yourself`];
    }
    return [];
}

/**
 * The other source files a task may have been archived with: for Rust the modules its source keeps in
 * files of their own, and the parts where those are programs; for the rest the parts the project has
 * templates for.
 */
function modules(workspace: Workspace, source: string): string[] {
    if (workspace.language.id !== 'rust') {
        return parts(workspace);
    }
    return [...new Set([...declaredModules(source), ...(workspace.processTester ? parts(workspace) : [])])];
}

/** The modules a Rust source keeps in files of their own. */
function declaredModules(source: string): string[] {
    return [...source.matchAll(new RegExp(MODULE, 'gm'))].map(found => found[3]);
}

export interface Restored {
    task: string;
    /** Whether its description and tests were in the archive. */
    described: boolean;
    /** What whoever restored it is to be told of the task: it is there all the same. */
    notices: string[];
}

/**
 * Brings an archived task back: it is made again from the archived solution, `<task>.<ext>`, with the
 * description and the tests of `<task>.json`, and with the files that are archived under the directory
 * `<task>/` next to them, each where it was in the directory of the task, those of its directory `tests`
 * that are no tests among them. A `Cargo.toml`, a `build.rs` and a `src/tester.rs` that are archived
 * there are the ones the task gets, in place of what the templates give; nothing else that is made here
 * is written over by a file of that directory.
 *
 * Where there is no such directory the archive is taken for one made before tasks had directories there:
 * the files of the task are next to the solution as `<task>_<file>`, the modules of a Rust solution and
 * the parts found by their names, the rest named in the `files` of the description, to be copied to the
 * directory of the task or, the ones listed as `src/<name>` of a Rust task, to its sources. A task with
 * nothing but its solution has no directory either: a file next to it that has a description of its own,
 * `<task>_<m>.json`, is another task of the folder and no module or part of this one, and a solution that
 * has a description is restored as a task whatever it is called.
 *
 * An archive without a description gives a task with no tests, of the contest and the date the folder is
 * named after. The archive is left as it is. A task that runs a program of its own as its interactor is
 * restored as any other, and said to be one: the command came with the archive.
 */
export function restore(workspace: Workspace, file: string): Restored {
    const fileName = path.basename(file);
    const extension = workspace.sourceExtension;
    const rust = workspace.language.id === 'rust';
    if (!fileName.endsWith(extension) || !isFile(file)) {
        throw new Error('it is not an archived solution');
    }
    const name = fileName.slice(0, -extension.length);
    if (!/^[a-z][a-z0-9_]*$/.test(name)) {
        throw new Error('its name cannot be the name of a task');
    }
    const folder = path.dirname(path.resolve(file));
    // the files of the task where they were, or null for an archive that has them next to the solution
    const archived = isDirectory(path.join(folder, name)) ? path.join(folder, name) : null;
    // of an archive that has the files next to the solution: what the solution says its modules are
    const main = archived === null ? lines(file) : [];
    if (archived === null && !isFile(path.join(folder, name + '.json'))) {
        // a module of a task is not a task; one with a description of its own is no module
        for (const other of fs.readdirSync(folder)) {
            if (!other.endsWith(extension) || !isFile(path.join(folder, other))) {
                continue;
            }
            const owner = other.slice(0, -extension.length);
            if (owner !== name && name.startsWith(owner + '_') &&
                modules(workspace, fs.readFileSync(path.join(folder, other), 'utf8')).includes(name.slice(owner.length + 1))) {
                throw new Error(`it is the ${name.slice(owner.length + 1)} of the task ${owner}: restore ${owner}${extension}`);
            }
        }
    }
    const manifestFile = path.join(workspace.root, 'Cargo.toml');
    const manifest = rust ? lines(manifestFile) : [];
    const directory = workspace.taskDirectory(name);
    if (isLeftover(workspace, name)) {
        throw leftover(workspace, name);
    }
    if (fs.existsSync(directory) || manifest.some(line => line.includes(`"${workspace.member(name)}"`))) {
        throw new Error(`there is a task ${name} already`);
    }
    if (workspace.language.id === 'cpp' && isTakenTarget(name)) {
        throw new Error(`a task cannot be called ${name} in this project: rename the file`);
    }
    if (rust && workspacePackages(workspace, manifest).has(name)) {
        throw new Error(`a task cannot be called ${name} in this project: it is the name of a package of the workspace`);
    }
    const named = partNamed(workspace, name);
    if (named !== null) {
        throw new Error(`a task cannot be called ${name} in this project: it is the name of the ${named.part} of a task ${named.task}; ` +
            'rename the file');
    }
    // the files of the directory of the archived task, each by the names of the directories it is in and its own
    const files = archived === null ? [] : tree(archived, () => false).map(relative => {
        const names = relative.split('/');
        // one rule wherever it runs, and the one of the plugin: a `:` is a drive on Windows, see [checkArchivable]
        if (names.some(one => one === '' || one === '.' || one === '..' || one.includes(':'))) {
            throw new Error(`the archive has ${relative} as a file of the task, which is no place in a task`);
        }
        return { relative, target: path.join(directory, ...names) };
    });
    const has = (relative: string) => files.some(one => one.relative === relative);
    const templates = workspace.templates;
    const required = (template: string): string => {
        const found = readOrNull(path.join(templates, template));
        if (found === null) {
            throw new Error(`${workspace.settings.templatesDirectory}/${template} not found`);
        }
        return found;
    };
    let cargo: string | null = null;
    let build: string | null = null;
    if (rust) {
        const members = manifest.indexOf('members = [');
        if (members === -1) {
            throw new Error("No 'members = [' line in Cargo.toml");
        }
        manifest.splice(members + 1, 0, `    "${workspace.member(name)}",`);
        // the ones that were archived are the ones of the task
        cargo = has('Cargo.toml') ? null : required('Cargo.toml').split('$TASK').join(name);
        build = has('build.rs') ? null : required('build.rs');
    }
    let stored: Description | null = null;
    const json = readOrNull(path.join(folder, name + '.json'));
    if (json !== null) {
        try {
            stored = JSON.parse(json);
        } catch {
            stored = null;
        }
        if (typeof stored !== 'object' || stored === null || Array.isArray(stored)) {
            throw new Error(`its description, ${name}.json, cannot be read`);
        }
    }
    let description: Description;
    if (stored !== null) {
        description = stored;
    } else {
        const made: Description = { name };
        const dated = /^(\d{4})\.(\d{2})\.(\d{2}) - (.*)$/.exec(path.basename(folder));
        if (dated !== null) {
            made.group = dated[4];
            made.date = `${dated[1]}-${dated[2]}-${dated[3]}`;
        }
        description = normalize(made);
    }
    try {
        fs.mkdirSync(workspace.sourceDirectory(name), { recursive: true });
        fs.mkdirSync(path.join(directory, 'tests'), { recursive: true });
        // the tests become files again; task.json keeps them the way a new task has them
        const tests: Description[] = [];
        const names = new Set<string>();
        // what the test that had a name in the archive is called now: the first one of that name
        const called = new Map<string, string>();
        let renamed = false;
        for (const test of Array.isArray(description.tests) ? description.tests : []) {
            if (typeof test !== 'object' || test === null || Array.isArray(test)) {
                continue;
            }
            const archivedName = text(test, 'name');
            let testName = archivedName;
            if (!/^[A-Za-z0-9_]+$/.test(testName) || names.has(testName)) {
                testName = freeName(names, '');
                // a test the archive does not name has not had another name
                renamed = renamed || archivedName !== '';
            }
            names.add(testName);
            if (!called.has(archivedName || testName)) {
                called.set(archivedName || testName, testName);
            }
            fs.writeFileSync(path.join(directory, 'tests', testName + workspace.settings.inputExtension), text(test, 'input'));
            if (typeof (test as Description).output === 'string') {
                fs.writeFileSync(path.join(directory, 'tests', testName + workspace.settings.answerExtension),
                    (test as Description).output as string);
            }
            tests.push({ input: text(test, 'input'), output: text(test, 'output') });
        }
        description.tests = tests;
        if (renamed && Array.isArray(description.disabledTests)) {
            // the tests that are switched off are named: one that was renamed is switched off under its new
            // name, and a name of no test of the archive must not switch off the test that is called so now
            description.disabledTests = [...new Set(description.disabledTests
                .filter((one): one is string => typeof one === 'string' && called.has(one)).map(one => called.get(one)!))];
        }
        const listed = archived === null && Array.isArray(description.files) ? description.files : [];
        delete description.files;
        if (build !== null) {
            fs.writeFileSync(path.join(directory, 'build.rs'), build);
        }
        if (cargo !== null) {
            fs.writeFileSync(path.join(directory, 'Cargo.toml'), cargo);
        }
        // as it is, whatever it is written in and however its lines end, in an archive of either kind
        fs.copyFileSync(file, workspace.mainFile(name));
        if (archived === null) {
            const declared = rust ? declaredModules(main.join('\n')) : [];
            for (const module of modules(workspace, main.join('\n'))) {
                const flat = path.join(folder, `${name}_${module}${extension}`);
                // one with a description of its own is a task of the folder, called as a module of this one would be
                if (isFile(flat) && !isFile(path.join(folder, `${name}_${module}.json`))) {
                    // a module of the solution is a file next to it; a part that is a program has a place of its own
                    const restored = workspace.processTester && !declared.includes(module) ? partFile(workspace, name, module)
                        : path.join(workspace.sourceDirectory(name), module + extension);
                    fs.mkdirSync(path.dirname(restored), { recursive: true });
                    writeLines(restored, lines(flat));
                }
            }
        }
        const tester = rust && !has('src/tester.rs') ? testerSource(workspace, name, description) : null;
        if (tester !== null) {
            fs.writeFileSync(path.join(directory, 'src', 'tester.rs'), tester);
        }
        save(workspace, name, description);
        for (const one of listed) {
            // a name that is not just a name is not followed out of the task; nothing is written over
            const found = listedFile(workspace, one);
            if (found === null) {
                continue;
            }
            const flat = path.join(folder, `${name}_${found.name}`);
            const restored = path.join(found.inSources ? workspace.sourceDirectory(name) : directory, found.name);
            if (isFile(flat) && !fs.existsSync(restored)) {
                fs.copyFileSync(flat, restored);
            }
        }
        for (const one of files) {
            // what was made above is the task's: its solution, its description and its tests
            if (!fs.existsSync(one.target)) {
                fs.mkdirSync(path.dirname(one.target), { recursive: true });
                fs.copyFileSync(path.join(archived!, ...one.relative.split('/')), one.target);
            }
        }
        if (rust) {
            writeLines(manifestFile, manifest);
        }
    } catch (error) {
        fs.rmSync(directory, { recursive: true, force: true });
        throw error;
    }
    // what came with the archive and is run, or handed to what is run, when the task is
    const notices: string[] = [];
    const command = text(description, 'externalInteractor').trim();
    if (command !== '') {
        notices.push(`the task runs a program of its own as its interactor: ${command}`);
    }
    const given = text(description, 'cargoArguments').trim();
    if (given !== '') {
        notices.push(`the task has arguments for cargo of its own: ${given}`);
    }
    return { task: name, described: stored !== null, notices };
}
