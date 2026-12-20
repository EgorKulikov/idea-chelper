import * as cp from 'child_process';
import * as fs from 'fs';
import * as path from 'path';
import { Workspace } from './workspace';
import { Description, disabledTests, load, site as siteOf, testNames } from './tasks';

/**
 * The commands a project is run by. Building and testing are the business of the project: a cargo
 * workspace, the cmake script of a C++ project, the tool of a Python one. This says how each is started.
 */

/** Splits arguments the way a shell does: quotes keep one with spaces together. */
export function splitArguments(value: string): string[] {
    const result: string[] = [];
    let current = '';
    let quote = '';
    let started = false;
    for (const c of value) {
        if (quote !== '') {
            if (c === quote) {
                quote = '';
            } else {
                current += c;
            }
        } else if (c === '"' || c === "'") {
            quote = c;
            started = true;
        } else if (/\s/.test(c)) {
            if (started || current !== '') {
                result.push(current);
            }
            current = '';
            started = false;
        } else {
            current += c;
        }
    }
    if (started || current !== '') {
        result.push(current);
    }
    return result;
}

/** The command that runs Python for a Python project: what the settings say, or the name it has here. */
export function pythonCommand(workspace: Workspace, platform: string = process.platform): string[] {
    const given = splitArguments(workspace.settings.arguments);
    return given.length > 0 ? given : [defaultPython(platform)];
}

/** What Python is called where nothing says otherwise: `python3`, and `python` on Windows. */
export function defaultPython(platform: string = process.platform): string {
    return platform === 'win32' ? 'python' : 'python3';
}

function isRelease(description: Description | null): boolean {
    return description?.release === true || description?.release === 'true';
}

/**
 * The arguments for cargo of a Rust task, the ones of the project and then its own. Which build it is is
 * the switch's to say: `--release` among them is dropped, and a `--profile` there is the build whatever
 * the switch says.
 */
function cargoArguments(workspace: Workspace, description: Description | null): { extra: string[]; profile: boolean } {
    const own = typeof description?.cargoArguments === 'string' ? description.cargoArguments : '';
    const extra = splitArguments(workspace.settings.arguments + ' ' + own).filter(argument => argument !== '--release' && argument !== '-r');
    return { extra, profile: extra.some(argument => argument === '--profile' || argument.startsWith('--profile=')) };
}

function cmake(workspace: Workspace, task: string, action: string, release: boolean): string[] {
    const command = ['cmake', `-DTASK=${task}`, `-DACTION=${action}`, `-DCONFIG=${release ? 'Release' : 'Debug'}`];
    if (workspace.settings.arguments.trim() !== '') {
        command.push('-DCONFIGURE=' + workspace.settings.arguments);
    }
    return [...command, '-P', 'tools/chelper.cmake'];
}

/**
 * What runs a task on its tests, in the directory of the project. Which build it is the task says, with
 * "release" in its task.json; debugging takes the debug build whatever it says.
 */
export function runCommand(workspace: Workspace, task: string, description: Description | null,
                           mayBeRelease = true, platform: string = process.platform): string[] {
    const release = mayBeRelease && isRelease(description);
    switch (workspace.language.id) {
        case 'cpp':
            return cmake(workspace, task, 'run', release);
        case 'python':
            return [...pythonCommand(workspace, platform), 'tools/chelper.py', 'run', task];
        default: {
            const { extra, profile } = cargoArguments(workspace, description);
            if (workspace.processTester) {
                // the tester is run, and builds the task itself, with the arguments for cargo after a -- of their own
                return ['cargo', 'run', '--quiet', '--package', 'tester', '--', 'run', task, ...(release && !profile ? ['--release'] : []),
                    ...(extra.length === 0 ? [] : ['--', ...extra])];
            }
            return ['cargo', 'run', ...(release && !profile ? ['--release'] : []), ...extra, '--package', task, '--bin', task];
        }
    }
}

/**
 * What writes the submission of a task, and checks it where it can: to the submission file of the project,
 * which every task of it writes, and to the file CHELPER_SUBMISSION of the environment names, if it names
 * one, see [submissionPlace]: the tool of a C++ or a Python project does that, and the build script of a
 * Rust task.
 */
