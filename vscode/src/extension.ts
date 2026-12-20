import * as cp from 'child_process';
import * as fs from 'fs';
import * as path from 'path';
import * as vscode from 'vscode';
import { LANGUAGES, Language, PROPERTIES_ENCODING, SETTINGS_FILE, Settings, Workspace, isFile, readOrNull } from './workspace';
import { Properties } from './properties';
import * as tasks from './tasks';
import * as starter from './starter';
import { JUDGES, Judge, SESSIONS, SUBMITTER_SITES, debugBuildCommand, Debugged, debugConfiguration, debugOneByOne, freeRecording, freeRecordings, keepRecording, leavesExtra, leavesRuns, ofGenerated, GENERATED, newRecording, recordedRuns, fromRoot, gone, kill, runCommand, submissionCommand, submissionCopy,
    submissionPlace, judgesFor, loginCommand, sessionsAreTracked, submitterCommand, submitterRefusal, testerEnvironment, testsCommand, writtenSince } from './commands';
import { Listener } from './listener';
import { DRAIN, Failure, Testing } from './testing';
import { plain } from './teamcity';

/**
 * CHelper for Visual Studio Code: tasks from the browser or by hand, run on their tests in the Testing
 * view, with the single file to submit written by the project. What a task is, how it is built and
 * tested and how its submission is made belongs to the project, the same project the IntelliJ plugin
 * works with; this creates the files and starts the commands.
 */
let testing: Testing | undefined;
let listener: Listener | undefined;
let output: vscode.OutputChannel;
let taskStatus: vscode.StatusBarItem;
let listenerStatus: vscode.StatusBarItem;
let lastTask: string | undefined;
let starterDirectory: string;

/** The folder of the window that is a project, or the first one, for a project that is not set up yet. */
function folder(): string | null {
    const folders = vscode.workspace.workspaceFolders ?? [];
    const found = folders.find(candidate => Workspace.detect(candidate.uri.fsPath) !== null) ?? folders[0];
    return found?.uri.scheme === 'file' ? found.uri.fsPath : null;
}

function project(): Workspace | null {
    const root = folder();
    return root === null ? null : Workspace.detect(root);
}

function requireProject(): Workspace | null {
    const workspace = project();
    if (workspace === null) {
        vscode.window.showWarningMessage('This folder is not a CHelper project yet.', 'Set Up Project').then(choice => {
            if (choice !== undefined) {
                vscode.commands.executeCommand('chelper.setup');
            }
        });
    }
    return workspace;
}

/** The task of the file being edited, else the one that was edited last. */
function currentTask(workspace: Workspace): string | null {
    const file = vscode.window.activeTextEditor?.document.uri;
    const task = file?.scheme === 'file' ? workspace.taskOf(file.fsPath) : null;
    if (task !== null) {
        return task;
    }
    return lastTask !== undefined && workspace.hasTask(lastTask) ? lastTask : null;
}

async function requireTask(workspace: Workspace): Promise<string | null> {
    const task = currentTask(workspace);
    if (task !== null) {
        return task;
    }
    const names = workspace.taskNames();
    if (names.length === 0) {
        vscode.window.showWarningMessage('The project has no tasks yet: CHelper: New Task makes one.');
        return null;
    }
    return await vscode.window.showQuickPick(names, { placeHolder: 'The task' }) ?? null;
}

function report(error: unknown, what: string): void {
    vscode.window.showErrorMessage(`${what}: ${error instanceof Error ? error.message : String(error)}`);
}

async function open(file: string, line = 1, column = 1, beside = false): Promise<void> {
    const position = new vscode.Position(Math.max(line - 1, 0), Math.max(column - 1, 0));
    await vscode.window.showTextDocument(vscode.Uri.file(file), {
        selection: new vscode.Range(position, position),
        viewColumn: beside ? vscode.ViewColumn.Beside : undefined,
        preview: false,
    });
}

// ---- the project ----

/**
 * Makes the folder a project. The language is asked for, unless it is given: a test, or a key binding,
 * may name it.
 */
async function setup(given?: unknown): Promise<void> {
    const root = folder();
    if (root === null) {
        vscode.window.showWarningMessage('Open the folder of the project first.');
        return;
    }
    const existing = readOrNull(path.join(root, SETTINGS_FILE), PROPERTIES_ENCODING);
    const properties = new Properties(existing ?? '');
    let language: Language | undefined = project()?.language;
    if (language === undefined) {
        const named = properties.get('language').trim().toLowerCase();
        if (existing !== null && named !== '' && !LANGUAGES.some(known => known.id === named)) {
            vscode.window.showWarningMessage(`This is a ${named} project of CHelper, which needs IntelliJ IDEA: ` +
                'here it is Rust, C++ and Python.');
            return;
        }
        if (typeof given === 'string') {
            language = LANGUAGES.find(known => known.id === given.trim().toLowerCase());
            if (language === undefined) {
                vscode.window.showWarningMessage(`CHelper has no projects of ${given}: it is ${LANGUAGES.map(known => known.id).join(', ')}.`);
                return;
            }
        } else {
            const picked = await vscode.window.showQuickPick(LANGUAGES.map(known => ({
                label: known.title,
                description: isFile(path.join(root, known.manifest)) ? `the folder has ${known.manifest}` : undefined,
                language: known,
            })), { placeHolder: 'The language of the tasks of this project' });
            if (picked === undefined) {
                return;
            }
            language = picked.language;
        }
    }
    const settings = new Settings(language, properties);
    try {
        settings.save(root);
        const created = starter.isNeeded(root, settings) ? starter.create(starterDirectory, root, settings) : [];
        const problem = starter.layoutProblem(settings);
        if (created.length > 0) {
            const message = `Created ${created.join(', ')}. The project is ready for tasks` +
                (problem === null ? '.' : `, except that ${problem}: change the templates to fit.`);
            if (problem === null) {
                vscode.window.showInformationMessage(message);
            } else {
                vscode.window.showWarningMessage(message);
            }
        }
    } catch (error) {
        report(error, 'Could not set the project up');
    }
    await projectChanged();
    if (project() !== null) {
        await open(path.join(root, SETTINGS_FILE));
    }
}

/** Brings what depends on the folder being a project up to date: the listener, the tree, the status. */
async function projectChanged(): Promise<void> {
    const workspace = project();
    await vscode.commands.executeCommand('setContext', 'chelper.project', workspace !== null);
    testing?.refresh();
    if (workspace !== null && vscode.workspace.getConfiguration('chelper').get<boolean>('listen', true)) {
        await startListener(false);
    }
    updateStatus();
}

function updateStatus(): void {
    const workspace = project();
    if (workspace === null) {
        taskStatus.hide();
        listenerStatus.hide();
        vscode.commands.executeCommand('setContext', 'chelper.inTask', false);
        return;
    }
    const file = vscode.window.activeTextEditor?.document.uri;
    const inTask = file?.scheme === 'file' ? workspace.taskOf(file.fsPath) : null;
    if (inTask !== null) {
        lastTask = inTask;
    }
    vscode.commands.executeCommand('setContext', 'chelper.inTask', inTask !== null);
    const task = currentTask(workspace);
    if (task === null) {
        taskStatus.hide();
    } else {
        const described = tasks.load(workspace, task);
        const release = workspace.language.id !== 'python' && (described?.release === true || described?.release === 'true');
        taskStatus.text = `$(play) ${task}` + (workspace.language.id === 'python' ? '' : release ? ' (release)' : ' (debug)');
        taskStatus.tooltip = 'CHelper: run the task on its tests';
        taskStatus.show();
    }
    listenerStatus.text = listener?.isListening ? '$(radio-tower) CHelper' : '$(circle-slash) CHelper';
    listenerStatus.tooltip = listener?.isListening ? 'CHelper takes tasks from the browser: click to stop'
        : 'CHelper does not take tasks from the browser: click to start';
    listenerStatus.show();
}

// ---- tasks ----

/**
 * Makes a task and opens its solution. How the task is interacted with is New Task's to say; a task from
 * the browser comes with its description only, see tasks.create.
 */
async function createAndOpen(workspace: Workspace, description: tasks.Description, interaction?: tasks.Interaction,
                             command = ''): Promise<void> {
    let created: tasks.Created;
    try {
        created = tasks.create(workspace, description, interaction, command);
    } catch (error) {
        report(error, 'Could not create the task');
        return;
    }
    testing?.refresh();
    if (created.problems.length > 0) {
        // the task is there, without all of the interactor it was to have
        vscode.window.showWarningMessage(`Task ${created.task} was created, but: ${created.problems.join('\n')}`);
    }
    await open(workspace.mainFile(created.task), created.line, created.column);
    if (!created.existed) {
        vscode.window.setStatusBarMessage(`CHelper: task ${created.task} created`, 5000);
    }
}

