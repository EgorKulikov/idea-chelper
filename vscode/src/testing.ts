import * as cp from 'child_process';
import * as vscode from 'vscode';
import * as path from 'path';
import { Workspace } from './workspace';
import * as tasks from './tasks';
import { kill, runCommand, testerEnvironment } from './commands';
import { parseMessage, storedTest } from './teamcity';

/** What a run of a task came to: the tests it reported as failed and as passed, as the tree names them. */
export interface Outcome {
    passed: boolean;
    failedTests: string[];
    passedTests: string[];
}

/** A run of a task that is under way. */
interface Running {
    outcome: Promise<Outcome>;
    /** Stops it, for whoever of those that wait for it asks. */
    cancel(): void;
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
    /**
     * The runs under way, by project and task. A task is run once at a time: its runs write the same
     * files, the results of its tests and what its build makes. Who asks for a task that is running
     * waits for that run and gets what it comes to.
     */
    private readonly running = new Map<string, Running>();

    /**
     * @param workspace the project as it is now, or null
     * @param debug starts the debugger on a task, reading a test
     */
    constructor(private readonly workspace: () => Workspace | null,
                private readonly debug: (task: string, test: string | null) => Thenable<unknown>) {
        this.controller = vscode.tests.createTestController('chelper', 'CHelper');
        this.controller.refreshHandler = () => this.refresh();
        this.controller.createRunProfile('Run', vscode.TestRunProfileKind.Run, (request, token) => this.run(request, token), true);
        this.controller.createRunProfile('Debug', vscode.TestRunProfileKind.Debug, async request => {
            const [task, test] = (request.include?.[0]?.id ?? '').split('/');
            if (task) {
                await this.debug(task, test === undefined || test.startsWith(':') ? null : test);
            }
        }, true);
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
        this.disposables.forEach(disposable => disposable.dispose());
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
        if (workspace === null) {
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
                const stored = tasks.testNames(workspace, task);
                const left = stored.filter(name => !excluded.has(`${task}/${name}`));
                chosen.set(task, left.length === stored.length ? undefined : left);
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
        this.lastFailed = failed;
        this.lastPassed = passed;
        try {
            for (const [task, tests] of chosen) {
                if (token.isCancellationRequested) {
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
                const outcome = await this.runOnce(workspace, run, task, { tests }, token);
                failed.push(...outcome.failedTests);
                passed.push(...outcome.passedTests);
            }
        } finally {
            run.end();
            this.refresh();
        }
    }

    /**
     * Runs a task as the Run button does: all its tests, or a stress run. Returns whether everything passed.
     * If the task is running already, however it was started, this is that run: nothing else is started,
     * and what it comes to is returned.
     */
    async start(task: string, stress: boolean): Promise<boolean> {
        const workspace = this.workspace();
        if (workspace === null) {
            return false;
        }
        const failed: string[] = [];
        const passed: string[] = [];
        this.lastFailed = failed;
        this.lastPassed = passed;
        const finish = (outcome: Outcome): boolean => {
            failed.push(...outcome.failedTests);
            passed.push(...outcome.passedTests);
            return outcome.passed;
        };
        const already = this.running.get(key(workspace, task));
        if (already !== undefined) {
            return finish(await already.outcome);
        }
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
     * The run of the task that is under way, or a new one if there is none. A run that is joined reports
     * its tests to the run of the Testing view it was started for; the one that joins it has its result,
     * and stops it if it is cancelled.
     */
    private async runOnce(workspace: Workspace, run: vscode.TestRun, task: string, options: { tests?: string[]; stress?: boolean },
                          token: vscode.CancellationToken): Promise<Outcome> {
        const id = key(workspace, task);
        const already = this.running.get(id);
        if (already !== undefined) {
            run.appendOutput(`${task} is running already: this is the result of that run\r\n`);
            const stop = token.onCancellationRequested(() => already.cancel());
            try {
                return await already.outcome;
            } finally {
                stop.dispose();
            }
        }
        const source = new vscode.CancellationTokenSource();
        const stop = token.onCancellationRequested(() => source.cancel());
        if (token.isCancellationRequested) {
            source.cancel();
        }
        const outcome = this.runTask(workspace, run, task, options, source.token);
        this.running.set(id, { outcome, cancel: () => source.cancel() });
        try {
            return await outcome;
        } finally {
            this.running.delete(id);
            stop.dispose();
            source.dispose();
        }
    }

    private runTask(workspace: Workspace, run: vscode.TestRun, task: string, options: { tests?: string[]; stress?: boolean },
                    token: vscode.CancellationToken): Promise<Outcome> {
        const failedTests: string[] = [];
        const passedTests: string[] = [];
        // the one place a test is said to have passed or failed, to the view and to who asks the extension
        const pass = (item: vscode.TestItem, duration: number | undefined) => {
            run.passed(item, duration);
            passedTests.push(item.id);
        };
        const fail = (item: vscode.TestItem, message: vscode.TestMessage, duration: number | undefined) => {
            run.failed(item, message, duration);
            failedTests.push(item.id);
        };
        const result = (passed: boolean): Outcome => ({ passed, failedTests, passedTests });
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
            const line = (text: string) => {
                const message = parseMessage(text);
                if (message === null) {
                    run.appendOutput(text + '\r\n', undefined, current);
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
            const feed = (stream: NodeJS.ReadableStream | null) => {
                let rest = '';
                stream?.setEncoding('utf8');
                stream?.on('data', (chunk: string) => {
                    const lines = (rest + chunk).split('\n');
                    rest = lines.pop() ?? '';
                    lines.forEach(text => line(text.replace(/\r$/, '')));
                });
                stream?.on('end', () => {
                    if (rest !== '') {
                        line(rest);
                    }
                });
            };
            feed(process.stdout);
            feed(process.stderr);
            process.on('error', error => {
                stop.dispose();
                run.errored(parent, new vscode.TestMessage(`Could not run ${command[0]}: ${error.message}`));
                resolve(result(false));
            });
            process.on('close', code => {
                stop.dispose();
                if (current !== undefined) {
                    run.errored(current, new vscode.TestMessage('The run ended before the test did'));
                }
                if (code !== 0 && !failed && !token.isCancellationRequested) {
                    // nothing failed and still it did not end well: it was not built, most likely
                    run.errored(parent, new vscode.TestMessage(reported ? `${command[0]} ended with ${code}`
                        : `The task could not be run (${command[0]} ended with ${code}): see the output of the run`));
                }
                resolve(result(code === 0 && !failed));
            });
        });
    }
}

function key(workspace: Workspace, task: string): string {
    return workspace.root + '\n' + task;
}