export function submissionCommand(workspace: Workspace, task: string, description: Description | null,
                                  platform: string = process.platform): string[] {
    switch (workspace.language.id) {
        case 'cpp':
            return cmake(workspace, task, 'submission', isRelease(description));
        case 'python':
            return [...pythonCommand(workspace, platform), 'tools/chelper.py', 'submission', task];
        default:
            return ['cargo', 'build', '--package', task];
    }
}

/** What runs the tasks that are kept as tests of the library. */
export function testsCommand(workspace: Workspace, platform: string = process.platform): string[] {
    switch (workspace.language.id) {
        case 'cpp':
            return cmake(workspace, '', 'tests', true).filter(argument => argument !== '-DTASK=');
        case 'python':
            return [...pythonCommand(workspace, platform), 'tools/chelper.py', 'tests'];
        default:
            return ['cargo', 'test', ...splitArguments(workspace.settings.arguments)];
    }
}

export interface RunOptions {
    /** The names of the stored tests to run; all of them without it. */
    tests?: string[];
    stress?: boolean;
    /** The numbers of the generated tests to run, and no others: the stored ones are then only those that are named. */
    extra?: number[];
    /** Whether the tests are to be reported as service messages, for a test tree. */
    report?: boolean;
}

/**
 * What the tester of a task is told through its environment: to report, and then either that this is a
 * stress run, or which tests to run, or which tests are switched off.
 */
export function testerEnvironment(workspace: Workspace, task: string, options: RunOptions): Record<string, string> {
    const variables: Record<string, string> = {};
    if (options.report !== false) {
        variables.CHELPER_TEAMCITY = '1';
    }
    if (workspace.language.id === 'rust') {
        variables.RUST_BACKTRACE = '1';
    }
    if (workspace.language.id === 'python') {
        variables.PYTHONUNBUFFERED = '1';
    }
    if (options.stress) {
        variables.CHELPER_STRESS = '1';
    } else if (options.extra !== undefined) {
        variables.CHELPER_EXTRA_TESTS = options.extra.join(',');
        // (said also where there is none: the stored tests are those and no others, whatever the editor itself was started with)
        variables.CHELPER_TESTS = (options.tests ?? []).join(',');
    } else if (options.tests !== undefined) {
        variables.CHELPER_TESTS = options.tests.join(',');
    } else {
        const skipped = disabledTests(workspace, task);
        if (skipped.length > 0) {
            variables.CHELPER_SKIP_TESTS = skipped.join(',');
        }
    }
    return variables;
}

/**
 * The stored tests to run of a task that was chosen whole, with some of its tests left out: undefined if
 * none is left out, for the task to be run as it is, and the names of the ones that are left otherwise.
 * A tester runs the tests it is given the names of whether they are switched off or not, which is for a
 * test that was chosen itself: the ones that are switched off are not among what is left of a task.
 */
export function testsLeft(workspace: Workspace, task: string, isLeftOut: (test: string) => boolean): string[] | undefined {
    const stored = testNames(workspace, task);
    const left = stored.filter(name => !isLeftOut(name));
    if (left.length === stored.length) {
        return undefined;
    }
    const skipped = disabledTests(workspace, task);
    return left.filter(name => !skipped.includes(name));
}

/** The sites the submitter tool knows; for the rest the submission is copied to the clipboard. */
export const SUBMITTER_SITES = new Set(['codeforces', 'codechef', 'ucup', 'eolymp', 'toph', 'yandex', 'uoj', 'kattis',
    'atcoder', 'luogu', 'kep', 'repovive', 'yosupo', 'doj', 'samcoding']);

/**
 * What submits a file: the submitter of the project, which is a command line, so that a program can be given
 * arguments of its own (`wsl submitter`), with the address of the task, the language and the file after
 * them, each one argument. A setting that names nothing is the tool by its name.
 */
export function submitterCommand(workspace: Workspace, url: string, file: string): string[] {
    const submitter = splitArguments(workspace.settings.submitterCommand);
    return [...(submitter.length === 0 ? ['submitter'] : submitter), url, workspace.settings.submitLanguage, file];
}

/**
 * A judge the submitter logs in to: how it is shown, the name `submitter login` takes, what `site` makes of
 * the addresses of its problems, and, for a judge that shares its site with another (the three of Yandex),
 * the host its problems are at.
 */
export interface Judge { title: string; name: string; site: string; host?: string }

