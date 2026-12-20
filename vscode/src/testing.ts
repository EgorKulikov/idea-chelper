import * as cp from 'child_process';
import * as vscode from 'vscode';
import * as path from 'path';
import { Workspace } from './workspace';
import * as tasks from './tasks';
import { generatedItem, kill, runCommand, testerEnvironment, testsLeft } from './commands';
import { Printed, lineReader, parseMessage, plain, storedTest } from './teamcity';

/** What a test that failed was reported with. */
export interface Failure {
    /** The test as the tree names it, `<task>/<test>`. */
    test: string;
    message: string;
    /** Of a wrong answer: what was expected, and what the solution printed. */
    expected?: string;
    actual?: string;
}

/** What a run of a task came to: the tests it reported as failed and as passed, as the tree names them. */
export interface Outcome {
    passed: boolean;
    failedTests: string[];
    passedTests: string[];
    failures: Failure[];
    /** What the command of the run ended with; null if it was not started, or was ended by a signal. */
    exitCode: number | null;
    /**
     * What it printed, line by line, without the colours. Of a run that printed more than is kept, see
     * Printed of teamcity.ts, the first and the last of it, with a line between them that says so.
     */
    output: string;
}

/**
 * How long what a run printed is waited for once its program has ended, in milliseconds: a program that
 * outlives it, and was not ended with it, may keep its output open for as long as it likes.
 */
export const DRAIN = 1000;

/** A run of a task that is under way. */
interface Running {
    outcome: Promise<Outcome>;
    /** Stops it, the programs it started with it. With `why`, that is said in its output first. */
    cancel(why?: string): void;
}

/** What is said of a task that reads what is typed, where nothing can be typed. */
export function consoleMessage(task: string): string {
    return `${task} is interactive and has no interactor: its solution reads what you type. ` +
        'It is not run here: use "CHelper: Run in Terminal".';
}

/**
 * The tasks of the project and their tests in the Testing view. A run starts the command of the project
 * that runs a task, see commands.ts; its tester reports the tests as service messages, and those become
 * the results. The tests that a task makes as it runs (generated tests, a stress run) appear when they
 * are reported.
 */
export class Testing implements vscode.Disposable {
    readonly controller: vscode.TestController;
    private readonly disposables: vscode.Disposable[] = [];
    private refreshing: NodeJS.Timeout | undefined;
    /**
     * The tests that failed in the run that was started last, as the tree names them: `<task>/<test>`.
     * A run of several tasks has the failed tests of all of them.
     */
    lastFailed: string[] = [];
    /** The tests that passed in the run that was started last, named the same way. */
    lastPassed: string[] = [];
    /** What the failed tests of that run were reported with. */
    lastFailures: Failure[] = [];
    /** What the command of the task that was run last ended with, and what the tasks of that run printed. */
    lastExitCode: number | null = null;
    lastOutput = '';
    /** How many runs have ended, however they were started. */
    finished = 0;
    private readonly profiles: Record<'run' | 'debug', vscode.TestRunProfile>;
    /**
     * The runs under way, by project and task. A task is run once at a time: its runs write the same
     * files, the results of its tests and what its build makes. Who asks for a task to be run while it is
     * running has that run stopped, and a run of its own once it is gone: nothing stops a solution for
     * taking too long, so the run under way may be of a solution that never ends, and the one who asks
     * has changed the solution since. Nobody is given what the earlier run came to.
     */
    private readonly running = new Map<string, Running>();
    /**
     * For every task that was asked to be run, the number of the request that asked last. Of those that
     * wait for a run of the task to be gone, only that one starts its own.
     */
    private readonly asked = new Map<string, number>();
    /** For every task, the requests that wait for a run of it to be gone, by their numbers. */
    private readonly waiting = new Map<string, Set<number>>();
    private requests = 0;
    /**
     * Whether the runs were stopped for good, as the window goes: nothing is started from then on. A run
     * that waited for another to end, and a run of several tasks that has more of them to go, would start
     * a program just when the ones there were have been ended.
     */
    private stopped = false;