async function newTask(): Promise<void> {
    const workspace = requireProject();
    if (workspace === null) {
        return;
    }
    const name = await vscode.window.showInputBox({ prompt: 'The name of the task', validateInput: value => value.trim() === '' ? 'Enter the name of the task' : undefined });
    if (name === undefined) {
        return;
    }
    const type = await vscode.window.showQuickPick([
        { label: 'Single test', id: 'single' },
        { label: 'Number of tests given', id: 'multiNumber' },
        { label: 'Read until EOF', id: 'multiEof' },
    ], { placeHolder: 'How the tests are read' });
    if (type === undefined) {
        return;
    }
    const chosen = await askInteraction(workspace, 'NONE', '');
    if (chosen === null) {
        return;
    }
    const task = tasks.manualTask(name.trim(), type.id, chosen.interaction !== 'NONE' && chosen.interaction !== 'RUN_TWICE', 1);
    // what the task is given once it is there, see tasks.create
    await createAndOpen(workspace, task, chosen.interaction, chosen.command);
}

/**
 * Asks how a task is interacted with: one of what the project offers, and the command of the program of
 * the problem setters for an external interactor. Null if no answer was given.
 */
async function askInteraction(workspace: Workspace, current: tasks.Interaction, command: string):
    Promise<{ interaction: tasks.Interaction; command: string } | null> {
    const offered = tasks.interactions(workspace);
    // what the task has is a choice even where the project would not offer it
    const items = tasks.INTERACTIONS.filter(known => offered.includes(known.id) || known.id === current)
        .map(known => ({ label: known.title, description: known.id === current ? 'as it is' : undefined, id: known.id }));
    items.sort((a, b) => Number(b.id === current) - Number(a.id === current));
    const picked = await vscode.window.showQuickPick(items, { placeHolder: 'The interactor of the task' });
    if (picked === undefined) {
        return null;
    }
    if (picked.id !== 'EXTERNAL') {
        return { interaction: picked.id, command: '' };
    }
    const entered = await vscode.window.showInputBox({
        prompt: 'The command that runs the program of the problem setters',
        placeHolder: 'python3 interactor.py {input}, or a testing tool: python3 tool.py {solution}',
        value: command,
        validateInput: value => value.trim() === '' ? 'The command that runs the program of the problem setters' : undefined,
    });
    return entered === undefined ? null : { interaction: picked.id, command: entered.trim() };
}

/**
 * Says how a task is interacted with, as Edit Task of the IntelliJ plugin does. The interaction, the
 * command of an external interactor and the task are asked for, unless they are given: the name of the
 * interaction ("NONE", "CONSOLE", "EXTERNAL", "CUSTOM", "RUN_TWICE"), the command, and the name of the
 * task, the current one if it is left out. Resolves to what could not be done, or to nothing if nothing
 * was done at all.
 */
async function setInteractor(given?: unknown, command?: unknown, named?: unknown): Promise<string[] | undefined> {
    const workspace = requireProject();
    if (workspace === null) {
        return undefined;
    }
    const asked = typeof given !== 'string';
    let task: string | null;
    if (typeof named === 'string') {
        task = workspace.hasTask(named) ? named : null;
        if (task === null) {
            vscode.window.showWarningMessage(`The project has no task ${named}`);
        }
    } else {
        task = await requireTask(workspace);
    }
    if (task === null) {
        return undefined;
    }
    let chosen: { interaction: tasks.Interaction; command: string } | null;
    if (asked) {
        const current = tasks.interaction(workspace, task);
        chosen = await askInteraction(workspace, current.interaction, current.externalInteractor);
        if (chosen === null) {
            return undefined;
        }
    } else {
        const id = (given as string).trim().toUpperCase();
        const known = tasks.INTERACTIONS.find(one => one.id === id);
        if (known === undefined || !tasks.interactions(workspace).includes(known.id)) {
            vscode.window.showWarningMessage(known === undefined ? `CHelper has no interactor ${given}: it is ${tasks.INTERACTIONS.map(one => one.id).join(', ')}.`
                : `A task of this project cannot have the interactor "${known.title}".`);
            return undefined;
        }
        chosen = { interaction: known.id, command: typeof command === 'string' ? command.trim() : '' };
        if (chosen.interaction === 'EXTERNAL' && chosen.command === '') {
            vscode.window.showWarningMessage('An external interactor needs the command that runs the program of the problem setters.');
            return undefined;
        }
    }
    await vscode.workspace.saveAll(false);
    let problems: string[];
    try {
        problems = tasks.setInteraction(workspace, task, chosen.interaction, chosen.command);
    } catch (error) {
        report(error, `Could not set the interactor of ${task}`);
        return undefined;
    }
    testing?.refresh();
    updateStatus();
    if (problems.length > 0) {
        vscode.window.showWarningMessage(problems.join('\n'));
    }
    const part = tasks.INTERACTIONS.find(one => one.id === chosen.interaction)?.part ?? null;
    if (asked && part !== null && isFile(tasks.partFile(workspace, task, part))) {
        // the interactor is there to be read, and written
        await open(tasks.partFile(workspace, task, part));
    } else if (problems.length === 0) {
        vscode.window.setStatusBarMessage(`CHelper: the interactor of ${task} is "${tasks.INTERACTIONS.find(one => one.id === chosen.interaction)!.title}"`, 5000);
    }
    return problems;
}

async function addPart(): Promise<void> {
    const workspace = requireProject();
    const task = workspace && await requireTask(workspace);
    if (!workspace || !task) {
        return;
    }
    // an interactor is chosen with CHelper: Set Interactor
    const available = tasks.partsToAdd(workspace);
    if (available.length === 0) {
        vscode.window.showWarningMessage(`The project has no templates of parts: ${workspace.settings.templatesDirectory}/parts`);
        return;
    }
    const picked = await vscode.window.showQuickPick(available.map(part => ({
        label: tasks.title(part),
        description: path.basename(tasks.partFile(workspace, task, part)) + (isFile(tasks.partFile(workspace, task, part)) ? ' (there already)' : ''),
        part,
    })), { placeHolder: `A part of ${task}` });
    if (picked === undefined) {
        return;
    }
    try {
        await open(tasks.createPart(workspace, task, picked.part));
    } catch (error) {
        report(error, 'Could not create the part');
    }
}

async function addTest(): Promise<void> {
    const workspace = requireProject();
    const task = workspace && await requireTask(workspace);
    if (!workspace || !task) {
        return;
    }
    try {
        const test = tasks.addTest(workspace, task);
        testing?.refresh();
        await open(test.input);
        await open(test.answer, 1, 1, true);
    } catch (error) {
        report(error, 'Could not create the test');
    }
}

async function toggleRelease(): Promise<void> {
    const workspace = requireProject();
    const task = workspace && await requireTask(workspace);
    if (!workspace || !task) {
        return;
    }
    if (workspace.language.id === 'python') {
        vscode.window.showInformationMessage('A Python task has one way of being run.');
        return;
    }
    try {
        // a description that cannot be read is not written over
        tasks.toggleRelease(workspace, task);
    } catch (error) {
        report(error, `Could not switch the build of ${task}`);
    }
    updateStatus();
}

// ---- running ----

/**
 * Runs the current task on its tests, or stress tests it. Resolves to whether everything passed. If the
 * task is running already, that run is stopped, and this one starts when it is gone: a run is not stopped
 * for taking long, and the one under way may be of the solution as it was before it was changed.
 *
 * A task that is interactive with no interactor reads what is typed, and nothing can be typed to a run
 * in the Testing view. Run Task starts such a task in a terminal instead, as CHelper: Run Task in
 * Terminal does, and resolves to undefined: there is no result to give.
 */