/** The judges of `submitter login`, as its README lists them. The list of the plugin, Judge.ALL. */
export const JUDGES: Judge[] = [
    { title: 'Codeforces', name: 'codeforces', site: 'codeforces' },
    { title: 'CodeChef', name: 'codechef', site: 'codechef' },
    { title: 'AtCoder', name: 'atcoder', site: 'atcoder' },
    { title: 'Universal Cup', name: 'ucup', site: 'ucup' },
    { title: 'Yandex Contest', name: 'yandex', site: 'yandex' },
    { title: 'Yandex Contest (new)', name: 'newyandex', site: 'yandex', host: 'new.contest.yandex.ru' },
    { title: 'Yandex CodeRun', name: 'coderun', site: 'yandex', host: 'coderun.yandex.ru' },
    { title: 'Eolymp', name: 'eolymp', site: 'eolymp' },
    { title: 'Kattis', name: 'kattis', site: 'kattis' },
    { title: 'Toph', name: 'toph', site: 'toph' },
    { title: 'UOJ', name: 'uoj', site: 'uoj' },
    { title: 'Luogu', name: 'luogu', site: 'luogu' },
    { title: 'Library Checker', name: 'yosupo', site: 'yosupo' },
    { title: 'KEP.uz', name: 'kep', site: 'kep' },
    { title: 'Repovive', name: 'repovive', site: 'repovive' },
    { title: 'DOJ', name: 'doj', site: 'doj' },
    { title: 'SamCoding', name: 'samcoding', site: 'samcoding' },
];

/**
 * The judge of a problem at that address, if it is one of them: the one whose host it is at, else the
 * first of its site. The rule of the plugin, Judge.of.
 */
export function judgeOf(url: string): Judge | undefined {
    const site = siteOf(url);
    if (site === '') {
        return undefined;
    }
    const host = new URL(url.trim()).hostname.toLowerCase();
    return JUDGES.find(judge => judge.host !== undefined && (host === judge.host || host.endsWith('.' + judge.host)))
        ?? JUDGES.find(judge => judge.host === undefined && judge.site === site);
}

/** The judges to choose from, the one of the problem at that address first. */
export function judgesFor(url: string): Judge[] {
    const first = judgeOf(url);
    return first === undefined ? JUDGES : [first, ...JUDGES.filter(judge => judge !== first)];
}

/** The file the submitter keeps its sessions in, in the folder it is started in. */
export const SESSIONS = '.submitter_cookies.json';

/**
 * Whether git would take the sessions of the submitter with the rest of that folder: it is a repository,
 * and the file is not ignored there (git says 1; 0 is ignored, anything else no repository or no git).
 */
export function sessionsAreTracked(folder: string): Promise<boolean> {
    return new Promise(resolve => {
        try {
            cp.execFile('git', ['check-ignore', '-q', SESSIONS], { cwd: folder, windowsHide: true, timeout: 10000 },
                error => resolve(error !== null && (error as { code?: unknown }).code === 1));
        } catch {
            resolve(false);
        }
    });
}

/** What logs in to a judge ahead of the submissions: `<submitter> login <judge>`. */
export function loginCommand(workspace: Workspace, judge: Judge): string[] {
    const submitter = splitArguments(workspace.settings.submitterCommand);
    return [...(submitter.length === 0 ? ['submitter'] : submitter), 'login', judge.name];
}

/**
 * Why an address cannot be handed to the submitter of the project, or null if it can: an `&` in it would
 * end the command for a shell and start another, and `wsl` without `--exec` (or `-e`) runs what it is
 * given through a shell. `&` cannot be encoded as the rest of an address is, see webAddress of tasks.ts:
 * a query would not be the same query. `--exec` is one only among the options of wsl itself, see
 * wslRunsNoShell. The rule of the plugin, Web.submitterRefusal.
 */
const SHELLS = new Set(['ssh', 'cmd', 'powershell', 'pwsh', 'sh', 'bash', 'zsh', 'fish', 'dash']);
const WSL_OPTIONS_WITH_A_VALUE = new Set(['-d', '--distribution', '-u', '--user', '--cd', '--shell-type']);
const WSL_OPTIONS = new Set(['--system']);

/**
 * Whether the words after `wsl` tell it to run the command with no shell: `--exec` or `-e` among its own
 * options. Those end at `--` or at the first word that is no option of it, where the command for Linux
 * starts: the `-e` of `wsl -- sh -e wrapper` or of `wsl sh -e wrapper` is an option of sh, and a shell
 * runs that. An option that takes a value is passed with its value, so that a distribution or a user
 * called `-e` is not taken for the option.
 */