    /**
     * @param workspace the project as it is now, or null
     * @param debug starts the debugger on a task, reading a test
     */
    constructor(private readonly workspace: () => Workspace | null,
                private readonly debug: (task: string, test: string | null, extra?: number) => Thenable<unknown>) {
        this.controller = vscode.tests.createTestController('chelper', 'CHelper');
        this.controller.refreshHandler = () => this.refresh();
        this.profiles = {
            run: this.controller.createRunProfile('Run', vscode.TestRunProfileKind.Run, (request, token) => this.run(request, token), true),
            debug: this.controller.createRunProfile('Debug', vscode.TestRunProfileKind.Debug, async request => {
                // (the task, and all that comes after it: what a run reported a test as may have a `/` in it)
                const id = request.include?.[0]?.id ?? '';
                const [task, test] = id.includes('/') ? [id.slice(0, id.indexOf('/')), id.slice(id.indexOf('/') + 1)] : [id, undefined];
                if (task) {
                    // (a generated test, which a run has reported, is debugged by its number: there is no file
                    // of it; and no stored test is called so: an item of one has its file)
                    const reported = request.include?.[0]?.uri === undefined && test !== undefined && test.startsWith(':');
                    const extra = reported ? generatedItem(test!.slice(1)) : undefined;
                    if (extra === null) {
                        vscode.window.showWarningMessage(`${test!.slice(1)} of ${task} is no test that is there: nothing is debugged.`);
                        return;
                    }
                    await this.debug(task, test === undefined || test.startsWith(':') ? null : test, extra);
                }
            }, true),
        };
        const watcher = vscode.workspace.createFileSystemWatcher('**/*');
        const changed = (uri: vscode.Uri) => {
            const workspace = this.workspace();
            if (workspace !== null && !path.relative(workspace.tasks, uri.fsPath).startsWith('..') && !uri.fsPath.endsWith('.out')) {
                this.refreshSoon();
            }
        };
        watcher.onDidCreate(changed);
        watcher.onDidDelete(changed);
        this.disposables.push(this.controller, watcher);
        this.refresh();
    }

    dispose(): void {
        clearTimeout(this.refreshing);
        // a run is a group of programs of its own, which would go on without the window; and none is started after this
        this.stopped = true;
        this.cancelAll();
        this.disposables.forEach(disposable => disposable.dispose());
    }

    /** Stops every run that is under way. */
    cancelAll(): void {
        for (const running of [...this.running.values()]) {
            running.cancel();
        }
    }

    /**
     * Stops every run that is under way, for good: no run is started after this, by who waited for one of
     * them or by anyone else. Resolves when the runs have ended.
     */
    async stop(): Promise<void> {
        // before anything is cancelled: who waits for a run that is cancelled wakes to this
        this.stopped = true;
        const outcomes = [...this.running.values()].map(running => running.outcome.catch(() => undefined));
        this.cancelAll();
        await Promise.all(outcomes);
    }

    /** The tests the tree has, each by its name there, `<task>/<test>`. */
    tests(): string[] {
        const result: string[] = [];
        this.controller.items.forEach(task => task.children.forEach(test => result.push(test.id)));
        return result;
    }

    /**
     * Calls what a profile of the Testing view calls, with the tests of those names (`<task>` or
     * `<task>/<test>`) to run, all of them without it, and the ones to leave out. For the tests of the
     * extension: the view has no command that leaves a test out.
     */
    async runProfile(kind: 'run' | 'debug', include: string[] | undefined, exclude: string[]): Promise<void> {
        this.refresh();
        const item = (id: string): vscode.TestItem => {
            const slash = id.indexOf('/');
            const found = slash === -1 ? this.controller.items.get(id) : this.controller.items.get(id.slice(0, slash))?.children.get(id);
            if (found === undefined) {
                throw new Error(`The Testing view has no ${id}`);
            }
            return found;
        };
        const request = new vscode.TestRunRequest(include?.map(item), exclude.map(item), this.profiles[kind]);
        const source = new vscode.CancellationTokenSource();
        try {
            await this.profiles[kind].runHandler(request, source.token);
        } finally {
            source.dispose();
        }
    }

    refreshSoon(): void {
        clearTimeout(this.refreshing);
        this.refreshing = setTimeout(() => this.refresh(), 300);
    }