async function run(stress: boolean): Promise<boolean | undefined> {
    const workspace = requireProject();
    const task = workspace && await requireTask(workspace);
    if (!workspace || !task) {
        return false;
    }
    await vscode.workspace.saveAll(false);
    if (stress) {
        if (!tasks.parts(workspace).includes(tasks.STRESS)) {
            vscode.window.showWarningMessage('The project has no template for the stress set of a task: ' +
                `${workspace.settings.templatesDirectory}/parts/${tasks.STRESS}${workspace.sourceExtension}`);
            return false;
        }
        let file: string;
        try {
            file = tasks.createPart(workspace, task, tasks.STRESS);
        } catch (error) {
            report(error, `Could not create the stress set of ${task}`);
            return false;
        }
        if (tasks.isUntouched(workspace, task, tasks.STRESS)) {
            await open(file);
            vscode.window.showInformationMessage('Write the stress set of the task, then start the stress test again.');
            return false;
        }
    }
    lastTask = task;
    if (!stress && tasks.interaction(workspace, task).interaction === 'CONSOLE') {
        vscode.window.setStatusBarMessage(`CHelper: ${task} reads what you type, so it is run in a terminal`, 8000);
        await terminalRun(workspace, task);
        return undefined;
    }
    vscode.commands.executeCommand('workbench.panel.testResults.view.focus');
    return await testing?.start(task, stress) ?? false;
}

/**
 * Runs a command of the project in a terminal, where it can be typed to. Resolves to the command, once it
 * is started: what it ends with is told by the editor, as the end of the process of a task of that name.
 */
async function inTerminal(workspace: Workspace, name: string, command: string[], environment: Record<string, string>): Promise<string[]> {
    const task = new vscode.Task({ type: 'chelper' }, vscode.TaskScope.Workspace, name, 'CHelper',
        new vscode.ProcessExecution(command[0], command.slice(1), { cwd: workspace.root, env: environment }), []);
    task.presentationOptions = { reveal: vscode.TaskRevealKind.Always, focus: true, panel: vscode.TaskPanelKind.Dedicated, clear: true };
    await vscode.tasks.executeTask(task);
    return command;
}

/**
 * Runs a task in a terminal, where its solution can be typed to. Resolves to the command that was started
 * there, as the name of the program and its arguments, or to nothing if none was.
 */
async function runInTerminal(): Promise<string[] | undefined> {
    const workspace = requireProject();
    const task = workspace && await requireTask(workspace);
    if (!workspace || !task) {
        return undefined;
    }
    await vscode.workspace.saveAll(false);
    return await terminalRun(workspace, task);
}

function terminalRun(workspace: Workspace, task: string): Promise<string[]> {
    return inTerminal(workspace, task, runCommand(workspace, task, tasks.load(workspace, task)),
        testerEnvironment(workspace, task, { report: false }));
}

/**
 * Runs the tasks that are kept as tests, in a terminal. Resolves to the command that was started there, or
 * to nothing if none was.
 */
async function libraryTests(): Promise<string[] | undefined> {
    const workspace = requireProject();
    if (workspace === null) {
        return undefined;
    }
    await vscode.workspace.saveAll(false);
    return await inTerminal(workspace, 'tests', testsCommand(workspace), {});
}

/**
 * Runs a command of the project to its end, with a notification that can stop it. It is over when its
 * program has ended and what it printed is read, which is waited for no longer than [DRAIN]: a program
 * that outlives it, a build server for one, may keep its output open for as long as it likes.
 */
/** What is run by [execute] and can be stopped from elsewhere: how, while its program is there, and whether it was asked to. */
interface Running {
    stop?: () => void;
    stopping?: boolean;
}

function execute(workspace: Workspace, title: string, command: string[], environment: Record<string, string> = {},
                 cancelled: () => void = () => undefined, running?: Running): Thenable<{ code: number | null; text: string }> {
    return vscode.window.withProgress({ location: vscode.ProgressLocation.Notification, title, cancellable: true }, (_, token) =>
        new Promise(resolve => {
            let text = '';
            let process: cp.ChildProcess;
            try {
                process = cp.spawn(command[0], command.slice(1), {
                    cwd: workspace.root, detached: globalThis.process.platform !== 'win32', windowsHide: true,
                    env: { ...globalThis.process.env, ...environment },
                });
            } catch (error) {
                resolve({ code: null, text: String(error) });
                return;
            }
            process.stdin?.end();
            let stopped = false;
            const stop = token.onCancellationRequested(() => {
                stopped = true;
                cancelled();
                kill(process);
            });
            if (running) {
                // (stopped from here as by the one who cancels it, for as long as its program is there)
                running.stop = () => {
                    running.stop = undefined;
                    stopped = true;
                    cancelled();
                    kill(process);
                };
                if (running.stopping) {
                    running.stop();
                }
            }
            for (const stream of [process.stdout, process.stderr]) {
                stream?.setEncoding('utf8');
                stream?.on('data', (chunk: string) => text += chunk);
            }
            let over = false;
            let draining: NodeJS.Timeout | undefined;
            process.on('error', error => {
                if (running) {
                    running.stop = undefined;
                }
                if (over) {
                    return;
                }
                over = true;
                clearTimeout(draining);
                stop.dispose();
                resolve({ code: null, text: `Could not run ${command[0]}: ${error.message}` });
            });
            const ended = (code: number | null) => {
                if (over) {
                    return;
                }
                over = true;
                clearTimeout(draining);
                stop.dispose();
                // what still holds the output is not read any longer
                process.stdout?.destroy();
                process.stderr?.destroy();
                const result = { code: token.isCancellationRequested ? null : code, text };
                if (stopped) {
                    // one that was stopped is over when nothing of what it started is there any more: what
                    // comes after it builds and runs the same
                    void gone(process).then(() => resolve(result));
                } else {
                    resolve(result);
                }
            };
            process.on('exit', code => {
                if (running) {
                    // (its number may be another program's from now on)
                    running.stop = undefined;
                }
                draining = setTimeout(() => ended(code), DRAIN);
            });
            process.on('close', code => ended(code));
        }));
}

/** A submission that was written: its text, and the file of its own it is in, from the root of the project, if it has one. */
interface Submission {
    source: string;
    file: string | null;
}

/** The submissions that are being written, by project: the last of them, which the next one waits for. */
const writing = new Map<string, Promise<unknown>>();

/**
 * Does one thing at a time in a project: the submissions of its tasks are written one after another, as
 * every one of them writes the submission file of the project.
 */
function oneAtATime<T>(root: string, action: () => Promise<T>): Promise<T> {
    const result = (writing.get(root) ?? Promise.resolve()).then(action, action);
    const over = result.then(() => undefined, () => undefined);
    writing.set(root, over);
    over.then(() => {
        if (writing.get(root) === over) {
            writing.delete(root);
        }
    });
    return result;
}

function modified(file: string): number | null {
    try {
        return fs.statSync(file).mtimeMs;
    } catch {
        return null;
    }
}

/**
 * Has the project write the submission of a task, and returns it; null if that did not work, which is
 * said. One submission is written at a time in a project.
 *
 * Every task writes the submission file of the project, so what is in it after a build may be of another
 * task that was built since. What writes a submission, the tool of a C++ or a Python project and the build
 * script of a Rust task, is told of a file of its own for this submission, CHELPER_SUBMISSION of its
 * environment, and that file is the one that is read; one that does not know of it, in a project made by
 * an earlier version, has written the file of the project, which is read then. For a Rust task that takes
 * a check, as cargo does not run such a build script for a task nothing of which has changed: the file is
 * to have been written since the build was started, and if it was not, the task is built once more with
 * its build script made to run, by a build.rs that looks changed. A file that is not written then either
 * is not taken for the submission of the task.
 */
function submission(workspace: Workspace, task: string): Promise<Submission | null> {
    return oneAtATime(workspace.root, () => writeSubmission(workspace, task));
}