function wslRunsNoShell(words: string[]): boolean {
    for (let index = 0; index < words.length;) {
        const word = words[index];
        if (word === '--exec' || word === '-e') {
            return true;
        } else if (WSL_OPTIONS_WITH_A_VALUE.has(word)) {
            index += 2;
        } else if (WSL_OPTIONS.has(word)) {
            index++;
        } else {
            return false;
        }
    }
    return false;
}

export function submitterRefusal(workspace: Workspace, url: string): string | null {
    const submitter = splitArguments(workspace.settings.submitterCommand);
    const program = (submitter[0] ?? '').split(/[\\/]/).pop()!.toLowerCase();
    if (!url.includes('&')) {
        return null;
    }
    const name = program.replace(/\.exe$/, '');
    if (name === 'wsl') {
        if (wslRunsNoShell(submitter.slice(1))) {
            return null;
        }
        return 'the address has an & in it, which wsl would hand to a shell as the end of a command: '
            + 'make the submitter of the project settings `wsl --exec submitter`';
    }
    // the other programs that are a shell or give their words to one: a script of cmd among them
    if (SHELLS.has(name) || program.endsWith('.cmd') || program.endsWith('.bat')) {
        return `the address has an & in it, which ${program} would hand to a shell as the end of a command: `
            + 'make the submitter of the project settings the program itself';
    }
    return null;
}

/** Where the build of the project keeps what it makes: a copy of a submission goes under it. */
export function builtDirectory(workspace: Workspace): string {
    return path.join(workspace.root, workspace.language.id === 'rust' ? 'target' : 'build');
}

/**
 * A file of its own for one submission, `<built>/chelper/<time>/main.<ext>`, in a directory that is made
 * for it: no other task, and no other writing of this one, has the same. The file itself is not made.
 * The directories of earlier days are removed.
 */
export function submissionPlace(workspace: Workspace, now = Date.now()): string {
    const holder = path.join(builtDirectory(workspace), 'chelper');
    fs.mkdirSync(holder, { recursive: true });
    for (const name of fs.readdirSync(holder)) {
        if (/^\d+$/.test(name) && now - Number(name) > 24 * 60 * 60 * 1000) {
            fs.rmSync(path.join(holder, name), { recursive: true, force: true });
        }
    }
    for (let time = now; ; time++) {
        try {
            // made by this call or not at all: two that ask at one moment get two directories
            fs.mkdirSync(path.join(holder, String(time)));
            return path.join(holder, String(time), 'main' + workspace.sourceExtension);
        } catch (error) {
            if ((error as NodeJS.ErrnoException).code !== 'EEXIST') {
                throw error;
            }
        }
    }
}

/** A path of the project as a program that is started in it is given it: from its root, with forward slashes. */
export function fromRoot(workspace: Workspace, file: string): string {
    return path.relative(workspace.root, file).split(path.sep).join('/');
}

/**
 * Puts the submission into a file of its own under what the build of the project makes, see
 * [submissionPlace], and returns its path relative to the project.
 */
export function submissionCopy(workspace: Workspace, source: string, now = Date.now()): string {
    const file = submissionPlace(workspace, now);
    fs.writeFileSync(file, source);
    return fromRoot(workspace, file);
}

/**
 * Whether a file with that modification time was written since the moment, both in milliseconds. A file
 * system that keeps whole seconds, or every other one, is given that much: a time with no part of a second
 * in it is compared with the moment less what such a file system drops.
 */
export function writtenSince(modified: number, moment: number): boolean {
    return modified >= (modified % 1000 === 0 ? Math.floor(moment / 2000) * 2000 : moment);
}

/**
 * What debugging a task takes, as a launch configuration for the debugger of the language: CodeLLDB for
 * Rust, the Python debugger for Python, and for C++ CodeLLDB if it is there, the C++ tools otherwise.
 * The solution reads the test as its input; a Rust task of a project whose tester is a library tests
 * itself, and is told which tests to run.
 *
 * @param lldb whether CodeLLDB is installed
 */