    /** Makes the tree what the project has: a task for every task, and under it its stored tests. */
    refresh(): void {
        const workspace = this.workspace();
        const names = workspace?.taskNames() ?? [];
        this.controller.items.forEach(item => {
            if (!names.includes(item.id)) {
                this.controller.items.delete(item.id);
            }
        });
        if (workspace === null) {
            return;
        }
        for (const name of names) {
            const item = this.taskItem(workspace, name);
            const tests = tasks.testNames(workspace, name);
            item.children.forEach(child => {
                // a test that was reported by a run stays until the next run
                if (child.uri !== undefined && !tests.includes(child.id.slice(name.length + 1))) {
                    item.children.delete(child.id);
                }
            });
            tests.forEach((test, index) => this.testItem(workspace, item, test).sortText = String(index).padStart(6, '0'));
        }
    }

    taskItem(workspace: Workspace, task: string): vscode.TestItem {
        let item = this.controller.items.get(task);
        if (item === undefined) {
            item = this.controller.createTestItem(task, task, vscode.Uri.file(workspace.mainFile(task)));
            this.controller.items.add(item);
        }
        const described = tasks.load(workspace, task);
        item.description = typeof described?.name === 'string' && described.name !== task ? described.name : undefined;
        return item;
    }

    private testItem(workspace: Workspace, parent: vscode.TestItem, test: string): vscode.TestItem {
        const id = `${parent.id}/${test}`;
        let item = parent.children.get(id);
        if (item === undefined) {
            const input = path.join(workspace.taskDirectory(parent.id), 'tests', test + workspace.settings.inputExtension);
            item = this.controller.createTestItem(id, 'Test ' + test, vscode.Uri.file(input));
            item.range = new vscode.Range(0, 0, 0, 0);
            parent.children.add(item);
        }
        return item;
    }

    /** A test that is not a file: it is there once it is reported, after the stored ones. */
    private reportedItem(parent: vscode.TestItem, name: string): vscode.TestItem {
        const id = `${parent.id}/:${name}`;
        let item = parent.children.get(id);
        if (item === undefined) {
            item = this.controller.createTestItem(id, name);
            item.sortText = 'z' + name.replace(/\d+/g, digits => digits.padStart(6, '0'));
            parent.children.add(item);
        }
        return item;
    }

    /** Runs what was asked for: whole tasks, or the chosen stored tests of one. */
    private async run(request: vscode.TestRunRequest, token: vscode.CancellationToken): Promise<void> {
        const workspace = this.workspace();
        if (workspace === null || this.stopped) {
            return;
        }
        this.refresh();
        const chosen = new Map<string, string[] | undefined>();
        const included: vscode.TestItem[] = [];
        if (request.include === undefined) {
            this.controller.items.forEach(item => included.push(item));
        } else {
            included.push(...request.include);
        }
        const excluded = new Set((request.exclude ?? []).map(item => item.id));
        for (const item of included) {
            if (excluded.has(item.id)) {
                continue;
            }
            const slash = item.id.indexOf('/');
            if (slash === -1) {
                const task = item.id;
                chosen.set(task, testsLeft(workspace, task, name => excluded.has(`${task}/${name}`)));
                continue;
            }
            const task = item.id.slice(0, slash);
            const test = item.id.slice(slash + 1);
            // a test that a run made cannot be run by itself, and a task that is run whole has it all
            if (test.startsWith(':') || (chosen.has(task) && chosen.get(task) === undefined)) {
                continue;
            }
            chosen.set(task, [...(chosen.get(task) ?? []), test]);
        }
        const run = this.controller.createTestRun(request);
        const failed: string[] = [];
        const passed: string[] = [];
        const failures: Failure[] = [];
        this.lastFailed = failed;
        this.lastPassed = passed;
        this.lastFailures = failures;
        this.lastExitCode = null;
        this.lastOutput = '';
        // Set when a run of this request is stopped for a newer request, or gives way to one. The tasks
        // that are left are not run then: a second "Run all" asks for each of them in turn, so each would
        // be built here only to be stopped there, one doomed build per task.
        let displaced: string | null = null;
        try {
            for (const [task, tests] of chosen) {
                // looked at before every task: the one before it may have been ended because the window goes
                if (token.isCancellationRequested || this.stopped) {
                    break;
                }
                if (displaced !== null) {
                    run.appendOutput(`${displaced} was started anew: the tasks of this request that are left are not run\r\n`);
                    break;
                }
                if (tasks.interaction(workspace, task).interaction === 'CONSOLE') {
                    // its solution would read a closed stream here, and the tester might make a pass of that
                    const parent = this.taskItem(workspace, task);
                    run.appendOutput(consoleMessage(task) + '\r\n', undefined, parent);
                    run.skipped(parent);
                    parent.children.forEach(child => run.skipped(child));
                    continue;
                }
                const outcome = await this.runOnce(workspace, run, task, { tests }, token, () => displaced = task);
                failed.push(...outcome.failedTests);
                passed.push(...outcome.passedTests);
                failures.push(...outcome.failures);
                this.lastExitCode = outcome.exitCode;
                this.lastOutput += outcome.output;
            }
        } finally {
            run.end();
            this.refresh();
            this.finished++;
        }
    }