async function writeSubmission(workspace: Workspace, task: string): Promise<Submission | null> {
    await vscode.workspace.saveAll(false);
    const command = submissionCommand(workspace, task, tasks.load(workspace, task));
    const rust = workspace.language.id === 'rust';
    let own: string;
    try {
        own = submissionPlace(workspace);
    } catch (error) {
        report(error, `Could not make a file for the submission of ${task}`);
        return null;
    }
    /** Takes the directory that was made for the submission away again, if nothing was written to it. */
    const unused = () => {
        if (!isFile(own)) {
            fs.rmSync(path.dirname(own), { recursive: true, force: true });
        }
    };
    /** Runs the build. Returns when it was started, or null, with that said, if it did not end well. */
    const build = async (): Promise<number | null> => {
        const started = Date.now();
        const result = await execute(workspace, `Writing the submission of ${task}`, command, { CHELPER_SUBMISSION: own });
        output.appendLine(`> ${command.join(' ')}`);
        output.appendLine(plain(result.text));
        if (result.code === 0) {
            return started;
        }
        if (result.code !== null || result.text !== '') {
            const tail = plain(result.text).trim().split(/\r?\n/).filter(line => line.trim() !== '').slice(-3).join(' | ');
            vscode.window.showErrorMessage(`The submission of ${task} was not made: ${tail}`, 'Show Output').then(choice => {
                if (choice !== undefined) {
                    output.show();
                }
            });
        }
        return null;
    };
    let started = await build();
    if (started === null) {
        unused();
        return null;
    }
    if (rust && !isFile(own)) {
        // a build script of an earlier version: it knows of the file of the project only
        const written = () => {
            const time = modified(workspace.submissionFile);
            return time !== null && started !== null && writtenSince(time, started);
        };
        if (!written()) {
            // cargo had nothing to do for the task: its build script is made to run, and to write the file
            const script = path.join(workspace.taskDirectory(task), 'build.rs');
            try {
                const now = new Date();
                fs.utimesSync(script, now, now);
            } catch {
                // a task with no build script, or one that cannot be touched: the build below says what it comes to
            }
            started = await build();
            if (started === null) {
                unused();
                return null;
            }
        }
        // the second build is one of a build script that was changed meanwhile, if it wrote the file of its own
        if (!isFile(own) && !written()) {
            unused();
            vscode.window.showErrorMessage(`the submission of ${task} was not written by its build: build it again`);
            return null;
        }
    }
    const mine = readOrNull(own);
    if (mine !== null) {
        return { source: mine, file: fromRoot(workspace, own) };
    }
    // a tool that knows of no file but the one of the project
    unused();
    const source = readOrNull(workspace.submissionFile);
    if (source === null) {
        vscode.window.showErrorMessage(`${workspace.settings.outputFile} was not written: the build of the task is the one to write it`);
        return null;
    }
    return { source, file: null };
}

async function copySubmission(): Promise<void> {
    const workspace = requireProject();
    const task = workspace && await requireTask(workspace);
    if (!workspace || !task) {
        return;
    }
    const written = await submission(workspace, task);
    if (written !== null) {
        await vscode.env.clipboard.writeText(written.source);
        vscode.window.showInformationMessage(`The submission of ${task} is in the clipboard`);
    }
}

/**
 * Logs in to a judge now, ahead of a contest, and not at the first submission: some judges keep a session
 * for a short time only. The login is the submitter's, in a terminal, where it asks what it has to. The
 * judge is chosen from a list, the one of the task that is open first; a caller that names one (the name
 * `submitter login` takes) is asked nothing. Resolves to the command that was started, or to nothing.
 */
async function login(named?: unknown): Promise<string[] | undefined> {
    const workspace = requireProject();
    if (workspace === null) {
        return undefined;
    }
    let judge: Judge | undefined;
    if (typeof named === 'string') {
        judge = JUDGES.find(one => one.name === named);
        if (judge === undefined) {
            vscode.window.showWarningMessage(`${named} is no judge the submitter logs in to: ${JUDGES.map(one => one.name).join(', ')}`);
        }
    } else {
        const task = currentTask(workspace);
        const described = task === null ? undefined : tasks.load(workspace, task);
        const judges = judgesFor(typeof described?.url === 'string' ? described.url : '');
        // what is started, said before it is: it is given the answers
        const runs = loginCommand(workspace, { title: '', name: '<judge>', site: '' }).join(' ');
        const chosen = await vscode.window.showQuickPick(judges.map(one => one.title), { placeHolder: `The judge to log in to (runs: ${runs})` });
        judge = judges.find(one => one.title === chosen);
    }
    if (judge === undefined) {
        return undefined;
    }
    if (await sessionsAreTracked(workspace.root)) {
        vscode.window.showWarningMessage(`The submitter keeps its sessions in ${SESSIONS}, in the folder of the project, and git does not `
            + 'ignore that file there: whoever has it is logged in as you. Add it to .gitignore.');
    }
    try {
        // In a terminal the submitter asks in the terminal: a variable that is there for a tool that
        // answers for the user (SUBMITTER_EVENTS=ask) would have it wait for that tool
        return await inTerminal(workspace, `log in to ${judge.title}`, loginCommand(workspace, judge), { SUBMITTER_EVENTS: '' });
    } catch (error) {
        report(error, 'Could not log in');
        return undefined;
    }
}

/**
 * Submits the solution of a task: has its submission written, and starts the submitter of the project on
 * it in a terminal. Resolves to the command that was started there, as the name of the program and its
 * arguments, or to nothing if none was.
 */
async function submit(): Promise<string[] | undefined> {
    const workspace = requireProject();
    const task = workspace && await requireTask(workspace);
    if (!workspace || !task) {
        return undefined;
    }
    const described = tasks.load(workspace, task);
    // the address as an address is written, whatever the description has: it is an argument of a program
    let url = tasks.webAddress(typeof described?.url === 'string' ? described.url : '');
    if (url === '') {
        const entered = (await vscode.window.showInputBox({ prompt: 'The task has no URL yet. Its problem page:' }))?.trim() ?? '';
        if (entered === '') {
            return undefined;
        }
        url = tasks.webAddress(entered);
        if (url === '') {
            vscode.window.showErrorMessage(`Not a web address: ${entered}`);
            return undefined;
        }
        try {
            // the description as it is now: what was changed of it while the address was asked for stays
            tasks.setUrl(workspace, task, url);
        } catch (error) {
            report(error, `Could not keep the URL of ${task}`);
        }
    }
    if (SUBMITTER_SITES.has(tasks.site(url))) {
        // said before anything is built: the address is not one this submitter can be given
        const refusal = submitterRefusal(workspace, url);
        if (refusal !== null) {
            vscode.window.showErrorMessage(`${task} was not submitted: ${refusal}`);
            return undefined;
        }
    }
    const written = await submission(workspace, task);
    if (written === null) {
        return undefined;
    }
    if (!SUBMITTER_SITES.has(tasks.site(url))) {
        await vscode.env.clipboard.writeText(written.source);
        vscode.window.showWarningMessage(`The submitter tool does not support this site; the submission of ${task} is in the clipboard`);
        return undefined;
    }
    try {
        // a file of its own, which no other task writes while the submitter reads it
        const file = written.file ?? submissionCopy(workspace, written.source);
        return await inTerminal(workspace, `submit ${task}`, submitterCommand(workspace, url, file), {});
    } catch (error) {
        report(error, 'Could not submit');
        return undefined;
    }
}

/** Starts the debugger on a task reading a test, the first one if none is named. Resolves to whether it started. */
/**
 * @param extra the number of a generated test, one the part extra_tests makes, to debug the task on in the
 *     place of a stored one: the tester is run first, to leave it
 */