export function debugConfiguration(workspace: Workspace, task: string, test: string | null, lldb: boolean,
                                   platform: string = process.platform, given: string | null = null, run = 0): Record<string, unknown> {
    // what the solution reads: the test, or what a run of it was sent, see recordDirectory
    given = test === null ? null : given;
    const input = test === null ? null : given ?? path.join(workspace.taskDirectory(task), 'tests', test + workspace.settings.inputExtension);
    const name = `CHelper: ${task}` + (run > 0 ? `, run ${run}` : '');
    switch (workspace.language.id) {
        case 'python':
            if (platform === 'win32') {
                // the terminal there is PowerShell as a rule, which has no way to give a file as the input:
                // the tool runs the solution in its own process, the one the debugger is in, and opens the test
                return {
                    type: 'debugpy', request: 'launch', name, program: path.join(workspace.root, 'tools', 'chelper.py'),
                    cwd: workspace.root, env: { PYTHONPATH: workspace.root, CHELPER_LOCAL: '1' }, console: 'integratedTerminal',
                    args: ['debug', task, ...(test === null ? [] : [test]), ...(given === null ? [] : [given])],
                };
            }
            return {
                type: 'debugpy', request: 'launch', name, program: workspace.mainFile(task), cwd: workspace.root,
                env: { PYTHONPATH: workspace.root, CHELPER_LOCAL: '1' }, console: 'integratedTerminal',
                args: input === null ? [] : ['<', input],
            };
        case 'cpp': {
            const program = path.join(workspace.root, 'build', 'debug', 'bin', task + (platform === 'win32' ? '.exe' : ''));
            if (lldb) {
                return { type: 'lldb', request: 'launch', name, program, cwd: workspace.taskDirectory(task),
                    stdio: input === null ? null : [input, null, null] };
            }
            return {
                type: platform === 'win32' ? 'cppvsdbg' : 'cppdbg', request: 'launch', name, program,
                cwd: workspace.taskDirectory(task), args: input === null ? [] : ['<', input],
                ...(platform === 'win32' ? { console: 'integratedTerminal' } : { MIMode: platform === 'darwin' ? 'lldb' : 'gdb' }),
            };
        }
        default:
            if (workspace.processTester) {
                // the solution itself is debugged, in the debug build, with nothing of the tester around it
                const { extra } = cargoArguments(workspace, load(workspace, task));
                return {
                    type: 'lldb', request: 'launch', name, cwd: workspace.root,
                    cargo: { args: ['build', ...extra, '--package', task, '--bin', task], filter: { name: task, kind: 'bin' } },
                    env: { RUST_BACKTRACE: '1' }, stdio: input === null ? null : [input, null, null],
                };
            }
            return {
                type: 'lldb', request: 'launch', name, cwd: workspace.root,
                cargo: { args: ['build', '--package', task, '--bin', task], filter: { name: task, kind: 'bin' } },
                env: { RUST_BACKTRACE: '1', ...(test === null ? {} : { CHELPER_TESTS: test }) },
            };
    }
}

/**
 * Where, from the root of the project, the tester leaves what the runs of the solution of a task were sent
 * (it is told to by CHELPER_RUN_INPUTS): a directory git does not look at. Every Debug has a directory of
 * its own there, see [newRecording].
 */
export function recordDirectory(workspace: Workspace, task: string): string {
    return (workspace.language.id === 'rust' ? 'target' : 'build') + '/chelper_debug/' + task;
}

let recordings = 0;

/**
 * The directory, from the root of the project, a Debug of the task that starts now has what its runs were
 * sent left in: a new one, so that a Debug that still goes on keeps what it reads. What Debugs before it
 * left is removed, as far as it lets itself: a file a debugged program still reads may stay.
 *
 */
