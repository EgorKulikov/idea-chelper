import * as assert from 'node:assert/strict';
import * as cp from 'child_process';
import * as fs from 'fs';
import * as http from 'http';
import * as path from 'path';
import * as vscode from 'vscode';
import { defaultPython } from '../../src/commands';

/**
 * The walk of ../../../e2e/scenario.json in the window Visual Studio Code has started with the extension
 * on an empty folder, for the language run.ts names, and after it a debugging session on the task and,
 * for Python, a task that is run twice and the Testing view itself: runs that are started by its own
 * commands and by what its profiles call, of all the tests, of one, and of a task less a test. The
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

interface Scenario {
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

    const extension = vscode.extensions.all.find(candidate => candidate.packageJSON.name === 'chelper')!;
    assert.ok(extension, 'the extension is there');
    const api: Api = await extension.activate();
    /** The stored tests of the task as the extension names them. */
    const stored = scenario.task.tests.map((_, index) => `${task}/${index + 1}`);
    const execute = <T>(command: string, ...given: unknown[]) => vscode.commands.executeCommand<T>(command, ...given);
    const showMain = async () => {
        await vscode.window.showTextDocument(vscode.Uri.file(main));
    };

    await step('1. set up', async () => {
        const all = await vscode.commands.getCommands(true);
        for (const command of extension.packageJSON.contributes.commands) {
            assert.ok(all.includes(command.command), command.command + ' is registered');
        }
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
        // a page that is open in the browser can post there too: it is refused, and no task comes of it
        for (const origin of ['https://evil.example', 'null']) {
            assert.equal(await post(port, JSON.stringify({ ...scenario.task, name: 'From a page', url: '' }), origin), 403, `a post of ${origin}`);
        }
        await new Promise(resolve => setTimeout(resolve, SECOND));
        assert.deepEqual(fs.readdirSync(path.join(root, 'tasks')), [task], 'the tasks of the project');
        assert.equal(vscode.window.activeTextEditor?.document.uri.fsPath, main);
        assert.ok(!read(main).includes('$'), `no $ is left in ${data.main}`);
        // the caret is told of a moment after the editor is
        const editor = vscode.window.activeTextEditor!;
        const caret = () => editor.document.lineAt(editor.selection.active.line).text + '|' + editor.selection.active.character;
        await until('the caret is in the solution', () => caret() === '    |4', 5 * SECOND).catch(() => undefined);
        assert.equal(caret(), '    |4', 'the line of the caret and where in it the caret is');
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
        assert.ok(!fs.existsSync(path.join(root, 'tasks', task)), 'the directory of the task is gone');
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
            if (fs.existsSync(path.join(root, 'tasks', 'twice'))) {
                await execute('chelper.archive', ['twice'], 'delete');
            }
            assert.deepEqual(fs.readdirSync(path.join(root, 'tasks')), [task], 'the tasks of the project');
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
            await new Promise(resolve => setTimeout(resolve, SECOND));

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
                assert.ok(Array.isArray(configuration.args) && configuration.args.length === 2 && configuration.args[0] === '<' &&
                    path.basename(String(configuration.args[1])) === '2.in', `the solution reads the test: ${JSON.stringify(configuration.args)}`);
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

    const failed = steps.filter(result => result.status === 'failed');
    if (failed.length > 0) {
        throw new Error(`${id}: ${failed.map(result => `${result.step}: ${result.note}`).join('\n')}`);
    }
}