async function debug(task?: string, test?: string | null, anyway = false, extra?: number): Promise<boolean> {
    const workspace = requireProject();
    task = task ?? (workspace && await requireTask(workspace)) ?? undefined;
    if (!workspace || !task) {
        return false;
    }
    const named: string = task, key = workspace.root + '\n' + named;
    if (anyway) {
        // (the one before is given up on: what it was starting is waited for no longer)
        starting.delete(key);
    }
    if (!anyway && (starting.get(key)?.size ?? 0) > 0) {
        // One Debug of a task is started at a time: a session that starts is of the Debug that waits for it.
        // The one who knows that nothing will come of the earlier one says so. (Not waited for: the answer
        // may never come.)
        const asked = test;
        void vscode.window.showWarningMessage(`A Debug of ${named} is still starting: this one is not started. ` +
            '(Once its session is there, Debug starts the task anew.)', 'Debug Anyway').then(choice => {
            if (choice !== undefined) {
                debug(named, asked, true, extra).then(undefined, error => report(error, `Could not debug ${named}`));
            }
        });
        return false;
    }
    // One Debug of a task at a time: this one takes the place of the one before from here on, which starts no
    // session any more, and whose build and run of the test, if they are still going, are over before
    // anything is built here.
    // (what is prepared for it is over when it says so: a Debug that comes later waits for that from now on)
    let settled: () => void = () => undefined;
    const chain: Chain = { prepared: new Promise<void>(resolve => settled = resolve) };
    const before = chains.get(key);
    chains.set(key, chain);
    const replaced = () => chains.get(key) !== chain;
    const over = () => {
        if (!replaced()) {
            chains.delete(key);
        }
    };
    // Nothing comes of this Debug before it has done anything: the one before it is the Debug of the task still.
    const backOut = () => {
        // (what the one before it is still preparing is waited for by the Debug after this one: through this one)
        if (before !== undefined) {
            before.prepared.then(settled, settled);
        } else {
            settled();
        }
        if (!replaced()) {
            if (before !== undefined) {
                chains.set(key, before);
            } else {
                chains.delete(key);
            }
        }
    };
    try {
        await whileStarting(key, vscode.workspace.saveAll(false));
    } catch (error) {
        backOut();
        throw error;
    }
    // (whatever fails from here on, what a later Debug of the task waits for is over)
    let twice: boolean;
    let alone: boolean;
    try {
        alone = workspace.language.id !== 'rust' || workspace.processTester;
        if (extra !== undefined && !alone) {
            // (a task that is debugged with its tester is debugged on all its tests, or on stored ones)
            notDebugged(`${named} is not debugged on a generated test: the tester of this project is a library, ` +
                'with which a task is debugged whole. Debug Task debugs it on its tests.');
            backOut();
            return false;
        }
        if (extra !== undefined) {
            test = GENERATED;
        } else if (test === undefined || test === null) {
            const skipped = tasks.disabledTests(workspace, task);
            test = tasks.testNames(workspace, task).find(name => !skipped.includes(name)) ?? null;
        }
        twice = test !== null && alone && tasks.interaction(workspace, named).interaction === 'RUN_TWICE';
        // (said before anything is built for it)
        if (extra !== undefined && (!leavesExtra(workspace) || (twice && !leavesRuns(workspace)))) {
            notDebugged(`${named} is not debugged on a generated test: the tester of the project is older than this extension, ` +
                'or was changed, and does not leave such a test for a debugger. CHelper: Update Project Files (Tester, Templates) brings one that is older up to date.');
            backOut();
            return false;
        }
    } catch (error) {
        backOut();
        throw error;
    }
    const lldb = vscode.extensions.getExtension('vadimcn.vscode-lldb') !== undefined;
    const needed = workspace.language.id === 'python' ? ['ms-python.debugpy']
        : workspace.language.id === 'rust' ? ['vadimcn.vscode-lldb'] : ['vadimcn.vscode-lldb', 'ms-vscode.cpptools'];
    if (!needed.some(id => vscode.extensions.getExtension(id) !== undefined)) {
        vscode.window.showWarningMessage(`Debugging a ${workspace.language.title} task needs a debugger extension: ${needed.join(' or ')}`);
        backOut();
        return false;
    }
    const on = test;
    const root = vscode.workspace.workspaceFolders?.find(candidate => candidate.uri.fsPath === workspace.root);
    // What comes before the sessions: null if there are to be none, and what the runs read if the tester left it.
    const preparing = (async (): Promise<{ recorded?: Recorded } | null> => {
        if (before) {
            before.stopping = true;
            before.stop?.();
            await before.prepared;
        }
        if (replaced()) {
            return null;
        }
        const build = debugBuildCommand(workspace, named);
        if (build !== null) {
            let cancelled = false;
            const built = await execute(workspace, `Building ${named}`, build, {}, () => cancelled = true, chain);
            if (replaced() || cancelled) {
                // (the one who cancelled it knows)
                return null;
            }
            if (built.code !== 0) {
                output.appendLine(plain(built.text));
                output.show();
                vscode.window.showErrorMessage(`${named} could not be built`);
                return null;
            }
        }
        if (!twice && extra === undefined) {
            return {};
        }
        if (extra === undefined && !leavesRuns(workspace)) {
            // (said once for a project: it is so for every task of it)
            if (!olderSaid.has(workspace.root)) {
                olderSaid.add(workspace.root);
                vscode.window.showWarningMessage(`${named} is debugged reading its test as it is, and not what each of its runs is sent: ` +
                    'the tester of the project is older than this extension, or was changed. CHelper: Update Project Files (Tester, Templates) brings one that is older up to date.');
            }
            return {};
        }
        // The solution is debugged by itself, and reads what the tester would have sent it: the tester runs
        // the test first, leaving what every run was sent, and the runs are debugged one after the other.
        const recorded = await recordRuns(workspace, named, on!, chain, extra);
        if (recorded !== null && (replaced() || (recorded.inputs.length === 0 && recorded.whole === undefined))) {
            // (nothing of it is read: a generated test that was left is, by the one session)
            freeRecording(workspace, recorded.recording);
        }
        return recorded === null || replaced() ? null : { recorded };
    })();
    preparing.then(settled, settled);
    whileStarting(key, preparing);
    let prepared: { recorded?: Recorded } | null;
    try {
        prepared = await preparing;
    } catch (error) {
        over();
        throw error;
    }
    if (prepared !== null && replaced()) {
        // another Debug of the task has come meanwhile: this one starts no session
        if (prepared.recorded !== undefined) {
            freeRecording(workspace, prepared.recorded.recording);
        }
        prepared = null;
    }
    if (prepared === null) {
        over();
        return false;
    }
    const recorded = prepared.recorded;
    if (recorded !== undefined) {
        const printed = () => {
            output.appendLine(plain(recorded.text));
            return ' What the run printed is in the output of CHelper.';
        };
        const ended = recorded.code === 0 ? '' : ` (it ended with ${recorded.code ?? 'no exit code'})`;
        const label = extra !== undefined ? `extra test ${extra}` : `test ${on}`;
        const made = extra === undefined ? null : ofGenerated(twice, recorded.inputs.length, recorded.whole !== undefined);
        if (made === 'nothing') {
            // there is nothing to read a generated test from but what the tester left
            notDebugged(recorded.recording === '' ? `${named} could not be run before it is debugged: ${recorded.text}. Nothing is debugged.`
                : `The run of ${named} on extra test ${extra} that comes before the debugger left no test${ended}` +
                    // (the usual reason, in the words of the tester)
                    `${(/there is no generated test[^\r\n]*/.exec(plain(recorded.text)) ?? [''])[0].replace(/^(.)/, ', $1')}: nothing is debugged.` + printed());
            freeRecording(workspace, recorded.recording);
            over();
            return false;
        }
        if (recorded.recording === '') {
            // (nowhere to keep it: the test was not run)
            vscode.window.showWarningMessage(`${named} could not be run before it is debugged: ${recorded.text}. ` +
                'The solution is debugged reading the test as it is.');
        } else if (made !== null || recorded.inputs.length > 0) {
            // A generated test of a task that is not run twice is read as it is, in the one session, whatever
            // its interactor was sent: as a stored one is.
            const numbered = made === null || made === 'runs';
            if (made === 'test' && !fs.existsSync(recorded.whole!.replace(/\.in$/, '.ans')) && /brute\S* failed/.test(plain(recorded.text))) {
                // (the test is there, and its answer is not: why is in what the run printed)
                vscode.window.showWarningMessage(`The slow solution of ${named} failed on extra test ${extra}, which has no answer for it: ` +
                    'the solution is debugged on it all the same.' + printed());
            }
            if (extra !== undefined && recorded.whole !== undefined) {
                // (a generated test is no file of the task: where it is, with its answer if it has one, is told)
                output.appendLine(`Extra test ${extra} of ${named} is debugged: the test is ${recorded.whole}` +
                    (fs.existsSync(recorded.whole.replace(/\.in$/, '.ans')) ? `, its answer ${recorded.whole.replace(/\.in$/, '.ans')}` : ''));
            }
            const runs = numbered ? recorded.inputs : [recorded.whole!];
            if (made === 'testForRuns') {
                // (as with a stored test whose run left nothing of what its runs read)
                vscode.window.showWarningMessage(`The run of ${named} on ${label} left nothing of what its runs read${ended}` +
                    ': the solution is debugged reading the test as it is.' + printed());
            }
            if (numbered && recorded.inputs.length === 1) {
                // (a first run that failed is the usual reason, and the run says it)
                vscode.window.showWarningMessage(`The run of ${named} on ${label} left what only its first run read${ended}: ` +
                    'that run is debugged, and no second one.' + (/stopped after/.test(recorded.text)
                        ? ' (The run before the debugger is of the build that is debugged, and is stopped at twice the time limit.)' : '') + printed());
            }
            let lost = false;
            let configurations: vscode.DebugConfiguration[];
            try {
                configurations = runs.map((input, index) =>
                    debugConfiguration(workspace, named, on, lldb, process.platform, input, numbered ? index + 1 : 0) as unknown as vscode.DebugConfiguration);
            } catch (error) {
                over();
                freeRecording(workspace, recorded.recording);
                throw error;
            }
            return await debugOneByOne(configurations.length, index => {
                if (index + 1 === configurations.length) {
                    // nothing comes after this one: the Debug is over but for its last session
                    over();
                }
                const session = debugged(root, configurations[index], () => lost = true);
                whileStarting(key, session.started);
                if (session.known !== undefined) {
                    // (starting until it is known which session it is: the editor may say that it started before that)
                    whileStarting(key, session.known);
                }
                return session;
            }, replaced, (index, code) => {
                vscode.window.showInformationMessage(`Run ${index + 1} of ${named} ` +
                    (lost ? 'could not be followed (its session was not found)'
                        : code === undefined ? 'was stopped, or its debugger did not say how it ended' : `ended with ${code}`) +
                    `: run ${index + 2} is not debugged.`);
            }, error => report(error, `Could not debug the next run of ${named}`), () => {
                // No session of this Debug is there any more: what its runs read may go. (Not where a session was
                // started and never known: it may still be there, reading.)
                over();
                if (!lost) {
                    freeRecording(workspace, recorded.recording);
                }
            });
        }
        else {
            vscode.window.showWarningMessage(`The run of ${named} on test ${on} left nothing of what its runs read${ended}` +
                ': the solution is debugged reading the test as it is.' + printed());
        }
    }
    over();
    return await whileStarting(key, vscode.debug.startDebugging(root, debugConfiguration(workspace, named, on, lldb) as unknown as vscode.DebugConfiguration));
}