export function newRecording(workspace: Workspace, task: string): string {
    if (!isPlainName(task)) {
        // (the directory is made of the name, and cleared of what earlier Debugs left)
        throw new Error(`${task} is not the name of a directory: what its runs read is not kept`);
    }
    const all = path.join(workspace.root, ...recordDirectory(workspace, task).split('/'));
    let earlier: fs.Dirent[] = [];
    try {
        earlier = fs.readdirSync(all, { withFileTypes: true });
    } catch {
        // none: there is no such directory, or it cannot be read
    }
    for (const left of earlier) {
        // the directories of Debugs, and nothing else that is there; not what is read from, here or elsewhere
        const recording = `${recordDirectory(workspace, task)}/${left.name}`;
        if (left.isFile() && left.name.endsWith(IN_USE_MARK) && /^[0-9a-z]+_[0-9]+$/.test(left.name.slice(0, -IN_USE_MARK.length))) {
            // (a file that says of a directory that is not there that it is read from, and is old: of a Debug
            // whose editor was gone before anything was in its directory)
            const of = recording.slice(0, -IN_USE_MARK.length);
            if (!fs.existsSync(path.join(all, left.name.slice(0, -IN_USE_MARK.length))) && !isRecordingKept(workspace, of)) {
                try {
                    fs.rmSync(path.join(all, left.name), { force: true });
                } catch {
                    // it stays
                }
            }
            continue;
        }
        if (!left.isDirectory() || !/^[0-9a-z]+_[0-9]+$/.test(left.name) || isRecordingKept(workspace, recording)) {
            continue;
        }
        try {
            fs.rmSync(path.join(all, left.name), { recursive: true, force: true });
            fs.rmSync(marker(workspace, recording), { force: true });
        } catch {
            // still read
        }
    }
    // (named by the moment, by chance and by its number here: an IDE or another editor that has the project
    // open does not come to the same name)
    return `${recordDirectory(workspace, task)}/${Date.now().toString(36)}${Math.floor(Math.random() * 36 ** 6).toString(36)}_${++recordings}`;
}

/** The directories of what the runs of the Debugs that go on here read, each with its project before it: they are not removed. */
const used = new Set<string>();

/** What the name of the file that says that a directory of a Debug is read from has after the name of the directory. */
const IN_USE_MARK = '.in_use';

/** For how long such a file is believed, in milliseconds: one left by an editor that is gone does not keep its directory for good. */
const MARK_BELIEVED = 24 * 60 * 60 * 1000;

function marker(workspace: Workspace, recording: string): string {
    return path.join(workspace.root, ...recording.split('/')) + IN_USE_MARK;
}

/**
 * The directory of a Debug, from the root of the project, is read from by a Debug that goes on: [newRecording]
 * leaves it where it is. Here, and in an IDE or another editor that has the project open, which is told by
 * a file beside the directory.
 */
export function keepRecording(workspace: Workspace, recording: string): void {
    used.add(workspace.root + '\n' + recording);
    try {
        fs.mkdirSync(path.dirname(marker(workspace, recording)), { recursive: true });
        fs.writeFileSync(marker(workspace, recording), '');
    } catch {
        // kept here all the same
    }
}

/** No Debug reads from the directory any more: the next [newRecording] of its task removes it. */
export function freeRecording(workspace: Workspace, recording: string): void {
    if (recording === '') {
        // (there was none)
        return;
    }
    used.delete(workspace.root + '\n' + recording);
    try {
        fs.rmSync(marker(workspace, recording), { force: true });
    } catch {
        // it grows old
    }
}

/** No Debug here reads from anything any more: the editor is closing, or the extension is turned off. */
export function freeRecordings(): void {
    for (const kept of [...used]) {
        const at = kept.indexOf('\n');
        try {
            fs.rmSync(path.join(kept.slice(0, at), ...kept.slice(at + 1).split('/')) + IN_USE_MARK, { force: true });
        } catch {
            // it grows old
        }
    }
    used.clear();
}

/** Whether the directory of a Debug is read from: by a Debug here, or by one elsewhere whose file is there and not old. */
export function isRecordingKept(workspace: Workspace, recording: string): boolean {
    if (used.has(workspace.root + '\n' + recording)) {
        return true;
    }
    try {
        return Date.now() - fs.statSync(marker(workspace, recording)).mtimeMs < MARK_BELIEVED;
    } catch {
        return false;
    }
}

/** Whether the name is one a task can have where what its runs read is kept: a directory by that name, and nothing that leads elsewhere. */
export function isPlainName(task: string): boolean {
    // eslint-disable-next-line no-control-regex
    return task !== '' && task !== '.' && task !== '..' && !/[/\\:\x00-\x1f]/.test(task);
}

/** The file of what a run of the solution was sent on a test, runs counted from 1, in the directory of a Debug. */
export function recordedRun(workspace: Workspace, recording: string, test: string, run: number): string {
    return path.join(workspace.root, ...recording.split('/'), `${test}.${run}.in`);
}

/** What the runs of the solution were sent on a test, as far as the directory of a Debug has it: the files, in the order of the runs. */
export function recordedRuns(workspace: Workspace, recording: string, test: string): string[] {
    const inputs: string[] = [];
    for (let run = 1; fs.existsSync(recordedRun(workspace, recording, test, run)); run++) {
        inputs.push(recordedRun(workspace, recording, test, run));
    }
    return inputs;
}