    /**
     * Runs a task as the Run button does: all its tests, or a stress run. Returns whether everything passed.
     * A run of the task that is under way, whatever it was started for, is stopped first, and this one
     * starts when it is gone: see runOnce.
     */
    async start(task: string, stress: boolean): Promise<boolean> {
        const workspace = this.workspace();
        if (workspace === null || this.stopped) {
            return false;
        }
        const failed: string[] = [];
        const passed: string[] = [];
        const failures: Failure[] = [];
        this.lastFailed = failed;
        this.lastPassed = passed;
        this.lastFailures = failures;
        this.lastExitCode = null;
        this.lastOutput = '';
        const finish = (outcome: Outcome): boolean => {
            failed.push(...outcome.failedTests);
            passed.push(...outcome.passedTests);
            failures.push(...outcome.failures);
            this.lastExitCode = outcome.exitCode;
            this.lastOutput = outcome.output;
            this.finished++;
            return outcome.passed;
        };
        this.refresh();
        const item = this.taskItem(workspace, task);
        const source = new vscode.CancellationTokenSource();
        const run = this.controller.createTestRun(new vscode.TestRunRequest([item]), stress ? `${task}: stress` : task);
        const cancelled = run.token.onCancellationRequested(() => source.cancel());
        try {
            return finish(await this.runOnce(workspace, run, task, { stress }, source.token));
        } finally {
            cancelled.dispose();
            source.dispose();
            run.end();
            this.refresh();
        }
    }

    /**
     * A new run of the task. One that is under way is stopped first, with all it started, whatever it was
     * asked for and whoever asked: a run is not stopped for taking long, so the one under way may be of a
     * solution that loops, which was changed since. It is waited for until it is gone, and this one starts
     * then: the two would write the same files. Whoever waited for the earlier run has what it came to as
     * it was stopped, which is no pass.
     *
     * If the task is asked for again while this one waits, the one that asked last is the one that runs,
     * and this one runs nothing; nor does it if it is cancelled while it waits. One that is cancelled while
     * it waits and was the last to ask hands its turn back to the last of the others that wait: they would
     * give way to a run that is not to be, and nothing would run.
     *
     * @param displaced called when this run is stopped for a newer request for the task, or gives way to
     * one while it waits: who asked for more tasks than this one does not run the rest, see run()
     */
    private async runOnce(workspace: Workspace, run: vscode.TestRun, task: string, options: { tests?: string[]; stress?: boolean },
                          token: vscode.CancellationToken, displaced?: () => void): Promise<Outcome> {
        const id = key(workspace, task);
        const nothing = (): Outcome => ({ passed: false, failedTests: [], passedTests: [], failures: [], exitCode: null, output: '' });
        const turn = ++this.requests;
        this.asked.set(id, turn);
        let said = false;
        const waiters = this.waiting.get(id) ?? new Set<number>();
        this.waiting.set(id, waiters);
        waiters.add(turn);
        // whether this one was cancelled while it waited
        let left = false;
        try {
            // looked at anew after every wait: another that waited may have started its run by then
            for (let already = this.running.get(id); already !== undefined; already = this.running.get(id)) {
                if (token.isCancellationRequested || this.stopped) {
                    left = true;
                    return nothing();
                }
                if (!said) {
                    said = true;
                    run.appendOutput(`${task} is running already: that run is stopped, and this one starts when it is gone\r\n`);
                }
                already.cancel(`Stopped: ${task} was started anew`);
                let stop: vscode.Disposable | undefined;
                const cancelled = new Promise<void>(resolve => stop = token.onCancellationRequested(() => resolve()));
                try {
                    await Promise.race([already.outcome.then(() => undefined, () => undefined), cancelled]);
                } finally {
                    stop?.dispose();
                }
                // after the wait: the run that was waited for may have been ended because the window goes
                if (token.isCancellationRequested || this.stopped) {
                    left = true;
                    return nothing();
                }
                if (this.asked.get(id) !== turn) {
                    run.appendOutput(`${task} was started again since: this run gives way to that one\r\n`);
                    displaced?.();
                    return nothing();
                }
            }
        } finally {
            waiters.delete(turn);
            if (left && this.asked.get(id) === turn && waiters.size > 0) {
                // the turn was this one's, and it runs nothing: the last that asked of the ones still waiting has it
                this.asked.set(id, Math.max(...waiters));
            }
            if (waiters.size === 0 && this.waiting.get(id) === waiters) {
                this.waiting.delete(id);
            }
        }
        // before a program is started, whoever asks
        if (this.stopped) {
            return nothing();
        }
        const source = new vscode.CancellationTokenSource();
        const stop = token.onCancellationRequested(() => source.cancel());
        if (token.isCancellationRequested) {
            source.cancel();
        }
        const outcome = this.runTask(workspace, run, task, options, source.token);
        const mine: Running = {
            outcome,
            cancel: why => {
                // said once, by the first that stops it
                if (why !== undefined && !source.token.isCancellationRequested) {
                    run.appendOutput(why + '\r\n');
                }
                // a reason is given by a newer request for the task, and by nothing else: see stop()
                if (why !== undefined) {
                    displaced?.();
                }
                source.cancel();
            },
        };
        this.running.set(id, mine);
        try {
            return await outcome;
        } finally {
            if (this.running.get(id) === mine) {
                this.running.delete(id);
            }
            stop.dispose();
            source.dispose();
        }
    }