/** Why a generated test was not debugged, each time it was not: said, and kept for the tests of the extension. */
const notDebuggedSaid: string[] = [];

function notDebugged(message: string): void {
    // (the last of them: nobody reads a long history)
    notDebuggedSaid.push(message);
    notDebuggedSaid.splice(0, Math.max(0, notDebuggedSaid.length - 20));
    vscode.window.showWarningMessage(message);
}

/** What the Debug of a task is starting, by project and task: the run before its sessions, a session. */
const starting = new Map<string, Set<object>>();

/** The Debug of that project and task is starting something until the promise is settled. */
function whileStarting<T>(key: string, promise: PromiseLike<T>): PromiseLike<T> {
    const what = {};
    const all = starting.get(key) ?? new Set<object>();
    starting.set(key, all.add(what));
    const settled = () => {
        // (in the set it was put in: a Debug that was started anyway has a set of its own)
        all.delete(what);
        if (all.size === 0 && starting.get(key) === all) {
            starting.delete(key);
        }
    };
    promise.then(settled, settled);
    return promise;
}

/**
 * A Debug of a task that goes on: what of it is run before its sessions, the build and the run that has what
 * its runs read, which can be stopped, and when that is over.
 */
interface Chain extends Running {
    prepared: Promise<void>;
}

/** What the run that comes before the sessions of a Debug left: the files in the order of the runs, in their directory (from the root of the project), and how it ended. */
interface Recorded {
    inputs: string[];
    /** The generated test that was run, as the tester left it. */
    whole?: string;
    recording: string;
    code: number | null;
    text: string;
}

/** The projects it was said of that their files are older than what Debug of a run twice task asks for. */
const olderSaid = new Set<string>();


/** The Debugs of run twice tasks that go on, by project and task: what is there for a task is the latest. */
const chains = new Map<string, Chain>();

/**
 * Runs the task on the test, with the tester, in the build that is debugged, to have what every run of the
 * solution is sent: the files, in the order of the runs, in a directory of this Debug, which is kept until
 * it is freed. No files if the task could not be run, fewer than there are runs if a run
 * failed; null if the run was cancelled.
 */
async function recordRuns(workspace: Workspace, task: string, test: string, running: Running, extra?: number): Promise<Recorded | null> {
    const command = runCommand(workspace, task, tasks.load(workspace, task), false);
    let recording: string;
    try {
        recording = newRecording(workspace, task);
    } catch (error) {
        // nowhere to keep what the runs read: the solution is debugged reading the test, and why is said
        return { inputs: [], recording: '', code: null, text: error instanceof Error ? error.message : String(error) };
    }
    keepRecording(workspace, recording);
    let cancelled = false;
    let ran: { code: number | null; text: string };
    try {
        // (told what a run of the task is told, but for the tests: what the programs print is not kept back)
        // (a generated test is asked for by its number, and is called the same whatever its number)
        ran = await execute(workspace, extra === undefined ? `Running ${task} on test ${test} for what its runs read`
            : `Running ${task} on extra test ${extra} for the debugger to have it`, command,
            { ...testerEnvironment(workspace, task, extra === undefined ? { report: false, tests: [test] } : { report: false, extra: [extra] }),
                CHELPER_RUN_INPUTS: recording },
            () => cancelled = true, running);
    } catch (error) {
        freeRecording(workspace, recording);
        throw error;
    }
    if (cancelled) {
        freeRecording(workspace, recording);
        return null;
    }
    const whole = path.join(workspace.root, ...recording.split('/'), GENERATED + '.in');
    return { inputs: recordedRuns(workspace, recording, test), whole: extra !== undefined && fs.existsSync(whole) ? whole : undefined,
        recording, code: ran.code, text: ran.text };
}

/** How many debug sessions were started by [debugged]: what tells the session of one from that of another. */
let launches = 0;

/** What a configuration that [debugged] starts has the number of its launch in: sessions are alike by their names. */
const LAUNCH = '__chelperLaunch';

/** How long a session that is said to have started is waited for to be known. */
const UNKNOWN = 5000;

/** How long the debugger of a session that is started anew is waited for, once the one before it is gone: there is a build before it, at times. */
const RESTART = 10 * 60 * 1000;

/** How long what a debugger said last is waited for once the debugger is gone. */
const LAST_WORDS = 250;

/** How long the exit code of a program is waited for once its debug session is over: a debugger may tell it last. */
const EXIT_CODE = 2000;

/**
 * Starts a debug session. `started` says whether it did, and `over` is over when the session is, with the
 * exit code of the program that was debugged, if the debugger told it. The session is the one that has the
 * number of this launch in its configuration.
 */