/**
 * Whether the tester of the project leaves what the runs of a solution were sent when it is told to by
 * CHELPER_RUN_INPUTS: one of a project whose files are older than that does not.
 */
export function leavesRuns(workspace: Workspace): boolean {
    const source = workspace.language.id === 'cpp' ? ['tools', 'tester.cpp']
        : workspace.language.id === 'python' ? ['tools', 'chelper.py'] : ['tester', 'src', 'interactive.rs'];
    try {
        return fs.readFileSync(path.join(workspace.root, ...source), 'utf8').includes('CHELPER_RUN_INPUTS');
    } catch {
        return false;
    }
}

/** What a generated test is called where the tester leaves it and what its runs were sent: `extra.in`, `extra.1.in`. */
export const GENERATED = 'extra';

/**
 * Whether the tester of the project runs a generated test by its number and leaves it for a debugger
 * (CHELPER_EXTRA_TESTS): one of a project whose files are older than that does not.
 */
export function leavesExtra(workspace: Workspace): boolean {
    const source = workspace.language.id === 'cpp' ? ['tools', 'tester.cpp']
        : workspace.language.id === 'python' ? ['tools', 'chelper.py'] : ['tester', 'src', 'test_set.rs'];
    try {
        return fs.readFileSync(path.join(workspace.root, ...source), 'utf8').includes('CHELPER_EXTRA_TESTS');
    } catch {
        return false;
    }
}

/**
 * The number of the generated test that an item of the Testing view which a run has reported stands for,
 * by what it is called after the `:` of its name, "Extra test 3": null if it is called as one and has no
 * number of a test (one the tester said there is none of), undefined if it is no generated test.
 */
export function generatedItem(name: string): number | null | undefined {
    if (!name.startsWith('Extra test ')) {
        return undefined;
    }
    // (a number that is one here as it is in the tester: of fifteen digits at most)
    const number = /^Extra test ([1-9][0-9]{0,14})$/.exec(name);
    return number ? Number(number[1]) : null;
}

/**
 * What the run that comes before the debugger left of a generated test, and so what is debugged: what the
 * runs of a run twice task read, one by one (`runs`); the test, which the solution reads as it is (`test`);
 * the test where nothing is there of what the runs of a run twice task read, which is said (`testForRuns`);
 * or nothing (`nothing`).
 *
 * @param twice whether the runs of the task are debugged one by one
 * @param runs how many runs left what they read
 * @param whole whether the test itself was left
 */
export function ofGenerated(twice: boolean, runs: number, whole: boolean): 'runs' | 'test' | 'testForRuns' | 'nothing' {
    return twice && runs > 0 ? 'runs' : !whole ? 'nothing' : twice ? 'testForRuns' : 'test';
}

/** A debug session that was asked for: whether it started, and how what it debugged ended once it is over. */
export interface Debugged {
    started: PromiseLike<boolean>;
    /** Settled once the session is known, or is known not to come: until then it is starting. Where there is none, `started` says it. */
    known?: PromiseLike<unknown>;
    over: PromiseLike<{ code: number | undefined }>;
}

/**
 * Debugs the runs of a solution one after the other: the next one starts when the one before has ended
 * with 0, one that failed or was stopped is the last. Resolves to whether the first session started; what
 * comes after it goes on by itself.
 *
 * @param start starts the session of the run of that index
 * @param replaced whether another Debug has taken the place of this one, which starts no session then
 * @param last is told the run after which no other was debugged though there was one, and how it ended
 * @param failed is told what went wrong with a run after the first, if something did
 * @param done is told when no session of these runs is there any more, and none is to come
 */
export async function debugOneByOne(runs: number, start: (index: number) => Debugged, replaced: () => boolean,
                                    last: (index: number, code: number | undefined) => void,
                                    failed: (error: unknown) => void = () => undefined, done: () => void = () => undefined): Promise<boolean> {
    let first: Debugged;
    try {
        first = start(0);
    } catch (error) {
        done();
        throw error;
    }
    void (async () => {
        let run = first;
        // (what goes wrong with the start of the first run is the business of the one who asked for it)
        if (!await Promise.resolve(first.started).then(did => did, () => false)) {
            return;
        }
        for (let index = 1; index < runs; index++) {
            if (!await run.started) {
                return;
            }
            const { code } = await run.over;
            if (replaced()) {
                return;
            }
            if (code !== 0) {
                last(index - 1, code);
                return;
            }
            run = start(index);
            if (!await run.started) {
                // (the debugger says why, as a rule; that it is this run that is not there is said here)
                throw new Error(`run ${index + 1} was not started`);
            }
        }
        if (await run.started) {
            await run.over;
        }
    })().catch(failed).then(done, done);
    return await first.started;
}