    private runTask(workspace: Workspace, run: vscode.TestRun, task: string, options: { tests?: string[]; stress?: boolean },
                    token: vscode.CancellationToken): Promise<Outcome> {
        const failedTests: string[] = [];
        const passedTests: string[] = [];
        const failures: Failure[] = [];
        const printed = new Printed();
        // whether it was said that not all of the output is shown as it comes
        let more = false;
        // the one place a test is said to have passed or failed, to the view and to who asks the extension
        const pass = (item: vscode.TestItem, duration: number | undefined) => {
            run.passed(item, duration);
            passedTests.push(item.id);
        };
        const fail = (item: vscode.TestItem, message: vscode.TestMessage, duration: number | undefined) => {
            run.failed(item, message, duration);
            failedTests.push(item.id);
            failures.push({
                test: item.id, message: typeof message.message === 'string' ? message.message : message.message.value,
                ...(message.expectedOutput === undefined ? {} : { expected: message.expectedOutput }),
                ...(message.actualOutput === undefined ? {} : { actual: message.actualOutput }),
            });
        };
        const result = (passed: boolean, exitCode: number | null = null): Outcome =>
            ({ passed, failedTests, passedTests, failures, exitCode, output: printed.text() });
        const parent = this.taskItem(workspace, task);
        const description = tasks.load(workspace, task);
        const command = runCommand(workspace, task, description);
        // what an earlier run reported is gone, the tests of this one appear as they are reported
        parent.children.forEach(child => {
            if (child.uri === undefined) {
                parent.children.delete(child.id);
            }
        });
        if (options.tests === undefined && !options.stress) {
            parent.children.forEach(child => run.enqueued(child));
        }
        if (this.stopped) {
            // nothing is started once the runs were stopped for good, see stop()
            return Promise.resolve(result(false));
        }
        run.appendOutput(`> ${command.join(' ')}\r\n`);
        return new Promise<Outcome>(resolve => {
            let process: cp.ChildProcess;
            try {
                process = cp.spawn(command[0], command.slice(1), {
                    cwd: workspace.root,
                    env: { ...globalThis.process.env, ...testerEnvironment(workspace, task, options) },
                    detached: globalThis.process.platform !== 'win32',
                    windowsHide: true,
                });
            } catch (error) {
                run.errored(parent, new vscode.TestMessage(`Could not run ${command[0]}: ${(error as Error).message}`));
                resolve(result(false));
                return;
            }
            // nothing is typed here; a task that reads what is typed is not run here, see run()
            process.stdin?.end();
            let current: vscode.TestItem | undefined;
            let failure: vscode.TestMessage | undefined;
            let failed = false;
            let reported = false;
            const stop = token.onCancellationRequested(() => kill(process));
            // once the run is over nothing more is made of what comes of it
            let over = false;
            const line = (text: string) => {
                if (over) {
                    return;
                }
                // every line is looked at for what it reports, kept or not
                const shown = printed.add(plain(text));
                const message = parseMessage(text);
                if (message === null) {
                    // the view keeps what it is given: it is given what is kept here, the rest of that at the end
                    if (shown) {
                        run.appendOutput(text + '\r\n', undefined, current);
                    } else if (!more) {
                        more = true;
                        run.appendOutput('... the run has printed more than is shown as it comes: the last of the rest ' +
                            'is shown when the run has ended ...\r\n');
                    }
                    return;
                }
                const name = message.attributes.name ?? '';
                switch (message.kind) {
                    case 'testStarted': {
                        const stored = storedTest(message.attributes.locationHint);
                        current = stored !== null ? this.testItem(workspace, parent, stored.test) : this.reportedItem(parent, name);
                        failure = undefined;
                        reported = true;
                        run.started(current);
                        break;
                    }
                    case 'testFailed':
                        failure = message.attributes.type === 'comparisonFailure'
                            ? vscode.TestMessage.diff(message.attributes.message ?? 'Failed', message.attributes.expected ?? '',
                                message.attributes.actual ?? '')
                            : new vscode.TestMessage(message.attributes.message ?? 'Failed');
                        failed = true;
                        break;
                    case 'testIgnored': {
                        const test = /^Test (.+)$/.exec(name);
                        run.skipped(test !== null ? this.testItem(workspace, parent, test[1]) : this.reportedItem(parent, name));
                        break;
                    }
                    case 'testFinished':
                        if (current !== undefined) {
                            const duration = Number(message.attributes.duration);
                            if (failure !== undefined) {
                                fail(current, failure, Number.isFinite(duration) ? duration : undefined);
                            } else {
                                pass(current, Number.isFinite(duration) ? duration : undefined);
                            }
                        }
                        current = undefined;
                        failure = undefined;
                        break;
                }
            };
            /** Reads the lines of a stream, see lineReader. Returns what gives the line that was not ended, once. */
            const feed = (stream: NodeJS.ReadableStream | null): (() => void) => {
                const reader = lineReader(line);
                stream?.setEncoding('utf8');
                stream?.on('data', (chunk: string) => reader.feed(chunk));
                stream?.on('end', reader.flush);
                return reader.flush;
            };
            const flushes = [feed(process.stdout), feed(process.stderr)];
            let draining: NodeJS.Timeout | undefined;
            process.on('error', error => {
                if (over) {
                    return;
                }
                over = true;
                clearTimeout(draining);
                stop.dispose();
                run.errored(parent, new vscode.TestMessage(`Could not run ${command[0]}: ${error.message}`));
                resolve(result(false));
            });
            const ended = (code: number | null) => {
                if (over) {
                    return;
                }
                clearTimeout(draining);
                flushes.forEach(flush => flush());
                over = true;
                if (more) {
                    // what was not shown as it came: the last of it, and how much there was before that
                    const rest = printed.rest().filter(text => parseMessage(text) === null);
                    run.appendOutput([...(printed.note() === null ? [] : [printed.note()!]), ...rest].map(text => text + '\r\n').join(''));
                }
                stop.dispose();
                // what still holds the output of the run is not read any longer
                process.stdout?.destroy();
                process.stderr?.destroy();
                if (current !== undefined) {
                    run.errored(current, new vscode.TestMessage('The run ended before the test did'));
                }
                if (code !== 0 && !failed && !token.isCancellationRequested) {
                    // nothing failed and still it did not end well: it was not built, most likely
                    run.errored(parent, new vscode.TestMessage(reported ? `${command[0]} ended with ${code}`
                        : `The task could not be run (${command[0]} ended with ${code}): see the output of the run`));
                }
                resolve(result(code === 0 && !failed, code));
            };
            // the output is closed when the last program that has it ends, which may be one the run did
            // not end: the run is over when its own program is, and what it printed has been read
            process.on('exit', code => {
                draining = setTimeout(() => ended(code), DRAIN);
            });
            process.on('close', code => ended(code));
        });
    }
}

function key(workspace: Workspace, task: string): string {
    return workspace.root + '\n' + task;
}