function debugged(root: vscode.WorkspaceFolder | undefined, configuration: vscode.DebugConfiguration, lost: () => void = () => undefined): Debugged {
    const launch = ++launches;
    let code: number | undefined;
    let own: string | undefined;
    let told: (() => void) | undefined;
    let silent = false;
    // Whether the program was ending by itself when the debugger was told to end it. One that is told to
    // while the program goes on was stopped, by the one who debugs it: how it ended then says nothing.
    let ending = false;
    let stopped = false;
    // Whether the session is being started anew, by the one who debugs: what ends then is not the run.
    let anew = false;
    // Which of the debuggers of the session is the one that is heard: one that is started anew has another,
    // and what the one before it still says, or what was waited for on its account, is of no run any more.
    let generation = 0;
    // Whether the editor is still to say that the session whose debugger was ended, to be started anew, is
    // over: that is not the end of the run, whenever it is said. (Not once the program that was started
    // anew is ending itself: what is over then is that.)
    let endOfOld = false;
    let waitedAnew: ReturnType<typeof setTimeout> | undefined;
    let learnt: () => void = () => undefined;
    const known = new Promise<void>(resolve => learnt = resolve);
    const tracker = vscode.debug.registerDebugAdapterTrackerFactory(configuration.type, {
        createDebugAdapterTracker: session => {
            if (session.configuration[LAUNCH] !== launch || session.parentSession !== undefined) {
                return undefined;
            }
            own = session.id;
            learnt();
            // (what the debugger of a session that was started anew says is not what the one before it said)
            code = undefined;
            ending = stopped = silent = anew = false;
            const mine = ++generation;
            clearTimeout(waitedAnew);
            waitedAnew = undefined;
            return {
                onDidSendMessage: (message: { type?: string; event?: string; body?: { exitCode?: number } }) => {
                    if (mine !== generation || anew) {
                        // (a debugger that is ended for another to come says nothing of the run any more)
                        return;
                    }
                    if (message.type === 'event' && (message.event === 'exited' || message.event === 'terminated')) {
                        ending = true;
                        endOfOld = false;
                    }
                    if (message.type === 'event' && message.event === 'exited') {
                        code = message.body?.exitCode;
                        told?.();
                    }
                },
                onWillReceiveMessage: (message: { type?: string; command?: string; arguments?: { restart?: boolean } }) => {
                    if (mine !== generation) {
                        return;
                    }
                    if (message.type === 'request' && message.command === 'restart') {
                        // (the program is started anew by its debugger: how the one before it ended says nothing)
                        code = undefined;
                        ending = false;
                    }
                    // (one that is started anew is not stopped for that, nor is it over: how the program
                    // that is ended for it ended says nothing)
                    if (message.type === 'request' && (message.command === 'terminate' || message.command === 'disconnect')) {
                        if (message.arguments?.restart === true) {
                            anew = true;
                            endOfOld = true;
                            code = undefined;
                        } else if (!ending) {
                            stopped = true;
                        }
                    }
                },
                // a debugger that is gone tells nothing any more
                onExit: () => {
                    if (mine !== generation) {
                        return;
                    }
                    if (anew) {
                        // (the debugger that comes in its place tells the rest; should none come, the session is over)
                        code = undefined;
                        clearTimeout(waitedAnew);
                        waitedAnew = setTimeout(() => {
                            if (anew && mine === generation) {
                                // (no run that ended well: it was ended, and nothing came in its place)
                                anew = false;
                                code = undefined;
                                stopped = true;
                                over_();
                            }
                        }, RESTART);
                        return;
                    }
                    // (what it said last may still be on its way: how the program ended is waited for a moment longer)
                    setTimeout(() => {
                        if (mine === generation) {
                            silent = true;
                            endOfOld = false;
                            told?.();
                        }
                    }, LAST_WORDS);
                },
            };
        },
    });
    // (the session is known when it starts as well, should its debugger be told of in another way)
    const beginning = vscode.debug.onDidStartDebugSession(session => {
        if (session.configuration[LAUNCH] === launch && session.parentSession === undefined) {
            own = session.id;
            learnt();
        }
    });
    const started = vscode.debug.startDebugging(root, { ...configuration, [LAUNCH]: launch });
    let over_: () => void = () => undefined;
    const over = new Promise<{ code: number | undefined }>(resolve => {
        const done = () => {
            learnt();
            clearTimeout(waitedAnew);
            ended.dispose();
            beginning.dispose();
            tracker.dispose();
            resolve({ code: stopped ? undefined : code });
        };
        const ended = vscode.debug.onDidTerminateDebugSession(session => {
            if (session.parentSession !== undefined || (session.id !== own && session.configuration[LAUNCH] !== launch)) {
                return;
            }
            if (anew || endOfOld) {
                // It is started anew: the session that comes of that is this run still (should none come, it
                // is over). Also where the debugger that came in its place is there already.
                endOfOld = false;
                if (anew && waitedAnew === undefined) {
                    const mine = generation;
                    waitedAnew = setTimeout(() => {
                        if (anew && mine === generation) {
                            anew = false;
                            code = undefined;
                            stopped = true;
                            done();
                        }
                    }, RESTART);
                }
                return;
            }
            if (code !== undefined || silent || stopped) {
                done();
                return;
            }
            const waited = setTimeout(done, EXIT_CODE);
            told = () => {
                clearTimeout(waited);
                done();
            };
        });
        over_ = done;
        // one that did not start is over, and so is one that started as a session that is not known here
        // a moment later: the editor may say that it started before it says which session it is
        started.then(did => {
            if (!did) {
                done();
            } else if (own === undefined) {
                setTimeout(() => {
                    if (own === undefined) {
                        lost();
                        done();
                    }
                }, UNKNOWN);
            }
        }, done);
    });
    return { started, over, known };
}

// ---- the archive ----

async function closeEditors(workspace: Workspace, names: string[]): Promise<void> {
    const gone = vscode.window.tabGroups.all.flatMap(group => group.tabs).filter(tab => {
        const uri = (tab.input as { uri?: vscode.Uri } | undefined)?.uri;
        return uri?.scheme === 'file' && names.includes(workspace.taskOf(uri.fsPath) ?? '');
    });
    await vscode.window.tabGroups.close(gone, true);
}

async function remove(workspace: Workspace, names: string[], mode: tasks.ArchiveMode): Promise<void> {
    await vscode.workspace.saveAll(false);
    await closeEditors(workspace, names);
    const done: string[] = [];
    for (const name of names) {
        try {
            const problems = tasks.archive(workspace, name, mode);
            done.push(name);
            if (problems.length > 0) {
                // the task is archived all the same
                vscode.window.showWarningMessage(`Task ${name}: ${problems.join('\n')}`);
            }
        } catch (error) {
            report(error, `Could not archive ${name}`);
        }
    }
    testing?.refresh();
    updateStatus();
    if (done.length > 0) {
        vscode.window.showInformationMessage(done.length === 1 ? `Task ${done[0]} is done with` : `${done.length} tasks are done with`);
    }
}

const ARCHIVE_MODES: tasks.ArchiveMode[] = ['solution', 'solutionAndTests', 'delete'];

/**
 * Archives tasks. Which ones and how is asked for, unless both are given: the names of the tasks, and
 * "solution", "solutionAndTests" or "delete".
 */
async function archive(given?: unknown, how?: unknown): Promise<void> {
    const workspace = requireProject();
    if (workspace === null) {
        return;
    }
    if (Array.isArray(given) && ARCHIVE_MODES.includes(how as tasks.ArchiveMode)) {
        const known = given.filter((name): name is string => typeof name === 'string' && workspace.hasTask(name));
        if (known.length > 0) {
            await remove(workspace, known, how as tasks.ArchiveMode);
        }
        return;
    }
    const contests = tasks.contests(workspace);
    if (contests.size === 0) {
        vscode.window.showInformationMessage('There are no tasks to archive');
        return;
    }
    const current = currentTask(workspace);
    const items: (vscode.QuickPickItem & { task?: string })[] = [];
    for (const [contest, names] of contests) {
        items.push({ label: contest, kind: vscode.QuickPickItemKind.Separator });
        const mine = current !== null && names.includes(current);
        items.push(...names.map(name => ({ label: name, task: name, picked: mine })));
    }
    const picked = await vscode.window.showQuickPick(items, { canPickMany: true, placeHolder: 'The tasks to archive' });
    const names = (picked ?? []).map(item => item.task).filter((name): name is string => name !== undefined);
    if (names.length === 0) {
        return;
    }
    const modes: { label: string; mode: tasks.ArchiveMode }[] = [{ label: 'Archive', mode: 'solution' }];
    if (tasks.canArchiveWithTests(workspace)) {
        modes.push({ label: 'Archive with tests', mode: 'solutionAndTests' });
    }
    modes.push({ label: 'Delete', mode: 'delete' });
    const mode = await vscode.window.showQuickPick(modes, { placeHolder: names.length === 1 ? `What to do with ${names[0]}` : `What to do with ${names.length} tasks` });
    if (mode !== undefined) {
        await remove(workspace, names, mode.mode);
    }
}

async function deleteTask(): Promise<void> {
    const workspace = requireProject();
    const task = workspace && await requireTask(workspace);
    if (!workspace || !task) {
        return;
    }
    const choice = await vscode.window.showWarningMessage(`Delete task ${task} with its tests?`, { modal: true }, 'Delete');
    if (choice === 'Delete') {
        await remove(workspace, [task], 'delete');
    }
}

/** Makes archived solutions tasks again. The files are asked for, unless their paths are given. */
async function restore(given?: unknown): Promise<void> {
    const workspace = requireProject();
    if (workspace === null) {
        return;
    }
    const files = Array.isArray(given) ? given.filter((file): file is string => typeof file === 'string').map(file => vscode.Uri.file(file))
        : await vscode.window.showOpenDialog({
            defaultUri: vscode.Uri.file(fs.existsSync(workspace.archive) ? workspace.archive : workspace.root),
            canSelectMany: true, openLabel: 'Restore', title: 'The archived solutions to make tasks again',
            filters: { [workspace.language.title]: [workspace.language.extension] },
        });
    const bare: string[] = [];
    for (const file of files ?? []) {
        try {
            const restored = tasks.restore(workspace, file.fsPath);
            if (!restored.described) {
                bare.push(restored.task);
            }
            if (restored.notices.length > 0) {
                // a command that came with the archive is run when the task is: it is said before that
                vscode.window.showWarningMessage(`Task ${restored.task} was restored: ${restored.notices.join('\n')}`);
            }
            testing?.refresh();
            await open(workspace.mainFile(restored.task));
        } catch (error) {
            report(error, `Could not restore ${path.basename(file.fsPath)}`);
        }
    }
    if (bare.length > 0) {
        vscode.window.showWarningMessage(`Restored without tests and settings, which were not archived: ${bare.join(', ')}`);
    }
}

// ---- the browser ----

