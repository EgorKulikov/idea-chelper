import * as assert from 'node:assert/strict';
import * as cp from 'child_process';
import * as fs from 'fs';
import * as http from 'http';
import * as path from 'path';
import * as vscode from 'vscode';
import { defaultPython, recordDirectory, recordedRun, recordedRuns } from '../../src/commands';
import { plain } from '../../src/teamcity';
import { Properties } from '../../src/properties';
import * as tasks from '../../src/tasks';
import { DEFAULT_MEMORY_LIMIT, Workspace } from '../../src/workspace';

/**
 * The walk of ../../../e2e/scenario.json in the window Visual Studio Code has started with the extension
 * on an empty folder, for the language run.ts names, and after it a debugging session on the task and,
 * for Python, a task that is run twice and the Testing view itself: runs that are started by its own
 * commands and by what its profiles call, of all the tests, of one, and of a task less a test; and the
 * commands that start a program in a terminal: Submit Solution with a program of the walk for the
 * submitter, Run Task in Terminal with what is typed there, and Run the Tasks Kept as Tests. Then, for
 * Python, the `interactions` of the scenario, see ../../../e2e/README.md: every case of it is a step, a
 * task that is given an interactor with CHelper: Set Interactor and run with CHelper: Run Task. The
 * extension is driven by its commands and by what the browser would send; what each step came to is
 * written to the file run.ts reads.
 */

interface Step {
    step: string;
    status: 'passed' | 'skipped' | 'failed' | 'not run';
    note?: string;
    /** Of a step that was skipped: that it is not one a machine with all the tools would have run. */
    allowed?: boolean;
}

interface TextFile {
    file: string;
    text: string;
}

interface LanguageData {
    main: string;
    taskDirectory: string;
    tests: string;
    submission: string;
    /** Whether the command of a run with a failed test ends with a status that is not 0. */
    failedRunEndsWithError: boolean;
    setup: string[];
    library: TextFile[];
    append: TextFile[];
    edits: { find: string; replace: string }[];
    submissionHas: string[];
    submissionLacks: string[];
    standalone: { build: string[] | null; run: string[] };
    stressFiles: TextFile[];
    archived: string;
}

/** A case of the interactions. What it may have is in KNOWN below; a case with anything else fails the walk. */
interface InteractionCase extends Record<string, unknown> {
    name: string;
    /** That a machine where everything is meant to be there is to have walked it. */
    required?: boolean;
    create?: { name: string; directory: string; interactive: boolean };
    interaction?: string;
    command?: string;
    needs?: string[];
    timeLimit?: number;
    /** The run is a stress run: Stress Test and not Run Task. */
    stress?: boolean;
    /** The memory a solution may use in the project while the case is walked, in megabytes; that of a new project without. */
    memoryLimit?: number;
    parts?: string[];
    is?: string;
    input?: string;
    answer?: string;
    part?: Record<string, TextFile | undefined>;
    /** A part that is kept as its template gave it but for one place: `find`, which is there once, becomes `replace`. */
    partEdits?: Record<string, { file: string; find: string; replace: string } | undefined>;
    files?: TextFile[];
    stale?: string;
    /** That `1.out` of the test is a directory with a file in it when the task is run: it cannot be written. */
    outDirectory?: boolean;
    /** What is typed to a task that is talked to in the console: not here, such a task is run in a terminal. */
    typed?: string;
    passes?: boolean;
    has?: string[];
    /** What the run of a language prints besides: a list, or one for each kind of system, `posix` and `windows`. */
    hasOn?: Record<string, string[] | Record<string, string[]>>;
    /** What the run does not print. */
    lacks?: string[];
    out?: string | null;
    /** A file of the directory of the task with the number of a program that is to be gone once the run is over. */
    gone?: string;
    /** How long the run may take at most. */
    seconds?: number;
    /** What every run of the solution is sent: what a debug run of the task has the runs read. */
    runs?: string[];
    /** That the case waits a limit out. It is walked as any other here: no run of this walk has a time it is to end by. */
    slow?: boolean;
}

/**
 * What the walk of the interactions makes something of, in a case; `jvm` and `jvmHas` are what the tester of
 * Java and Kotlin is told of the case, and nothing for this walk.
 */
const KNOWN = new Set(['name', 'required', 'create', 'interaction', 'command', 'needs', 'timeLimit', 'parts', 'is', 'input', 'answer',
    'part', 'partEdits', 'files', 'stale', 'outDirectory', 'typed', 'passes', 'has', 'hasOn', 'lacks', 'out', 'gone', 'seconds', 'slow', 'jvm', 'jvmHas', 'kept', 'memoryLimit', 'stress', 'runs']);

/** Whether a program of that number is running. */
function isRunning(pid: number): boolean {
    try {
        process.kill(pid, 0);
        return true;
    } catch (error) {
        return (error as NodeJS.ErrnoException).code === 'EPERM';
    }
}

interface Interactions {
    task: Record<string, unknown>;
    /** In the paths of these `{task}` is the directory of the task a case is about. */
    languages: Record<string, { main: string; taskDirectory: string; tests: string; edits: { find: string; replace: string }[] } | undefined>;
    cases: InteractionCase[];
    /** The tasks of the cases that are kept as tests at the end of the walk, see e2e/README.md. */
    kept?: {
        tasks: string[];
        languages: Record<string, { testDirectory: string; command: string[]; has: string[] } | undefined>;
        /** A test that would fail, which a task is given switched off. */
        disabled?: { task: string; test: string; input: string; answer: string };
        /** A kept task made to loop on its first test: the run of the kept tasks stops it and fails. */
        stuck?: { task: string; input: string; timeLimit: number; seconds: number; has: string[] };
    } & Record<string, unknown>;
}

interface Scenario {
    interactions?: Interactions;
    task: { tests: { input: string; output: string }[] } & Record<string, unknown>;
    directory: string;
    output: string;
    wrong: { answer: string; test: string };
    stress: { in: string; ans: string; says: string };
    languages: Record<string, LanguageData>;
}

/**
 * A step that is left out, with the reason: a tool it needs is not here. With CHELPER_REQUIRE_TOOLS set,
 * as where everything is meant to be there, it is a step that failed.
 */
class Skipped extends Error {
}

/** A step that is left out wherever it is run: it is not for this machine, and that is no failure anywhere. */
class LeftOut extends Error {
}

/** What a failed test was reported with, as the extension tells it. */
interface Failure {
    test: string;
    message: string;
    expected?: string;
    actual?: string;
}

/** What the extension shows of itself to its tests: see Api of extension.ts. */
interface Api {
    failedTests(): string[];
    passedTests(): string[];
    failures(): Failure[];
    lastRun(): { exitCode: number | null; output: string };
    finishedRuns(): number;
    runProfile(kind: 'run' | 'debug', include: string[] | undefined, exclude: string[]): Promise<void>;
    tests(): string[];
    notDebugged(): string[];
}

const REQUIRE_TOOLS = (process.env.CHELPER_REQUIRE_TOOLS ?? '') !== '';

/** What the walk writes into the solution before the submission is made, to find it in the submission. */
const MARKER = 'chelper-e2e-marker';
const MARKED: Record<string, string> = {
    python: `marker = "${MARKER}"`,
    cpp: `(void) "${MARKER}";`,
    rust: `let _marker = "${MARKER}";`,
};

const SECOND = 1000;
const MINUTE = 60 * SECOND;

async function until(what: string, condition: () => boolean | Promise<boolean>, timeout = 20 * SECOND): Promise<void> {
    const end = Date.now() + timeout;
    while (Date.now() < end) {
        if (await condition()) {
            return;
        }
        await new Promise(resolve => setTimeout(resolve, 100));
    }
    throw new Error('It did not happen: ' + what);
}

/** Posts to the listener, as a program does, or as a page of the origin would. */
function post(port: number, body: string, origin?: string): Promise<number> {
    return new Promise((resolve, reject) => {
        const request = http.request({
            host: '127.0.0.1', port, method: 'POST', path: '/', headers: origin === undefined ? {} : { Origin: origin },
        }, response => {
            response.resume();
            response.on('end', () => resolve(response.statusCode ?? 0));
        });
        request.on('error', reject);
        request.end(body);
    });
}

function read(file: string): string {
    return fs.readFileSync(file, 'utf8').replace(/\r/g, '');
}

function count(text: string, piece: string): number {
    return text.split(piece).length - 1;
}

/** The file with the name somewhere under the directory, or null. */
function find(directory: string, name: string): string | null {
    if (!fs.existsSync(directory)) {
        return null;
    }
    for (const entry of fs.readdirSync(directory, { withFileTypes: true })) {
        const full = path.join(directory, entry.name);
        const found = entry.isDirectory() ? find(full, name) : entry.name === name ? full : null;
        if (found !== null) {
            return found;
        }
    }
    return null;
}

function isThere(command: string): boolean {
    const found = cp.spawnSync(command, ['--version'], { stdio: 'ignore' });
    return found.error === undefined;
}

/** What a debugger says as a session goes: where it stopped, and how the program ended. */
class Debugged implements vscode.Disposable {
    readonly stops: { session: vscode.DebugSession; thread: number; reason: string }[] = [];
    readonly output: string[] = [];
    exitCode: number | undefined;
    ended = false;
    private readonly disposables: vscode.Disposable[];

    constructor() {
        this.disposables = [
            vscode.debug.registerDebugAdapterTrackerFactory('*', {
                createDebugAdapterTracker: session => ({
                    onDidSendMessage: (message: { type?: string; event?: string; body?: Record<string, unknown> }) => {
                        if (message.type !== 'event') {
                            return;
                        }
                        if (message.event === 'stopped') {
                            this.stops.push({ session, thread: Number(message.body?.threadId), reason: String(message.body?.reason) });
                        } else if (message.event === 'exited') {
                            this.exitCode = Number(message.body?.exitCode);
                        } else if (message.event === 'output') {
                            this.output.push(String(message.body?.output ?? ''));
                        }
                    },
                }),
            }),
            // the session of the program: a debugger may have others under it, which end before it does
            vscode.debug.onDidTerminateDebugSession(session => this.ended = this.ended || session.parentSession === undefined),
        ];
    }

    dispose(): void {
        this.disposables.forEach(disposable => disposable.dispose());
    }

    /** Waits for the stop with the number, and returns the value the expression has in its top frame. */
    async valueAt(stop: number, expression: string, timeout: number): Promise<string> {
        await until(`the debugger stops, time ${stop + 1}; it said: ${this.output.join('').slice(-2000)}`,
            () => this.stops.length > stop || this.ended, timeout);
        assert.ok(this.stops.length > stop, `the program ended before stop ${stop + 1}; the debugger said: ${this.output.join('').slice(-2000)}`);
        const { session, thread, reason } = this.stops[stop];
        assert.equal(reason, 'breakpoint', 'what it stopped at');
        const trace = await session.customRequest('stackTrace', { threadId: thread, startFrame: 0, levels: 1 });
        const value = await session.customRequest('evaluate', { expression, frameId: trace.stackFrames[0].id, context: 'watch' });
        return String(value.result);
    }

    async proceed(stop: number): Promise<void> {
        await this.stops[stop].session.customRequest('continue', { threadId: this.stops[stop].thread });
    }
}