/** What builds the program of a C++ task for the debugger, in the debug build of the project. */
export function debugBuildCommand(workspace: Workspace, task: string): string[] | null {
    return workspace.language.id === 'cpp' ? cmake(workspace, task, 'build', false) : null;
}

/** How long a program that was asked to stop is given to do so, in milliseconds. */
export const STOP_GRACE = 2000;

/**
 * Over once nothing of what the program started is there any more, or the time for it is: a program that was
 * told to end ([kill]) leaves its group a moment later, at the latest when the group is ended for good. On
 * Windows the tree is ended at once, and there is nothing to ask.
 */
export async function gone(process: cp.ChildProcess, limit = 2 * STOP_GRACE + 1000): Promise<void> {
    const pid = process.pid;
    if (pid === undefined || globalThis.process.platform === 'win32') {
        return;
    }
    const until = Date.now() + limit;
    while (Date.now() < until) {
        try {
            globalThis.process.kill(-pid, 0);
        } catch {
            // no such group any more (or none that is this program's to ask)
            return;
        }
        await new Promise(resolve => setTimeout(resolve, 50));
    }
}

/**
 * Stops a program with the ones it started: cargo and cmake run the tester, which runs the solution. The
 * program is to have been started as the leader of a group of its own (`detached`), where there are groups.
 *
 * There the group is asked to end first, with SIGTERM: a tester may have put what it runs, the solution or
 * a testing tool of the problem setters, in a group or a session of its own, which a signal to this group
 * does not reach, and it is the tester that knows of those and ends them when it is asked to end. What is
 * still there after the grace period is killed. On Windows the tree of the program is ended by taskkill,
 * and the program itself if that could not be done.
 *
 * A program that has ended may have left some of what it started behind, in its group: the group is
 * signalled whether its leader is still there or not. Once the program has ended and nothing of its group
 * is left, nothing more is sent: the grace period is not waited out to signal a number that may be another
 * group's by then. On Windows there is no tree to end by then.
 */
export function kill(process: cp.ChildProcess, grace = STOP_GRACE): void {
    const pid = process.pid;
    if (pid === undefined) {
        return;
    }
    if (globalThis.process.platform === 'win32') {
        if (process.exitCode !== null || process.signalCode !== null) {
            return;
        }
        const itself = () => {
            if (process.exitCode === null && process.signalCode === null) {
                process.kill();
            }
        };
        try {
            const killer = cp.spawn('taskkill', ['/pid', String(pid), '/T', '/F'], { windowsHide: true, stdio: 'ignore' });
            killer.on('error', itself);
            killer.on('exit', code => {
                if (code !== 0) {
                    itself();
                }
            });
        } catch {
            itself();
        }
        return;
    }
    const signal = (name: NodeJS.Signals) => {
        try {
            globalThis.process.kill(-pid, name);
        } catch {
            // no such group: the program is not the leader of one, or all of it has ended
            if (process.exitCode === null && process.signalCode === null) {
                process.kill(name);
            }
        }
    };
    /** Whether the program has ended and nothing of its group is left: there is nobody to signal then. */
    const gone = () => {
        if (process.exitCode === null && process.signalCode === null) {
            return false;
        }
        try {
            globalThis.process.kill(-pid, 0);
            return false;
        } catch (error) {
            // one that may not be signalled is there all the same
            return (error as NodeJS.ErrnoException).code !== 'EPERM';
        }
    };
    signal('SIGTERM');
    // the group may outlive the program that led it, so it is the group that is looked at, not the program.
    // Once all of it has ended it is not signalled again: its number may be that of another group by then.
    const forget = () => {
        clearTimeout(timer);
        clearInterval(watch);
        process.removeListener('exit', ended);
    };
    const ended = () => {
        if (gone()) {
            forget();
        }
    };
    const timer = setTimeout(() => {
        forget();
        if (!gone()) {
            signal('SIGKILL');
        }
    }, grace);
    const watch = setInterval(ended, 50);
    timer.unref();
    watch.unref();
    process.once('exit', ended);
    ended();
}