async function startListener(loud: boolean): Promise<void> {
    const port = vscode.workspace.getConfiguration('chelper').get<number>('port', 4243);
    const on = await listener!.start(port);
    if (!on && loud) {
        vscode.window.showWarningMessage(`Port ${port} is taken, probably by another window or by an IDE with CHelper. ` +
            'Tasks from the browser go there.');
    }
    updateStatus();
}

async function toggleListener(): Promise<void> {
    if (listener!.isListening) {
        listener!.stop();
        updateStatus();
    } else if (requireProject() !== null) {
        await startListener(true);
    }
}

/** What the extension shows of itself to who activates it: its own tests ask it what a run ended with. */
export interface Api {
    /**
     * The tests that failed in the run that was started last, each as `<task>/<test>`; of a run of several
     * tasks, the ones of them all.
     */
    failedTests(): string[];
    /** The tests that were reported to the Testing view as passed in that run, named the same way. */
    passedTests(): string[];
    /** What the failed tests of that run were reported with: the message, and what a wrong answer was compared to. */
    failures(): Failure[];
    /**
     * Of that run: what the command of the task that was run last ended with (null if it was not started or
     * was ended by a signal), and what the commands of its tasks printed, without the colours.
     */
    lastRun(): { exitCode: number | null; output: string };
    /** How many runs have ended since the extension was started, however they were started. */
    finishedRuns(): number;
    /**
     * Calls what the Run or the Debug profile of the Testing view calls, for the tests of those names
     * (`<task>` or `<task>/<test>`; all without them), leaving the excluded ones out.
     */
    runProfile(kind: 'run' | 'debug', include: string[] | undefined, exclude: string[]): Promise<void>;
    /** The tests the Testing view has been given, each as `<task>/<test>`. */
    tests(): string[];
    /** Why generated tests were not debugged, each time one was not, in what was said then. */
    notDebugged(): string[];
}

/** Where it is kept which starter the update of the project files was last offered for. */
const OFFERED = 'chelper.starter.offered';

/**
 * Update Project Files: what the project was given when it was set up, its tester and its templates, is
 * compared with what a project is given today, see `starter.outdated`. The files nobody changed can be
 * replaced; the ones that were changed stay, and can be looked at next to those of today.
 *
 * @param asked whether somebody asked for it. Otherwise it is the look taken when the folder is opened: it
 * says nothing if there is nothing to do, and offers the same starter once.
 */
async function updateProjectFiles(context: vscode.ExtensionContext, asked: boolean): Promise<void> {
    const workspace = asked ? requireProject() : project();
    if (workspace === null) {
        return;
    }
    const settings = workspace.settings;
    try {
        const version = starter.version(starterDirectory, settings.language);
        if (!asked && context.workspaceState.get(OFFERED) === version) {
            return;
        }
        const found = starter.outdated(starterDirectory, workspace.root, settings);
        const updates = [...found.stale, ...found.added];
        if (updates.length === 0 && found.changed.length === 0) {
            if (asked) {
                vscode.window.showInformationMessage('The tester and the templates of the project are the ones this version of CHelper gives a new project.');
            }
            return;
        }
        const names = (items: starter.Item[]) => items.slice(0, 6).map(item => item.file).join(', ') +
            (items.length > 6 ? ` and ${items.length - 6} more` : '');
        let message = 'This version of CHelper gives a new project another tester or other templates than this project has.';
        if (updates.length > 0) {
            message += ` Can be updated, not changed since the project was given them, or new: ${names(updates)}.`;
        }
        if (found.changed.length > 0) {
            message += ` Changed in the project, or with a file that was, and left as ${found.changed.length === 1 ? 'it is' : 'they are'}: ${names(found.changed)}.`;
        }
        const update = `Update ${updates.length} ${updates.length === 1 ? 'File' : 'Files'}`;
        const differences = 'Show Differences';
        const later = 'Not Now';
        const choice = await vscode.window.showInformationMessage(message,
            ...(updates.length > 0 ? [update] : []), ...(found.changed.length > 0 ? [differences] : []), later);
        if (choice === undefined) {
            return;
        }
        await context.workspaceState.update(OFFERED, version);
        if (choice === update) {
            const written = starter.update(starterDirectory, workspace.root, settings);
            vscode.window.showInformationMessage(written.length === 0 ? 'Nothing was updated: the files are not what they were.'
                : `Updated ${written.join(', ')}. Tasks that are there already stay as they are.`);
        } else if (choice === differences) {
            for (const item of found.changed) {
                if (!fs.existsSync(item.target) || fs.statSync(item.target).isDirectory()) {
                    continue;
                }
                // what a new project is given, as the extension has it, on the left; the project's own on the right
                await vscode.commands.executeCommand('vscode.diff',
                    vscode.Uri.file(path.join(starterDirectory, settings.language.id, item.file)), vscode.Uri.file(item.target),
                    `${item.file}: CHelper ↔ this project`, { preview: false });
            }
        }
    } catch (error) {
        if (asked) {
            report(error, 'Could not compare the project with what CHelper gives a new one');
        }
    }
}

export async function activate(context: vscode.ExtensionContext): Promise<Api> {
    starterDirectory = path.join(context.extensionPath, 'starter');
    output = vscode.window.createOutputChannel('CHelper');
    taskStatus = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Left, 10);
    taskStatus.command = 'chelper.run';
    listenerStatus = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Left, 9);
    listenerStatus.command = 'chelper.toggleListener';
    listener = new Listener(task => {
        const workspace = project();
        if (workspace !== null) {
            // the description only: how a task is interacted with, a command that is run, is not for a request to say
            createAndOpen(workspace, task).catch(error => report(error, 'Could not open the task that came from the browser'));
        }
    });
    testing = new Testing(project, (task, test, extra) => debug(task, test, false, extra));
    const commands: Record<string, (...given: unknown[]) => unknown> = {
        'chelper.setup': setup,
        'chelper.updateProjectFiles': () => updateProjectFiles(context, true),
        'chelper.newTask': newTask,
        'chelper.run': () => run(false),
        'chelper.stress': () => run(true),
        'chelper.runInTerminal': runInTerminal,
        'chelper.debug': () => debug(),
        'chelper.copySubmission': copySubmission,
        'chelper.submit': submit,
        'chelper.login': login,
        'chelper.addPart': addPart,
        'chelper.setInteractor': setInteractor,
        'chelper.addTest': addTest,
        'chelper.toggleRelease': toggleRelease,
        'chelper.archive': archive,
        'chelper.restore': restore,
        'chelper.deleteTask': deleteTask,
        'chelper.libraryTests': libraryTests,
        'chelper.toggleListener': toggleListener,
    };
    for (const [id, handler] of Object.entries(commands)) {
        context.subscriptions.push(vscode.commands.registerCommand(id, handler));
    }
    const settings = vscode.workspace.createFileSystemWatcher(`**/${SETTINGS_FILE}`);
    settings.onDidChange(projectChanged);
    settings.onDidCreate(projectChanged);
    settings.onDidDelete(projectChanged);
    context.subscriptions.push(output, taskStatus, listenerStatus, testing, settings,
        { dispose: () => listener?.stop() },
        vscode.window.onDidChangeActiveTextEditor(updateStatus),
        vscode.workspace.onDidChangeWorkspaceFolders(projectChanged),
        vscode.workspace.onDidSaveTextDocument(document => {
            if (path.basename(document.uri.fsPath) === 'task.json') {
                testing?.refresh();
                updateStatus();
            }
        }));
    await projectChanged();
    // a project set up by an earlier version keeps the tester and the templates of that version
    void updateProjectFiles(context, false);
    return {
        failedTests: () => [...(testing?.lastFailed ?? [])],
        passedTests: () => [...(testing?.lastPassed ?? [])],
        failures: () => (testing?.lastFailures ?? []).map(failure => ({ ...failure })),
        lastRun: () => ({ exitCode: testing?.lastExitCode ?? null, output: testing?.lastOutput ?? '' }),
        finishedRuns: () => testing?.finished ?? 0,
        runProfile: async (kind, include, exclude) => {
            await testing?.runProfile(kind, include, exclude);
        },
        tests: () => testing?.tests() ?? [],
        notDebugged: () => [...notDebuggedSaid],
    };
}

/** The runs that are under way are stopped: they are groups of programs of their own, and would go on. */
export async function deactivate(): Promise<void> {
    listener?.stop();
    // what is run before the sessions of a Debug is not left running
    for (const chain of chains.values()) {
        chain.stopping = true;
        chain.stop?.();
    }
    chains.clear();
    // (and nothing is read from by a Debug of this editor any more, as far as another one is told)
    freeRecordings();
    await testing?.stop();
}