/** What Visual Studio Code calls in the window it has started with the extension. */
export async function run(): Promise<void> {
    const id = process.env.CHELPER_E2E_LANGUAGE!;
    const scenario: Scenario = JSON.parse(fs.readFileSync(process.env.CHELPER_E2E_SCENARIO!, 'utf8'));
    const data = scenario.languages[id];
    const port = Number(process.env.CHELPER_E2E_PORT);
    const work = process.env.CHELPER_E2E_WORK!;
    const root = vscode.workspace.workspaceFolders![0].uri.fsPath;
    const task = scenario.directory;
    const main = path.join(root, data.main);
    /** Where the tasks of the project are. */
    const tasksDirectory = path.dirname(path.join(root, data.taskDirectory));
    const tests = path.join(root, data.tests);
    const first = scenario.task.tests[0];
    const steps: Step[] = [];
    let broken = false;

    /**
     * A step of the walk. Once one has failed the rest are not run: each stands on the ones before it.
     * What the body returns is a note to the step: something of it that was left out, and why.
     */
    const step = async (name: string, body: () => Promise<string | void>): Promise<void> => {
        if (broken) {
            steps.push({ step: name, status: 'not run' });
            return;
        }
        try {
            const note = await body();
            steps.push({ step: name, status: 'passed', ...(typeof note === 'string' ? { note } : {}) });
        } catch (error) {
            if (error instanceof LeftOut) {
                steps.push({ step: name, status: 'skipped', note: error.message, allowed: true });
            } else if (error instanceof Skipped && !REQUIRE_TOOLS) {
                steps.push({ step: name, status: 'skipped', note: error.message });
            } else {
                broken = true;
                steps.push({ step: name, status: 'failed', note: error instanceof Error ? error.stack ?? error.message : String(error) });
            }
        }
        const last = steps[steps.length - 1];
        console.log(`[chelper e2e] ${id}: ${name}: ${last.status}${last.note === undefined ? '' : ': ' + last.note}`);
        fs.writeFileSync(process.env.CHELPER_E2E_RESULT!, JSON.stringify(steps, null, 2));
    };

    const extension = vscode.extensions.all.find(candidate => candidate.packageJSON.name === 'contest-helper')!;
    assert.ok(extension, 'the extension is there');
    const api: Api = await extension.activate();
    /** The stored tests of the task as the extension names them. */
    const stored = scenario.task.tests.map((_, index) => `${task}/${index + 1}`);
    const execute = <T>(command: string, ...given: unknown[]) => vscode.commands.executeCommand<T>(command, ...given);
    const showMain = async () => {
        await vscode.window.showTextDocument(vscode.Uri.file(main));
    };
    /** The solution of another task of the project, where the one of the walk has its own. */
    const mainOf = (directory: string) => path.join(root, data.main.split('/').map(part => part === task ? directory : part).join('/'));
    // the programs that were run in a terminal and have ended, in the order they ended, each with what it ended with
    const ended: { name: string; exitCode: number | undefined }[] = [];
    const terminals = vscode.tasks.onDidEndTaskProcess(event => ended.push({ name: event.execution.task.name, exitCode: event.exitCode }));
    /** Waits for a program of that name that was started in a terminal to end, not counting the first `before` that did. */
    const terminalEnd = async (name: string, before: number): Promise<number | undefined> => {
        await until(`the program ${name} that was started in a terminal ends`, () => ended.slice(before).some(one => one.name === name), 5 * MINUTE);
        return ended.slice(before).find(one => one.name === name)!.exitCode;
    };
    /** Changes the settings of the project, as its chelper.properties: the extension reads the file whenever it is asked to do something. */
    const configure = (values: Record<string, string>) => {
        const file = path.join(root, 'chelper.properties');
        const properties = new Properties(fs.readFileSync(file, 'utf8'));
        for (const [key, value] of Object.entries(values)) {
            properties.set(key, value);
        }
        fs.writeFileSync(file, properties.toString());
    };

    await step('1. set up', async () => {
        const all = await vscode.commands.getCommands(true);
        for (const command of extension.packageJSON.contributes.commands) {
            assert.ok(all.includes(command.command), command.command + ' is registered');
        }
        // and the other way: no command of the extension that the palette and the keys know nothing of
        const contributed: string[] = extension.packageJSON.contributes.commands.map((command: { command: string }) => command.command);
        assert.deepEqual(all.filter(command => command.startsWith('chelper.')).filter(command => !contributed.includes(command)), [],
            'every command that is registered is contributed');
        assert.deepEqual(fs.readdirSync(root).filter(name => name !== '.vscode'), [], 'the folder is empty');
        await execute('chelper.setup', id);
        for (const file of data.setup) {
            assert.ok(fs.statSync(path.join(root, file), { throwIfNoEntry: false })?.isFile(), `${file} is there`);
        }
        await until('the settings of the project are open',
            () => vscode.window.activeTextEditor?.document.uri.fsPath === path.join(root, 'chelper.properties'));
    });

    await step('2. create', async () => {
        // the task comes from the browser: it is made, and its solution is open with the caret in it
        let status = 0;
        await until('the listener takes a task', async () => {
            try {
                status = await post(port, 'json\n' + JSON.stringify(scenario.task));
                return true;
            } catch {
                return false;
            }
        });
        assert.equal(status, 200);
        await until('the solution is open', () => vscode.window.activeTextEditor?.document.uri.fsPath === main);
        assert.deepEqual(fs.readdirSync(tasksDirectory), [task], `the tasks of the project: ${fs.readdirSync(tasksDirectory)}`);
        assert.ok(!read(main).includes('$'), `no $ is left in ${data.main}`);
        // the caret is told of a moment after the editor is
        const editor = vscode.window.activeTextEditor!;
        const caret = () => editor.document.lineAt(editor.selection.active.line).text + '|' + editor.selection.active.character;
        await until('the caret is in the solution', () => caret() === '    |4', 5 * SECOND).catch(() => undefined);
        assert.equal(caret(), '    |4', 'the line of the caret and where in it the caret is');
        // a page that is open in the browser can post there too: it is refused, and no task comes of it
        for (const origin of ['https://evil.example', 'null']) {
            assert.equal(await post(port, 'json\n' + JSON.stringify({ ...scenario.task, name: 'From a page', url: '' }), origin), 403, `a post of ${origin}`);
        }
        // a task that is posted after them, as the extension of the browser posts, is taken: the posts are
        // answered in their order and a task is made before its post is, so once this one is there, one of
        // the refused posts would be there too
        const after = 'after_the_refused';
        assert.equal(await post(port, 'json\n' + JSON.stringify({ ...scenario.task, name: 'After the refused', url: '' })), 200);
        // (it is looked for among the editors that are shown, not as the one with the focus: on macOS the
        // output of the debugger's extension has had the focus at this moment, and the step failed with the
        // task made)
        await until('the solution of the task that was posted after the refused ones is open',
            () => vscode.window.visibleTextEditors.some(editor => editor.document.uri.fsPath === mainOf(after))).catch(error => {
            throw new Error(`${error.message}: the editors have ${vscode.window.visibleTextEditors.map(editor => editor.document.uri.fsPath)}, ` +
                `the tasks are ${fs.readdirSync(tasksDirectory)}`);
        });
        assert.deepEqual(fs.readdirSync(tasksDirectory).sort(), [task, after].sort(), 'the tasks of the project: no task came of a refused post');
        await execute('chelper.archive', [after], 'delete');
        assert.deepEqual(fs.readdirSync(tasksDirectory), [task], `the tasks of the project: ${fs.readdirSync(tasksDirectory)}`);
        await showMain();
        await until('the solution is open again', () => vscode.window.activeTextEditor?.document.uri.fsPath === main);
    });

    await step('3. edit', async () => {
        for (const file of data.library) {
            fs.mkdirSync(path.dirname(path.join(root, file.file)), { recursive: true });
            fs.writeFileSync(path.join(root, file.file), file.text);
        }
        for (const file of data.append) {
            fs.appendFileSync(path.join(root, file.file), file.text);
        }
        // the solution is written in the editor, and is not saved: the run is to do that
        const document = vscode.window.activeTextEditor!.document;
        for (const edit of data.edits) {
            const text = document.getText();
            const found = count(text.replace(/\r/g, ''), edit.find);
            assert.equal(found, 1, `TODO the data of the scenario: languages.${id}.edits has the find text ${JSON.stringify(edit.find)}, ` +
                `which is in ${data.main} ${found} times and not once. The file is:\n${text}`);
            const at = text.indexOf(text.includes(edit.find) ? edit.find : edit.find.replace(/\n/g, '\r\n'));
            const length = text.includes(edit.find) ? edit.find.length : edit.find.replace(/\n/g, '\r\n').length;
            const change = new vscode.WorkspaceEdit();
            change.replace(document.uri, new vscode.Range(document.positionAt(at), document.positionAt(at + length)), edit.replace);
            assert.ok(await vscode.workspace.applyEdit(change), 'the edit is made');
        }
        assert.ok(document.isDirty, 'the solution is not saved yet');
    });

    await step('4. run', async () => {
        assert.equal(await execute('chelper.run'), true, 'every test passes');
        assert.equal(read(path.join(tests, '1.out')), scenario.output);
        for (const edit of data.edits) {
            assert.ok(read(main).includes(edit.replace), 'the solution was saved before the run');
        }
        // what the run told the Testing view, not only what the command resolved to
        assert.deepEqual(api.failedTests(), [], 'the tests reported as failed');
        assert.deepEqual(api.passedTests().sort(), [...stored].sort(), 'the tests reported as passed');
    });

    let submission = '';
    await step('5. submission', async () => {
        // the run before this may have written the submission already: the solution is changed, in the
        // editor and not saved, and it is the changed one that is to be in the file and in the clipboard
        const line = data.edits[data.edits.length - 1].replace.split('\n').filter(text => text.trim() !== '').pop()!;
        await showMain();
        const document = vscode.window.activeTextEditor!.document;
        const at = Array.from({ length: document.lineCount }, (_, index) => index).filter(index => document.lineAt(index).text === line);
        assert.equal(at.length, 1, `${JSON.stringify(line)} is one line of ${data.main}`);
        const change = new vscode.WorkspaceEdit();
        change.insert(document.uri, new vscode.Position(at[0], 0), /^\s*/.exec(line)![0] + MARKED[id] + '\n');
        assert.ok(await vscode.workspace.applyEdit(change), 'the edit is made');
        assert.ok(document.isDirty, 'the change is not saved yet');
        assert.ok(!fs.existsSync(path.join(root, data.submission)) || !read(path.join(root, data.submission)).includes(MARKER),
            'the submission that is there is of the solution as it was');
        await vscode.env.clipboard.writeText('');
        await execute('chelper.copySubmission');
        assert.ok(read(main).includes(MARKED[id]), 'the solution was saved before the submission was made');
        submission = read(path.join(root, data.submission));
        assert.ok(submission.includes(MARKER), `${data.submission} is of the solution as it is now:\n${submission}`);
        const copied = (await vscode.env.clipboard.readText()).replace(/\r/g, '');
        assert.ok(copied.includes(MARKER), `the clipboard has the submission of the solution as it is now:\n${copied}`);
        assert.equal(copied, submission, 'the submission is in the clipboard');
        for (const text of data.submissionHas) {
            assert.ok(submission.includes(text), `${data.submission} has ${JSON.stringify(text)}:\n${submission}`);
        }
        for (const text of data.submissionLacks) {
            assert.ok(!submission.includes(text), `${data.submission} has no ${JSON.stringify(text)}:\n${submission}`);
        }
    });

    await step('5. submission, by itself', async () => {
        const source = path.join(work, path.basename(data.submission));
        const exe = path.join(work, 'submission' + (process.platform === 'win32' ? '.exe' : ''));
        const fill = (command: string[]) => command.map(part => part.split('{source}').join(source).split('{exe}').join(exe));
        fs.writeFileSync(source, submission);
        // python3 of the scenario stands for the Python of the machine, as the extension calls it
        const named = (command: string[]) => command[0] === 'python3' ? [defaultPython(), ...command.slice(1)] : command;
        const build = data.standalone.build === null ? null : named(data.standalone.build);
        const start = named(data.standalone.run);
        for (const command of [build, start]) {
            if (command !== null && !command[0].includes('{') && !isThere(command[0])) {
                const what = `${command[0]} is not here: the submission was not built and run by itself`;
                if (process.platform === 'win32' && id === 'cpp' && command === build) {
                    // the build of the project needs no compiler on the PATH there: cmake finds the one of Visual Studio
                    throw new LeftOut(what + '. On Windows that is no tool the project needs: CMake finds the compiler itself');
                }
                throw new Skipped(what);
            }
        }
        if (build !== null) {
            const [command, ...given] = fill(build);
            const built = cp.spawnSync(command, given, { cwd: work, encoding: 'utf8' });
            assert.equal(built.status, 0, `${command} ${given.join(' ')}:\n${built.stdout}${built.stderr}`);
        }
        const [command, ...given] = fill(start);
        const ran = cp.spawnSync(command, given, { cwd: work, encoding: 'utf8', input: first.input, timeout: MINUTE });
        assert.equal(ran.status, 0, `${command} ${given.join(' ')}:\n${ran.stdout}${ran.stderr}`);
        assert.equal(ran.stdout.replace(/\r/g, ''), scenario.output);
    });

    await step('6. wrong answer', async () => {
        const answer = path.join(tests, scenario.wrong.test + '.ans');
        const right = fs.readFileSync(answer);
        fs.writeFileSync(answer, scenario.wrong.answer);
        try {
            await showMain();
            assert.equal(await execute('chelper.run'), false, 'the run fails');
            // exactly the test whose answer is wrong is reported as failed, and the others as passed
            assert.deepEqual(api.failedTests(), [`${task}/${scenario.wrong.test}`], 'the tests reported as failed');
            assert.deepEqual(api.passedTests().sort(), stored.filter(name => name !== `${task}/${scenario.wrong.test}`).sort(),
                'the tests reported as passed');
            assert.deepEqual(api.failures().map(failure => failure.test), [`${task}/${scenario.wrong.test}`]);
            assert.match(api.failures()[0].message, /\S/, 'the failed test has a message');
            // and the command of the run ended as a failed run of the language does
            const ran = api.lastRun();
            assert.equal(ran.exitCode !== 0, data.failedRunEndsWithError,
                `languages.${id}.failedRunEndsWithError is ${data.failedRunEndsWithError}, and the command of the run ended with ${ran.exitCode}:\n${ran.output}`);
        } finally {
            fs.writeFileSync(answer, right);
        }
    });

    await step('7. stress', async () => {
        const kept = ['_1.in', '_1.ans', '_1.out'].map(name => path.join(tests, name));
        for (const file of data.stressFiles) {
            fs.mkdirSync(path.dirname(path.join(root, file.file)), { recursive: true });
            fs.writeFileSync(path.join(root, file.file), file.text);
        }
        try {
            await showMain();
            assert.equal(await execute('chelper.stress'), false, 'the stress run fails');
            const ran = api.lastRun();
            assert.ok(ran.output.includes(scenario.stress.says), `the stress run says ${JSON.stringify(scenario.stress.says)}:\n${ran.output}`);
            assert.equal(ran.exitCode !== 0, data.failedRunEndsWithError,
                `languages.${id}.failedRunEndsWithError is ${data.failedRunEndsWithError}, and the command of the stress run ended with ${ran.exitCode}:\n${ran.output}`);
            assert.ok(fs.existsSync(kept[0]), `the failed test is kept as ${data.tests}/_1.in; the tests are: ${fs.readdirSync(tests).join(', ')}`);
            assert.equal(read(kept[0]), scenario.stress.in);
            assert.equal(read(kept[1]), scenario.stress.ans);
        } finally {
            for (const file of [...kept, ...data.stressFiles.map(file => path.join(root, file.file))]) {
                fs.rmSync(file, { force: true });
            }
        }
    });

    let archived = '';
    await step('8. archive', async () => {
        await showMain();
        await execute('chelper.archive', [task], 'solution');
        assert.ok(!fs.existsSync(path.join(root, data.taskDirectory)), `the directory of the task, ${data.taskDirectory}, is gone`);
        archived = find(path.join(root, 'archive'), data.archived) ?? '';
        assert.notEqual(archived, '', `${data.archived} is in the archive`);
        assert.ok(vscode.window.tabGroups.all.flatMap(group => group.tabs)
            .every(tab => (tab.input as { uri?: vscode.Uri } | undefined)?.uri?.fsPath !== main), 'the editor of the solution is closed');
    });

    await step('9. restore', async () => {
        await execute('chelper.restore', [archived]);
        assert.ok(fs.existsSync(main), 'the task is back');
        await until('the solution is open', () => vscode.window.activeTextEditor?.document.uri.fsPath === main);
        assert.equal(await execute('chelper.run'), true, 'a run passes');
        assert.equal(read(path.join(tests, '1.out')), scenario.output);
        assert.deepEqual(api.failedTests(), [], 'the tests reported as failed');
        assert.deepEqual(api.passedTests().sort(), [...stored].sort(), 'the tests reported as passed');
    });

    await step('debug', async () => {
        const needed = id === 'python' ? ['ms-python.debugpy'] : id === 'rust' ? ['vadimcn.vscode-lldb'] : ['vadimcn.vscode-lldb', 'ms-vscode.cpptools'];
        if (!needed.some(one => vscode.extensions.getExtension(one) !== undefined)) {
            throw new Skipped(`${needed.join(' or ')} is not installed in this Visual Studio Code: ${process.env.CHELPER_E2E_EXTENSIONS ?? ''}`);
        }
        // the breakpoint is on the line that prints the sum, the last one the scenario writes into the
        // solution: the two numbers of a case are read by then, and it is come to once for every case
        const line = data.edits[data.edits.length - 1].replace.split('\n').filter(text => text.trim() !== '').pop()!;
        const lines = read(main).split('\n');
        assert.equal(lines.filter(text => text === line).length, 1, `${JSON.stringify(line)} is one line of ${data.main}`);
        const numbers = first.input.split(/\s+/).filter(text => text !== '').map(Number);
        const cases = numbers[0];
        const breakpoint = new vscode.SourceBreakpoint(new vscode.Location(vscode.Uri.file(main), new vscode.Position(lines.indexOf(line), 0)));
        const debugged = new Debugged();
        vscode.debug.addBreakpoints([breakpoint]);
        try {
            await showMain();
            assert.equal(await execute('chelper.debug'), true, 'the debugger starts');
            assert.ok(vscode.debug.activeDebugSession !== undefined || debugged.ended, 'a session is there');
            for (let i = 0; i < cases; i++) {
                // the first stop comes after the debugger and the program are built and started
                assert.equal(Number(await debugged.valueAt(i, 'a', i === 0 ? 10 * MINUTE : MINUTE)), numbers[1 + 2 * i], `a of case ${i + 1}`);
                assert.equal(Number(await debugged.valueAt(i, 'b', MINUTE)), numbers[2 + 2 * i], `b of case ${i + 1}`);
                await debugged.proceed(i);
            }
            await until('the program ends', () => debugged.ended, MINUTE);
            assert.equal(debugged.stops.length, cases, 'the stops');
            if (debugged.exitCode !== undefined) {
                assert.equal(debugged.exitCode, 0, `the program ends well; the debugger said: ${debugged.output.join('').slice(-2000)}`);
            }
        } finally {
            vscode.debug.removeBreakpoints([breakpoint]);
            if (!debugged.ended) {
                await vscode.debug.stopDebugging();
            }
            debugged.dispose();
        }
    });

    if (id === 'python') {
        await step('run twice', async () => {
            // a task of its own, from the browser as the first one: the test is what the statement of
            // such a task shows, and the answer what the second run is to print
            const name = 'twice';
            const directory = path.join(path.dirname(path.dirname(main)), name);
            const solution = path.join(directory, path.basename(main));
            assert.equal(await post(port, 'json\n' + JSON.stringify({
                name: 'Twice', group: scenario.task.group, url: '', interactive: false, timeLimit: 2000, testType: 'single',
                tests: [{ input: 'first\n5\n', output: '11\n' }], input: { type: 'stdin' }, output: { type: 'stdout' },
            })), 200);
            await until('the solution of the new task is open', () => vscode.window.activeTextEditor?.document.uri.fsPath === solution);
            const part = path.join(directory, 'run_twice.py');
            assert.ok(!fs.existsSync(part), 'a task has no interactor until it is given one');
            assert.deepEqual(await execute('chelper.setInteractor', 'RUN_TWICE'), [], 'what could not be done');
            assert.ok(fs.existsSync(part), 'run_twice.py of the task is there');
            assert.equal(fs.existsSync(path.join(directory, 'interactor.py')), false);
            // the first run doubles what it reads, the second adds one to what the first printed
            const document = await vscode.workspace.openTextDocument(vscode.Uri.file(solution));
            const text = document.getText();
            const find = text.includes('\r\n') ? 'def solve():\r\n    \r\n' : 'def solve():\n    \n';
            assert.equal(count(text, find), 1, `the solution has one empty solve():\n${text}`);
            const change = new vscode.WorkspaceEdit();
            change.replace(document.uri, new vscode.Range(document.positionAt(text.indexOf(find)), document.positionAt(text.indexOf(find) + find.length)),
                'def solve():\n    mode = input()\n    n = int(input())\n    print(n * 2 if mode == "first" else n + 1)\n');
            assert.ok(await vscode.workspace.applyEdit(change), 'the edit is made');
            await vscode.window.showTextDocument(document);
            assert.equal(await execute('chelper.run'), true, 'the test passes');
            assert.deepEqual(api.failedTests(), []);
            assert.deepEqual(api.passedTests(), [`${name}/1`]);
            assert.equal(read(path.join(directory, 'tests', '1.out')), '11\n', 'what is left is what the second run printed');
            // and back: the part was not written, so it goes
            assert.deepEqual(await execute('chelper.setInteractor', 'NONE', undefined, name), []);
            assert.ok(!fs.existsSync(part), 'run_twice.py is gone');
        });

        await step('the Testing view', async () => {
            // the task of the walk by itself, with a second stored test: a run of one test is not a run of them all
            if (fs.existsSync(path.join(tasksDirectory, 'twice'))) {
                await execute('chelper.archive', ['twice'], 'delete');
            }
            assert.deepEqual(fs.readdirSync(tasksDirectory), [task], `the tasks of the project: ${fs.readdirSync(tasksDirectory)}`);
            const one = `${task}/1`;
            const two = `${task}/2`;
            const three = `${task}/3`;
            const answer = path.join(tests, '2.ans');
            fs.writeFileSync(path.join(tests, '2.in'), '1\n10 20\n');
            fs.writeFileSync(answer, '30\n');
            /** Does what starts a run in the Testing view, and waits for a run to end. */
            const ran = async (what: string, start: () => Thenable<unknown>) => {
                const before = api.finishedRuns();
                await start();
                await until(`a run ends that ${what} started`, () => api.finishedRuns() > before, 2 * MINUTE);
            };
            const atCursor = async (file: string) => {
                const editor = await vscode.window.showTextDocument(vscode.Uri.file(file));
                editor.selection = new vscode.Selection(0, 0, 0, 0);
            };
            // the view is told of the new test, by the command of its own that asks the extension for its tests
            await execute('testing.refreshTests');
            await until(`the Testing view has the test ${two}`, () => api.tests().includes(two));

            // Testing: Run All Tests, which calls the Run profile for everything there is
            await ran('testing.runAll', () => execute('testing.runAll'));
            assert.deepEqual(api.failedTests(), [], 'run all: the tests reported as failed');
            assert.deepEqual(api.passedTests().sort(), [one, two], 'run all: the tests reported as passed');

            // Testing: Run Test at Cursor, in the input of the second test, whose answer is wrong now: that
            // test is run and no other, and it is failed with what was expected and what was printed
            fs.writeFileSync(answer, '31\n');
            await atCursor(path.join(tests, '2.in'));
            await ran('testing.runAtCursor', () => execute('testing.runAtCursor'));
            assert.deepEqual(api.failedTests(), [two], 'run at cursor: the tests reported as failed');
            assert.deepEqual(api.passedTests(), [], 'run at cursor: the tests reported as passed');
            const failures = api.failures();
            assert.deepEqual(failures.map(failure => failure.test), [two]);
            assert.match(failures[0].message, /\S/, 'the failed test has a message');
            assert.deepEqual([failures[0].expected?.replace(/\r/g, ''), failures[0].actual?.replace(/\r/g, '')], ['31\n', '30\n'],
                `what the failed test is reported with: ${JSON.stringify(failures[0])}`);

            // what the Run profile is called with when a task is chosen and a test of it is left out, which
            // the view has no command for: the test that is left out, the one that would fail, is not run
            await api.runProfile('run', [task], [two]);
            assert.deepEqual([api.failedTests(), api.passedTests()], [[], [one]], 'the task less its second test: failed, passed');
            await api.runProfile('run', undefined, [one]);
            assert.deepEqual([api.failedTests(), api.passedTests()], [[two], []], 'everything less the first test: failed, passed');
            // a test that is switched off is not among what is left of a task, and is run when it is chosen itself
            const file = path.join(path.dirname(tests), 'task.json');
            const description = JSON.parse(fs.readFileSync(file, 'utf8'));
            fs.writeFileSync(file, JSON.stringify({ ...description, disabledTests: ['2'] }, null, 2));
            fs.writeFileSync(path.join(tests, '3.in'), '1\n5 6\n');
            fs.writeFileSync(path.join(tests, '3.ans'), '11\n');
            await api.runProfile('run', [task], [one]);
            assert.deepEqual([api.failedTests(), api.passedTests()], [[], [three]], 'the task less its first test, the second switched off: failed, passed');
            await api.runProfile('run', [two], []);
            assert.deepEqual([api.failedTests(), api.passedTests()], [[two], []], 'the test that is switched off, chosen itself: failed, passed');
            fs.writeFileSync(file, JSON.stringify(description, null, 2));
            fs.writeFileSync(answer, '30\n');

            // Testing: Debug Test at Cursor, which calls the Debug profile: the solution is debugged, reading that test
            if (vscode.extensions.getExtension('ms-python.debugpy') === undefined) {
                return 'the Debug profile was not started: ms-python.debugpy is not installed in this Visual Studio Code';
            }
            const debugged = new Debugged();
            const sessions: vscode.DebugSession[] = [];
            const listening = vscode.debug.onDidStartDebugSession(session => {
                if (session.parentSession === undefined) {
                    sessions.push(session);
                }
            });
            try {
                await atCursor(path.join(tests, '2.in'));
                await execute('testing.debugAtCursor');
                await until('a debugging session starts', () => sessions.length > 0, 2 * MINUTE);
                const configuration = sessions[0].configuration;
                assert.equal(configuration.name, `CHelper: ${task}`, 'the session that was started');
                // the test is the input of the program, or on Windows what the tool is told to open
                const args: unknown[] = Array.isArray(configuration.args) ? configuration.args : [];
                const reads = process.platform === 'win32' && id === 'python'
                    ? JSON.stringify(args) === JSON.stringify(['debug', task, '2'])
                    : args.length === 2 && args[0] === '<' && path.basename(String(args[1])) === '2.in';
                assert.ok(reads, `the solution reads the test: ${JSON.stringify(configuration.args)}`);
                await until('the program ends', () => debugged.ended, 2 * MINUTE);
                if (debugged.exitCode !== undefined) {
                    assert.equal(debugged.exitCode, 0, `the program ends well; the debugger said: ${debugged.output.join('').slice(-2000)}`);
                }
            } finally {
                listening.dispose();
                if (!debugged.ended) {
                    await vscode.debug.stopDebugging();
                }
                debugged.dispose();
            }
        });
    }

    await step('debug a generated test', async () => {
        const needed = id === 'python' ? ['ms-python.debugpy'] : id === 'rust' ? ['vadimcn.vscode-lldb'] : ['vadimcn.vscode-lldb', 'ms-vscode.cpptools'];
        if (!needed.some(one => vscode.extensions.getExtension(one) !== undefined)) {
            throw new Skipped(`${needed.join(' or ')} is not installed in this Visual Studio Code: ${process.env.CHELPER_E2E_EXTENSIONS ?? ''}`);
        }
        // A test that a program of the task makes is no file: a run reports it, and the Debug profile on it
        // has the tester leave it, for the solution to read under the debugger. Three tests, each of one
        // case whose first number is the number of the test, and the second of them is debugged.
        const workspace = Workspace.detect(root);
        assert.ok(workspace, 'the folder is a project');
        const generator = tasks.createPart(workspace, task, 'extra_tests');
        fs.writeFileSync(generator, id === 'python'
            ? 'import sys\nif len(sys.argv) < 2:\n    print(3)\nelse:\n    print(1)\n    print(sys.argv[1], 100)\n'
            : id === 'cpp'
                ? '#include <iostream>\nint main(int argc, char** argv) {\n    if (argc < 2) {\n        std::cout << 3 << std::endl;\n        return 0;\n    }\n' +
                    '    std::cout << 1 << "\\n" << argv[1] << " 100\\n";\n}\n'
                : 'fn main() {\n    match std::env::args().nth(1) {\n        None => println!("3"),\n        Some(number) => println!("1\\n{number} 100"),\n    }\n}\n');
        const line = data.edits[data.edits.length - 1].replace.split('\n').filter(text => text.trim() !== '').pop()!;
        const breakpoint = new vscode.SourceBreakpoint(new vscode.Location(vscode.Uri.file(main), new vscode.Position(read(main).split('\n').indexOf(line), 0)));
        const debugged = new Debugged();
        const started: vscode.DebugSession[] = [];
        const starting = vscode.debug.onDidStartDebugSession(session => {
            if (session.parentSession === undefined) {
                started.push(session);
            }
        });
        try {
            await api.runProfile('run', [task], []);
            const second = `${task}/:Extra test 2`;
            assert.ok([1, 2, 3].every(number => api.tests().includes(`${task}/:Extra test ${number}`)),
                `the generated tests are in the view once a run has reported them: ${api.tests().join(', ')}; ${api.lastRun().output.slice(-2000)}`);
            assert.deepEqual(api.failedTests(), [], `the generated tests pass: ${api.lastRun().output.slice(-2000)}`);
            vscode.debug.addBreakpoints([breakpoint]);
            await api.runProfile('debug', [second], []);
            // the solution has read the second test, and no other: what it holds where it prints the sum
            assert.equal(Number(await debugged.valueAt(0, 'a', 10 * MINUTE)), 2, 'a of the generated test');
            assert.equal(Number(await debugged.valueAt(0, 'b', MINUTE)), 100, 'b of the generated test');
            assert.equal(started.length, 1, `one session: ${started.map(session => session.name).join(', ')}`);
            assert.equal(started[0].configuration.name, `CHelper: ${task}`, 'the session that was started');
            const file = /"((?:[^"\\]|\\.)*extra\.in)"/.exec(JSON.stringify(started[0].configuration));
            assert.ok(file, `the solution reads the generated test: ${JSON.stringify(started[0].configuration)}`);
            const left = JSON.parse(`"${file[1]}"`);
            assert.equal(read(left), '1\n2 100\n', 'the test that was left is the second one');
            // what it reads is kept while it is debugged: the file beside its directory says so
            assert.ok(fs.existsSync(path.dirname(left) + '.in_use'), `the directory of the test is said to be read from: ${path.dirname(left)}`);
            await debugged.proceed(0);
            await until('the program ends', () => debugged.ended, MINUTE);
            assert.equal(debugged.stops.length, 1, 'the stops: the test has one case');
            if (debugged.exitCode !== undefined) {
                assert.equal(debugged.exitCode, 0, `the program ends well; the debugger said: ${debugged.output.join('').slice(-2000)}`);
            }
            await until('what the session read is let go of', () => !fs.existsSync(path.dirname(left) + '.in_use'), MINUTE);
            // A test that is not there any more, the program having one test now, is not debugged: the run
            // that comes before the debugger leaves nothing, and no session is started.
            fs.writeFileSync(generator, fs.readFileSync(generator, 'utf8').replace('3', '1'));
            const said = api.notDebugged().length;
            await api.runProfile('debug', [second], []);
            assert.equal(started.length, 1, `no session for a generated test that is not there: ${started.map(session => session.name).join(', ')}`);
            assert.deepEqual(api.notDebugged().slice(said).map(message => /left no test/.test(message) && /there is no generated test 2/.test(message)), [true],
                `why it was not debugged: ${api.notDebugged().slice(said).join(' | ')}`);
            const kept = path.dirname(path.dirname(left));
            assert.deepEqual(fs.readdirSync(kept).filter(name => name.endsWith('.in_use')), [], 'nothing is said to be read from');
            // nor is one of a project whose tester is older than generated tests that are run by their numbers
            const tester = path.join(root, ...(id === 'cpp' ? ['tools', 'tester.cpp'] : id === 'python' ? ['tools', 'chelper.py'] : ['tester', 'src', 'test_set.rs']));
            const current = fs.readFileSync(tester);
            const modified = fs.statSync(tester).mtime;
            fs.writeFileSync(tester, current.toString('utf8').split('CHELPER_EXTRA_TESTS').join('CHELPER_EXTRA_NOTHING'));
            try {
                await api.runProfile('debug', [second], []);
                assert.equal(started.length, 1, `no session with a tester that is older: ${started.map(session => session.name).join(', ')}`);
                assert.deepEqual(api.notDebugged().slice(said + 1).map(message => /older than this extension/.test(message)), [true],
                    `why it was not debugged: ${api.notDebugged().slice(said + 1).join(' | ')}`);
            } finally {
                fs.writeFileSync(tester, current);
                fs.utimesSync(tester, modified, modified);
            }
        } finally {
            starting.dispose();
            vscode.debug.removeBreakpoints([breakpoint]);
            if (!debugged.ended && started.length > 0) {
                await vscode.debug.stopDebugging();
            }
            debugged.dispose();
            fs.rmSync(generator, { force: true });
        }
    });

    if (id === 'python') {
        // the Python of the machine, as the extension calls it where the project does not say
        const python = defaultPython();

        await step('submit', async () => {
            // a program of the walk for the submitter: it writes down what it was started with, where, and
            // what is in the file it was given
            const marker = path.join(work, 'submitted.json');
            const script = path.join(work, 'submitter.py');
            fs.writeFileSync(script, [
                'import json, os, sys',
                'with open(sys.argv[-1], encoding="utf-8", newline="") as given:',
                '    source = given.read()',
                `with open(${JSON.stringify(marker)}, "w", encoding="utf-8", newline="") as marker:`,
                '    json.dump({"arguments": sys.argv[1:], "directory": os.getcwd(), "source": source}, marker)',
                '',
            ].join('\n'));
            configure({ submitterCommand: `"${python}" "${script}"` });
            // the address of a site the submitter knows; the one of the scenario is of none
            const url = 'https://codeforces.com/contest/1/problem/A';
            const described = path.join(root, data.taskDirectory, 'task.json');
            fs.writeFileSync(described, JSON.stringify({ ...JSON.parse(fs.readFileSync(described, 'utf8')), url }, null, 2));
            const workspace = Workspace.detect(root);
            assert.ok(workspace, 'the folder is a project');
            const language = workspace.settings.submitLanguage;
            assert.match(language, /\S/, 'the project says what the language is called where it is submitted');
            await showMain();
            const before = ended.length;
            const command = await execute<string[] | undefined>('chelper.submit');
            assert.ok(Array.isArray(command), `Submit Solution resolves to the command it started, not to ${JSON.stringify(command)}`);
            const file = command[command.length - 1];
            assert.deepEqual(command, [python, script, url, language, file], 'the command of the submitter');
            assert.match(file, /^build\/chelper\/\d+\/main\.py$/, 'the file that is submitted is one of its own, from the root of the project');
            assert.equal(await terminalEnd(`submit ${task}`, before), 0, 'what the submitter ended with');
            const submitted: { arguments: string[]; directory: string; source: string } = JSON.parse(fs.readFileSync(marker, 'utf8'));
            assert.deepEqual(submitted.arguments, [url, language, file], 'what the submitter was started with');
            const same = (one: string) => process.platform === 'win32' ? fs.realpathSync(one).toLowerCase() : fs.realpathSync(one);
            assert.equal(same(submitted.directory), same(root), 'where the submitter was started');
            // the file it was given is the submission of the task: of its solution as it is, with what it uses put in
            const source = submitted.source.replace(/\r/g, '');
            assert.equal(source, read(path.join(root, file)), 'what the submitter read');
            assert.ok(source.includes(MARKER), `the submission is of the solution as it is now:\n${source}`);
            for (const text of data.submissionHas) {
                assert.ok(source.includes(text), `the submission has ${JSON.stringify(text)}:\n${source}`);
            }
            for (const text of data.submissionLacks) {
                assert.ok(!source.includes(text), `the submission has no ${JSON.stringify(text)}:\n${source}`);
            }
            await vscode.env.clipboard.writeText('');
            await execute('chelper.copySubmission');
            assert.equal((await vscode.env.clipboard.readText()).replace(/\r/g, ''), source, 'it is what Copy Submission copies');
        });

        await step('log in', async () => {
            // the submitter is asked to log in, with the name of the judge, in the folder of the project
            const marker = path.join(work, 'logged.json');
            const script = path.join(work, 'login.py');
            fs.writeFileSync(script, [
                'import json, os, sys',
                `with open(${JSON.stringify(marker)}, "w", encoding="utf-8") as marker:`,
                '    json.dump({"arguments": sys.argv[1:], "directory": os.getcwd()}, marker)',
                '',
            ].join('\n'));
            configure({ submitterCommand: `"${python}" "${script}"` });
            assert.equal(await execute('chelper.login', 'no such judge'), undefined, 'a judge that is none is not logged in to');
            const before = ended.length;
            const command = await execute<string[] | undefined>('chelper.login', 'codechef');
            assert.deepEqual(command, [python, script, 'login', 'codechef'], 'the command of the login');
            assert.equal(await terminalEnd('log in to CodeChef', before), 0, 'what the submitter ended with');
            const logged: { arguments: string[]; directory: string } = JSON.parse(fs.readFileSync(marker, 'utf8'));
            assert.deepEqual(logged.arguments, ['login', 'codechef'], 'what the submitter was started with');
            const same = (one: string) => process.platform === 'win32' ? fs.realpathSync(one).toLowerCase() : fs.realpathSync(one);
            assert.equal(same(logged.directory), same(root), 'where the submitter was started');
            // it is among the commands of the palette, as every command that is registered for one is
            assert.ok(extension.packageJSON.contributes.menus.commandPalette.some((entry: { command: string }) => entry.command === 'chelper.login'));
        });

        await step('run in terminal', async () => {
            // a task whose solution reads what is typed: it is run in a terminal, and what is typed there reaches it
            const name = 'typed';
            const solution = mainOf(name);
            const marker = path.join(work, 'typed.txt');
            assert.equal(await post(port, 'json\n' + JSON.stringify({
                name: 'Typed', group: scenario.task.group, url: '', interactive: true, timeLimit: 2000, testType: 'single',
                tests: [{ input: '', output: '' }], input: { type: 'stdin' }, output: { type: 'stdout' },
            })), 200);
            await until('the solution of the new task is open', () => vscode.window.activeTextEditor?.document.uri.fsPath === solution);
            const workspace = Workspace.detect(root);
            assert.ok(workspace, 'the folder is a project');
            assert.equal(tasks.interaction(workspace, name).interaction, 'CONSOLE', 'how the task says it is interacted with');
            // the solution writes down what it read, and prints the number doubled
            const document = await vscode.workspace.openTextDocument(vscode.Uri.file(solution));
            const change = new vscode.WorkspaceEdit();
            change.replace(document.uri, new vscode.Range(new vscode.Position(0, 0), document.positionAt(document.getText().length)), [
                'import sys',
                'word = sys.stdin.readline().strip()',
                'number = int(sys.stdin.readline())',
                `with open(${JSON.stringify(marker)}, "w", encoding="utf-8") as marker:`,
                '    marker.write(word + "|" + str(number))',
                'print(number * 2, flush=True)',
                '',
            ].join('\n'));
            assert.ok(await vscode.workspace.applyEdit(change), 'the edit is made');
            await vscode.window.showTextDocument(document);
            const before = ended.length;
            const open = [...vscode.window.terminals];
            // not saved yet: the command is to do that
            const command = await execute<string[] | undefined>('chelper.runInTerminal');
            assert.deepEqual(command, [python, 'tools/chelper.py', 'run', name], 'the command that was started in the terminal');
            assert.ok(read(solution).includes('number * 2'), 'the solution was saved before the run');
            const running = () => vscode.tasks.taskExecutions.find(execution => execution.task.name === name);
            // the terminal of a task is one of the terminals of the window, if the editor shows it to extensions
            let note: string | undefined;
            await until('the terminal of the run is there', () => vscode.window.terminals.some(one => !open.includes(one)), 20 * SECOND)
                .catch(() => undefined);
            const terminal = vscode.window.terminals.find(one => !open.includes(one));
            if (terminal === undefined) {
                note = 'nothing was typed to the run: its terminal is not among the terminals the editor shows to an extension (' +
                    `${vscode.window.terminals.map(one => one.name).join(', ')}); the run was ended instead`;
                assert.ok(running() !== undefined || ended.slice(before).some(one => one.name === name), 'the program was started in a terminal');
                running()?.terminate();
                await terminalEnd(name, before);
            } else {
                terminal.sendText('first');
                terminal.sendText('21');
                await until(`the solution has read what was typed in the terminal ${terminal.name}`,
                    () => fs.existsSync(marker) && fs.readFileSync(marker, 'utf8') !== '', MINUTE);
                assert.equal(fs.readFileSync(marker, 'utf8'), 'first|21', 'what the solution read');
                assert.equal(await terminalEnd(name, before), 0, 'what the run ended with: the solution ended well');
            }
            // Run Task does the same for such a task, and resolves to nothing: there is no result to give.
            // Nothing is typed to this one: it is there, waiting, and is ended
            const again = ended.length;
            assert.equal(await execute('chelper.run'), undefined, 'Run Task of a task that is typed to');
            await until('Run Task has started the program in a terminal', () => running() !== undefined || ended.length > again);
            running()?.terminate();
            await terminalEnd(name, again);
            await execute('chelper.archive', [name], 'delete');
            assert.deepEqual(fs.readdirSync(tasksDirectory), [task], `the tasks of the project: ${fs.readdirSync(tasksDirectory)}`);
            return note;
        });

        await step('library tests', async () => {
            // the task of the walk, which passes, is archived with its tests: it is kept as it is where the tests are
            configure({ enableUnitTests: 'true', testDirectory: 'library_tests' });
            await showMain();
            assert.equal(await execute('chelper.run'), true, 'the task passes before it is archived');
            await execute('chelper.archive', [task], 'solutionAndTests');
            assert.ok(!fs.existsSync(path.join(root, data.taskDirectory)), `the directory of the task, ${data.taskDirectory}, is gone`);
            const kept = path.join(root, 'library_tests', task);
            for (const file of [path.basename(data.main), 'task.json', 'tests/1.in', 'tests/1.ans']) {
                assert.ok(fs.statSync(path.join(kept, file), { throwIfNoEntry: false })?.isFile(), `library_tests/${task}/${file} is there`);
            }
            const output = path.join(kept, 'tests', '1.out');
            assert.ok(!fs.existsSync(output), 'what a run left is not kept');
            // Run the Tasks Kept as Tests: the command, what it ended with, and what the kept task printed for its test
            let before = ended.length;
            assert.deepEqual(await execute('chelper.libraryTests'), [python, 'tools/chelper.py', 'tests'], 'the command that was started in the terminal');
            assert.equal(await terminalEnd('tests', before), 0, 'what the tests ended with');
            assert.equal(read(output), scenario.output, 'the kept task was run on its test');
            // and it is the kept task that decides what they end with: with a wrong answer they fail
            const answer = path.join(kept, 'tests', scenario.wrong.test + '.ans');
            const right = fs.readFileSync(answer);
            fs.writeFileSync(answer, scenario.wrong.answer);
            try {
                before = ended.length;
                await execute('chelper.libraryTests');
                const code = await terminalEnd('tests', before);
                assert.ok(code !== undefined && code !== 0, `the tests fail when the kept task does; they ended with ${code}`);
            } finally {
                fs.writeFileSync(answer, right);
            }
            // what is kept at the end of the walk, of the interactions, is counted there: this one goes again
            fs.rmSync(kept, { recursive: true, force: true });
            configure({ enableUnitTests: 'false' });
        });
    }

    // The interactions of the scenario: tasks that are interacted with in every way there is, each case a
    // step. It is walked for Python, whose tester needs nothing built, and for the other languages only the
    // cases that are debugged (`runs`), a debugger being what differs here; ScenarioTest of the plugin walks it
    // for every language, with what New Task and Edit Task call, and this does what it does through what
    // the extension has commands for: the task comes from the browser, CHelper: Set Interactor gives it its
    // interactor, CHelper: Run Task runs it, and what the run came to is asked of the extension.
    const section = scenario.interactions;
    const paths = section?.languages[id];
    if (section !== undefined && paths !== undefined) {
        // the task the cases are about; null once the case that was to make it was passed over, with why
        let current: string | null = null;
        let passedOver: Skipped | LeftOut | null = null;
        // python3 in a command of the scenario is the Python of this machine
        const local = (command: string) => {
            const words = command.split(' ');
            return (words[0] === 'python3' ? [defaultPython(), ...words.slice(1)] : words).join(' ');
        };
        for (const [index, one] of section.cases.entries()) {
            if (id !== 'python' && one.runs === undefined) {
                continue;
            }
            await step(`interaction ${index + 1}: ${one.name}`, async () => {
                const what = `${id}, ${one.name}`;
                const creates = one.create !== undefined;
                // a case that has what this walk makes nothing of is not walked as if it had not, and is not
                // passed over either: the walk fails, until it is taught what that is
                const unknown = Object.keys(one).filter(key => !KNOWN.has(key));
                // and so is a way of interacting that the extension has no name for
                for (const key of ['interaction', 'is']) {
                    if (one[key] !== undefined && !tasks.INTERACTIONS.some(known => known.id === one[key])) {
                        unknown.push(`${key}: ${one[key]}`);
                    }
                }
                const lacking = (one.needs ?? []).find(need => !isThere(need === 'python3' ? defaultPython() : need));
                if (unknown.length > 0) {
                    throw new Error(`the walk does not know what ${unknown.map(key => JSON.stringify(key)).join(', ')} of the case is: ` +
                        'the case was not walked. KNOWN of suite.ts lists what a case may have');
                }
                let reason: Skipped | LeftOut | null = null;
                if (lacking === undefined && creates && one.interaction === 'CONSOLE') {
                    // the task is made, as it may be one that is kept as a test at the end; that it is not
                    // run is said below, once it is there
                } else if (one.kept === true) {
                    // a run as of a task kept as a test: the extension runs a task for the one who works on it
                    reason = new LeftOut('the case is of a task run as one kept as a test, which the extension does not do: ' +
                        'it runs a task for the one who works on it, and stops no run for its time');
                } else if (one.typed !== undefined || one.interaction === 'CONSOLE') {
                    // not for want of a tool: Run Task starts such a task in a terminal, and resolves to nothing
                    reason = new LeftOut('the solution is talked to in the console: Visual Studio Code runs such a task in a terminal, ' +
                        'where this walk can type nothing and is told nothing of the run');
                } else if (lacking !== undefined) {
                    reason = new Skipped(`${lacking} is not here`);
                } else if (!creates && current === null) {
                    const text = `the case before it, which makes its task, was passed over: ${passedOver?.message ?? 'there is none'}`;
                    reason = passedOver instanceof LeftOut ? new LeftOut(text) : new Skipped(text);
                }
                if (reason !== null) {
                    if (creates) {
                        current = null;
                        passedOver = reason;
                    }
                    throw reason;
                }
                const interaction = one.interaction;
                const command = local(one.command ?? '');
                if (one.create !== undefined) {
                    // from the browser, as the task of the walk: the description, and then how it is interacted with
                    current = null;
                    const directory = one.create.directory;
                    const solution = path.join(root, paths.main.split('{task}').join(directory));
                    assert.ok(!fs.existsSync(solution), `${what}: there is no task ${directory} yet`);
                    assert.equal(await post(port, 'json\n' + JSON.stringify({ ...section.task, name: one.create.name, interactive: one.create.interactive })), 200);
                    await until(`${what}: the solution of the new task, ${solution}, is open`,
                        () => vscode.window.activeTextEditor?.document.uri.fsPath === solution);
                    current = directory;
                    if (interaction !== undefined) {
                        assert.deepEqual(await execute('chelper.setInteractor', interaction, command, current), [], `${what}: what could not be done`);
                    }
                    // the solution is written, in the editor, and saved
                    const document = await vscode.workspace.openTextDocument(vscode.Uri.file(solution));
                    for (const edit of paths.edits) {
                        const text = document.getText();
                        const find = text.includes(edit.find) ? edit.find : edit.find.replace(/\n/g, '\r\n');
                        assert.equal(count(text, find), 1, `TODO the data of the scenario: interactions.languages.${id}.edits has the find text ` +
                            `${JSON.stringify(edit.find)}, which is not once in the solution:\n${text}`);
                        const change = new vscode.WorkspaceEdit();
                        change.replace(document.uri, new vscode.Range(document.positionAt(text.indexOf(find)), document.positionAt(text.indexOf(find) + find.length)),
                            edit.replace);
                        assert.ok(await vscode.workspace.applyEdit(change), `${what}: the edit is made`);
                    }
                    assert.ok(await document.save(), `${what}: the solution is saved`);
                } else if (interaction !== undefined) {
                    assert.deepEqual(await execute('chelper.setInteractor', interaction, command, current), [], `${what}: what could not be done`);
                }
                const name = current!;
                const where = (text: string) => path.join(root, text.split('{task}').join(name));
                // the project as the extension sees it now, for what it has no command to ask
                const workspace = Workspace.detect(root);
                assert.ok(workspace, 'the folder is a project');
                if (interaction !== undefined) {
                    assert.deepEqual(tasks.interaction(workspace, name), { interaction, externalInteractor: interaction === 'EXTERNAL' ? command : '' },
                        `${what}: how the task says it is interacted with`);
                }
                // what the plugin changes with Edit Task is the description and the files of the task here
                const described = path.join(where(paths.taskDirectory), 'task.json');
                // the memory a solution may use is a setting of the project: that of the case, and what a
                // project has without one for every other
                configure({ memoryLimit: String(one.memoryLimit ?? DEFAULT_MEMORY_LIMIT) });
                if (one.timeLimit !== undefined) {
                    fs.writeFileSync(described, JSON.stringify({ ...JSON.parse(fs.readFileSync(described, 'utf8')), timeLimit: one.timeLimit }, null, 2));
                }
                for (const part of one.parts ?? []) {
                    tasks.createPart(workspace, name, part);
                    assert.ok(fs.statSync(tasks.partFile(workspace, name, part)).isFile(), `${what}: the part ${part}`);
                }
                if (one.is !== undefined) {
                    assert.equal(tasks.interaction(workspace, name).interaction, one.is, `${what}: how the task says it is interacted with`);
                }
                const tests = where(paths.tests);
                if (one.input !== undefined) {
                    fs.writeFileSync(path.join(tests, '1.in'), one.input);
                }
                if (one.answer !== undefined) {
                    fs.writeFileSync(path.join(tests, '1.ans'), one.answer);
                }
                const part = one.part?.[id];
                if (part !== undefined) {
                    assert.ok(fs.statSync(where(part.file), { throwIfNoEntry: false })?.isFile(), `${what}: ${part.file} is the part the task was given`);
                    fs.writeFileSync(where(part.file), part.text);
                }
                const edit = one.partEdits?.[id];
                if (edit !== undefined) {
                    assert.ok(fs.statSync(where(edit.file), { throwIfNoEntry: false })?.isFile(), `${what}: ${edit.file} is the part the task was given`);
                    const text = fs.readFileSync(where(edit.file), 'utf8');
                    assert.equal(count(text, edit.find), 1, `${what}: ${edit.file} has ${JSON.stringify(edit.find)} once:\n${text}`);
                    fs.writeFileSync(where(edit.file), text.replace(edit.find, () => edit.replace));
                }
                for (const file of one.files ?? []) {
                    fs.writeFileSync(path.join(where(paths.taskDirectory), file.file), file.text);
                }
                // the output of an earlier run is not taken away here: that is the tester's, when the test starts
                if (one.stale !== undefined) {
                    fs.writeFileSync(path.join(tests, '1.out'), one.stale);
                }

                if (tasks.interaction(workspace, name).interaction === 'CONSOLE') {
                    throw new LeftOut('the task is talked to in the console by now: Visual Studio Code runs it in a terminal, ' +
                        'where this walk can type nothing and is told nothing of the run');
                }
                // a directory where the output of the test would be, with a file in it: it cannot be written, nor taken away
                const output = path.join(tests, '1.out');
                if (one.outDirectory === true) {
                    fs.rmSync(output, { recursive: true, force: true });
                    fs.mkdirSync(output, { recursive: true });
                    fs.writeFileSync(path.join(output, 'in the way'), '');
                }
                await vscode.window.showTextDocument(vscode.Uri.file(where(paths.main)));
                const started = Date.now();
                let result: unknown;
                try {
                    result = await execute(one.stress === true ? 'chelper.stress' : 'chelper.run');
                } finally {
                    if (one.stress === true) {
                        // the test a stress run kept is not one for the cases after this one
                        for (const kept of fs.readdirSync(tests).filter(file => file.startsWith('_'))) {
                            fs.rmSync(path.join(tests, kept), { recursive: true, force: true });
                        }
                    }
                    if (one.outDirectory === true) {
                        fs.rmSync(output, { recursive: true, force: true });
                    }
                }
                const took = (Date.now() - started) / SECOND;
                const ran = api.lastRun();
                const test = `${name}/1`;
                const said = `\nRun Task resolved to ${result}; failed: ${api.failedTests().join(', ')}; passed: ${api.passedTests().join(', ')}; ` +
                    `the command ended with ${ran.exitCode}; ${JSON.stringify(api.failures())}\n${ran.output}`;
                if (one.gone !== undefined) {
                    // a program that was to be gone with the run: stopped here if it is not, and then that is the failure
                    const file = path.join(where(paths.taskDirectory), one.gone);
                    assert.ok(fs.existsSync(file), `${what} wrote ${one.gone}:${said}`);
                    const left = Number(read(file).trim());
                    assert.ok(Number.isInteger(left) && left > 1, `${what}: ${one.gone} has the number of a program, not ${JSON.stringify(read(file))}`);
                    await until('the program that was left behind ends', () => !isRunning(left), 5 * SECOND).catch(() => undefined);
                    const there = isRunning(left);
                    if (there) {
                        try {
                            process.kill(left, 'SIGKILL');
                        } catch {
                            // it ended just now
                        }
                    }
                    assert.ok(!there, `${what}: the program that was left behind is still running:${said}`);
                }
                if (one.seconds !== undefined) {
                    assert.ok(took <= one.seconds, `${what} took ${took} s, and has ${one.seconds}:${said}`);
                }
                assert.equal(typeof one.passes, 'boolean', `TODO the data of the scenario: the case ${one.name} does not say whether it passes`);
                if (one.passes) {
                    assert.ok(result === true && ran.exitCode === 0 && api.passedTests().includes(test) && api.failedTests().length === 0,
                        `${what} passes:${said}`);
                } else {
                    // (a stress run is no test of the view: that it failed is what the command resolved to)
                    assert.ok(result === false && (one.stress === true || api.failedTests().includes(test)) && (ran.exitCode !== 0) === data.failedRunEndsWithError,
                        `${what} fails, and the run ends as a failed run does:${said}`);
                }
                // what this language says, where the languages or the systems differ
                let here: string[] = [];
                if (one.hasOn !== undefined) {
                    assert.deepEqual(Object.keys(one.hasOn).sort(), ['cpp', 'python', 'rust'], `${what}: hasOn is by language`);
                    const mine = one.hasOn[id];
                    if (Array.isArray(mine)) {
                        here = mine;
                    } else {
                        assert.deepEqual(Object.keys(mine).sort(), ['posix', 'windows'], `${what}: hasOn of a language is a list, or one for each kind of system`);
                        here = mine[process.platform === 'win32' ? 'windows' : 'posix'];
                    }
                }
                for (const has of [...(one.has ?? []), ...here]) {
                    assert.ok(ran.output.includes(has), `${what} says ${JSON.stringify(has)}:${said}`);
                }
                for (const lacks of one.lacks ?? []) {
                    assert.ok(!ran.output.includes(lacks), `${what} does not say ${JSON.stringify(lacks)}:${said}`);
                }
                if (one.out === null) {
                    assert.ok(!fs.existsSync(path.join(tests, '1.out')), `${what} leaves no 1.out:${said}`);
                } else if (one.out !== undefined) {
                    assert.equal(read(path.join(tests, '1.out')), one.out, `${what}: 1.out${said}`);
                }
                // Debug: the runs of the solution are debugged one after the other, each reading what it was sent
                const debuggers = id === 'python' ? ['ms-python.debugpy'] : id === 'rust' ? ['vadimcn.vscode-lldb'] : ['vadimcn.vscode-lldb', 'ms-vscode.cpptools'];
                if (one.runs !== undefined && !debuggers.some(needed => vscode.extensions.getExtension(needed) !== undefined)) {
                    throw new Skipped(`the runs are not debugged: ${debuggers.join(' or ')} is not installed in this Visual Studio Code`);
                }
                if (one.runs !== undefined) {
                    const runs = one.runs;
                    const names = runs.map((_, index) => `CHelper: ${name}, run ${index + 1}`);
                    let started: vscode.DebugSession[] = [];
                    let ended: string[] = [];
                    // the sessions as they started and ended: a run is debugged when the one before it is over
                    let order: string[] = [];
                    let codes: Record<string, number> = {};
                    const heard: string[] = [];
                    // a first run that is to be stopped is held where it starts: it would have ended before it is stopped
                    let held = false;
                    let holding: vscode.DebugSession | undefined;
                    let holdingThread: unknown;
                    // a first run that is to fail under its debugger, having ended well in the run before it
                    let failing = false;
                    // what the programs printed, as far as their debuggers pass it on, by session
                    const printed: Record<string, string> = {};
                    // how the programs ended, by session: the sessions of two Debugs are called the same
                    const codesOf: Record<string, number> = {};
                    // what a session is called here is what its configuration is: the editor numbers the sessions
                    // of configurations that are called the same
                    const called = (session: vscode.DebugSession): string => String(session.configuration.name ?? session.name);
                    const watching = [
                        vscode.debug.registerDebugConfigurationProvider('*', {
                            resolveDebugConfiguration: (_, configuration) => {
                                if (failing && configuration.name === names[0]) {
                                    // the first run is given, in the place of what it was sent, what the solution ends with 3 on
                                    const file = /"((?:[^"\\]|\\.)*1\.1\.in)"/.exec(JSON.stringify(configuration));
                                    assert.ok(file, `${what}: the first run reads a file: ${JSON.stringify(configuration)}`);
                                    fs.writeFileSync(JSON.parse(`"${file[1]}"`), 'second\n90\n');
                                }
                                return held && configuration.name === names[0] ? { ...configuration, stopOnEntry: true, stopAtEntry: true } : configuration;
                            },
                        }),
                        vscode.debug.registerDebugAdapterTrackerFactory('*', {
                            createDebugAdapterTracker: session => ({
                                onDidSendMessage: (message: { type?: string; event?: string; body?: Record<string, unknown> }) => {
                                    if (message.type === 'event' && message.event === 'exited') {
                                        codes[called(session)] = Number(message.body?.exitCode);
                                        codesOf[session.id] = Number(message.body?.exitCode);
                                    } else if (message.type === 'event' && message.event === 'output') {
                                        heard.push(String(message.body?.output ?? ''));
                                        if (message.body?.category === 'stdout') {
                                            printed[called(session)] = (printed[called(session)] ?? '') + String(message.body?.output ?? '');
                                        }
                                    } else if (message.type === 'event' && message.event === 'stopped' && session.parentSession === undefined) {
                                        holdingThread = message.body?.threadId;
                                        holding = session;
                                    }
                                },
                            }),
                        }),
                        vscode.debug.onDidStartDebugSession(session => {
                            if (session.parentSession === undefined) {
                                started.push(session);
                                order.push(`start ${called(session)}`);
                            }
                        }),
                        vscode.debug.onDidTerminateDebugSession(session => {
                            if (session.parentSession === undefined) {
                                ended.push(called(session));
                                order.push(`end ${called(session)}`);
                            }
                        }),
                    ];
                    const said = () => `; the debugger said: ${heard.join('').slice(-2000)}`;
                    const all = path.join(workspace.root, ...recordDirectory(workspace, name).split('/'));
                    try {
                        // what an earlier Debug left is not taken for what this one has, and goes
                        fs.mkdirSync(path.join(all, 'earlier_1'), { recursive: true });
                        fs.writeFileSync(path.join(all, 'earlier_1', `1.${runs.length + 1}.in`), 'left');
                        await vscode.window.showTextDocument(vscode.Uri.file(where(paths.main)));
                        if (runs.length > 1) {
                            // a first run that is stopped is the last: the second is not debugged
                            held = true;
                            assert.equal(await execute('chelper.debug'), true, `${what}: the debugger starts`);
                            await until(`${what}: the first run is held where it starts${said()}`, () => holding !== undefined, 10 * MINUTE);
                            held = false;
                            assert.equal(called(holding!), names[0], `${what}: the session that is held`);
                            await vscode.debug.stopDebugging(holding);
                            await until(`${what}: the run that was stopped is over${said()}`, () => ended.length > 0, MINUTE);
                            // (no session is the proof here, and one that were started would be there by now)
                            await new Promise(resolve => setTimeout(resolve, 5000));
                            assert.deepEqual(started.map(called), [names[0]], `${what}: no run after one that was stopped${said()}`);
                            started = [];
                            ended = [];
                            order = [];
                            codes = {};
                            if (one.name === 'run twice') {
                                // A first run that the one who debugs starts anew is that run still: the second is
                                // not debugged because the debugger of the first was ended for that, and it is once
                                // the first has ended well.
                                console.log(`    ${what}: a first run that is started anew`);
                                held = true;
                                holding = undefined;
                                assert.equal(await execute('chelper.debug'), true, `${what}: the debugger starts`);
                                await until(`${what}: the first run is held where it starts${said()}`, () => holding !== undefined, 10 * MINUTE);
                                holding = undefined;
                                await vscode.commands.executeCommand('workbench.action.debug.restart');
                                // (held once more where its debugger holds one that is started anew; one that lets it run sees it end)
                                await until(`${what}: the first run, started anew, is held or over${said()}`,
                                    () => holding !== undefined || order.includes(`start ${names[1]}`), 10 * MINUTE);
                                held = false;
                                const again = holding as vscode.DebugSession | undefined;
                                if (again !== undefined) {
                                    await new Promise(resolve => setTimeout(resolve, 5000));
                                    assert.ok(!started.map(called).includes(names[1]), `${what}: no second run while the first, started anew, is held: ${order.join(', ')}${said()}`);
                                    console.log(`    ${what}: the first run was started anew and held again: ${order.join(', ')}`);
                                    await again.customRequest('continue', { threadId: holdingThread });
                                } else {
                                    console.log(`    ${what}: the first run was started anew and ran to its end: ${order.join(', ')}`);
                                }
                                await until(`${what}: the second run follows the first that was started anew${said()}`, () => order.includes(`end ${names[1]}`), 10 * MINUTE);
                                assert.equal(started.map(called).filter(session => session === names[1]).length, 1, `${what}: one second run: ${order.join(', ')}${said()}`);
                                assert.equal(codes[names[1]], 0, `${what}: that run ends well${said()}`);
                                started = [];
                                ended = [];
                                order = [];
                                codes = {};
                                holding = undefined;
                            }
                            // A Debug that another Debug of the task takes the place of starts no session any more: its
                            // first run is held, the Debug after it goes through both of its runs meanwhile, and
                            // when the held one is over nothing comes of it. The sessions are alike by their names.
                            // (Not where the program of a task cannot be built while it runs, which is so of a Rust
                            // task on Windows: cargo writes the program anew, and Windows does not let go of one that runs.)
                            const rebuilt = !(process.platform === 'win32' && id === 'rust');
                            console.log(`    ${what}: a Debug that takes the place of one whose first run is held${rebuilt ? '' : ': not here'}`);
                            if (rebuilt) {
                            held = true;
                            holding = undefined;
                            assert.equal(await execute('chelper.debug'), true, `${what}: the debugger starts`);
                            await until(`${what}: the first run is held where it starts${said()}`, () => holding !== undefined, 10 * MINUTE);
                            held = false;
                            const earlier: vscode.DebugSession = holding!;
                            assert.equal(await execute('chelper.debug'), true, `${what}: the debugger starts once more, while the first run is held`);
                            await until(`${what}: the Debug that took the place of the first has debugged both runs${said()}`,
                                () => order.includes(`end ${names[1]}`), 10 * MINUTE);
                            // what the held run reads is still there, whatever the Debug after it has left since
                            const reads = /"((?:[^"\\]|\\.)*1\.1\.in)"/.exec(JSON.stringify(earlier.configuration));
                            assert.ok(reads && fs.existsSync(JSON.parse(`"${reads[1]}"`)), `${what}: what the held run reads is kept: ${reads?.[1]}`);
                            // The held run is let go, and ends well: a run that was stopped would be the last
                            // anyway, and this one is followed by none because its Debug is not the one of the task any more.
                            await earlier.customRequest('continue', { threadId: holdingThread });
                            await until(`${what}: the run that was held is over${said()}`, () => ended.filter(session => session === names[0]).length === 2, MINUTE);
                            await new Promise(resolve => setTimeout(resolve, 5000));
                            assert.deepEqual(started.map(called).sort(), [names[0], names[0], names[1]],
                                `${what}: the runs of the Debug that took the place, and none after the one that was held${said()}`);
                            // the second run read what the Debug it is of had left, not what the one before it had
                            const directory = (session: vscode.DebugSession) =>
                                /chelper_debug[\\/]+[^\\/]+[\\/]+([a-z0-9_]+)[\\/]+1\.[0-9]+\.in/.exec(JSON.stringify(session.configuration))?.[1];
                            const later = started.find(session => called(session) === names[0] && session.id !== earlier.id)!;
                            const second = started.find(session => called(session) === names[1])!;
                            assert.ok(directory(earlier) !== undefined && directory(later) !== undefined && directory(earlier) !== directory(later),
                                `${what}: every Debug has what its runs read in a directory of its own: ${directory(earlier)}, ${directory(later)}`);
                            assert.equal(directory(second), directory(later), `${what}: the second run is of the Debug that took the place`);
                            assert.equal(codes[names[1]], 0, `${what}: that run ends well${said()}`);
                            assert.deepEqual([codesOf[earlier.id], codesOf[later.id]], [0, 0],
                                `${what}: the run that was held ended well, as the first run of the Debug that took the place did${said()}`);
                            }
                            started = [];
                            ended = [];
                            order = [];
                            codes = {};
                            if (one.name === 'run twice') {
                                // A first run that fails under its debugger, by itself, is the last, the second
                                // being there to be debugged: what the debugger says of how it ended is heard.
                                console.log(`    ${what}: a first run that fails under its debugger`);
                                failing = true;
                                holding = undefined;
                                assert.equal(await execute('chelper.debug'), true, `${what}: the debugger starts`);
                                failing = false;
                                await until(`${what}: the first run, which fails, is over${said()}`, async () => {
                                    // (a debugger may hold a program where it ends itself with an error: it is let go)
                                    const paused = holding;
                                    if (paused !== undefined && ended.length === 0) {
                                        holding = undefined;
                                        await paused.customRequest('continue', { threadId: holdingThread }).then(() => undefined, () => undefined);
                                    }
                                    return ended.length > 0;
                                }, 10 * MINUTE);
                                await new Promise(resolve => setTimeout(resolve, 5000));
                                assert.deepEqual([started.map(called), codes[names[0]]], [[names[0]], 3], `${what}: no run after one that failed${said()}`);
                                started = [];
                                ended = [];
                                order = [];
                                codes = {};
                            }
                            for (const session of Object.keys(printed)) {
                                delete printed[session];
                            }
                        }
                        // (a Debug that is asked for while this one is still starting is not started: one at a time)
                        const asked = execute('chelper.debug');
                        assert.equal(await execute('chelper.debug'), false, `${what}: a second Debug while the first is starting`);
                        assert.equal(await asked, true, `${what}: the debugger starts`);
                        await until(`${what}: a session for every run has ended${said()}`, () => ended.length >= runs.length, 10 * MINUTE);
                        assert.deepEqual(order, names.flatMap(session => [`start ${session}`, `end ${session}`]), `${what}: the sessions, one after the other`);
                        // one directory, of this Debug, with a file for every run and no other
                        // (but for the file that says, while its last session is there, that it is read from)
                        const kept = fs.readdirSync(all).filter(entry => !entry.endsWith('.in_use'));
                        assert.equal(kept.length, 1, `${what}: what earlier Debugs left is gone: ${kept}`);
                        const recording = `${recordDirectory(workspace, name)}/${kept[0]}`;
                        // (beside them, where it is the tool of a Python project that is debugged, what says that a run came to its end)
                        // and what the solution printed in the run that came before the debugger, which is not left by the test
                        assert.deepEqual(fs.readdirSync(path.join(all, kept[0])).filter(file => !file.endsWith('.in.ended')).sort(),
                            [...runs.map((_, index) => `1.${index + 1}.in`), ...(runs.length > 1 ? ['1.out'] : [])], `${what}: the files`);
                        assert.deepEqual(recordedRuns(workspace, recording, '1').map(read), runs, `${what}: what the runs read`);
                        runs.forEach((_, index) => {
                            // every session was given the file of its own run for its input, and ended well
                            const session = started.find(candidate => called(candidate) === names[index]);
                            const file = recordedRun(workspace, recording, '1', index + 1);
                            assert.ok(JSON.stringify(session?.configuration).includes(JSON.stringify(file).slice(1, -1)),
                                `${what}: ${names[index]} reads ${file}: ${JSON.stringify(session?.configuration)}`);
                            assert.equal(codes[names[index]], 0, `${what}: ${names[index]} ends well${said()}`);
                        });
                        // where the debugger passes on what the program prints, the last run printed the output of the test
                        const answered = printed[names[runs.length - 1]];
                        if (answered === undefined) {
                            console.log(`    ${what}: the debugger passed on nothing of what ${names[runs.length - 1]} printed: not looked at`);
                        }
                        if (answered !== undefined && typeof one.out === 'string') {
                            assert.ok(answered.replace(/\r/g, '').includes(one.out.trim()), `${what}: what ${names[runs.length - 1]} printed: ${JSON.stringify(answered)}`);
                        }
                        if (runs.length > 1 && one.name === 'run twice') {
                            // A test that a program of the task makes, here the one that is in the file, is
                            // debugged run by run as a stored one is: a session for every run, each reading
                            // what the run before the debugger left of what it was sent.
                            const generator = tasks.createPart(workspace, name, 'extra_tests');
                            const literal = JSON.stringify(read(path.join(tests, '1' + workspace.settings.inputExtension)));
                            fs.writeFileSync(generator, id === 'python'
                                ? `import sys\nif len(sys.argv) < 2:\n    print(1)\nelse:\n    sys.stdout.write(${literal})\n`
                                : id === 'cpp'
                                    ? `#include <iostream>\nint main(int argc, char**) {\n    if (argc < 2) {\n        std::cout << 1 << std::endl;\n        return 0;\n    }\n    std::cout << ${literal};\n}\n`
                                    : `fn main() {\n    match std::env::args().nth(1) {\n        None => println!("1"),\n        Some(_) => print!("{}", ${literal}),\n    }\n}\n`);
                            try {
                                await api.runProfile('run', [name], []);
                                assert.ok(api.tests().includes(`${name}/:Extra test 1`), `${what}: the generated test is in the view: ${api.tests().join(', ')}`);
                                started = [];
                                ended = [];
                                order = [];
                                codes = {};
                                await api.runProfile('debug', [`${name}/:Extra test 1`], []);
                                await until(`${what}: a session for every run of the generated test has ended${said()}`, () => ended.length >= runs.length, 10 * MINUTE);
                                assert.deepEqual(order, names.flatMap(session => [`start ${session}`, `end ${session}`]), `${what}: the sessions of the generated test, one after the other`);
                                runs.forEach((sent, index) => {
                                    const session = started.find(candidate => called(candidate) === names[index]);
                                    const file = /"((?:[^"\\]|\\.)*extra\.[0-9]+\.in)"/.exec(JSON.stringify(session?.configuration));
                                    assert.ok(file && JSON.parse(`"${file[1]}"`).endsWith(`extra.${index + 1}.in`),
                                        `${what}: ${names[index]} reads what run ${index + 1} of the generated test was sent: ${JSON.stringify(session?.configuration)}`);
                                    assert.equal(read(JSON.parse(`"${file[1]}"`)), sent, `${what}: what run ${index + 1} of the generated test was sent`);
                                    assert.equal(codes[names[index]], 0, `${what}: ${names[index]} ends well on the generated test${said()}`);
                                });
                            } finally {
                                fs.rmSync(generator, { force: true });
                            }
                            started = [];
                            ended = [];
                            order = [];
                            codes = {};
                        }
                        if (runs.length > 1) {
                            // A project whose tester is older than this leaves nothing of the runs, and is not
                            // asked to: the solution is debugged as it was, in one session, reading the test.
                            const tester = path.join(workspace.root, ...(id === 'cpp' ? ['tools', 'tester.cpp']
                                : id === 'python' ? ['tools', 'chelper.py'] : ['tester', 'src', 'interactive.rs']));
                            const current = fs.readFileSync(tester, 'utf8');
                            assert.ok(current.includes('CHELPER_RUN_INPUTS'), `${what}: ${tester} leaves what the runs are sent`);
                            fs.writeFileSync(tester, current.split('CHELPER_RUN_INPUTS').join('CHELPER_NOT_YET'));
                            try {
                                started = [];
                                order = [];
                                assert.equal(await execute('chelper.debug'), true, `${what}: the debugger starts in a project whose tester is older`);
                                // (the solution makes little of a test it was to be sent after "first", and its
                                // debugger may hold it where it fails: the session is ended from here)
                                await until(`${what}: the session of a project whose tester is older has started${said()}`,
                                    () => started.length > 0, 10 * MINUTE);
                                await new Promise(resolve => setTimeout(resolve, 3000));
                                assert.deepEqual(started.map(called), [`CHelper: ${name}`], `${what}: one session, of the solution reading the test`);
                                const test = path.join(tests, '1' + workspace.settings.inputExtension);
                                assert.ok(JSON.stringify(started[0].configuration).includes(JSON.stringify(test).slice(1, -1)) ||
                                    JSON.stringify(started[0].configuration.args) === JSON.stringify(['debug', name, '1']),
                                    `${what}: the session reads the test: ${JSON.stringify(started[0].configuration)}`);
                            } finally {
                                fs.writeFileSync(tester, current);
                                await vscode.debug.stopDebugging();
                                await until(`${what}: the session of a project whose tester is older is over`,
                                    () => vscode.debug.activeDebugSession === undefined, MINUTE).catch(() => undefined);
                            }
                            // So is one of a project whose tester left nothing, though it is asked to: there is
                            // a file where the directory of what the runs read would be.
                            fs.rmSync(all, { recursive: true, force: true });
                            fs.writeFileSync(all, 'in the way');
                            try {
                                started = [];
                                order = [];
                                assert.equal(await execute('chelper.debug'), true, `${what}: the debugger starts where nothing can be left of the runs`);
                                await until(`${what}: the session of a task whose runs left nothing has started${said()}`, () => started.length > 0, 10 * MINUTE);
                                await new Promise(resolve => setTimeout(resolve, 3000));
                                assert.deepEqual(started.map(called), [`CHelper: ${name}`], `${what}: one session, of the solution reading the test`);
                            } finally {
                                fs.rmSync(all, { force: true });
                                await vscode.debug.stopDebugging();
                                await until(`${what}: the session of a task whose runs left nothing is over`,
                                    () => vscode.debug.activeDebugSession === undefined, MINUTE).catch(() => undefined);
                            }
                        }
                    } finally {
                        watching.forEach(one => one.dispose());
                        await vscode.debug.stopDebugging();
                    }
                }
            });
        }
    }

    // The tasks of the interactions that are kept as tests, and the `tests` action of the project, which runs
    // them: a kept task is not run on a test it has switched off, and the one that is talked to in the console
    // is not run at all, which is said.
    const kept = section?.kept;
    const keptData = kept?.languages[id];
    if (id === 'python' && section !== undefined && paths !== undefined && kept !== undefined && keptData !== undefined) {
        await step('the tasks kept as tests', async () => {
            const what = `${id}, the tasks kept as tests`;
            assert.deepEqual(Object.keys(kept).filter(key => !['tasks', 'languages', 'disabled', 'stuck'].includes(key)), [], `${what}: keys that are not known`);
            const where = (text: string, name: string) => path.join(root, text.split('{task}').join(name));
            const absent = kept.tasks.find(name => !fs.existsSync(where(paths.main, name)));
            if (absent !== undefined) {
                throw new Skipped(`the case that makes ${absent} was passed over`);
            }
            configure({ enableUnitTests: 'true', testDirectory: keptData.testDirectory });
            const workspace = Workspace.detect(root);
            assert.ok(workspace !== null && tasks.canArchiveWithTests(workspace), `${what}: the project keeps tasks as tests`);
            // a test that would fail and is switched off, as the description of the task says it
            const disabled = kept.disabled;
            if (disabled !== undefined) {
                assert.ok(!tasks.testNames(workspace, disabled.task).includes(disabled.test), `${what}: ${disabled.task} has no test ${disabled.test} yet`);
                const tests = where(paths.tests, disabled.task);
                fs.writeFileSync(path.join(tests, disabled.test + workspace.settings.inputExtension), disabled.input);
                fs.writeFileSync(path.join(tests, disabled.test + workspace.settings.answerExtension), disabled.answer);
                const description = tasks.loadToChange(workspace, disabled.task) ?? {};
                tasks.save(workspace, disabled.task, { ...description, disabledTests: [disabled.test] });
                assert.deepEqual(tasks.disabledTests(workspace, disabled.task), [disabled.test], what);
            }
            await execute('chelper.archive', kept.tasks, 'solutionAndTests');
            for (const name of kept.tasks) {
                assert.ok(!fs.existsSync(where(paths.taskDirectory, name)), `${what}: ${name} is archived`);
                assert.ok(fs.statSync(path.join(root, keptData.testDirectory, name, 'task.json'), { throwIfNoEntry: false })?.isFile(),
                    `${what}: ${name} is kept in ${keptData.testDirectory}`);
            }
            // the command of the scenario, in the root of the project; python3 there is the Python of this machine
            const [command, ...given] = keptData.command[0] === 'python3' ? [defaultPython(), ...keptData.command.slice(1)] : keptData.command;
            const environment = Object.fromEntries(Object.entries(process.env).filter(([key]) => !key.startsWith('CHELPER_')));
            const ran = cp.spawnSync(command, given, { cwd: root, encoding: 'utf8', env: environment, timeout: 5 * MINUTE });
            const output = plain((ran.stdout ?? '') + (ran.stderr ?? '')).replace(/\r/g, '');
            assert.equal(ran.status, 0, `${what}: ${command} ${given.join(' ')} ended with ${ran.status}${ran.error === undefined ? '' : ', ' + ran.error.message}:\n${output}`);
            for (const has of keptData.has) {
                assert.ok(output.includes(has), `${what} says ${JSON.stringify(has)}:\n${output}`);
            }
            // a kept task whose solution does not end on a test: nobody is there to stop it, so the run of
            // the kept tasks does, by the same command and with nothing in the environment that says so
            const stuck = kept.stuck;
            if (stuck !== undefined) {
                const directory = path.join(root, keptData.testDirectory, stuck.task);
                fs.writeFileSync(path.join(directory, 'tests', '1' + workspace.settings.inputExtension), stuck.input);
                const described = path.join(directory, 'task.json');
                fs.writeFileSync(described, JSON.stringify({ ...JSON.parse(fs.readFileSync(described, 'utf8')), timeLimit: stuck.timeLimit }));
                const started = Date.now();
                const again = cp.spawnSync(command, given, { cwd: root, encoding: 'utf8', env: environment, timeout: 5 * MINUTE });
                const took = (Date.now() - started) / SECOND;
                const said = plain((again.stdout ?? '') + (again.stderr ?? '')).replace(/\r/g, '');
                assert.ok(again.status !== 0 && again.status !== null, `${what}, one of them stuck: the run fails, and ended with ${again.status}:\n${said}`);
                assert.ok(took <= stuck.seconds, `${what}, one of them stuck: took ${took} s:\n${said}`);
                for (const has of stuck.has) {
                    assert.ok(said.includes(has), `${what}, one of them stuck, says ${JSON.stringify(has)}:\n${said}`);
                }
            }
        });
    }

    terminals.dispose();
    const failed = steps.filter(result => result.status === 'failed');
    if (failed.length > 0) {
        throw new Error(`${id}: ${failed.map(result => `${result.step}: ${result.note}`).join('\n')}`);
    }
}
