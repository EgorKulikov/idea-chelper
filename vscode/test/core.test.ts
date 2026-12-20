import { test } from 'node:test';
import * as assert from 'node:assert/strict';
import * as cp from 'child_process';
import * as fs from 'fs';
import * as http from 'http';
import * as net from 'net';
import * as os from 'os';
import * as path from 'path';
import { Properties } from '../src/properties';
import { LANGUAGES, Settings, Workspace, isMemoryLimit, language, replaceFile } from '../src/workspace';
import * as starter from '../src/starter';
import * as tasks from '../src/tasks';
import { Debugged, debugConfiguration, debugOneByOne, freeRecording, freeRecordings, generatedItem, isPlainName, isRecordingKept, keepRecording, leavesExtra, leavesRuns, ofGenerated, newRecording, recordDirectory, recordedRun, recordedRuns, defaultPython, gone, kill, pythonCommand, runCommand, splitArguments, submissionCommand,
    submissionCopy, submissionPlace, writtenSince,
    JUDGES, SUBMITTER_SITES, judgeOf, judgesFor, loginCommand, submitterCommand, submitterRefusal, testerEnvironment, testsCommand, testsLeft } from '../src/commands';
import { Printed, lineReader, parseMessage, plain, storedTest } from '../src/teamcity';
import { Listener, answer, isLoopback, parseTask } from '../src/listener';

/** The starters as they are in the repository: what the IntelliJ plugin hands out too. */
const STARTER = path.join(__dirname, '..', '..', '..', 'src', 'main', 'resources', 'starter');

const TASK = {
    name: 'A. Sum', group: 'Codeforces - Probe Round', url: 'https://codeforces.com/contest/1/problem/A',
    interactive: false, timeLimit: 1000, tests: [{ input: '2\n1 2\n-3 4\n', output: '3\n1\n' }],
    testType: 'multiNumber', input: { type: 'stdin' }, output: { type: 'stdout' },
};

function temporary(): string {
    return fs.mkdtempSync(path.join(os.tmpdir(), 'chelper-vscode-'));
}

function project(id: string): Workspace {
    const root = temporary();
    const settings = new Settings(language(id)!);
    settings.save(root);
    starter.create(STARTER, root, settings);
    const workspace = Workspace.detect(root);
    assert.ok(workspace, 'the folder is a project now');
    return workspace;
}

function files(directory: string): string[] {
    const result: string[] = [];
    const walk = (current: string) => {
        for (const name of fs.readdirSync(current).sort()) {
            const full = path.join(current, name);
            if (fs.statSync(full).isDirectory()) {
                walk(full);
            } else {
                result.push(path.relative(directory, full).split(path.sep).join('/'));
            }
        }
    };
    walk(directory);
    return result;
}

function available(command: string): boolean {
    return cp.spawnSync(command, ['--version'], { stdio: 'ignore' }).status === 0;
}

/**
 * With CHELPER_REQUIRE_TOOLS set to anything, a test whose tools are not on the machine fails instead of
 * being skipped: where everything is meant to be there, a skip is a test that did not run.
 */
const REQUIRE_TOOLS = (process.env.CHELPER_REQUIRE_TOOLS ?? '') !== '';
const CARGO = available('cargo');
/** Python as the extension starts it where the project does not say: the name it has on this machine. */
const PYTHON_NAME = defaultPython();
const PYTHON = available(PYTHON_NAME);
if (CARGO && !process.env.CARGO_TARGET_DIR) {
    // a new project builds its crates anew: with one place for all the runs, the one the integration
    // tests use too, only the first is long
    process.env.CARGO_TARGET_DIR = path.join(os.homedir(), '.cache', 'chelper-vscode-test', 'cargo-target');
}

/** Whether a test that needs the tool is skipped; when the tools are required it runs, and [needs] fails it. */
function skipWithout(tool: boolean): boolean {
    return !tool && !REQUIRE_TOOLS;
}

function needs(tool: boolean, name: string): void {
    assert.ok(tool, `${name} is not on this machine, and CHELPER_REQUIRE_TOOLS is set`);
}

test('properties are read as Java reads them and changed in place', () => {
    const properties = new Properties('# mine\nlanguage = cpp\npath\\ with=a\\\\b\\u0041\nother : kept\nlong=a\\\n   b\n');
    assert.equal(properties.get('language'), 'cpp');
    assert.equal(properties.get('path with'), 'a\\bA');
    assert.equal(properties.get('other'), 'kept');
    assert.equal(properties.get('long'), 'ab');
    assert.equal(properties.get('none', 'x'), 'x');
    properties.set('language', 'python');
    properties.set('added', ' é\\');
    assert.equal(properties.toString(), '# mine\nlanguage=python\npath\\ with=a\\\\b\\u0041\nother : kept\nlong=a\\\n   b\n' +
        'added=\\ \\u00e9\\\\\n');
    assert.equal(new Properties(properties.toString()).get('added'), ' é\\');
});

test('settings: a save leaves the bytes of what it does not set, and writes what Java reads', () => {
    const root = temporary();
    fs.writeFileSync(path.join(root, 'CMakeLists.txt'), 'project(x)\n');
    const file = path.join(root, 'chelper.properties');
    // written by hand as Java reads the file, in Latin-1: the 0xE9 is an e with an acute, and no UTF-8
    const mine = Buffer.concat([Buffer.from('# caf'), Buffer.from([0xe9]), Buffer.from('\nauthor=Ren'), Buffer.from([0xe9]),
        Buffer.from(' \\u0416\n')]);
    fs.writeFileSync(file, Buffer.concat([Buffer.from('language=cpp\n'), mine, Buffer.from('submitterCommand=old\n')]));
    const settings = Workspace.detect(root)!.settings;
    assert.equal(settings.submitterCommand, 'old');
    settings.submitterCommand = 'caf\u00e9 \u0436 --fast';
    settings.save(root);
    const saved = fs.readFileSync(file);
    assert.ok(saved.includes(mine), 'the lines of another tool have the bytes they had');
    assert.ok(saved.every(byte => byte === 0xe9 || byte < 0x7f), 'and nothing else that is not ASCII is written');
    assert.equal(saved.filter(byte => byte === 0xe9).length, 2);
    // what is set is written as Java's store writes it: an escape for every character that is not ASCII
    assert.ok(saved.includes(Buffer.from('submitterCommand=caf\\u00e9 \\u0436 --fast\n')), saved.toString('latin1'));
    // read as Java reads it, each byte a character and the escapes decoded: the same values
    const java = new Properties(saved.toString('latin1'));
    assert.equal(java.get('submitterCommand'), 'caf\u00e9 \u0436 --fast');
    assert.equal(java.get('author'), 'Ren\u00e9 \u0416');
    assert.equal(Workspace.detect(root)!.settings.submitterCommand, 'caf\u00e9 \u0436 --fast');
    // and a second save changes nothing
    Workspace.detect(root)!.settings.save(root);
    assert.deepEqual(fs.readFileSync(file), saved);
});

test('properties: what is written is read back, whatever letters it is in', () => {
    const values: Record<string, string> = {
        defaultDirectory: '\u0437\u0430\u0434\u0430\u0447\u0438',
        submitterCommand: 'C:\\tools\\sub mitter\t--fast',
        spaces: ' \u043f\u0440\u043e\u0431\u0435\u043b \u0432 \u043d\u0430\u0447\u0430\u043b\u0435 \u0438 \u0432 \u043a\u043e\u043d\u0446\u0435 ',
        '\u043a\u043b\u044e\u0447 \u0441 = \u0438 : \u0438 #': '# \u043d\u0435 \u043a\u043e\u043c\u043c\u0435\u043d\u0442\u0430\u0440\u0438\u0439! = :',
        outside: 'a \u{1F600} b',
        lines: 'a\nb\r\nc\fd',
        ends: 'with a backslash\\',
        nothing: '',
    };
    assert.equal(values.defaultDirectory.length, 6, 'six letters, not the text of their codes');
    const properties = new Properties('# a comment\n');
    for (const [key, value] of Object.entries(values)) {
        properties.set(key, value);
    }
    const written = properties.toString();
    // as Java writes it, and as it reads the file whatever it takes its bytes for
    assert.match(written, /^[\x20-\x7e\n]*$/, 'nothing but ASCII is written');
    assert.ok(written.includes('defaultDirectory=\\u0437\\u0430\\u0434\\u0430\\u0447\\u0438\n'), written);
    assert.ok(written.includes('submitterCommand=C:\\\\tools\\\\sub mitter\\t--fast\n'), written);
    const read = new Properties(written);
    for (const [key, value] of Object.entries(values)) {
        assert.ok(read.has(key), key);
        assert.equal(read.get(key), value, key);
    }
    // and set again over what is there, it is one line of each still
    for (const [key, value] of Object.entries(values)) {
        read.set(key, value);
    }
    assert.equal(read.toString(), written);

    // a project whose tasks are in a directory of such a name
    const root = temporary();
    const settings = new Settings(language('python')!);
    settings.tasksDirectory = values.defaultDirectory;
    settings.submitterCommand = values.submitterCommand;
    settings.save(root);
    starter.create(STARTER, root, settings);
    const workspace = Workspace.detect(root)!;
    assert.equal(workspace.settings.tasksDirectory, values.defaultDirectory);
    assert.equal(workspace.settings.submitterCommand, values.submitterCommand);
    assert.deepEqual(workspace.settings.problems, []);
    assert.equal(tasks.create(workspace, TASK).task, 'a_sum');
    assert.ok(fs.statSync(path.join(root, values.defaultDirectory, 'a_sum', 'main.py')).isFile());
    assert.deepEqual(workspace.taskNames(), ['a_sum']);
});

test('settings: defaults, what cannot be, and what is kept of the file', () => {
    const root = temporary();
    fs.writeFileSync(path.join(root, 'chelper.properties'), 'author=me\nlanguage=cpp\ndefaultDirectory=../out\ninputExtension=.out\n');
    assert.equal(Workspace.detect(root), null, 'no manifest, no project');
    fs.writeFileSync(path.join(root, 'CMakeLists.txt'), 'project(x)\n');
    const workspace = Workspace.detect(root)!;
    assert.equal(workspace.language.id, 'cpp');
    assert.equal(workspace.settings.tasksDirectory, 'tasks');
    assert.equal(workspace.settings.inputExtension, '.in');
    assert.equal(workspace.settings.problems.length, 2);
    assert.equal(workspace.settings.outputFile, 'output/main.cpp');
    workspace.settings.save(root);
    const saved = fs.readFileSync(path.join(root, 'chelper.properties'), 'utf8');
    assert.ok(saved.startsWith('author=me\nlanguage=cpp\ndefaultDirectory=tasks\n'), saved);
    assert.ok(saved.includes('cppSubmitLanguage=c++\n') && saved.includes('cmakeArguments=\n'), saved);
    // a Java project of the IntelliJ plugin is not one of these
    fs.writeFileSync(path.join(root, 'chelper.properties'), 'language=kotlin\n');
    assert.equal(Workspace.detect(root), null);
    // and a cargo workspace laid out as the command line tool has it is, with no settings at all
    fs.rmSync(path.join(root, 'chelper.properties'));
    fs.writeFileSync(path.join(root, 'Cargo.toml'), '[workspace]\nmembers = [\n]\n');
    assert.equal(Workspace.detect(root), null);
    fs.mkdirSync(path.join(root, 'templates'));
    fs.writeFileSync(path.join(root, 'templates', 'main.rs'), '');
    assert.equal(Workspace.detect(root)!.language.id, 'rust');
});

for (const known of LANGUAGES) {
    test(`${known.title}: the starter is what the repository lists, and nothing is written over`, () => {
        const directory = path.join(STARTER, known.id);
        assert.deepEqual(starter.files(STARTER, known).sort(),
            files(directory).filter(file => file !== 'files.txt' && !file.includes('__pycache__')).sort());
        const root = temporary();
        const settings = new Settings(known);
        assert.ok(starter.isNeeded(root, settings));
        settings.save(root);
        const created = starter.create(STARTER, root, settings);
        assert.ok(created.includes('the templates in templates'), created.join());
        assert.ok(!starter.isNeeded(root, settings));
        assert.ok(fs.existsSync(path.join(root, '.gitignore')) && fs.existsSync(path.join(root, known.manifest)));
        // where the submitter keeps its sessions is not for git
        assert.ok(fs.readFileSync(path.join(root, '.gitignore'), 'utf8').split(/\r?\n/).includes('.submitter_cookies.json'));
        fs.appendFileSync(path.join(root, 'templates', 'main.' + known.extension), '// mine\n');
        fs.rmSync(path.join(root, 'templates', 'snippets.' + known.extension));
        assert.deepEqual(starter.create(STARTER, root, settings), ['the templates in templates']);
        assert.ok(fs.readFileSync(path.join(root, 'templates', 'main.' + known.extension), 'utf8').endsWith('// mine\n'));
    });
}

// ---- Update Project Files ----

test('every file a project is given today is written down in the history of the starter', () => {
    const missing: string[] = [];
    for (const known of LANGUAGES) {
        for (const file of starter.files(STARTER, known)) {
            const text = fs.readFileSync(path.join(STARTER, known.id, file), 'utf8');
            if (!starter.wasGiven(STARTER, known, file, text)) {
                missing.push(`${known.id}/${file}`);
            }
        }
    }
    assert.deepEqual(missing, [], 'a starter file was changed: StarterUpdateTest of the plugin says what to add to history.txt');
});

test('a project that was set up just now has nothing to update', () => {
    for (const known of LANGUAGES) {
        for (const templates of ['templates', 'my/own']) {
            const root = temporary();
            const settings = new Settings(known);
            settings.templatesDirectory = templates;
            starter.create(STARTER, root, settings);
            assert.deepEqual(starter.outdated(STARTER, root, settings), { stale: [], added: [], changed: [] }, `${known.id} ${templates}`);
            assert.deepEqual(starter.update(STARTER, root, settings), []);
        }
    }
    assert.notEqual(starter.version(STARTER, language('rust')!), starter.version(STARTER, language('cpp')!));
});

test('files nobody changed are replaced, new ones added, and the others stay', () => {
    const root = temporary();
    const settings = new Settings(language('rust')!);
    starter.create(STARTER, root, settings);
    const given = (_: string, text: string) => text === '// old\n' || text === '// older\n';
    const today = (file: string) => fs.readFileSync(path.join(STARTER, 'rust', file), 'utf8');
    const names = (items: starter.Item[]) => items.map(item => item.file).sort();
    const at = (file: string) => path.join(root, file);
    fs.writeFileSync(at('tester/src/test_set.rs'), '// old\r\n');
    fs.rmSync(at('tester/src/serve.rs'));
    fs.writeFileSync(at('templates/parts/stress.rs'), '// older\n');
    fs.appendFileSync(at('templates/main.rs'), '// mine\n');
    // the file the submission is written to, and the manifest, are the project's
    fs.writeFileSync(at('main/src/main.rs'), 'fn main() { /* a submission */ }\n');
    fs.appendFileSync(at('Cargo.toml'), '# mine\n');
    fs.appendFileSync(at('.gitignore'), 'mine\n');
    let found = starter.outdated(STARTER, root, settings, given);
    assert.deepEqual(names(found.stale), ['templates/parts/stress.rs', 'tester/src/test_set.rs']);
    assert.deepEqual(names(found.added), ['tester/src/serve.rs']);
    assert.deepEqual(names(found.changed), ['templates/main.rs']);
    assert.equal(found.changed[0].target, at('templates/main.rs'));

    assert.deepEqual(starter.update(STARTER, root, settings, given).sort(),
        ['templates/parts/stress.rs', 'tester/src/serve.rs', 'tester/src/test_set.rs']);
    for (const file of ['tester/src/test_set.rs', 'tester/src/serve.rs', 'templates/parts/stress.rs']) {
        assert.equal(fs.readFileSync(at(file), 'utf8'), today(file));
    }
    assert.ok(fs.readFileSync(at('templates/main.rs'), 'utf8').endsWith('// mine\n'));
    assert.equal(fs.readFileSync(at('main/src/main.rs'), 'utf8'), 'fn main() { /* a submission */ }\n');
    found = starter.outdated(STARTER, root, settings, given);
    assert.deepEqual([names(found.stale), names(found.added), names(found.changed)], [[], [], ['templates/main.rs']]);

    // a crate one file of which was changed is not updated in part
    fs.appendFileSync(at('tester/src/task.rs'), '// mine\n');
    fs.writeFileSync(at('tester/src/test_set.rs'), '// old\n');
    fs.rmSync(at('tester/src/serve.rs'));
    found = starter.outdated(STARTER, root, settings, given);
    assert.deepEqual([names(found.stale), names(found.added)], [[], []]);
    assert.deepEqual(names(found.changed), ['templates/main.rs', 'tester/src/task.rs', 'tester/src/test_set.rs']);
    assert.deepEqual(starter.update(STARTER, root, settings, given), []);
    assert.ok(!fs.existsSync(at('tester/src/serve.rs')));

    // a crate the project does not have is not the business of an update
    fs.rmSync(at('algo_lib'), { recursive: true });
    assert.ok(starter.outdated(STARTER, root, settings, given).added.every(item => !item.file.startsWith('algo_lib/')));

    // the line ends of a file that is as it is given today are not a change
    fs.writeFileSync(at('templates/main.rs'), today('templates/main.rs').split('\n').join('\r\n'));
    assert.deepEqual(names(starter.outdated(STARTER, root, settings, given).changed), ['tester/src/task.rs', 'tester/src/test_set.rs']);
});

test('the tools of a C++ project and the CMakeLists.txt that uses them are updated together', () => {
    const root = temporary();
    const settings = new Settings(language('cpp')!);
    starter.create(STARTER, root, settings);
    const given = (_: string, text: string) => text === '// old\n';
    fs.writeFileSync(path.join(root, 'tools', 'tester.cpp'), '// old\n');
    assert.deepEqual(starter.outdated(STARTER, root, settings, given).stale.map(item => item.file), ['tools/tester.cpp']);
    fs.appendFileSync(path.join(root, 'CMakeLists.txt'), '# mine\n');
    const found = starter.outdated(STARTER, root, settings, given);
    assert.deepEqual([found.stale, found.added], [[], []]);
    assert.deepEqual(found.changed.map(item => item.file).sort(), ['CMakeLists.txt', 'tools/tester.cpp']);
});

test('Rust: the manifest of a package becomes one of a workspace, and tasks are its members', () => {
    const root = temporary();
    fs.writeFileSync(path.join(root, 'Cargo.toml'), '[package]\nname = "mine"\n');
    const settings = new Settings(language('rust')!);
    settings.save(root);
    const created = starter.create(STARTER, root, settings);
    assert.ok(!created.includes('Cargo.toml') && created.includes('the tester crate'), created.join());
    const workspace = Workspace.detect(root)!;
    const made = tasks.create(workspace, TASK);
    assert.equal(made.task, 'a_sum');
    const manifest = fs.readFileSync(path.join(root, 'Cargo.toml'), 'utf8');
    assert.ok(manifest.startsWith('[package]\nname = "mine"\n\n[workspace]\nresolver = "2"\nmembers = [\n    "tasks/a_sum",\n    "algo_lib",\n'), manifest);
    assert.deepEqual(files(workspace.taskDirectory('a_sum')), ['Cargo.toml', 'build.rs', 'src/main.rs', 'task.json', 'tests/1.ans', 'tests/1.in']);
    assert.ok(fs.readFileSync(path.join(workspace.taskDirectory('a_sum'), 'Cargo.toml'), 'utf8').includes('name = "a_sum"'));
    const main = fs.readFileSync(workspace.mainFile('a_sum'), 'utf8');
    assert.ok(!main.includes('$'), main);
    // the tester is a program that runs the solution as a process: it is what is started, and it builds the task
    assert.ok(workspace.processTester);
    assert.deepEqual(runCommand(workspace, 'a_sum', { release: true, cargoArguments: '--features "a b" --release' }),
        ['cargo', 'run', '--quiet', '--package', 'tester', '--', 'run', 'a_sum', '--release', '--', '--features', 'a b']);
    assert.deepEqual(runCommand(workspace, 'a_sum', { release: true, cargoArguments: '-r --profile fast' }),
        ['cargo', 'run', '--quiet', '--package', 'tester', '--', 'run', 'a_sum', '--', '--profile', 'fast']);
    assert.deepEqual(runCommand(workspace, 'a_sum', { release: true }, false),
        ['cargo', 'run', '--quiet', '--package', 'tester', '--', 'run', 'a_sum']);
    assert.deepEqual(testerEnvironment(workspace, 'a_sum', { stress: true }), { CHELPER_TEAMCITY: '1', RUST_BACKTRACE: '1', CHELPER_STRESS: '1' });
    assert.deepEqual(submissionCommand(workspace, 'a_sum', null), ['cargo', 'build', '--package', 'a_sum']);
    assert.deepEqual(testsCommand(workspace), ['cargo', 'test']);
    // the solution itself is debugged, reading the test, with nothing of the tester
    assert.deepEqual(debugConfiguration(workspace, 'a_sum', '1', true, 'linux'), {
        type: 'lldb', request: 'launch', name: 'CHelper: a_sum', cwd: root,
        cargo: { args: ['build', '--package', 'a_sum', '--bin', 'a_sum'], filter: { name: 'a_sum', kind: 'bin' } },
        env: { RUST_BACKTRACE: '1' }, stdio: [path.join(root, 'tasks', 'a_sum', 'tests', '1.in'), null, null],
    });
    // a part is a program of the crate, named after the task; no other task gets such a name
    assert.deepEqual(tasks.parts(workspace), ['brute', 'checker', 'extra_tests', 'interactor', 'run_twice', 'stress']);
    const stress = path.join(workspace.taskDirectory('a_sum'), 'src', 'bin', 'a_sum_stress.rs');
    assert.equal(tasks.partFile(workspace, 'a_sum', 'stress'), stress);
    assert.equal(tasks.createPart(workspace, 'a_sum', 'stress'), stress);
    assert.ok(fs.readFileSync(stress, 'utf8').startsWith('// The stress set of a_sum: prints a test.'));
    assert.ok(tasks.isUntouched(workspace, 'a_sum', 'stress'));
    const namesake = tasks.create(workspace, { ...TASK, name: 'A Sum Stress', url: 'https://codeforces.com/contest/1/problem/S' });
    assert.deepEqual({ task: namesake.task, existed: namesake.existed }, { task: 'a_sum_stress_2', existed: false });
    assert.ok(workspace.hasTask('a_sum_stress_2') && !fs.existsSync(workspace.taskDirectory('a_sum_stress')));
    tasks.archive(workspace, 'a_sum_stress_2', 'delete');

    // archived with tests the task is an example of the library, with its description and tests next to the tests of it
    assert.ok(!tasks.canArchiveWithTests(workspace));
    assert.throws(() => tasks.archive(workspace, 'a_sum', 'solutionAndTests'), /does not say where tasks are kept as tests/);
    workspace.settings.enableUnitTests = true;
    workspace.settings.testDirectory = 'algo_lib/tests';
    assert.ok(tasks.canArchiveWithTests(workspace));
    fs.writeFileSync(path.join(workspace.taskDirectory('a_sum'), 'tests', '1.out'), 'left by a run\n');
    tasks.archive(workspace, 'a_sum', 'solutionAndTests');
    assert.ok(!fs.existsSync(workspace.taskDirectory('a_sum')));
    assert.ok(!fs.readFileSync(path.join(root, 'Cargo.toml'), 'utf8').includes('a_sum'));
    assert.deepEqual(files(path.join(root, 'algo_lib', 'examples')), ['a_sum.rs', 'a_sum_stress.rs']);
    const example = fs.readFileSync(path.join(root, 'algo_lib', 'examples', 'a_sum.rs'), 'utf8');
    assert.ok(example.includes('fn main() {') && example.endsWith('}\n') && !/cfg\s*\(\s*feature/.test(example) && !example.includes('$'), example);
    assert.equal(fs.readFileSync(path.join(root, 'algo_lib', 'examples', 'a_sum_stress.rs'), 'utf8'),
        fs.readFileSync(path.join(root, 'templates', 'parts', 'stress.rs'), 'utf8').split('$TASK').join('a_sum'));
    assert.deepEqual(files(path.join(root, 'algo_lib', 'tests')), ['a_sum/task.json', 'a_sum/tests/1.ans', 'a_sum/tests/1.in', 'kept_tasks.rs']);
    const kept = JSON.parse(fs.readFileSync(path.join(root, 'algo_lib', 'tests', 'a_sum', 'task.json'), 'utf8'));
    assert.deepEqual([kept.name, kept.timeLimit, kept.tests], ['A. Sum', 1000, [{ name: '1', input: '2\n1 2\n-3 4\n', output: '3\n1\n' }]]);
    assert.equal(fs.readFileSync(path.join(root, 'algo_lib', 'tests', 'a_sum', 'tests', '1.in'), 'utf8'), '2\n1 2\n-3 4\n');
    // and the archive has the solution, with its part where it was in the task, to restore the task from
    const folder = tasks.archiveFolder(workspace, { group: TASK.group });
    assert.deepEqual(files(folder), ['a_sum/src/bin/a_sum_stress.rs', 'a_sum.json', 'a_sum.rs']);
    assert.deepEqual(tasks.restore(workspace, path.join(folder, 'a_sum.rs')), { task: 'a_sum', described: true, notices: [] });
    assert.equal(fs.readFileSync(workspace.mainFile('a_sum'), 'utf8'), main);
    assert.ok(fs.readFileSync(path.join(root, 'Cargo.toml'), 'utf8').includes('    "tasks/a_sum",\n'));
    assert.equal(fs.readFileSync(path.join(workspace.taskDirectory('a_sum'), 'tests', '1.ans'), 'utf8'), '3\n1\n');
    assert.deepEqual(files(workspace.taskDirectory('a_sum')),
        ['Cargo.toml', 'build.rs', 'src/bin/a_sum_stress.rs', 'src/main.rs', 'task.json', 'tests/1.ans', 'tests/1.in']);
    assert.throws(() => tasks.archive(workspace, 'a_sum', 'solutionAndTests'), /there is a test called a_sum already/);
    fs.rmSync(path.join(root, 'algo_lib', 'tests', 'a_sum'), { recursive: true });
    assert.throws(() => tasks.archive(workspace, 'a_sum', 'solutionAndTests'), /there is a test called a_sum already/);
    assert.ok(workspace.hasTask('a_sum'), 'a task that is refused is left as it is');

    // a module of the solution is restored next to it, a part to the programs
    fs.rmSync(workspace.archive, { recursive: true });
    fs.writeFileSync(workspace.mainFile('a_sum'), 'mod helper;\n' + main);
    fs.writeFileSync(path.join(workspace.taskDirectory('a_sum'), 'src', 'helper.rs'), 'pub fn help() {}\n');
    tasks.createPart(workspace, 'a_sum', 'checker');
    tasks.archive(workspace, 'a_sum', 'solution');
    assert.deepEqual(files(folder), ['a_sum/src/bin/a_sum_checker.rs', 'a_sum/src/bin/a_sum_stress.rs', 'a_sum/src/helper.rs', 'a_sum.json', 'a_sum.rs']);
    tasks.restore(workspace, path.join(folder, 'a_sum.rs'));
    assert.deepEqual(files(path.join(workspace.taskDirectory('a_sum'), 'src')),
        ['bin/a_sum_checker.rs', 'bin/a_sum_stress.rs', 'helper.rs', 'main.rs']);
});

test('Rust: a project whose tester is a library keeps its ways', () => {
    const workspace = project('rust');
    const root = workspace.root;
    // as an older project is, and one of the command line tool: no program in the tester, a template for a kept task
    fs.rmSync(path.join(root, 'tester', 'src', 'main.rs'));
    fs.writeFileSync(path.join(root, 'templates', 'library_test.rs'), '// $TASK in $TIME_LIMIT\n$MAIN\n');
    assert.ok(!workspace.processTester);
    assert.equal(tasks.create(workspace, TASK).task, 'a_sum');
    const main = fs.readFileSync(workspace.mainFile('a_sum'), 'utf8');
    assert.deepEqual(runCommand(workspace, 'a_sum', { release: true, cargoArguments: '--features "a b" --release' }),
        ['cargo', 'run', '--release', '--features', 'a b', '--package', 'a_sum', '--bin', 'a_sum']);
    assert.deepEqual(runCommand(workspace, 'a_sum', { release: true }, false), ['cargo', 'run', '--package', 'a_sum', '--bin', 'a_sum']);
    assert.deepEqual(debugConfiguration(workspace, 'a_sum', '1', true, 'linux'), {
        type: 'lldb', request: 'launch', name: 'CHelper: a_sum', cwd: root,
        cargo: { args: ['build', '--package', 'a_sum', '--bin', 'a_sum'], filter: { name: 'a_sum', kind: 'bin' } },
        env: { RUST_BACKTRACE: '1', CHELPER_TESTS: '1' },
    });
    // a tester that is a library of the tasks takes no program of the setters
    assert.deepEqual(tasks.interactions(workspace), ['NONE', 'CONSOLE', 'CUSTOM', 'RUN_TWICE']);
    // a part is a module of the crate, and a task may be named as one
    assert.equal(tasks.createPart(workspace, 'a_sum', 'stress'), path.join(workspace.taskDirectory('a_sum'), 'src', 'stress.rs'));
    assert.equal(tasks.create(workspace, { ...TASK, name: 'A Sum Stress', url: '' }).task, 'a_sum_stress');
    tasks.archive(workspace, 'a_sum_stress', 'delete');
    // archived with tests the task is one file made from the template
    assert.ok(!tasks.canArchiveWithTests(workspace));
    workspace.settings.enableUnitTests = true;
    workspace.settings.testDirectory = 'algo_lib/tests';
    assert.ok(tasks.canArchiveWithTests(workspace));
    tasks.archive(workspace, 'a_sum', 'solutionAndTests');
    assert.ok(!fs.existsSync(workspace.taskDirectory('a_sum')) && !fs.existsSync(path.join(root, 'algo_lib', 'examples')));
    assert.ok(fs.readFileSync(path.join(root, 'algo_lib/tests/a_sum.rs'), 'utf8').startsWith('// a_sum in 1000\n'));
    assert.ok(fs.existsSync(path.join(root, 'algo_lib/tests/a_sum/1.in')));
    // the stress set is a module of the crate: it is archived where it is in the task, and restored there
    const folder = tasks.archiveFolder(workspace, { group: TASK.group });
    assert.deepEqual(files(folder), ['a_sum/src/stress.rs', 'a_sum.json', 'a_sum.rs']);
    assert.ok(!('files' in JSON.parse(fs.readFileSync(path.join(folder, 'a_sum.json'), 'utf8'))));
    tasks.restore(workspace, path.join(folder, 'a_sum.rs'));
    assert.deepEqual(files(path.join(workspace.taskDirectory('a_sum'), 'src')), ['main.rs', 'stress.rs']);
    assert.equal(fs.readFileSync(workspace.mainFile('a_sum'), 'utf8'), main);
    // a test of that name is not written over, whichever of its two halves is there
    assert.throws(() => tasks.archive(workspace, 'a_sum', 'solutionAndTests'),
        /it cannot be archived with tests: there is a test called a_sum already\. Archive it without them/);
    fs.rmSync(path.join(root, 'algo_lib/tests/a_sum.rs'));
    assert.throws(() => tasks.archive(workspace, 'a_sum', 'solutionAndTests'), /there is a test called a_sum already/);
    fs.rmSync(path.join(root, 'algo_lib/tests/a_sum'), { recursive: true });
    fs.writeFileSync(path.join(root, 'algo_lib/tests/a_sum.rs'), '// mine\n');
    assert.throws(() => tasks.archive(workspace, 'a_sum', 'solutionAndTests'), /there is a test called a_sum already/);
    assert.equal(fs.readFileSync(path.join(root, 'algo_lib/tests/a_sum.rs'), 'utf8'), '// mine\n');
    assert.ok(workspace.hasTask('a_sum') && fs.readFileSync(path.join(root, 'Cargo.toml'), 'utf8').includes('"tasks/a_sum"'));
});

test('C++: a task, its names, its commands, archive and restore', () => {
    const workspace = project('cpp');
    const made = tasks.create(workspace, TASK);
    assert.deepEqual({ task: made.task, existed: made.existed, column: made.column }, { task: 'a_sum', existed: false, column: 5 });
    const main = fs.readFileSync(workspace.mainFile('a_sum'), 'utf8');
    assert.ok(main.includes('void solve() {\n    \n}\n\nvoid run() {\n    int tests;\n    cin >> tests;\n    while (tests-- > 0) {\n        solve();\n    }\n}\n'), main);
    assert.ok(main.endsWith('int main() {\n    ios::sync_with_stdio(false);\n    cin.tie(nullptr);\n    run();\n}\n'), main);
    assert.equal(main.split('\n')[made.line - 1], '    ');
    assert.ok(tasks.create(workspace, TASK).existed);
    assert.equal(tasks.create(workspace, { ...TASK, name: 'Test', url: 'https://codeforces.com/contest/1/problem/T' }).task, 'test_2');
    const file = tasks.create(workspace, { ...TASK, name: 'B. Guess', url: '', interactive: true, testType: 'single',
        input: { type: 'file', fileName: 'gu"ess.in' }, output: { type: 'file', fileName: 'guess.out' } });
    const guess = fs.readFileSync(workspace.mainFile(file.task), 'utf8');
    assert.ok(guess.includes('#ifndef LOCAL\n    freopen("gu\\"ess.in", "r", stdin);\n#endif\n#ifndef LOCAL\n    freopen("guess.out", "w", stdout);\n#endif\n    run();\n}'), guess);
    assert.ok(!guess.includes('sync_with_stdio') && !guess.includes('$'));
    assert.deepEqual(runCommand(workspace, 'a_sum', { release: true }),
        ['cmake', '-DTASK=a_sum', '-DACTION=run', '-DCONFIG=Release', '-P', 'tools/chelper.cmake']);
    workspace.settings.arguments = '-G Ninja';
    assert.deepEqual(submissionCommand(workspace, 'a_sum', null),
        ['cmake', '-DTASK=a_sum', '-DACTION=submission', '-DCONFIG=Debug', '-DCONFIGURE=-G Ninja', '-P', 'tools/chelper.cmake']);
    workspace.settings.arguments = '';
    assert.deepEqual(testsCommand(workspace), ['cmake', '-DACTION=tests', '-DCONFIG=Release', '-P', 'tools/chelper.cmake']);
    assert.deepEqual(tasks.parts(workspace), ['brute', 'checker', 'extra_tests', 'interactor', 'run_twice', 'stress']);
    const stress = tasks.createPart(workspace, 'a_sum', 'stress');
    assert.ok(fs.readFileSync(stress, 'utf8').startsWith('// The stress set of a_sum: prints a test.'));
    assert.ok(tasks.isUntouched(workspace, 'a_sum', 'stress'));
    assert.deepEqual([...tasks.contests(workspace)], [['Codeforces - Probe Round', ['a_sum', 'b_guess', 'test_2']]]);

    // tests: their order, the next free one, the ones switched off
    for (const name of ['10', '2', '_2', '_10', 'big']) {
        fs.writeFileSync(path.join(workspace.taskDirectory('a_sum'), 'tests', name + '.in'), '');
    }
    assert.deepEqual(tasks.testNames(workspace, 'a_sum'), ['1', '2', '10', '_2', '_10', 'big']);
    assert.equal(tasks.addTest(workspace, 'a_sum').name, '11');
    const described = tasks.load(workspace, 'a_sum')!;
    described.disabledTests = ['2'];
    tasks.save(workspace, 'a_sum', described);
    assert.deepEqual(testerEnvironment(workspace, 'a_sum', {}), { CHELPER_TEAMCITY: '1', CHELPER_SKIP_TESTS: '2' });
    assert.deepEqual(testerEnvironment(workspace, 'a_sum', { tests: ['1', '_2'] }), { CHELPER_TEAMCITY: '1', CHELPER_TESTS: '1,_2' });
    // (generated tests are told by their numbers, and with them only the stored ones that are named)
    assert.deepEqual(testerEnvironment(workspace, 'a_sum', { extra: [3] }), { CHELPER_TEAMCITY: '1', CHELPER_EXTRA_TESTS: '3', CHELPER_TESTS: '' });
    // (none of them is none of them, and no stored test with that: not everything)
    assert.deepEqual(testerEnvironment(workspace, 'a_sum', { extra: [] }), { CHELPER_TEAMCITY: '1', CHELPER_EXTRA_TESTS: '', CHELPER_TESTS: '' });
    assert.deepEqual(testerEnvironment(workspace, 'a_sum', { extra: [3, 1], tests: ['2'] }), { CHELPER_TEAMCITY: '1', CHELPER_EXTRA_TESTS: '3,1', CHELPER_TESTS: '2' });
    assert.deepEqual(testerEnvironment(workspace, 'a_sum', { stress: true, report: false }), { CHELPER_STRESS: '1' });
    // a task that is run whole is run as it is; with a test left out, what is left is named, less what is switched off
    assert.equal(testsLeft(workspace, 'a_sum', () => false), undefined);
    assert.deepEqual(testsLeft(workspace, 'a_sum', name => name === '10'), ['1', '11', '_2', '_10', 'big']);
    assert.deepEqual(testsLeft(workspace, 'a_sum', name => name === '2'), ['1', '10', '11', '_2', '_10', 'big']);
    assert.deepEqual(testsLeft(workspace, 'a_sum', () => true), []);

    // archived as it is with its tests, and restored from the archive
    workspace.settings.enableUnitTests = true;
    workspace.settings.testDirectory = 'library_tests';
    fs.writeFileSync(path.join(workspace.taskDirectory('a_sum'), 'tests', '1.out'), 'left by a run\n');
    tasks.archive(workspace, 'a_sum', 'solutionAndTests');
    assert.ok(!fs.existsSync(workspace.taskDirectory('a_sum')));
    const kept = files(path.join(workspace.root, 'library_tests', 'a_sum'));
    assert.ok(kept.includes('main.cpp') && kept.includes('stress.cpp') && kept.includes('tests/1.ans') && !kept.includes('tests/1.out'), kept.join());
    const archived = files(workspace.archive);
    assert.deepEqual(archived.map(name => name.split('/').slice(3).join('/')), ['a_sum/stress.cpp', 'a_sum.cpp', 'a_sum.json']);
    assert.match(archived[1], /^\d{4}\/\d{2}\/\d{4}\.\d{2}\.\d{2} - Codeforces - Probe Round\/a_sum\.cpp$/);
    assert.deepEqual(tasks.restore(workspace, path.join(workspace.archive, archived[1])), { task: 'a_sum', described: true, notices: [] });
    assert.equal(fs.readFileSync(workspace.mainFile('a_sum'), 'utf8'), main);
    assert.ok(fs.existsSync(stress));
    assert.deepEqual(tasks.testNames(workspace, 'a_sum'), ['1', '2', '10', '11', '_2', '_10', 'big']);
    assert.throws(() => tasks.archive(workspace, 'a_sum', 'solutionAndTests'), /there is a test called a_sum already/);
    assert.throws(() => tasks.restore(workspace, path.join(workspace.archive, archived[1])), /there is a task a_sum already/);
    tasks.archive(workspace, 'a_sum', 'delete');
    assert.ok(!workspace.hasTask('a_sum'));
});

test('the runs of a run twice task are debugged one after the other', async () => {
    // what a session of a run is here: whether it starts, and how the program ends
    const sessions = (plan: Array<{ starts?: boolean; code?: number }>) => {
        const asked: number[] = [];
        const start = (index: number): Debugged => {
            asked.push(index);
            return { started: Promise.resolve(plan[index].starts ?? true), over: Promise.resolve({ code: plan[index].code }) };
        };
        return { asked, start };
    };
    const settled = () => new Promise(resolve => setTimeout(resolve, 20));
    const stops: Array<[number, number | undefined]> = [];
    const last = (index: number, code: number | undefined) => void stops.push([index, code]);

    // the second run follows the first that ended with 0
    let both = sessions([{ code: 0 }, { code: 0 }]);
    assert.equal(await debugOneByOne(2, both.start, () => false, last), true);
    await settled();
    assert.deepEqual([both.asked, stops], [[0, 1], []]);
    // one that failed is the last, and so is one whose debugger told no exit code, as one that was stopped
    for (const code of [1, undefined]) {
        const failed = sessions([{ code }, { code: 0 }]);
        stops.length = 0;
        assert.equal(await debugOneByOne(2, failed.start, () => false, last), true);
        await settled();
        assert.deepEqual([failed.asked, stops], [[0], [[0, code]]]);
    }
    // one that did not start is followed by none, and nothing is said of it: the debugger said it
    const none = sessions([{ starts: false, code: 0 }, { code: 0 }]);
    stops.length = 0;
    assert.equal(await debugOneByOne(2, none.start, () => false, last), false);
    await settled();
    assert.deepEqual([none.asked, stops], [[0], []]);
    // a Debug that another took the place of starts no session any more
    both = sessions([{ code: 0 }, { code: 0 }]);
    assert.equal(await debugOneByOne(2, both.start, () => true, last), true);
    await settled();
    assert.deepEqual([both.asked, stops], [[0], []]);

    // the second run is not started while the first goes on, and what goes wrong with it is told
    let end: (result: { code: number | undefined }) => void = () => undefined;
    const going: number[] = [];
    const errors: unknown[] = [];
    assert.equal(await debugOneByOne(2, index => {
        going.push(index);
        if (index === 1) {
            throw new Error('no debugger');
        }
        return { started: Promise.resolve(true), over: new Promise(resolve => end = resolve) };
    }, () => false, last, error => errors.push(error)), true);
    await settled();
    assert.deepEqual([going, errors], [[0], []]);
    end({ code: 0 });
    await settled();
    assert.deepEqual([going, errors.map(String)], [[0, 1], ['Error: no debugger']]);
    // a first run whose start goes wrong is told to the one who asked for it, and to nobody twice
    const told: unknown[] = [];
    await assert.rejects(debugOneByOne(2, () => ({ started: Promise.reject(new Error('no debugger')), over: Promise.resolve({ code: undefined }) }),
        () => false, last, error => told.push(error)), /no debugger/);
    await settled();
    assert.deepEqual(told, []);
    // a later run that is not started is told
    const refused = sessions([{ code: 0 }, { starts: false }]);
    const why: unknown[] = [];
    await debugOneByOne(2, refused.start, () => false, last, error => why.push(error));
    await settled();
    assert.deepEqual([refused.asked, why.map(String)], [[0, 1], ['Error: run 2 was not started']]);
    // what the runs read is kept in a directory called as the task is: a name, and no way elsewhere; only what
    // Debugs left there is removed
    assert.deepEqual(['a_sum', 'a.b c', '', '.', '..', '../a_sum', 'a\\b', 'c:'].map(isPlainName), [true, true, false, false, false, false, false, false]);
    const careful = project('cpp');
    assert.throws(() => newRecording(careful, '..'), /not the name of a directory/);
    fs.mkdirSync(path.join(careful.root, 'build', 'chelper_debug', 'a', 'yours'), { recursive: true });
    fs.mkdirSync(path.join(careful.root, 'build', 'chelper_debug', 'a', 'earlier_1'));
    fs.writeFileSync(path.join(careful.root, 'build', 'chelper_debug', 'a', 'notes_1'), 'a file, called as the directory of a Debug is');
    newRecording(careful, 'a');
    assert.deepEqual(fs.readdirSync(path.join(careful.root, 'build', 'chelper_debug', 'a')).sort(), ['notes_1', 'yours']);
    // a directory of what the runs read that cannot be read has nothing earlier in it
    const blocked = project('cpp');
    fs.mkdirSync(path.join(blocked.root, 'build', 'chelper_debug'), { recursive: true });
    fs.writeFileSync(path.join(blocked.root, 'build', 'chelper_debug', 'a'), 'in the way');
    assert.match(newRecording(blocked, 'a'), /^build\/chelper_debug\/a\/[a-z0-9_]+$/);

    // when no session of the runs is there any more, and none is to come, that is told: after the last one is over
    let endLast: (result: { code: number | undefined }) => void = () => undefined;
    let done = 0;
    assert.equal(await debugOneByOne(2, index => ({
        started: Promise.resolve(true),
        over: index === 0 ? Promise.resolve({ code: 0 }) : new Promise(resolve => endLast = resolve),
    }), () => false, last, () => undefined, () => done++), true);
    await settled();
    assert.equal(done, 0);
    endLast({ code: 3 });
    await settled();
    assert.equal(done, 1);
    // (and so it is when a run did not start, or failed)
    for (const plan of [[{ starts: false }, {}], [{ code: 1 }, {}]]) {
        done = 0;
        await debugOneByOne(2, sessions(plan).start, () => false, () => undefined, () => undefined, () => done++);
        await settled();
        assert.equal(done, 1);
    }

    // every Debug has a directory of its own for what the runs were sent; what the ones before left goes
    const cpp = project('cpp');
    assert.equal(leavesRuns(cpp), true);
    const earlier = newRecording(cpp, 'a');
    assert.match(earlier, /^build\/chelper_debug\/a\/[a-z0-9_]+$/);
    fs.mkdirSync(path.dirname(recordedRun(cpp, earlier, '1', 1)), { recursive: true });
    for (const run of [1, 2, 4]) {
        fs.writeFileSync(recordedRun(cpp, earlier, '1', run), String(run));
    }
    // (the runs are those that are there one after the other)
    assert.deepEqual(recordedRuns(cpp, earlier, '1'), [recordedRun(cpp, earlier, '1', 1), recordedRun(cpp, earlier, '1', 2)]);
    assert.deepEqual(recordedRuns(cpp, earlier, '2'), []);
    // (one that a Debug still reads from stays, with a file beside it that says so to whoever else has the project open)
    keepRecording(cpp, earlier);
    const meanwhile = newRecording(cpp, 'a');
    assert.deepEqual(fs.readdirSync(path.join(cpp.root, 'build', 'chelper_debug', 'a')).sort(), [earlier.split('/').pop(), earlier.split('/').pop() + '.in_use']);
    freeRecording(cpp, earlier);
    assert.equal(isRecordingKept(cpp, earlier), false);
    // and so does one that such a file of another editor says is read from, until that file is old
    const said = path.join(cpp.root, ...earlier.split('/')) + '.in_use';
    fs.writeFileSync(said, '');
    assert.equal(isRecordingKept(cpp, earlier), true);
    newRecording(cpp, 'a');
    assert.ok(fs.existsSync(path.join(cpp.root, ...earlier.split('/'))));
    const old = new Date(Date.now() - 2 * 24 * 60 * 60 * 1000);
    fs.utimesSync(said, old, old);
    assert.equal(isRecordingKept(cpp, earlier), false);
    const later = newRecording(cpp, 'a');
    assert.ok(later !== earlier && later !== meanwhile);
    assert.deepEqual(fs.readdirSync(path.join(cpp.root, 'build', 'chelper_debug', 'a')), []);
    // a file that says of a directory that is not there that it is read from goes once it is old, and not before
    const orphan = path.join(cpp.root, 'build', 'chelper_debug', 'a', 'gone_7.in_use');
    fs.writeFileSync(orphan, '');
    newRecording(cpp, 'a');
    assert.ok(fs.existsSync(orphan));
    fs.utimesSync(orphan, old, old);
    newRecording(cpp, 'a');
    assert.ok(!fs.existsSync(orphan));
    // a Debug that has no directory frees none: what is beside the project is not its file
    const beside = cpp.root + '.in_use';
    fs.writeFileSync(beside, 'of somebody');
    try {
        freeRecording(cpp, '');
        assert.equal(fs.readFileSync(beside, 'utf8'), 'of somebody');
    } finally {
        fs.rmSync(beside, { force: true });
    }
    // an editor that closes says of everything it read from that it does not any more
    const one = newRecording(cpp, 'a');
    const other = newRecording(cpp, 'b');
    assert.notEqual(one.split('/').pop()!.split('_')[0], other.split('/').pop()!.split('_')[0]);
    keepRecording(cpp, one);
    keepRecording(cpp, other);
    assert.ok(fs.existsSync(path.join(cpp.root, ...other.split('/')) + '.in_use'));
    freeRecordings();
    assert.equal(isRecordingKept(cpp, one), false);
    assert.equal(isRecordingKept(cpp, other), false);
    assert.equal(fs.existsSync(path.join(cpp.root, ...one.split('/')) + '.in_use'), false);
    assert.equal(fs.existsSync(path.join(cpp.root, ...other.split('/')) + '.in_use'), false);
    // a project whose tester is older than that leaves nothing, and is not asked to
    const tester = path.join(cpp.root, 'tools', 'tester.cpp');
    fs.writeFileSync(tester, fs.readFileSync(tester, 'utf8').split('CHELPER_RUN_INPUTS').join('CHELPER_NOTHING'));
    assert.equal(leavesRuns(cpp), false);
    assert.equal(leavesRuns(project('python')), true);
    assert.equal(leavesRuns(project('rust')), true);
    // and one that is older than generated tests that are run by their numbers does not leave one for a debugger
    assert.equal(leavesExtra(cpp), true);
    fs.writeFileSync(tester, fs.readFileSync(tester, 'utf8').split('CHELPER_EXTRA_TESTS').join('CHELPER_NOTHING'));
    assert.equal(leavesExtra(cpp), false);
    assert.equal(leavesExtra(project('python')), true);
    assert.equal(leavesExtra(project('rust')), true);
    // what a debugger is given of a generated test: what the runs of a run twice task read, the test, or nothing
    assert.deepEqual([ofGenerated(true, 2, true), ofGenerated(true, 1, true), ofGenerated(true, 2, false)], ['runs', 'runs', 'runs']);
    // (a task that is not run twice reads the test, whatever its interactor was sent, and nothing else in its place)
    assert.deepEqual([ofGenerated(false, 0, true), ofGenerated(false, 2, true), ofGenerated(false, 2, false), ofGenerated(false, 0, false)],
        ['test', 'test', 'nothing', 'nothing']);
    assert.deepEqual([ofGenerated(true, 0, true), ofGenerated(true, 0, false)], ['testForRuns', 'nothing']);
    // an item that a run reported is a generated test by what it is called, with the number it has there
    assert.deepEqual(['Extra test 3', 'Extra test 12', 'Extra test 0', 'Extra test x', 'Extra test 03', 'Extra tests', 'Test 3', 'Extra test'].map(generatedItem),
        [3, 12, null, null, null, undefined, undefined, undefined]);
    assert.deepEqual(['Extra test 123456789012345', 'Extra test 1234567890123456'].map(generatedItem), [123456789012345, null]);
});

test('how a task is debugged', () => {
    const cpp = project('cpp');
    const lldb = debugConfiguration(cpp, 'a', '1', true, 'linux');
    assert.equal(lldb.type, 'lldb');
    assert.equal(lldb.program, path.join(cpp.root, 'build', 'debug', 'bin', 'a'));
    assert.deepEqual(lldb.stdio, [path.join(cpp.root, 'tasks', 'a', 'tests', '1.in'), null, null]);
    const gdb = debugConfiguration(cpp, 'a', '1', false, 'linux');
    assert.deepEqual([gdb.type, gdb.MIMode, gdb.args], ['cppdbg', 'gdb', ['<', path.join(cpp.root, 'tasks', 'a', 'tests', '1.in')]]);
    assert.equal(debugConfiguration(cpp, 'a', null, false, 'win32').type, 'cppvsdbg');
    const python = project('python');
    // on Windows the tool is what is debugged: it runs the solution in its own process and opens the test
    const onWindows = debugConfiguration(python, 'a', '1', false, 'win32');
    assert.equal(onWindows.program, path.join(python.root, 'tools', 'chelper.py'));
    assert.deepEqual(onWindows.args, ['debug', 'a', '1']);
    assert.deepEqual(debugConfiguration(python, 'a', null, false, 'win32').args, ['debug', 'a']);
    const debugpy = debugConfiguration(python, 'a', null, false, 'linux');
    assert.deepEqual([debugpy.type, debugpy.args, debugpy.cwd], ['debugpy', [], python.root]);
    // a run of a run twice task reads what the tester left of it, and its session says which run it is
    assert.equal(recordDirectory(cpp, 'a'), 'build/chelper_debug/a');
    assert.equal(recordDirectory(project('rust'), 'a'), 'target/chelper_debug/a');
    const second = recordedRun(cpp, 'build/chelper_debug/a/x', '1', 2);
    assert.equal(second, path.join(cpp.root, 'build', 'chelper_debug', 'a', 'x', '1.2.in'));
    const run = debugConfiguration(cpp, 'a', '1', true, 'linux', second, 2);
    assert.deepEqual([run.name, run.stdio], ['CHelper: a, run 2', [second, null, null]]);
    assert.equal(lldb.name, 'CHelper: a');
    assert.deepEqual(debugConfiguration(cpp, 'a', '1', false, 'linux', second, 2).args, ['<', second]);
    assert.deepEqual(debugConfiguration(python, 'a', '1', false, 'win32', second, 2).args, ['debug', 'a', '1', second]);
    assert.deepEqual(debugConfiguration(python, 'a', '1', false, 'linux', second, 2).args, ['<', second]);
    assert.deepEqual(pythonCommand(python, 'win32'), ['python']);
    python.settings.arguments = 'py -3';
    assert.deepEqual(runCommand(python, 'a', null, true, 'linux'), ['py', '-3', 'tools/chelper.py', 'run', 'a']);
});

test('small things', () => {
    assert.equal(tasks.taskName('A. Sum of Two'), 'a_sum_of_two');
    assert.equal(tasks.taskName('1234'), 'task_1234');
    // a name from outside is cut, and is not one Windows keeps for a device, which is looked at after the cut
    assert.equal(tasks.taskName('ab'.repeat(40)), 'ab'.repeat(32));
    assert.equal(tasks.taskName('x'.repeat(63) + ' y z'), 'x'.repeat(63) + '_');
    assert.equal(tasks.taskName('9' + 'x'.repeat(70)), 'task_9' + 'x'.repeat(58));
    assert.deepEqual(['CON', 'prn', 'Aux', 'nul', 'COM1', 'com9', 'lpt1', 'LPT9'].map(tasks.taskName),
        ['task_con', 'task_prn', 'task_aux', 'task_nul', 'task_com1', 'task_com9', 'task_lpt1', 'task_lpt9']);
    assert.deepEqual(['com0', 'com10', 'lpt', 'con_', 'con.', 'console', 'a con'].map(tasks.taskName),
        ['com0', 'com10', 'lpt', 'con_', 'con_', 'console', 'a_con']);
    assert.equal(tasks.taskName('nul' + ' '.repeat(80) + 'x'), 'nul_x');
    assert.equal(tasks.taskName('com1' + 'x'.repeat(80)), 'com1' + 'x'.repeat(60));
    // an address is kept as an address is written: one argument for the program that submits
    assert.equal(tasks.webAddress(' https://Example.com/a b?q="x"&r=1 '), 'https://example.com/a%20b?q=%22x%22&r=1');
    assert.equal(tasks.webAddress('https://example.com'), 'https://example.com/');
    assert.deepEqual(['ftp://x', 'not one', '', 'javascript:alert(1)'].map(tasks.webAddress), ['', '', '', '']);
    // and nothing in it is anything to a shell, which a submitter may be run through: all but the plain
    // characters of an address are written as their bytes
    assert.equal(tasks.webAddress('https://example.com/p?a=1;touch x'), 'https://example.com/p?a=1%3Btouch%20x');
    assert.equal(tasks.webAddress('https://example.com/p?a=$(id)&b=`id`'), 'https://example.com/p?a=%24%28id%29&b=%60id%60');
    assert.equal(tasks.webAddress('https://example.com/p?a=1|sh&b=\'x\'"y"'), 'https://example.com/p?a=1%7Csh&b=%27x%27%22y%22');
    assert.equal(tasks.webAddress('https://example.com/a{b}c!*<>\\^[]'), 'https://example.com/a%7Bb%7Dc%21%2A%3C%3E/%5E%5B%5D');
    assert.equal(tasks.webAddress('https://example.com/é?q=ж#ю'), 'https://example.com/%C3%A9?q=%D0%B6#%D1%8E');
    for (const address of ['https://codeforces.com/contest/1/problem/A', 'https://atcoder.jp/contests/abc001/tasks/abc001_a',
        'https://contest.yandex.com/contest/1/problems/A/?a=1&b=2,3#x', 'https://example.com/~me/a-b.c_d+e@f%20g:h']) {
        assert.equal(tasks.webAddress(address), address);
    }
    assert.ok(!/[^A-Za-z0-9._~:/?#@%=+,&-]/.test(tasks.webAddress('https://example.com/?q=;$()`|\'"{}<>! *\t\\')));
    assert.equal(tasks.normalize({ ...TASK, url: 'https://example.com/a b"c' }).url, 'https://example.com/a%20b%22c');
    assert.equal(tasks.normalize({ ...TASK, url: 'x y' }).url, '');
    assert.equal(tasks.normalize(TASK).url, TASK.url, 'an address that is written as one stays as it is');
    assert.equal(tasks.contestName('Codeforces - Codeforces Round 1'), 'Codeforces Round 1');
    assert.equal(tasks.contestName('AtCoder - Beginner 1'), 'AtCoder - Beginner 1');
    assert.equal(tasks.site('https://contest.yandex.com/contest/1/problems/A'), 'yandex');
    assert.equal(tasks.site('https://www.codechef.com/problems/X'), 'codechef');
    assert.equal(tasks.site('ftp://x'), '');
    assert.equal(tasks.literal('a"b\\c\u0001', 'rust'), 'a\\"b\\\\c\\u{1}');
    assert.equal(tasks.literal('a\u0001', 'python'), 'a\\001');
    assert.deepEqual(splitArguments(' -G "Unix Makefiles"  -DX=\'a b\' "" '), ['-G', 'Unix Makefiles', '-DX=a b', '']);
    assert.deepEqual([...tasks.snippets('// about\n//=== one\n  a\n\n//=== two ===\nb\n')], [['one', '  a'], ['two', 'b']]);
    assert.deepEqual(parseMessage("noise ##teamcity[testFailed name='Test 1' message='Wrong Answer (expected |'2|')' expected='a|nb||c|[|]']"),
        { kind: 'testFailed', attributes: { name: 'Test 1', message: "Wrong Answer (expected '2')", expected: 'a\nb|c[]' } });
    assert.equal(parseMessage('just a line'), null);
    assert.equal(parseMessage("##teamcity[testFailed name='unfinished"), null);
    assert.deepEqual(storedTest('chelper-rust://./a_sum/_1'), { task: 'a_sum', test: '_1' });
    assert.equal(storedTest(undefined), null);
    assert.equal(plain('\u001B[36mVerdict: \u001B[32mOK\u001B[0m'), 'Verdict: OK');
    assert.deepEqual(parseTask('json\n{"name": "A"}'), { name: 'A' });
    assert.equal(parseTask('nothing'), null);
});

/** The stored tests a run reported as started, in the order it started them. */
function started(output: string): string[] {
    return output.split('\n').map(parseMessage).filter(message => message?.kind === 'testStarted')
        .map(message => storedTest(message!.attributes.locationHint)?.test ?? '?');
}

test('Rust: a task is run for real, and again as a test of the library', { skip: skipWithout(CARGO) }, () => {
    needs(CARGO, 'cargo');
    const workspace = project('rust');
    const task = tasks.create(workspace, TASK).task;
    const main = fs.readFileSync(workspace.mainFile(task), 'utf8');
    const solved = main.replace('_data: &mut PreCalc) {\n    \n',
        '_data: &mut PreCalc) {\n    let a: i64 = input.read();\n    let b: i64 = input.read();\n    out.println(a + b);\n');
    assert.notEqual(solved, main);
    fs.writeFileSync(workspace.mainFile(task), solved);
    tasks.createPart(workspace, task, 'checker');
    const run = (command: string[], environment: Record<string, string>) => cp.spawnSync(command[0], command.slice(1),
        { cwd: workspace.root, env: { ...process.env, ...environment }, encoding: 'utf8' });
    const passed = run(runCommand(workspace, task, null), testerEnvironment(workspace, task, {}));
    assert.equal(passed.status, 0, passed.stdout + passed.stderr);
    const messages = passed.stdout.split('\n').map(parseMessage).filter(message => message !== null);
    assert.deepEqual(messages.map(message => message!.kind), ['testSuiteStarted', 'testStarted', 'testFinished', 'testSuiteFinished']);
    assert.deepEqual(storedTest(messages[1]!.attributes.locationHint), { task, test: '1' });
    const submission = fs.readFileSync(workspace.submissionFile, 'utf8');
    assert.ok(submission.includes('fn solve(') && !submission.includes('tester') && !submission.includes('feature'), submission);
    // asked for with a file of its own, the submission is written there too, though nothing of the task has
    // changed since it was built: that file is the one Submit reads, whatever task writes the shared one next
    const own = submissionPlace(workspace);
    const asked = run(submissionCommand(workspace, task, null), { CHELPER_SUBMISSION: own });
    assert.equal(asked.status, 0, asked.stdout + asked.stderr);
    assert.equal(fs.readFileSync(own, 'utf8'), submission);
    // a name that is not absolute is one from the root of the project
    const again = run(submissionCommand(workspace, task, null), { CHELPER_SUBMISSION: 'target/chelper/mine/main.rs' });
    assert.equal(again.status, 0, again.stdout + again.stderr);
    assert.equal(fs.readFileSync(path.join(workspace.root, 'target', 'chelper', 'mine', 'main.rs'), 'utf8'), submission);
    // and a file that cannot be written is a build that failed, not a submission that is somewhere else
    const refused = run(submissionCommand(workspace, task, null), { CHELPER_SUBMISSION: path.join(workspace.submissionFile, 'main.rs') });
    assert.notEqual(refused.status, 0);
    assert.match(refused.stderr, /could not copy the submission .* \(CHELPER_SUBMISSION\)/);
    // a wrong answer is a failed test, and a stress run keeps the test that failed: the scenario of ../../e2e
    const scenario = JSON.parse(fs.readFileSync(path.join(__dirname, '..', '..', '..', 'e2e', 'scenario.json'), 'utf8'));
    const answer = path.join(workspace.taskDirectory(task), 'tests', '1.ans');
    // two stored tests, one of them with a wrong answer: the tests that are chosen are the ones that are run
    fs.writeFileSync(answer, scenario.wrong.answer);
    fs.writeFileSync(path.join(workspace.taskDirectory(task), 'tests', '2.in'), '1\n10 20\n');
    fs.writeFileSync(path.join(workspace.taskDirectory(task), 'tests', '2.ans'), '30\n');
    const failed = run(runCommand(workspace, task, null), testerEnvironment(workspace, task, { tests: ['1'] }));
    assert.notEqual(failed.status, 0);
    assert.deepEqual(started(failed.stdout), ['1']);
    const failure = failed.stdout.split('\n').map(parseMessage).find(message => message?.kind === 'testFailed')!;
    assert.deepEqual([failure.attributes.type, failure.attributes.expected, failure.attributes.actual], ['comparisonFailure', '3\n2\n', '3\n1\n']);
    const chosen = run(runCommand(workspace, task, null), testerEnvironment(workspace, task, { tests: ['2'] }));
    assert.equal(chosen.status, 0, chosen.stdout + chosen.stderr);
    assert.deepEqual(started(chosen.stdout), ['2']);
    fs.writeFileSync(answer, TASK.tests[0].output);
    const stressFiles: { file: string; text: string }[] = scenario.languages.rust.stressFiles;
    assert.deepEqual(stressFiles.map(file => path.join(workspace.root, file.file)),
        ['stress', 'brute'].map(part => tasks.partFile(workspace, task, part)), 'the parts are where the scenario writes them');
    for (const file of stressFiles) {
        fs.mkdirSync(path.dirname(path.join(workspace.root, file.file)), { recursive: true });
        fs.writeFileSync(path.join(workspace.root, file.file), file.text);
    }
    const stressed = run(runCommand(workspace, task, null), testerEnvironment(workspace, task, { stress: true }));
    assert.notEqual(stressed.status, 0, stressed.stdout + stressed.stderr);
    assert.equal(fs.readFileSync(path.join(workspace.taskDirectory(task), 'tests', '_1.in'), 'utf8'), scenario.stress.in);
    assert.equal(fs.readFileSync(path.join(workspace.taskDirectory(task), 'tests', '_1.ans'), 'utf8'), scenario.stress.ans);
    for (const file of [...stressFiles.map(file => path.join(workspace.root, file.file)),
        ...['_1.in', '_1.ans', '_1.out'].map(name => path.join(workspace.taskDirectory(task), 'tests', name))]) {
        fs.rmSync(file, { force: true });
    }
    workspace.settings.enableUnitTests = true;
    workspace.settings.testDirectory = 'algo_lib/tests';
    workspace.settings.save(workspace.root);
    tasks.archive(workspace, task, 'solutionAndTests');
    const kept = run(['cargo', 'run', '--quiet', '--package', 'tester', '--', 'tests'], {});
    assert.equal(kept.status, 0, kept.stdout + kept.stderr);
    assert.ok(plain(kept.stdout + kept.stderr).includes('All 1 tasks passed'), kept.stdout + kept.stderr);
    tasks.restore(workspace, path.join(workspace.archive, files(workspace.archive).find(file => file.endsWith(`/${task}.rs`))!));
    const back = run(runCommand(workspace, task, null), testerEnvironment(workspace, task, { tests: ['1'] }));
    assert.equal(back.status, 0, back.stdout + back.stderr);
});

test('Python: a task is run for real, by the command the extension starts', { skip: skipWithout(PYTHON) }, () => {
    needs(PYTHON, PYTHON_NAME);
    const workspace = project('python');
    const made = tasks.create(workspace, TASK);
    const file = workspace.mainFile(made.task);
    const main = fs.readFileSync(file, 'utf8');
    assert.ok(main.includes('def solve():\n    \n\n\ndef run():\n    for _ in range(int(input())):\n        solve()\n'), main);
    assert.ok(main.endsWith('def main():\n    run()\n\n\nif __name__ == "__main__":\n    main()\n'), main);
    fs.mkdirSync(path.join(workspace.root, 'library'), { recursive: true });
    fs.writeFileSync(path.join(workspace.root, 'library', 'add.py'), 'def add(a, b):\n    return a + b\n\n\ndef unused():\n    pass\n');
    fs.writeFileSync(file, main.replace('import sys\n', 'import sys\nfrom library.add import add\n')
        .replace('def solve():\n    \n', 'def solve():\n    print(add(*map(int, input().split())))\n'));
    const run = (command: string[], environment: Record<string, string>) => cp.spawnSync(command[0], command.slice(1),
        { cwd: workspace.root, env: { ...process.env, ...environment }, encoding: 'utf8' });
    const passed = run(runCommand(workspace, made.task, null), testerEnvironment(workspace, made.task, {}));
    assert.equal(passed.status, 0, passed.stdout + passed.stderr);
    const messages = passed.stdout.split('\n').map(parseMessage).filter(message => message !== null);
    assert.deepEqual(messages.map(message => message!.kind), ['testSuiteStarted', 'testStarted', 'testFinished', 'testSuiteFinished']);
    assert.deepEqual(storedTest(messages[1]!.attributes.locationHint), { task: 'a_sum', test: '1' });
    // the run wrote the submission too: it goes, so that what is read is what the command makes
    fs.rmSync(workspace.submissionFile);
    const made2 = run(submissionCommand(workspace, made.task, null), {});
    assert.equal(made2.status, 0, made2.stdout + made2.stderr);
    const submission = fs.readFileSync(workspace.submissionFile, 'utf8');
    assert.ok(submission.includes('def add(a, b):') && !submission.includes('unused') && !submission.includes('library.add'), submission);
    // two stored tests, one of them with a wrong answer: the tests that are chosen are the ones that are run
    fs.writeFileSync(path.join(workspace.taskDirectory(made.task), 'tests', '1.ans'), '3\n2\n');
    fs.writeFileSync(path.join(workspace.taskDirectory(made.task), 'tests', '2.in'), '1\n10 20\n');
    fs.writeFileSync(path.join(workspace.taskDirectory(made.task), 'tests', '2.ans'), '30\n');
    const failed = run(runCommand(workspace, made.task, null), testerEnvironment(workspace, made.task, { tests: ['1'] }));
    assert.notEqual(failed.status, 0);
    assert.deepEqual(started(failed.stdout), ['1']);
    const failure = failed.stdout.split('\n').map(parseMessage).find(message => message?.kind === 'testFailed')!;
    assert.deepEqual([failure.attributes.type, failure.attributes.expected, failure.attributes.actual], ['comparisonFailure', '3\n2\n', '3\n1\n']);
    const chosen = run(runCommand(workspace, made.task, null), testerEnvironment(workspace, made.task, { tests: ['2'] }));
    assert.equal(chosen.status, 0, chosen.stdout + chosen.stderr);
    assert.deepEqual(started(chosen.stdout), ['2']);
    const every = run(runCommand(workspace, made.task, null), testerEnvironment(workspace, made.task, {}));
    assert.notEqual(every.status, 0);
    assert.deepEqual(started(every.stdout), ['1', '2']);
});

test('how a task is interacted with: the choice, and what the tool makes of it', () => {
    const workspace = project('python');
    const root = workspace.root;
    const all = tasks.INTERACTIONS.map(known => known.id);
    assert.deepEqual(all, ['NONE', 'CONSOLE', 'EXTERNAL', 'CUSTOM', 'RUN_TWICE']);
    assert.deepEqual(tasks.interactions(workspace), all);
    assert.deepEqual(tasks.interactions(project('cpp')), all);
    assert.deepEqual(tasks.interactions(project('rust')), all);
    // the interactors are a choice, not among the parts to add
    assert.deepEqual(tasks.partsToAdd(workspace), ['brute', 'checker', 'extra_tests', 'stress']);
    const json = () => fs.readFileSync(path.join(root, 'tasks', 'a_sum', 'task.json'), 'utf8');
    const part = (name: string) => path.join(root, 'tasks', 'a_sum', name + '.py');

    // New Task says "run twice": the task comes with the part that runs it twice
    const source = { ...TASK, testType: 'single', tests: [{ input: 'first\n5\n', output: '11\n' }] };
    // what a description says of it is nothing: a description comes from the browser too
    const created = tasks.create(workspace, { ...source, interaction: 'CUSTOM', externalInteractor: 'rm -rf .' }, 'RUN_TWICE');
    assert.deepEqual([created.task, created.problems], ['a_sum', []]);
    assert.ok(!fs.existsSync(part('interactor')));
    assert.ok(fs.statSync(part('run_twice')).isFile());
    assert.ok(tasks.isUntouched(workspace, 'a_sum', 'run_twice'));
    assert.deepEqual(tasks.interaction(workspace, 'a_sum'), { interaction: 'RUN_TWICE', externalInteractor: '' });
    assert.ok(json().includes('"interactive": false') && !json().includes('interaction') && !json().includes('externalInteractor'), json());
    // a task that is there already is left as it is
    assert.deepEqual(tasks.create(workspace, source, 'CUSTOM').problems, []);
    assert.ok(tasks.create(workspace, source, 'CUSTOM').existed);
    assert.ok(!fs.existsSync(part('interactor')));

    if (REQUIRE_TOOLS) {
        needs(PYTHON, PYTHON_NAME);
    }
    if (PYTHON) {
        // the first run doubles what it reads, the second adds one to what the first printed
        const file = workspace.mainFile('a_sum');
        const main = fs.readFileSync(file, 'utf8');
        const solved = main.replace('def solve():\n    \n', 'def solve():\n    mode = input()\n    n = int(input())\n' +
            '    print(n * 2 if mode == "first" else n + 1)\n');
        assert.notEqual(solved, main);
        fs.writeFileSync(file, solved);
        const command = runCommand(workspace, 'a_sum', tasks.load(workspace, 'a_sum'));
        const ran = cp.spawnSync(command[0], command.slice(1),
            { cwd: root, env: { ...process.env, ...testerEnvironment(workspace, 'a_sum', {}) }, encoding: 'utf8' });
        assert.equal(ran.status, 0, ran.stdout + ran.stderr);
        assert.ok(ran.stdout.includes('--- run 2 ---'), ran.stdout);
        const kinds = ran.stdout.split('\n').map(parseMessage).filter(message => message !== null).map(message => message!.kind);
        assert.deepEqual(kinds, ['testSuiteStarted', 'testStarted', 'testFinished', 'testSuiteFinished']);
        assert.equal(fs.readFileSync(path.join(root, 'tasks', 'a_sum', 'tests', '1.out'), 'utf8').replace(/\r/g, ''), '11\n');
        // Told to, the tool leaves what every run was sent, in the directory it is told and nowhere without
        // being told; the test is named as the project names it, with an extension of an input that has two dots
        assert.ok(!fs.existsSync(path.join(root, 'build', 'chelper_debug')), 'nothing was left by the run that was not told to');
        const tests = path.join(root, 'tasks', 'a_sum', 'tests');
        fs.renameSync(path.join(tests, '1.in'), path.join(tests, '1.in.txt'));
        workspace.settings.inputExtension = '.in.txt';
        workspace.settings.save(root);
        const recording = newRecording(workspace, 'a_sum');
        fs.writeFileSync(path.join(tests, '1.out'), 'of the run before');
        const again = cp.spawnSync(command[0], command.slice(1),
            { cwd: root, env: { ...process.env, CHELPER_TESTS: '1', CHELPER_RUN_INPUTS: recording }, encoding: 'utf8' });
        assert.equal(again.status, 0, again.stdout + again.stderr);
        // (what the solution printed is left there as well, and not by the test: that file is of the run of the one who works on the task)
        assert.equal(fs.readFileSync(path.join(tests, '1.out'), 'utf8'), 'of the run before');
        assert.equal(fs.readFileSync(path.join(root, ...recording.split('/'), '1.out'), 'utf8').replace(/\r/g, ''), '11\n');
        assert.deepEqual(recordedRuns(workspace, recording, '1').map(file => fs.readFileSync(file, 'utf8').replace(/\r/g, '')),
            ['first\n5\n', 'second\n10\n'], again.stdout + again.stderr);
        fs.renameSync(path.join(tests, '1.in.txt'), path.join(tests, '1.in'));
        workspace.settings.inputExtension = '.in';
        workspace.settings.save(root);
    }

    // a program of the setters instead: its command is in the description, and the part, not written yet, goes
    assert.deepEqual(tasks.setInteraction(workspace, 'a_sum', 'EXTERNAL', ' python3 judge.py {input} '), []);
    assert.ok(!fs.existsSync(part('run_twice')));
    assert.deepEqual(tasks.interaction(workspace, 'a_sum'), { interaction: 'EXTERNAL', externalInteractor: 'python3 judge.py {input}' });
    assert.ok(json().includes('"externalInteractor": "python3 judge.py {input}"') && json().includes('"interactive": true'), json());

    // an interactor of one's own, written: choosing another way leaves it, and says so
    assert.deepEqual(tasks.setInteraction(workspace, 'a_sum', 'CUSTOM', ''), []);
    assert.ok(!json().includes('externalInteractor'), json());
    fs.appendFileSync(part('interactor'), '# mine\n');
    assert.equal(tasks.interaction(workspace, 'a_sum').interaction, 'CUSTOM');
    const problems = tasks.setInteraction(workspace, 'a_sum', 'NONE', '');
    assert.equal(problems.length, 1);
    assert.ok(problems[0].startsWith('interactor.py of a_sum was written and is still there'), problems[0]);
    assert.ok(fs.statSync(part('interactor')).isFile());
    assert.ok(json().includes('"interactive": false'), json());

    // a "run twice" task is as interactive as it was; with neither part it is what its description says
    fs.rmSync(part('interactor'));
    assert.equal(tasks.interaction(workspace, 'a_sum').interaction, 'NONE');
    assert.deepEqual(tasks.setInteraction(workspace, 'a_sum', 'CONSOLE', ''), []);
    assert.equal(tasks.interaction(workspace, 'a_sum').interaction, 'CONSOLE');
    assert.deepEqual(tasks.setInteraction(workspace, 'a_sum', 'RUN_TWICE', ''), []);
    assert.ok(json().includes('"interactive": true') && fs.existsSync(part('run_twice')), json());
    assert.equal(tasks.interaction(workspace, 'a_sum').interaction, 'RUN_TWICE');
    // a template that is gone is a thing that could not be done
    fs.rmSync(path.join(root, 'templates', 'parts', 'interactor.py'));
    assert.deepEqual(tasks.interactions(workspace), ['NONE', 'CONSOLE', 'EXTERNAL', 'RUN_TWICE']);
    assert.deepEqual(tasks.partsToAdd(workspace), ['brute', 'checker', 'extra_tests', 'stress']);
    // and it leaves the task as it was: the part of the new way is made before anything is changed
    const before = json();
    assert.match(tasks.setInteraction(workspace, 'a_sum', 'CUSTOM', '')[0], /^Could not create interactor\.py: templates\/parts\/interactor\.py not found/);
    assert.equal(tasks.setInteraction(workspace, 'a_sum', 'CUSTOM', '').length, 1);
    assert.equal(json(), before);
    assert.ok(fs.existsSync(part('run_twice')), 'the part of the way it had is still there');
    // a new task that cannot be given its interactor is there all the same, and says what it lacks
    const lacking = tasks.create(workspace, { ...TASK, name: 'Lacking', url: '' }, 'CUSTOM');
    assert.deepEqual([lacking.task, lacking.existed], ['lacking', false]);
    assert.match(lacking.problems.join(), /^Could not create interactor\.py: templates\/parts\/interactor\.py not found/);
    assert.ok(workspace.hasTask('lacking') && tasks.interaction(workspace, 'lacking').interaction === 'NONE');
    // an external interactor with no command is not one
    const blank = tasks.create(workspace, { ...TASK, name: 'Blank', url: '' }, 'EXTERNAL', '  ');
    assert.deepEqual([blank.problems, tasks.interaction(workspace, 'blank')], [[], { interaction: 'NONE', externalInteractor: '' }]);
    assert.ok(!fs.readFileSync(path.join(root, 'tasks', 'blank', 'task.json'), 'utf8').includes('externalInteractor'));
    if (process.platform !== 'win32' && process.getuid?.() !== 0) {
        // a part that cannot be deleted is said, not thrown: here its directory does not let it go
        assert.ok(tasks.isUntouched(workspace, 'a_sum', 'run_twice'));
        fs.chmodSync(path.join(root, 'tasks', 'a_sum'), 0o555);
        try {
            const stuck = tasks.setInteraction(workspace, 'a_sum', 'NONE', '');
            assert.equal(stuck.length, 1);
            assert.match(stuck[0], /^Could not delete run_twice\.py of a_sum: /);
        } finally {
            fs.chmodSync(path.join(root, 'tasks', 'a_sum'), 0o755);
        }
        assert.ok(fs.existsSync(part('run_twice')));
    }
    // a description that cannot be read is not written over
    fs.writeFileSync(path.join(root, 'tasks', 'a_sum', 'task.json'), '{ broken');
    assert.throws(() => tasks.setInteraction(workspace, 'a_sum', 'NONE', ''), /task\.json of a_sum cannot be read/);
    assert.equal(json(), '{ broken');

    // and a part of a Rust task is a program of its crate
    const rust = project('rust');
    const made = tasks.create(rust, TASK, 'EXTERNAL', ' judge {input} ').task;
    assert.deepEqual(tasks.interaction(rust, made), { interaction: 'EXTERNAL', externalInteractor: 'judge {input}' });
    assert.deepEqual(tasks.setInteraction(rust, made, 'RUN_TWICE', ''), []);
    assert.ok(fs.existsSync(path.join(rust.taskDirectory(made), 'src', 'bin', 'a_sum_run_twice.rs')));
    assert.equal(tasks.interaction(rust, made).interaction, 'RUN_TWICE');
});

/** Whether a file can be kept from being written or deleted by the mode of its directory: not for root, not on Windows. */
const MODES = process.platform !== 'win32' && process.getuid?.() !== 0;

test('a task that cannot be made leaves nothing behind', () => {
    const workspace = project('rust');
    const root = workspace.root;
    const manifest = fs.readFileSync(path.join(root, 'Cargo.toml'), 'utf8');
    const nothing = () => {
        assert.ok(!fs.existsSync(workspace.taskDirectory('a_sum')), 'no directory of the task');
        assert.equal(fs.readFileSync(path.join(root, 'Cargo.toml'), 'utf8'), manifest);
    };
    // more tests than a task has
    const many = (count: number) => ({ ...TASK, tests: Array.from({ length: count }, () => ({ input: '1\n', output: '1\n' })) });
    assert.throws(() => tasks.create(workspace, many(101)), /^Error: it has 101 tests: more than 100 is not a task$/);
    nothing();
    // a template that is not there is found out before anything is made
    const template = path.join(root, 'templates', 'Cargo.toml');
    const kept = fs.readFileSync(template);
    fs.rmSync(template);
    assert.throws(() => tasks.create(workspace, TASK), /templates\/Cargo\.toml not found/);
    nothing();
    fs.writeFileSync(template, kept);
    if (MODES) {
        // and what fails later takes the directory with it: here the manifest of the workspace cannot be written
        fs.chmodSync(path.join(root, 'Cargo.toml'), 0o444);
        try {
            assert.throws(() => tasks.create(workspace, TASK), /EACCES/);
        } finally {
            fs.chmodSync(path.join(root, 'Cargo.toml'), 0o644);
        }
        nothing();
    }
    const made = tasks.create(workspace, many(100));
    assert.deepEqual([made.task, made.existed, made.problems], ['a_sum', false, []]);
    assert.equal(tasks.testNames(workspace, 'a_sum').length, 100);
    if (MODES) {
        // archive: the member goes from the workspace before the directory does, so that a directory
        // that cannot be deleted is not a member without its files. A task that was to be deleted and
        // is still there is a member again; one of which only the directory is left, its own manifest
        // gone with the rest, is not, as it would be in the way of every build
        const listed = fs.readFileSync(path.join(root, 'Cargo.toml'), 'utf8');
        assert.ok(listed.includes('"tasks/a_sum"') && listed !== manifest);
        fs.chmodSync(workspace.tasks, 0o555);
        try {
            assert.throws(() => tasks.archive(workspace, 'a_sum', 'delete'), /EACCES|EPERM/);
        } finally {
            fs.chmodSync(workspace.tasks, 0o755);
        }
        // how much of a directory that cannot be removed is taken away is the system's to say
        assert.equal(fs.readFileSync(path.join(root, 'Cargo.toml'), 'utf8'),
            fs.existsSync(path.join(workspace.taskDirectory('a_sum'), 'Cargo.toml')) ? listed : manifest);
    }
});

test('archive: a task is its solution, its description and a directory of its other files, all as they are', () => {
    const workspace = project('rust');
    const root = workspace.root;
    workspace.settings.enableUnitTests = true;
    workspace.settings.testDirectory = 'algo_lib/tests';
    assert.equal(tasks.create(workspace, TASK, 'EXTERNAL', 'python3 judge/tool.py {solution}').task, 'a_sum');
    const directory = workspace.taskDirectory('a_sum');
    const main = fs.readFileSync(workspace.mainFile('a_sum'), 'utf8');
    const put = (file: string, content: string | Buffer) => {
        fs.mkdirSync(path.dirname(path.join(directory, file)), { recursive: true });
        fs.writeFileSync(path.join(directory, file), content);
    };
    const binary = Buffer.from([0, 1, 13, 10, 255, 10]);
    // a solution that is not UTF-8, with the line ends of two machines: it is archived as it is
    const solution = Buffer.concat([Buffer.from('mod helper;\r\nmod stress;\n// '), Buffer.from([0xff, 0xfe]), Buffer.from('\n' + main)]);
    fs.writeFileSync(workspace.mainFile('a_sum'), solution);
    // a module and a part of one name, and files of one name in the directory and in its sources: each has its place
    put('src/helper.rs', 'pub fn help() {}\n');
    put('src/stress.rs', 'pub fn mine() {}\n');
    tasks.createPart(workspace, 'a_sum', 'stress');
    put('helper.rs', 'not the module\n');
    put('stress.rs', 'not the part\n');
    put('src/data.txt', 'of src\n');
    put('data.txt', 'of the directory\n');
    put('data.bin', binary);
    // the program of the setters, in directories of its own
    put('judge/tool.py', 'print("tool")\r\n');
    put('judge/tools/deep.txt', 'deep\n');
    // what a build and a run leave is no file of the task
    put('tests/1.out', 'left by a run\n');
    put('target/debug/a_sum', 'built\n');
    put('build/x.o', 'built\n');
    put('judge/__pycache__/tool.pyc', 'built\n');
    put('.git/config', 'not of the task\n');
    // what the templates give is not archived, however its lines end and whatever blank lines follow it
    const manifestOfTask = fs.readFileSync(path.join(directory, 'Cargo.toml'), 'utf8');
    const script = fs.readFileSync(path.join(directory, 'build.rs'), 'utf8');
    put('Cargo.toml', manifestOfTask.replace(/\n/g, '\r\n') + '\r\n\r\n');
    put('build.rs', script + '\n\n');

    assert.deepEqual(tasks.archive(workspace, 'a_sum', 'solutionAndTests'), []);
    const folder = tasks.archiveFolder(workspace, { group: TASK.group });
    assert.deepEqual(files(workspace.archive), files(folder).map(file => path.relative(workspace.archive, path.join(folder, file)).split(path.sep).join('/')));
    assert.deepEqual(files(folder), ['a_sum/data.bin', 'a_sum/data.txt', 'a_sum/helper.rs', 'a_sum/judge/tool.py', 'a_sum/judge/tools/deep.txt',
        'a_sum/src/bin/a_sum_stress.rs', 'a_sum/src/data.txt', 'a_sum/src/helper.rs', 'a_sum/src/stress.rs', 'a_sum/stress.rs',
        'a_sum.json', 'a_sum.rs']);
    assert.deepEqual(fs.readFileSync(path.join(folder, 'a_sum.rs')), solution, 'the solution, byte for byte');
    assert.deepEqual(fs.readFileSync(path.join(folder, 'a_sum', 'data.bin')), binary);
    assert.equal(fs.readFileSync(path.join(folder, 'a_sum', 'judge', 'tool.py'), 'utf8'), 'print("tool")\r\n');
    assert.equal(fs.readFileSync(path.join(folder, 'a_sum', 'data.txt'), 'utf8'), 'of the directory\n');
    assert.equal(fs.readFileSync(path.join(folder, 'a_sum', 'src', 'data.txt'), 'utf8'), 'of src\n');
    const described = JSON.parse(fs.readFileSync(path.join(folder, 'a_sum.json'), 'utf8'));
    assert.deepEqual(['files' in described, described.externalInteractor, described.tests],
        [false, 'python3 judge/tool.py {solution}', [{ name: '1', input: '2\n1 2\n-3 4\n', output: '3\n1\n' }]]);
    // kept as a test: the solution and its part are examples, and the files that are no sources of the crate
    // are next to the description, where they were, for the command of the interactor to find them
    assert.deepEqual(files(path.join(root, 'algo_lib', 'examples')), ['a_sum.rs', 'a_sum_stress.rs']);
    assert.deepEqual(files(path.join(root, 'algo_lib', 'tests', 'a_sum')), ['data.bin', 'data.txt', 'helper.rs', 'judge/tool.py',
        'judge/tools/deep.txt', 'stress.rs', 'task.json', 'tests/1.ans', 'tests/1.in']);
    assert.deepEqual(fs.readFileSync(path.join(root, 'algo_lib', 'tests', 'a_sum', 'data.bin')), binary);

    // restored, every file is where it was, and the one who restores it is told of the command that came with it
    const whole = ['Cargo.toml', 'build.rs', 'data.bin', 'data.txt', 'helper.rs', 'judge/tool.py', 'judge/tools/deep.txt',
        'src/bin/a_sum_stress.rs', 'src/data.txt', 'src/helper.rs', 'src/main.rs', 'src/stress.rs', 'stress.rs', 'task.json',
        'tests/1.ans', 'tests/1.in'];
    assert.deepEqual(tasks.restore(workspace, path.join(folder, 'a_sum.rs')), { task: 'a_sum', described: true,
        notices: ['the task runs a program of its own as its interactor: python3 judge/tool.py {solution}'] });
    assert.deepEqual(files(directory), whole);
    assert.deepEqual(fs.readFileSync(workspace.mainFile('a_sum')), solution);
    assert.deepEqual(fs.readFileSync(path.join(directory, 'data.bin')), binary);
    assert.equal(fs.readFileSync(path.join(directory, 'Cargo.toml'), 'utf8'), manifestOfTask, 'what the template gives');
    assert.equal(fs.readFileSync(path.join(directory, 'build.rs'), 'utf8'), script);
    assert.ok(!('files' in JSON.parse(fs.readFileSync(path.join(directory, 'task.json'), 'utf8'))));

    // archived again, over its own archive: what the earlier one had and the task has no more is gone, and so
    // is what an archive made before tasks had directories there wrote for it next to the solution
    fs.rmSync(path.join(directory, 'judge'), { recursive: true });
    put('new.txt', 'new\n');
    put('Cargo.toml', manifestOfTask + '# mine\n');
    put('build.rs', 'fn main() {}\n');
    fs.writeFileSync(path.join(folder, 'a_sum.rs'), 'mod gone;\nmod helper;\nfn main() {}\n');
    fs.writeFileSync(path.join(folder, 'a_sum.json'), JSON.stringify({ ...described, files: ['notes.txt', 'src/extra.rs', '../a_sum_keep.txt'] }));
    for (const flat of ['a_sum_notes.txt', 'a_sum_extra.rs', 'a_sum_gone.rs', 'a_sum_helper.rs', 'a_sum_checker.rs', 'a_sum_keep.txt', 'other.rs']) {
        fs.writeFileSync(path.join(folder, flat), 'flat\n');
    }
    assert.deepEqual(tasks.archive(workspace, 'a_sum', 'solution'), []);
    assert.deepEqual(files(folder), ['a_sum/Cargo.toml', 'a_sum/build.rs', 'a_sum/data.bin', 'a_sum/data.txt', 'a_sum/helper.rs', 'a_sum/new.txt',
        'a_sum/src/bin/a_sum_stress.rs', 'a_sum/src/data.txt', 'a_sum/src/helper.rs', 'a_sum/src/stress.rs', 'a_sum/stress.rs',
        'a_sum.json', 'a_sum.rs', 'a_sum_keep.txt', 'other.rs']);
    assert.deepEqual(fs.readFileSync(path.join(folder, 'a_sum.rs')), solution);
    assert.ok(!('files' in JSON.parse(fs.readFileSync(path.join(folder, 'a_sum.json'), 'utf8'))));

    // restore: the manifest and the build script that were archived are the ones of the task; what restore
    // makes itself, the solution, the description and the tests, is not written over by a file of the directory
    fs.writeFileSync(path.join(folder, 'a_sum', 'task.json'), 'not the description\n');
    fs.writeFileSync(path.join(folder, 'a_sum', 'src', 'main.rs'), 'not the solution\n');
    fs.mkdirSync(path.join(folder, 'a_sum', 'tests'));
    fs.writeFileSync(path.join(folder, 'a_sum', 'tests', '1.in'), 'not the test\n');
    fs.writeFileSync(path.join(folder, 'a_sum', 'tests', 'more.in'), 'one more\n');
    tasks.restore(workspace, path.join(folder, 'a_sum.rs'));
    assert.deepEqual(files(directory), ['Cargo.toml', 'build.rs', 'data.bin', 'data.txt', 'helper.rs', 'new.txt',
        'src/bin/a_sum_stress.rs', 'src/data.txt', 'src/helper.rs', 'src/main.rs', 'src/stress.rs', 'stress.rs', 'task.json',
        'tests/1.ans', 'tests/1.in', 'tests/more.in']);
    assert.equal(fs.readFileSync(path.join(directory, 'Cargo.toml'), 'utf8'), manifestOfTask + '# mine\n');
    assert.equal(fs.readFileSync(path.join(directory, 'build.rs'), 'utf8'), 'fn main() {}\n');
    assert.deepEqual(fs.readFileSync(workspace.mainFile('a_sum')), solution);
    assert.equal(JSON.parse(fs.readFileSync(path.join(directory, 'task.json'), 'utf8')).name, 'A. Sum');
    assert.equal(fs.readFileSync(path.join(directory, 'tests', '1.in'), 'utf8'), '2\n1 2\n-3 4\n');
    assert.ok(fs.readFileSync(path.join(root, 'Cargo.toml'), 'utf8').includes('    "tasks/a_sum",\n'));
    tasks.archive(workspace, 'a_sum', 'delete');

    // a task with nothing but its solution has no directory in the folder
    assert.equal(tasks.create(workspace, { ...TASK, name: 'Bare', url: '' }).task, 'bare');
    tasks.archive(workspace, 'bare', 'solution');
    assert.deepEqual(files(folder).filter(file => file.startsWith('bare')), ['bare.json', 'bare.rs']);
    assert.ok(!fs.existsSync(path.join(folder, 'bare')));
    assert.deepEqual(tasks.restore(workspace, path.join(folder, 'bare.rs')), { task: 'bare', described: true, notices: [] });
    assert.deepEqual(files(workspace.taskDirectory('bare')), ['Cargo.toml', 'build.rs', 'src/main.rs', 'task.json', 'tests/1.ans', 'tests/1.in']);

    // C++ and Python: the same, with the parts next to the solution
    const python = project('python');
    python.settings.enableUnitTests = true;
    python.settings.testDirectory = 'kept';
    tasks.create(python, TASK, 'EXTERNAL', 'python3 judge/tool.py {solution}');
    const task = python.taskDirectory('a_sum');
    tasks.createPart(python, 'a_sum', 'checker');
    fs.mkdirSync(path.join(task, 'judge', '__pycache__'), { recursive: true });
    fs.writeFileSync(path.join(task, 'judge', 'tool.py'), 'print("tool")\r\n');
    fs.writeFileSync(path.join(task, 'judge', '__pycache__', 'tool.pyc'), 'built\n');
    fs.writeFileSync(path.join(task, 'helper.py'), 'def help():\r\n    pass\r\n');
    fs.writeFileSync(path.join(task, 'data.json'), '{}\n');
    fs.writeFileSync(path.join(task, 'tests', '1.out'), 'left by a run\n');
    assert.deepEqual(tasks.archive(python, 'a_sum', 'solutionAndTests'), []);
    const place = tasks.archiveFolder(python, { group: TASK.group });
    assert.deepEqual(files(place), ['a_sum/checker.py', 'a_sum/data.json', 'a_sum/helper.py', 'a_sum/judge/tool.py', 'a_sum.json', 'a_sum.py']);
    assert.equal(fs.readFileSync(path.join(place, 'a_sum', 'helper.py'), 'utf8'), 'def help():\r\n    pass\r\n', 'a file is archived as it is');
    assert.ok(!fs.readFileSync(path.join(place, 'a_sum.json'), 'utf8').includes('"files"'));
    // kept as a test it is the task as it is, with what is in its directories
    assert.deepEqual(files(path.join(python.root, 'kept')), ['a_sum/checker.py', 'a_sum/data.json', 'a_sum/helper.py', 'a_sum/judge/tool.py',
        'a_sum/main.py', 'a_sum/task.json', 'a_sum/tests/1.ans', 'a_sum/tests/1.in']);
    assert.deepEqual(tasks.restore(python, path.join(place, 'a_sum.py')).notices,
        ['the task runs a program of its own as its interactor: python3 judge/tool.py {solution}']);
    assert.deepEqual(files(task), ['checker.py', 'data.json', 'helper.py', 'judge/tool.py', 'main.py', 'task.json', 'tests/1.ans', 'tests/1.in']);
});

test('archive: only what a build or a run leaves is left out, and the rest of tests/ is kept', () => {
    for (const id of ['rust', 'python']) {
        const workspace = project(id);
        workspace.settings.enableUnitTests = true;
        workspace.settings.testDirectory = 'kept';
        assert.equal(tasks.create(workspace, TASK).task, 'a_sum');
        const directory = workspace.taskDirectory('a_sum');
        const put = (file: string, content: string | Buffer = 'mine\n') => {
            fs.mkdirSync(path.dirname(path.join(directory, file)), { recursive: true });
            fs.writeFileSync(path.join(directory, file), content);
        };
        const before = files(directory);
        // files of the user that are called as what a run or a build leaves, where neither leaves anything
        const mine = ['data/1.out', 'expected.out', 'judge/expected.out', 'judge/target/keep.txt', 'x/.git/keep.txt', 'x/build/keep.txt',
            // and what the directory of the tests has that is no test: a file the tests read, a directory, an answer to nothing
            // and a `.out` that is the output of no test: a run writes one for a test it has, and no other
            'tests/5.ans', 'tests/fixtures/graph.json', 'tests/fixtures/old.out', 'tests/notes.txt', 'tests/other.out', 'tests/.out'];
        mine.forEach(file => put(file, `${file}\n`));
        // what a build and a run do leave
        const left = ['.git/config', 'build/x.o', 'target/debug/a_sum', 'tests/1.out', 'x/__pycache__/tool.pyc'];
        left.forEach(file => put(file));
        // a Python task is kept as a test as it is, with all of the above that is of it
        const mode = id === 'python' ? 'solutionAndTests' : 'solution';
        assert.deepEqual(tasks.archive(workspace, 'a_sum', mode), [], id);
        assert.ok(!fs.existsSync(directory), id);
        const folder = tasks.archiveFolder(workspace, { group: TASK.group });
        assert.deepEqual(files(path.join(folder, 'a_sum')), [...mine].sort(), id);
        if (id === 'python') {
            assert.deepEqual(files(path.join(workspace.root, 'kept', 'a_sum')).sort(), [...before, ...mine].sort(), id);
        }
        tasks.restore(workspace, path.join(folder, 'a_sum' + workspace.sourceExtension));
        assert.deepEqual(files(directory).sort(), [...before, ...mine].sort(), id);
        for (const file of mine) {
            assert.equal(fs.readFileSync(path.join(directory, file), 'utf8'), `${file}\n`, `${id}: ${file}`);
        }
    }
});

test('archive: a test that is no UTF-8 text is not archived as something else', () => {
    const workspace = project('python');
    assert.equal(tasks.create(workspace, TASK).task, 'a_sum');
    const directory = workspace.taskDirectory('a_sum');
    // a byte order mark is text, and is archived as it is
    fs.writeFileSync(path.join(directory, 'tests', '1.in'), '﻿1\n');
    const before = files(directory);
    for (const file of ['2.in', '1.ans']) {
        const kept = fs.existsSync(path.join(directory, 'tests', file)) ? fs.readFileSync(path.join(directory, 'tests', file)) : null;
        fs.writeFileSync(path.join(directory, 'tests', file), Buffer.from([0x31, 0xff, 0xfe, 0x0a]));
        assert.throws(() => tasks.archive(workspace, 'a_sum', 'solution'),
            new RegExp(`^Error: tasks/a_sum/tests/${file.replace('.', '\\.')} is not UTF-8 text`), file);
        assert.deepEqual(fs.readFileSync(path.join(directory, 'tests', file)), Buffer.from([0x31, 0xff, 0xfe, 0x0a]), 'nothing is deleted');
        assert.ok(!fs.existsSync(workspace.archive), 'and nothing is archived');
        if (kept === null) {
            fs.rmSync(path.join(directory, 'tests', file));
        } else {
            fs.writeFileSync(path.join(directory, 'tests', file), kept);
        }
        assert.deepEqual(files(directory), before);
    }
    assert.deepEqual(tasks.archive(workspace, 'a_sum', 'solution'), []);
    const described = JSON.parse(fs.readFileSync(path.join(tasks.archiveFolder(workspace, { group: TASK.group }), 'a_sum.json'), 'utf8'));
    assert.equal(described.tests[0].input, '﻿1\n');
});

test('archive: the name of a contest as the name of a folder', () => {
    assert.equal(tasks.contestFolderName('Codeforces - Codeforces Round 1'), 'Codeforces Round 1');
    assert.equal(tasks.contestFolderName('A/B\\C: "what?" <x|y>*'), 'A_B_C_ _what__ _x_y__');
    assert.equal(tasks.contestFolderName('Round\t1\r\n\u0000\u001f\u007fend'), 'Round_1_____end');
    assert.equal(tasks.contestFolderName('Round 1. . '), 'Round 1');
    assert.equal(tasks.contestFolderName('...'), '');
    assert.equal(tasks.contestFolderName('x'.repeat(120)), 'x'.repeat(120));
    assert.equal(tasks.contestFolderName('x'.repeat(500)), 'x'.repeat(120));
    // not half of a character, and no dot or space where it was cut
    assert.equal(tasks.contestFolderName('x'.repeat(119) + '\u{1F600}'), 'x'.repeat(119));
    assert.equal(tasks.contestFolderName('x'.repeat(118) + '\u{1F600}!'), 'x'.repeat(118) + '\u{1F600}');
    assert.equal(tasks.contestFolderName('x'.repeat(117) + '. .y'), 'x'.repeat(117));
    const workspace = project('python');
    assert.equal(tasks.archiveFolder(workspace, { group: 'A: B\n' + 'x'.repeat(200), date: '2026-01-02' }),
        path.join(workspace.archive, '2026', '01', '2026.01.02 - A_ B_' + 'x'.repeat(115)));
    assert.equal(tasks.archiveFolder(workspace, { group: '. .', date: '2026-01-02' }), path.join(workspace.archive, '2026', '01', '2026.01.02 -'));
});

test('settings: the memory limit is a number written with digits, eight at most', () => {
    const root = temporary();
    fs.writeFileSync(path.join(root, 'CMakeLists.txt'), 'project(x)\n');
    const file = path.join(root, 'chelper.properties');
    const read = (line: string | null) => {
        // as Java writes one: what is not ASCII is an escape
        const written = (line ?? '').replace(/[^\x00-\x7f]/g, one => '\\u' + one.charCodeAt(0).toString(16).padStart(4, '0'));
        fs.writeFileSync(file, 'language=cpp\n' + (line === null ? '' : written + '\n'));
        return Workspace.detect(root)!.settings;
    };
    // what is a limit: it is read, saved and read again as it is
    for (const [text, limit] of [[null, 16384], ['0', 0], ['100', 100], [' 256 ', 256], ['007', 7], ['99999999', 99999999]] as [string | null, number][]) {
        const settings = read(text === null ? null : 'memoryLimit=' + text);
        assert.equal(settings.memoryLimit, limit, String(text));
        assert.deepEqual(settings.problems, [], String(text));
        settings.save(root);
        assert.ok(fs.readFileSync(file, 'utf8').includes(`memoryLimit=${limit}\n`), String(text));
        const again = Workspace.detect(root)!.settings;
        assert.deepEqual([again.memoryLimit, again.problems], [limit, []], String(text));
    }
    // what is none: the default, and it is said; saved, the file has the default
    // a no-break space is no white space to the testers, which take the limit for the default then
    for (const text of ['', 'abc', '-1', '+5', '1.5', '100000000', '1e3', '0x10', '1 000', '１２', '\u00a0100', '100\u00a0']) {
        const settings = read('memoryLimit=' + text);
        assert.equal(settings.memoryLimit, 16384, text);
        assert.deepEqual(settings.problems, [`memoryLimit is not a number of megabytes, 0 for no limit: ${text}`], text);
        assert.equal(isMemoryLimit(text), false, text);
        settings.save(root);
        const again = Workspace.detect(root)!.settings;
        assert.deepEqual([again.memoryLimit, again.problems], [16384, []], text);
    }
    assert.deepEqual(['0', '100', ' 12345678 '].map(isMemoryLimit), [true, true, true]);
});

test('settings: a file that cannot be read is not written over', () => {
    const root = temporary();
    const file = path.join(root, 'chelper.properties');
    // a directory where the file is: there is no reading it, on any system and for any user
    fs.mkdirSync(file);
    fs.writeFileSync(path.join(file, 'kept.txt'), 'mine\n');
    assert.throws(() => new Settings(language('cpp')!).save(root), /^Error: chelper\.properties cannot be read \(it is not a file\), so the settings were not saved/);
    assert.equal(fs.readFileSync(path.join(file, 'kept.txt'), 'utf8'), 'mine\n');
    // what the file has that is not understood stays as it is written, a `\u` that is no character too
    fs.rmSync(file, { recursive: true });
    fs.writeFileSync(file, '# mine\nlanguage=cpp\nother=a\\u12\nlast = kept\n');
    new Settings(language('cpp')!).save(root);
    const saved = fs.readFileSync(file, 'utf8');
    assert.ok(saved.startsWith('# mine\nlanguage=cpp\nother=a\\u12\nlast = kept\n'), saved);
    // it is written next to the file and moved over it, and nothing of that is left
    assert.deepEqual(fs.readdirSync(root), ['chelper.properties']);
});

test('settings: the file is replaced whole, and one that cannot be is as it was', () => {
    const root = temporary();
    const file = path.join(root, 'chelper.properties');
    replaceFile(file, 'first\n');
    replaceFile(file, 'second\n');
    assert.equal(fs.readFileSync(file, 'utf8'), 'second\n');
    assert.deepEqual(fs.readdirSync(root), ['chelper.properties']);
    if (process.platform !== 'win32') {
        // a link stays a link: what it leads to is what is written
        const link = path.join(root, 'link.properties');
        fs.symlinkSync(file, link);
        replaceFile(link, 'third\n');
        assert.ok(fs.lstatSync(link).isSymbolicLink());
        assert.equal(fs.readFileSync(file, 'utf8'), 'third\n');
        fs.rmSync(link);
    }
    if (MODES) {
        // nothing can be written next to it: the file is not emptied for a text that does not get there
        const before = fs.readFileSync(file, 'utf8');
        fs.chmodSync(root, 0o555);
        try {
            assert.throws(() => replaceFile(file, 'lost\n'));
        } finally {
            fs.chmodSync(root, 0o755);
        }
        assert.equal(fs.readFileSync(file, 'utf8'), before);
        assert.deepEqual(fs.readdirSync(root), ['chelper.properties']);
    }
});

test('archive: an earlier archive of the task is there until the new one is written whole', () => {
    const workspace = project('python');
    assert.equal(tasks.create(workspace, TASK).task, 'a_sum');
    const directory = workspace.taskDirectory('a_sum');
    fs.writeFileSync(path.join(directory, 'notes.txt'), 'first\n');
    fs.writeFileSync(workspace.mainFile('a_sum'), 'print(1)\n');
    assert.deepEqual(tasks.archive(workspace, 'a_sum', 'solution'), []);
    const folder = tasks.archiveFolder(workspace, { group: TASK.group });
    const content = () => Object.fromEntries(files(folder).map(file => [file, fs.readFileSync(path.join(folder, file), 'utf8')]));
    const first = content();
    assert.deepEqual(Object.keys(first), ['a_sum/notes.txt', 'a_sum.json', 'a_sum.py']);
    // archived again as another task than it was: every file of the earlier archive is replaced or gone
    tasks.restore(workspace, path.join(folder, 'a_sum.py'));
    fs.rmSync(path.join(directory, 'notes.txt'));
    fs.writeFileSync(path.join(directory, 'data.txt'), 'second\n');
    fs.writeFileSync(workspace.mainFile('a_sum'), 'print(2)\n');
    assert.deepEqual(tasks.archive(workspace, 'a_sum', 'solution'), []);
    const second = content();
    assert.deepEqual(Object.keys(second), ['a_sum/data.txt', 'a_sum.json', 'a_sum.py']);
    assert.equal(second['a_sum.py'], 'print(2)\n');
    assert.deepEqual(fs.readdirSync(folder).sort(), ['a_sum', 'a_sum.json', 'a_sum.py']);
    // one with no other files has no directory there, and the one of the earlier archive goes
    tasks.restore(workspace, path.join(folder, 'a_sum.py'));
    fs.rmSync(path.join(directory, 'data.txt'));
    assert.deepEqual(tasks.archive(workspace, 'a_sum', 'solution'), []);
    assert.deepEqual(fs.readdirSync(folder).sort(), ['a_sum.json', 'a_sum.py']);
    if (!MODES) {
        return;
    }
    // a file of the task that cannot be copied: the archive fails, and the earlier one is as it was
    tasks.restore(workspace, path.join(folder, 'a_sum.py'));
    fs.writeFileSync(path.join(directory, 'a.txt'), 'copied before the one that fails\n');
    fs.writeFileSync(path.join(directory, 'closed.txt'), 'not to be read\n');
    fs.writeFileSync(workspace.mainFile('a_sum'), 'print(3)\n');
    const earlier = content();
    fs.chmodSync(path.join(directory, 'closed.txt'), 0o000);
    try {
        assert.throws(() => tasks.archive(workspace, 'a_sum', 'solution'), /closed\.txt/);
    } finally {
        fs.chmodSync(path.join(directory, 'closed.txt'), 0o644);
    }
    assert.deepEqual(content(), earlier);
    assert.deepEqual(fs.readdirSync(folder).sort(), ['a_sum.json', 'a_sum.py'], 'nothing of the archive that failed is left');
    assert.equal(fs.readFileSync(workspace.mainFile('a_sum'), 'utf8'), 'print(3)\n', 'and the task is there');
    // and it is archived once the file can be read
    assert.deepEqual(tasks.archive(workspace, 'a_sum', 'solution'), []);
    assert.deepEqual(Object.keys(content()), ['a_sum/a.txt', 'a_sum/closed.txt', 'a_sum.json', 'a_sum.py']);
});

test('archive: a replacement that was stopped between its moves is put back by the next archive', () => {
    const workspace = project('python');
    assert.equal(tasks.create(workspace, TASK).task, 'a_sum');
    const directory = workspace.taskDirectory('a_sum');
    fs.writeFileSync(path.join(directory, 'notes.txt'), 'first\n');
    fs.writeFileSync(workspace.mainFile('a_sum'), 'print(1)\n');
    assert.deepEqual(tasks.archive(workspace, 'a_sum', 'solution'), []);
    const folder = tasks.archiveFolder(workspace, { group: TASK.group });
    const content = () => Object.fromEntries(files(folder).map(file => [file, fs.readFileSync(path.join(folder, file), 'utf8')]));
    const earlier = content();
    const entries = ['a_sum', 'a_sum.json', 'a_sum.py'];
    assert.deepEqual(fs.readdirSync(folder).sort(), entries);
    tasks.restore(workspace, path.join(folder, 'a_sum.py'));
    // as the editor that is killed between the two moves leaves the folder: `.a_sum.old` has the only
    // copy of the earlier archive
    const aside = path.join(folder, '.a_sum.old');
    const stopped = () => {
        fs.mkdirSync(aside);
        for (const one of entries) {
            fs.renameSync(path.join(folder, one), path.join(aside, one));
        }
        fs.writeFileSync(path.join(folder, '.a_sum.json.new'), '{}\n');
        assert.deepEqual(fs.readdirSync(folder).sort(), ['.a_sum.json.new', '.a_sum.old']);
    };
    stopped();
    fs.writeFileSync(workspace.mainFile('a_sum'), 'print(2)\n');
    if (MODES) {
        // the next archive fails while it is written: the earlier one is back, whole, and nothing else
        fs.writeFileSync(path.join(directory, 'closed.txt'), 'not to be read\n');
        fs.chmodSync(path.join(directory, 'closed.txt'), 0o000);
        try {
            assert.throws(() => tasks.archive(workspace, 'a_sum', 'solution'), /closed\.txt/);
        } finally {
            fs.chmodSync(path.join(directory, 'closed.txt'), 0o644);
        }
        assert.deepEqual(content(), earlier, 'the earlier archive is back');
        assert.deepEqual(fs.readdirSync(folder).sort(), entries, 'and nothing else is there');
        fs.rmSync(path.join(directory, 'closed.txt'));
        stopped();
    }
    // and the archive that gets through replaces it
    assert.deepEqual(tasks.archive(workspace, 'a_sum', 'solution'), []);
    assert.deepEqual(Object.keys(content()), ['a_sum/notes.txt', 'a_sum.json', 'a_sum.py']);
    assert.equal(content()['a_sum.py'], 'print(2)\n');
    assert.deepEqual(fs.readdirSync(folder).sort(), entries);
});

test('restore: a test that is renamed is switched off under its new name', () => {
    const workspace = project('python');
    assert.equal(tasks.create(workspace, TASK).task, 'a_sum');
    const directory = workspace.taskDirectory('a_sum');
    for (const name of ['edge-case', 'big.one', 'plain']) {
        fs.writeFileSync(path.join(directory, 'tests', name + workspace.settings.inputExtension), name + '\n');
    }
    const described = tasks.load(workspace, 'a_sum')!;
    tasks.save(workspace, 'a_sum', { ...described, disabledTests: ['edge-case', 'plain', 'gone', '3'] });
    assert.deepEqual(tasks.testNames(workspace, 'a_sum'), ['1', 'big.one', 'edge-case', 'plain']);
    tasks.archive(workspace, 'a_sum', 'solution');
    const folder = tasks.archiveFolder(workspace, { group: TASK.group });
    tasks.restore(workspace, path.join(folder, 'a_sum.py'));
    // big.one and edge-case are no names of tests here: they are 2 and 3 now
    assert.deepEqual(tasks.testNames(workspace, 'a_sum'), ['1', '2', '3', 'plain']);
    assert.equal(fs.readFileSync(path.join(directory, 'tests', '3' + workspace.settings.inputExtension), 'utf8'), 'edge-case\n');
    // the one that was switched off still is, and a name of no test does not switch off the one called so now
    assert.deepEqual(tasks.disabledTests(workspace, 'a_sum'), ['3', 'plain']);

    // where no test is renamed the list is as it was, and so it is in an archive that does not name its tests
    const flat = flatFolder({
        'b_two.py': 'print(1)\n',
        'b_two.json': JSON.stringify({ name: 'B', tests: [{ input: '1\n', output: '1\n' }, { input: '2\n' }], disabledTests: ['2', 'gone'] }),
        'c_three.py': 'print(1)\n',
        'c_three.json': JSON.stringify({ name: 'C', tests: [{ name: 'x', input: '1\n' }, { name: 'x', input: '2\n' }, { name: '1', input: '3\n' }],
            disabledTests: ['x', '1'] }),
    });
    tasks.restore(workspace, path.join(flat, 'b_two.py'));
    assert.deepEqual(tasks.disabledTests(workspace, 'b_two'), ['2', 'gone']);
    // of two tests of one name the first keeps it; one that takes the number of a later test moves that one on
    tasks.restore(workspace, path.join(flat, 'c_three.py'));
    assert.deepEqual(tasks.testNames(workspace, 'c_three'), ['1', '2', 'x']);
    assert.equal(fs.readFileSync(path.join(workspace.taskDirectory('c_three'), 'tests', '2' + workspace.settings.inputExtension), 'utf8'), '3\n');
    assert.deepEqual(tasks.disabledTests(workspace, 'c_three'), ['x', '2']);
});

test('archive and restore: a name with a colon in it is refused, and said', { skip: process.platform === 'win32' }, () => {
    const workspace = project('python');
    assert.equal(tasks.create(workspace, TASK).task, 'a_sum');
    const directory = workspace.taskDirectory('a_sum');
    fs.mkdirSync(path.join(directory, 'data'));
    fs.writeFileSync(path.join(directory, 'data', 'c:x.txt'), 'mine\n');
    assert.throws(() => tasks.archive(workspace, 'a_sum', 'solution'), /the task has the file data\/c:x\.txt, and a name with a ':' in it cannot be archived: rename it/);
    // nothing was written, and the task is as it was
    assert.ok(!fs.existsSync(workspace.archive));
    assert.equal(fs.readFileSync(path.join(directory, 'data', 'c:x.txt'), 'utf8'), 'mine\n');
    fs.renameSync(path.join(directory, 'data', 'c:x.txt'), path.join(directory, 'data', 'x.txt'));
    assert.deepEqual(tasks.archive(workspace, 'a_sum', 'solution'), []);
    // an archive that has one, made elsewhere or by an earlier version, is not restored half
    const folder = tasks.archiveFolder(workspace, { group: TASK.group });
    for (const name of ['C:evil.txt', 'a:b', ':']) {
        fs.writeFileSync(path.join(folder, 'a_sum', name), 'evil\n');
        assert.throws(() => tasks.restore(workspace, path.join(folder, 'a_sum.py')), /which is no place in a task/, name);
        assert.ok(!fs.existsSync(directory), name);
        fs.rmSync(path.join(folder, 'a_sum', name));
    }
    tasks.restore(workspace, path.join(folder, 'a_sum.py'));
    assert.equal(fs.readFileSync(path.join(directory, 'data', 'x.txt'), 'utf8'), 'mine\n');
});

test('what a run printed: the first and the last of it are kept, and a line has an end', () => {
    const printed = new Printed(3, 10);
    assert.deepEqual(['a', 'b', 'c'].map(line => printed.add(line)), [true, true, true]);
    assert.equal(printed.text(), 'a\nb\nc\n');
    assert.equal(printed.note(), null);
    assert.deepEqual(['d', 'e', 'f'].map(line => printed.add(line)), [false, false, false]);
    assert.equal(printed.text(), 'a\nb\nc\nd\ne\nf\n', 'as many again of the last ones');
    for (let i = 0; i < 100; i++) {
        printed.add(String(i));
    }
    assert.deepEqual(printed.rest(), ['97', '98', '99']);
    assert.equal(printed.leftOut, 100);
    assert.equal(printed.text(), 'a\nb\nc\n... 100 lines of the output left out: only the first and the last of what a run prints are kept ...\n97\n98\n99\n');
    // no more characters than are kept either, of the first lines and of the last ones
    printed.add('123456');
    printed.add('12345');
    assert.deepEqual(printed.rest(), ['12345']);
    const long = new Printed(100, 10);
    assert.deepEqual(['12345', '123456', '1'].map(line => long.add(line)), [true, false, false], 'once a line is not one of the first, none is');
    assert.equal(long.text(), '12345\n123456\n1\n');
    long.add('1234567890x');
    assert.deepEqual([long.rest(), long.leftOut], [[], 3]);
    // however much comes, what is kept stays as little
    const flood = new Printed();
    for (let i = 0; i < 100000; i++) {
        flood.add('line ' + i);
    }
    assert.equal(flood.text().split('\n').length, 20002);
    assert.ok(flood.text().startsWith('line 0\n') && flood.text().endsWith('line 99999\n'));
    assert.ok(flood.text().includes('\nline 9999\n... 80000 lines of the output left out'));

    // the lines of a stream, whatever pieces it comes in
    const lines: string[] = [];
    const reader = lineReader(line => lines.push(line), 8);
    reader.feed('one\r\ntw');
    reader.feed('o\n\nthree');
    assert.deepEqual(lines, ['one', 'two', '']);
    reader.flush();
    reader.flush();
    assert.deepEqual(lines.splice(0), ['one', 'two', '', 'three']);
    // a line that is longer than a line may be: its start, and how much more there was, however long it went on
    reader.feed('12345678');
    reader.feed('9');
    for (let i = 0; i < 1000; i++) {
        reader.feed('x'.repeat(1000));
    }
    reader.feed("\r\n##teamcity[testStarted name='Test 1']\r\nexactly8\r\nexactly8!\n123456789");
    reader.flush();
    assert.deepEqual(lines, ['12345678 ... (1000001 more characters of this line left out)', "##teamci ... (29 more characters of this line left out)",
        'exactly8', 'exactly8 ... (1 more character of this line left out)', '12345678 ... (1 more character of this line left out)']);
    // a line that reports a test is read whole where it is no longer than a line may be
    const messages: (string | undefined)[] = [];
    const whole = lineReader(line => messages.push(parseMessage(line)?.kind));
    whole.feed("##teamcity[testStarted name='Test 1']\nnoise" + 'x'.repeat(2 * 1024 * 1024) + "\n##teamcity[testFinished name='Test 1']\n");
    assert.deepEqual(messages, ['testStarted', undefined, 'testFinished']);
});

/** A folder of an archive as it was written before tasks had directories there: every file next to the solutions. */
function flatFolder(content: Record<string, string | Buffer>): string {
    const folder = path.join(temporary(), '2026.01.02 - Round');
    fs.mkdirSync(folder);
    for (const [name, value] of Object.entries(content)) {
        fs.mkdirSync(path.dirname(path.join(folder, name)), { recursive: true });
        fs.writeFileSync(path.join(folder, name), value);
    }
    return folder;
}

test('restore: an archive made before tasks had directories there is restored as it was', () => {
    const workspace = project('rust');
    const directory = workspace.taskDirectory('a_sum');
    const binary = Buffer.from([0, 1, 13, 10, 255, 10]);
    const described = { name: 'A. Sum', group: 'Round', timeLimit: 1000, externalInteractor: 'python3 tool.py {solution}',
        tests: [{ name: '1', input: '1\n', output: '2\n' }] };
    // the modules the solution declares and the parts are found by their names, the rest is named in "files"
    const folder = flatFolder({
        'a_sum.rs': 'mod helper;\r\nfn main() {}\r\n',
        'a_sum.json': JSON.stringify({ ...described, files: ['data.bin', 'tool.py', 'src/extra.rs', '../evil', 'sub/evil', 'sub\\evil', '..', '.', '',
            42, null, 'gone.txt', 'Cargo.toml'] }),
        'a_sum_helper.rs': 'pub fn help() {}\n',
        'a_sum_stress.rs': 'fn main() {}\n',
        'a_sum_data.bin': binary,
        'a_sum_tool.py': 'print("tool")\r\n',
        'a_sum_extra.rs': 'pub fn extra() {}\r\n',
        'a_sum_unlisted.txt': 'not a file of the task\n',
        'a_sum_Cargo.toml': 'evil\n',
        'evil': 'evil\n',
        'a_sum_sub/evil': 'evil\n',
    });
    assert.throws(() => tasks.restore(workspace, path.join(folder, 'a_sum_stress.rs')), /it is the stress of the task a_sum: restore a_sum.rs/);
    assert.throws(() => tasks.restore(workspace, path.join(folder, 'a_sum_helper.rs')), /it is the helper of the task a_sum: restore a_sum.rs/);
    assert.deepEqual(tasks.restore(workspace, path.join(folder, 'a_sum.rs')), { task: 'a_sum', described: true,
        notices: ['the task runs a program of its own as its interactor: python3 tool.py {solution}'] });
    // a name of the list that is not just a name is not followed, and what is there is not written over
    assert.deepEqual(files(directory), ['Cargo.toml', 'build.rs', 'data.bin', 'src/bin/a_sum_stress.rs', 'src/extra.rs', 'src/helper.rs',
        'src/main.rs', 'task.json', 'tests/1.ans', 'tests/1.in', 'tool.py']);
    assert.deepEqual(fs.readdirSync(workspace.tasks), ['a_sum']);
    assert.ok(fs.readFileSync(path.join(directory, 'Cargo.toml'), 'utf8').includes('name = "a_sum"'));
    assert.deepEqual(fs.readFileSync(path.join(directory, 'data.bin')), binary);
    assert.equal(fs.readFileSync(path.join(directory, 'tool.py'), 'utf8'), 'print("tool")\r\n');
    assert.equal(fs.readFileSync(path.join(directory, 'src', 'extra.rs'), 'utf8'), 'pub fn extra() {}\r\n');
    assert.equal(fs.readFileSync(workspace.mainFile('a_sum'), 'utf8'), 'mod helper;\r\nfn main() {}\r\n', 'the solution as it is, byte for byte');
    const restored = JSON.parse(fs.readFileSync(path.join(directory, 'task.json'), 'utf8'));
    assert.deepEqual(['files' in restored, restored.externalInteractor], [false, 'python3 tool.py {solution}']);
    assert.equal(fs.readFileSync(path.join(directory, 'tests', '1.ans'), 'utf8'), '2\n');

    // archived now, it has its directory, and the flat files of the old archive of the folder are gone: its
    // modules, its parts and the ones its description listed, a_sum_Cargo.toml among them
    fs.rmSync(workspace.archive, { recursive: true, force: true });
    restored.date = '2026-01-02';
    tasks.save(workspace, 'a_sum', restored);
    const place = tasks.archiveFolder(workspace, restored);
    fs.mkdirSync(path.dirname(place), { recursive: true });
    fs.cpSync(folder, place, { recursive: true });
    tasks.archive(workspace, 'a_sum', 'solution');
    assert.deepEqual(files(place), ['a_sum/data.bin', 'a_sum/src/bin/a_sum_stress.rs', 'a_sum/src/extra.rs', 'a_sum/src/helper.rs', 'a_sum/tool.py',
        'a_sum.json', 'a_sum.rs', 'a_sum_sub/evil', 'a_sum_unlisted.txt', 'evil']);
    // and from there it is restored by its directory: a file next to it that is called as a part is not looked at
    fs.writeFileSync(path.join(place, 'a_sum_checker.rs'), 'not of the task\n');
    tasks.restore(workspace, path.join(place, 'a_sum.rs'));
    assert.deepEqual(files(directory), ['Cargo.toml', 'build.rs', 'data.bin', 'src/bin/a_sum_stress.rs', 'src/extra.rs', 'src/helper.rs',
        'src/main.rs', 'task.json', 'tests/1.ans', 'tests/1.in', 'tool.py']);

    // where the tester is a library, a part is a module the solution may not name: it was listed as a file of src
    const old = project('rust');
    fs.rmSync(path.join(old.root, 'tester', 'src', 'main.rs'));
    const older = flatFolder({
        'a_sum.rs': 'fn main() {}\n',
        'a_sum.json': JSON.stringify({ name: 'A. Sum', tests: [], files: ['src/stress.rs'] }),
        'a_sum_stress.rs': 'pub fn stress() {}\n',
    });
    tasks.restore(old, path.join(older, 'a_sum.rs'));
    assert.deepEqual(files(path.join(old.taskDirectory('a_sum'), 'src')), ['main.rs', 'stress.rs']);

    // C++ and Python: the parts by their names, the rest by the list; src/<name> is a place of a Rust task only
    const python = project('python');
    const flat = flatFolder({
        'a_sum.py': 'print(1)\n',
        'a_sum.json': JSON.stringify({ name: 'A. Sum', tests: [], files: ['notes.txt', 'helper.py', 'src/helper.h'] }),
        'a_sum_checker.py': '# checker\n',
        'a_sum_notes.txt': 'notes\n',
        'a_sum_helper.py': 'def help():\r\n    pass\r\n',
        'a_sum_helper.h': '// h\n',
        'plain.py': 'print(2)\n',
    });
    assert.throws(() => tasks.restore(python, path.join(flat, 'a_sum_checker.py')), /it is the checker of the task a_sum: restore a_sum.py/);
    assert.deepEqual(tasks.restore(python, path.join(flat, 'a_sum.py')), { task: 'a_sum', described: true, notices: [] });
    assert.deepEqual(files(python.taskDirectory('a_sum')), ['checker.py', 'helper.py', 'main.py', 'notes.txt', 'task.json']);
    assert.equal(fs.readFileSync(path.join(python.taskDirectory('a_sum'), 'helper.py'), 'utf8'), 'def help():\r\n    pass\r\n');
    // one with no description is a task of the contest and the date of its folder, with no tests
    assert.deepEqual(tasks.restore(python, path.join(flat, 'plain.py')), { task: 'plain', described: false, notices: [] });
    const plain = JSON.parse(fs.readFileSync(path.join(python.taskDirectory('plain'), 'task.json'), 'utf8'));
    assert.deepEqual([plain.group, plain.date, plain.tests], ['Round', '2026-01-02', []]);
});

/** The names of the files under a directory, whatever folder each is in. */
function names(directory: string): string[] {
    return fs.existsSync(directory) ? files(directory).map(file => path.basename(file)) : [];
}

test('archive: tasks of one folder, the names that are taken, and a directory that cannot be deleted', () => {
    const python = project('python');
    assert.equal(tasks.create(python, TASK).task, 'a_sum');
    const task = python.taskDirectory('a_sum');
    tasks.createPart(python, 'a_sum', 'checker');
    fs.writeFileSync(path.join(task, 'helper.py'), '# helper\n');
    assert.deepEqual(tasks.archive(python, 'a_sum', 'solution'), []);
    const folder = tasks.archiveFolder(python, { group: TASK.group });
    const shown = path.relative(python.root, folder).split(path.sep).join('/');
    const mine = ['a_sum/checker.py', 'a_sum/helper.py', 'a_sum.json', 'a_sum.py'];
    assert.deepEqual(files(folder), mine);
    // tasks whose names are those of a file and of a part of another are tasks of the folder as any other
    for (const [title, name] of [['A Sum Helper', 'a_sum_helper'], ['A Sum Checker', 'a_sum_checker']]) {
        assert.equal(tasks.create(python, { ...TASK, name: title, url: `https://codeforces.com/contest/1/problem/${name}` }).task, name);
        assert.deepEqual(tasks.archive(python, name, 'solution'), []);
    }
    const all = [...mine, 'a_sum_checker.json', 'a_sum_checker.py', 'a_sum_helper.json', 'a_sum_helper.py'];
    assert.deepEqual(files(folder), all);
    // and a task that is archived again over its own archive leaves them alone, the one called as a part too
    tasks.restore(python, path.join(folder, 'a_sum.py'));
    assert.deepEqual(files(task), ['checker.py', 'helper.py', 'main.py', 'task.json', 'tests/1.ans', 'tests/1.in']);
    fs.rmSync(path.join(task, 'helper.py'));
    assert.deepEqual(tasks.archive(python, 'a_sum', 'solution'), []);
    assert.deepEqual(files(folder), all.filter(file => file !== 'a_sum/helper.py'));
    assert.deepEqual(tasks.restore(python, path.join(folder, 'a_sum_checker.py')), { task: 'a_sum_checker', described: true, notices: [] });
    tasks.archive(python, 'a_sum_checker', 'delete');
    // nor is it taken for the checker of a task that has no directory in the folder, as one with no other file has none
    fs.rmSync(path.join(folder, 'a_sum'), { recursive: true });
    tasks.restore(python, path.join(folder, 'a_sum.py'));
    assert.deepEqual(files(task), ['main.py', 'task.json', 'tests/1.ans', 'tests/1.in']);
    tasks.archive(python, 'a_sum', 'delete');

    // what is still refused: a task whose solution would be written over a file that an archive made before
    // tasks had directories there kept for another task, P_x.<ext> of the task P
    fs.writeFileSync(path.join(folder, 'p.json'), '{}\n');
    fs.writeFileSync(path.join(folder, 'p.py'), 'print(1)\n');
    fs.writeFileSync(path.join(folder, 'p_x.py'), '# the x of p\n');
    assert.equal(tasks.create(python, { ...TASK, name: 'P X', url: '' }).task, 'p_x');
    const before = files(folder);
    for (const mode of ['solution', 'solutionAndTests'] as tasks.ArchiveMode[]) {
        assert.throws(() => tasks.archive(python, 'p_x', mode), new Error(`the archive ${shown} has p_x.py as a file of the task p: rename this task`));
    }
    assert.ok(python.hasTask('p_x'));
    assert.deepEqual(files(folder), before, 'nothing was written');
    assert.equal(fs.readFileSync(path.join(folder, 'p_x.py'), 'utf8'), '# the x of p\n');
    // once it has a description of its own there, it is this task
    fs.writeFileSync(path.join(folder, 'p_x.json'), '{}\n');
    assert.deepEqual(tasks.archive(python, 'p_x', 'solution'), []);
    assert.notEqual(fs.readFileSync(path.join(folder, 'p_x.py'), 'utf8'), '# the x of p\n');

    // Rust: a task is a package of the workspace, and has the name of no other package a build of it knows
    const rust = project('rust');
    const root = rust.root;
    const manifest = path.join(root, 'Cargo.toml');
    assert.deepEqual([...tasks.workspacePackages(rust, fs.readFileSync(manifest, 'utf8').split('\n'))].sort(),
        ['algo_lib', 'main', 'rand', 'rust_competitive_helper_util', 'tester']);
    // however the members are written down, and whatever tables the dependencies are in
    fs.appendFileSync(path.join(root, 'templates', 'Cargo.toml'),
        '\n[dev-dependencies]\n"quoted-one" = "1"\n# commented = "1"\n\n[target.\'cfg(unix)\'.dependencies] # [features]\nlibc = "0.2" # mine = "1"\n\n' +
        '[dependencies.serde]\nversion = "1"\n');
    assert.deepEqual([...tasks.workspacePackages(rust, ['[workspace]', 'members = ["tools/one", "tasks/a", # "not/this"', '  "two/" ,', ']', '"three"'])].sort(),
        ['algo_lib', 'libc', 'one', 'quoted-one', 'rand', 'rust_competitive_helper_util', 'serde', 'two']);
    for (const [title, name] of [['Main', 'main_2'], ['Tester', 'tester_2'], ['Algo Lib', 'algo_lib_2'], ['Rand', 'rand_2'], ['Serde', 'serde_2'], ['Mine', 'mine']]) {
        const made = tasks.create(rust, { ...TASK, name: title, url: `https://codeforces.com/contest/1/problem/${name}` });
        assert.deepEqual([made.task, made.existed], [name, false]);
        tasks.archive(rust, name, 'delete');
    }
    assert.deepEqual(fs.readdirSync(rust.tasks), []);
    const taken = flatFolder({ 'main.rs': 'fn main() {}\n', 'rand.rs': 'fn main() {}\n', 'mine.rs': 'fn main() {}\n' });
    for (const name of ['main', 'rand']) {
        assert.throws(() => tasks.restore(rust, path.join(taken, name + '.rs')),
            new Error(`a task cannot be called ${name} in this project: it is the name of a package of the workspace`));
    }
    assert.deepEqual(fs.readdirSync(rust.tasks), []);
    assert.equal(tasks.restore(rust, path.join(taken, 'mine.rs')).task, 'mine');
    tasks.archive(rust, 'mine', 'delete');

    // the line of the member is found as a new task looks for it, whatever else is on it
    assert.equal(tasks.create(rust, TASK).task, 'a_sum');
    const directory = rust.taskDirectory('a_sum');
    fs.writeFileSync(path.join(directory, 'notes.txt'), 'notes\n');
    const listed = fs.readFileSync(manifest, 'utf8');
    assert.ok(listed.includes('    "tasks/a_sum",\n'), listed);
    fs.writeFileSync(manifest, listed.replace('    "tasks/a_sum",\n', '  "tasks/a_sum" , # mine\n'));
    const member = fs.readFileSync(manifest, 'utf8');
    const place = tasks.archiveFolder(rust, { group: TASK.group });
    if (MODES) {
        // a task that was to be deleted and cannot be: it is a member of the workspace as it was
        const locked = [directory, path.join(directory, 'src'), path.join(directory, 'tests')];
        locked.forEach(one => fs.chmodSync(one, 0o555));
        try {
            assert.throws(() => tasks.archive(rust, 'a_sum', 'delete'), /EACCES|EPERM/);
        } finally {
            locked.forEach(one => fs.chmodSync(one, 0o755));
        }
        assert.equal(fs.readFileSync(manifest, 'utf8'), member, 'the manifest as it was, to the letter');
        assert.deepEqual(files(directory), ['Cargo.toml', 'build.rs', 'notes.txt', 'src/main.rs', 'task.json', 'tests/1.ans', 'tests/1.in']);
        assert.ok(rust.hasTask('a_sum') && !fs.existsSync(rust.archive));
        // a directory that cannot be deleted: the task is archived and out of the workspace, and that is said
        fs.chmodSync(rust.tasks, 0o555);
        let problems: string[];
        try {
            problems = tasks.archive(rust, 'a_sum', 'solution');
        } finally {
            fs.chmodSync(rust.tasks, 0o755);
        }
        assert.equal(problems.length, 1);
        assert.match(problems[0], /^the task was archived, but its directory could not be deleted: .*(EACCES|EPERM).*; delete tasks\/a_sum yourself$/);
        assert.ok(fs.existsSync(directory), 'the directory is still there');
        assert.ok(!fs.readFileSync(manifest, 'utf8').includes('a_sum'));
    } else {
        assert.deepEqual(tasks.archive(rust, 'a_sum', 'solution'), []);
        assert.ok(!fs.readFileSync(manifest, 'utf8').includes('a_sum'));
    }
    assert.deepEqual(files(place), ['a_sum/notes.txt', 'a_sum.json', 'a_sum.rs']);
    // what is left of such a directory, with no description and no solution in it, is no task that is there already
    fs.rmSync(directory, { recursive: true, force: true });
    fs.mkdirSync(path.join(directory, 'tests'), { recursive: true });
    fs.writeFileSync(path.join(directory, 'tests', '1.out'), 'left\n');
    const left = new Error('there is a directory tasks/a_sum left of a task that was archived: delete it');
    assert.throws(() => tasks.create(rust, TASK), left);
    assert.throws(() => tasks.restore(rust, path.join(place, 'a_sum.rs')), left);
    assert.ok(!fs.readFileSync(manifest, 'utf8').includes('a_sum'));
    assert.deepEqual(files(directory), ['tests/1.out'], 'it is left as it is');
    fs.rmSync(directory, { recursive: true });
    assert.equal(tasks.restore(rust, path.join(place, 'a_sum.rs')).task, 'a_sum');
    assert.ok(fs.readFileSync(manifest, 'utf8').includes('    "tasks/a_sum",\n'));
    assert.deepEqual(files(directory), ['Cargo.toml', 'build.rs', 'notes.txt', 'src/main.rs', 'task.json', 'tests/1.ans', 'tests/1.in']);

    // a project whose tester is a library gives every task a tester.rs: it is archived once it was written
    const old = project('rust');
    fs.rmSync(path.join(old.root, 'tester', 'src', 'main.rs'));
    fs.writeFileSync(path.join(old.root, 'templates', 'tester.rs'), '// the tester of $TASK, with $TIME_LIMIT ms\n');
    assert.equal(tasks.create(old, TASK).task, 'a_sum');
    const tester = path.join(old.taskDirectory('a_sum'), 'src', 'tester.rs');
    assert.equal(fs.readFileSync(tester, 'utf8'), '// the tester of a_sum, with 1000 ms\n');
    fs.writeFileSync(tester, '// the tester of a_sum, with 1000 ms\r\n\r\n');
    tasks.archive(old, 'a_sum', 'solution');
    const kept = tasks.archiveFolder(old, { group: TASK.group });
    assert.deepEqual(files(kept), ['a_sum.json', 'a_sum.rs']);
    tasks.restore(old, path.join(kept, 'a_sum.rs'));
    assert.equal(fs.readFileSync(tester, 'utf8'), '// the tester of a_sum, with 1000 ms\n');
    fs.appendFileSync(tester, '// mine\n');
    tasks.archive(old, 'a_sum', 'solution');
    assert.deepEqual(files(kept), ['a_sum/src/tester.rs', 'a_sum.json', 'a_sum.rs']);
    tasks.restore(old, path.join(kept, 'a_sum.rs'));
    assert.equal(fs.readFileSync(tester, 'utf8'), '// the tester of a_sum, with 1000 ms\n// mine\n');
});

test('archive with tests: every name is looked at before, and a failure puts the task back', () => {
    const already = new Error('it cannot be archived with tests: there is a test called a_sum already. Archive it without them');
    const workspace = project('rust');
    const root = workspace.root;
    workspace.settings.enableUnitTests = true;
    workspace.settings.testDirectory = 'algo_lib/tests';
    assert.ok(workspace.processTester);
    assert.equal(tasks.create(workspace, TASK).task, 'a_sum');
    const directory = workspace.taskDirectory('a_sum');
    tasks.createPart(workspace, 'a_sum', 'stress');
    tasks.createPart(workspace, 'a_sum', 'checker');
    fs.writeFileSync(path.join(directory, 'notes.txt'), 'notes\n');
    const manifestFile = path.join(root, 'Cargo.toml');
    // with the ends of lines of another machine: it is the file as it was that comes back
    fs.writeFileSync(manifestFile, fs.readFileSync(manifestFile, 'utf8').replace(/\n/g, '\r\n'));
    const manifest = fs.readFileSync(manifestFile, 'utf8');
    const library = path.join(root, 'algo_lib');
    const examples = path.join(library, 'examples');
    const before = { library: files(library), task: files(directory) };
    const asItWas = (what: string, more: string[] = []) => {
        assert.deepEqual(files(library), [...before.library, ...more].sort(), `${what}: what is kept as tests`);
        assert.deepEqual(files(directory), before.task, `${what}: the task`);
        assert.equal(fs.readFileSync(manifestFile, 'utf8'), manifest, `${what}: the members of the workspace`);
        assert.ok(workspace.hasTask('a_sum'), what);
    };
    assert.ok(!fs.existsSync(examples));

    // a part that is a program would be an example of that name: it is looked for with the rest, before anything is written
    fs.mkdirSync(examples);
    fs.writeFileSync(path.join(examples, 'a_sum_stress.rs'), '// mine\n');
    assert.throws(() => tasks.archive(workspace, 'a_sum', 'solutionAndTests'), already);
    asItWas('an example called as a part', ['examples/a_sum_stress.rs']);
    assert.ok(!fs.existsSync(workspace.archive), 'nothing was written');
    assert.equal(fs.readFileSync(path.join(examples, 'a_sum_stress.rs'), 'utf8'), '// mine\n');
    fs.rmSync(examples, { recursive: true });
    for (const taken of [path.join(examples, 'a_sum.rs'), path.join(library, 'tests', 'a_sum')]) {
        fs.mkdirSync(path.dirname(taken), { recursive: true });
        fs.writeFileSync(taken, '// mine\n');
        assert.throws(() => tasks.archive(workspace, 'a_sum', 'solutionAndTests'), already);
        fs.rmSync(taken);
    }
    fs.rmSync(examples, { recursive: true });
    assert.ok(!fs.existsSync(workspace.archive), 'nothing was written');

    // the workspace cannot forget the task, once all of the test is written: the test goes again, the
    // directory that was made for it too, and the archive may stay
    fs.renameSync(manifestFile, manifestFile + '.away');
    try {
        assert.throws(() => tasks.archive(workspace, 'a_sum', 'solutionAndTests'), /ENOENT.*Cargo\.toml/);
    } finally {
        fs.renameSync(manifestFile + '.away', manifestFile);
    }
    asItWas('a manifest that cannot be read');
    assert.ok(!fs.existsSync(examples), 'the directory that was made for the examples is gone');
    assert.ok(names(workspace.archive).includes('a_sum.rs'), 'the archive was written by then');
    // examples of others are left alone, and so is their directory
    fs.mkdirSync(examples);
    fs.writeFileSync(path.join(examples, 'other.rs'), 'fn main() {}\n');
    if (MODES) {
        // the manifest cannot be written
        fs.chmodSync(manifestFile, 0o444);
        try {
            assert.throws(() => tasks.archive(workspace, 'a_sum', 'solutionAndTests'), /EACCES/);
        } finally {
            fs.chmodSync(manifestFile, 0o644);
        }
        asItWas('a manifest that cannot be written', ['examples/other.rs']);
        // a test that cannot be copied, half way through what is kept as a test
        fs.chmodSync(path.join(directory, 'tests', '1.ans'), 0o000);
        try {
            assert.throws(() => tasks.archive(workspace, 'a_sum', 'solutionAndTests'), /EACCES/);
        } finally {
            fs.chmodSync(path.join(directory, 'tests', '1.ans'), 0o644);
        }
        asItWas('a test that cannot be read', ['examples/other.rs']);
    }
    // and the task can be archived again
    assert.deepEqual(tasks.archive(workspace, 'a_sum', 'solutionAndTests'), []);
    assert.deepEqual(files(examples), ['a_sum.rs', 'a_sum_checker.rs', 'a_sum_stress.rs', 'other.rs']);
    assert.deepEqual(files(path.join(library, 'tests', 'a_sum')), ['notes.txt', 'task.json', 'tests/1.ans', 'tests/1.in']);
    assert.ok(!fs.existsSync(directory) && !fs.readFileSync(manifestFile, 'utf8').includes('a_sum'));

    // where the tester is a library: the tests of the task are moved, after the workspace has forgotten it
    const old = project('rust');
    fs.rmSync(path.join(old.root, 'tester', 'src', 'main.rs'));
    fs.writeFileSync(path.join(old.root, 'templates', 'library_test.rs'), '// $TASK in $TIME_LIMIT\n$MAIN\n');
    old.settings.enableUnitTests = true;
    old.settings.testDirectory = 'kept/tests';
    assert.equal(tasks.create(old, TASK).task, 'a_sum');
    const listed = fs.readFileSync(path.join(old.root, 'Cargo.toml'), 'utf8');
    const task = files(old.taskDirectory('a_sum')).filter(file => !file.startsWith('tests/'));
    // tests that cannot be moved: there are none
    fs.rmSync(path.join(old.taskDirectory('a_sum'), 'tests'), { recursive: true });
    assert.throws(() => tasks.archive(old, 'a_sum', 'solutionAndTests'), /ENOENT/);
    assert.ok(!fs.existsSync(path.join(old.root, 'kept')), 'the test that was written is gone, with the directories made for it');
    assert.equal(fs.readFileSync(path.join(old.root, 'Cargo.toml'), 'utf8'), listed, 'the task is a member again');
    assert.deepEqual(files(old.taskDirectory('a_sum')), task);
    tasks.addTest(old, 'a_sum');
    assert.deepEqual(tasks.archive(old, 'a_sum', 'solutionAndTests'), []);
    assert.deepEqual(files(path.join(old.root, 'kept')), ['tests/a_sum/1.ans', 'tests/a_sum/1.in', 'tests/a_sum.rs']);
    assert.ok(!fs.existsSync(old.taskDirectory('a_sum')) && !fs.readFileSync(path.join(old.root, 'Cargo.toml'), 'utf8').includes('a_sum'));

    // C++ and Python: the task is kept as it is, and what was copied of it goes again
    const python = project('python');
    python.settings.enableUnitTests = true;
    python.settings.testDirectory = 'kept';
    tasks.create(python, TASK);
    if (MODES) {
        const answer = path.join(python.taskDirectory('a_sum'), 'tests', '1.ans');
        fs.chmodSync(answer, 0o000);
        try {
            assert.throws(() => tasks.archive(python, 'a_sum', 'solutionAndTests'), /EACCES/);
        } finally {
            fs.chmodSync(answer, 0o644);
        }
        assert.ok(!fs.existsSync(path.join(python.root, 'kept')) && python.hasTask('a_sum'));
    }
    assert.deepEqual(tasks.archive(python, 'a_sum', 'solutionAndTests'), []);
    assert.deepEqual(files(path.join(python.root, 'kept')), ['a_sum/main.py', 'a_sum/task.json', 'a_sum/tests/1.ans', 'a_sum/tests/1.in']);
});

test('names: a member with no directory, the name of a part, and what a restored task is said to bring', () => {
    const workspace = project('rust');
    const root = workspace.root;
    const manifestFile = path.join(root, 'Cargo.toml');
    const manifest = fs.readFileSync(manifestFile, 'utf8');
    // a task the workspace lists and that is not there is not a task that is there already
    assert.ok(manifest.includes('members = [\n'));
    fs.writeFileSync(manifestFile, manifest.replace('members = [\n', 'members = [\n  "tasks/a_sum", # gone\n'));
    assert.throws(() => tasks.create(workspace, TASK), new Error('Cargo.toml lists the task tasks/a_sum, which has no directory: remove that line'));
    assert.ok(!fs.existsSync(workspace.taskDirectory('a_sum')));
    assert.ok(fs.readFileSync(manifestFile, 'utf8').includes('  "tasks/a_sum", # gone\n'));
    fs.writeFileSync(manifestFile, manifest);
    assert.deepEqual([tasks.create(workspace, TASK).existed, tasks.create(workspace, TASK).existed], [false, true]);
    // the same address, however it is written, is the same task
    const first = tasks.create(workspace, { ...TASK, name: 'B', url: 'https://example.com' });
    assert.deepEqual([first.task, first.existed], ['b', false]);
    assert.equal(JSON.parse(fs.readFileSync(path.join(workspace.taskDirectory('b'), 'task.json'), 'utf8')).url, 'https://example.com/');
    const again = tasks.create(workspace, { ...TASK, name: 'B', url: 'HTTPS://EXAMPLE.com/' });
    assert.deepEqual([again.task, again.existed], ['b', true]);
    assert.equal(tasks.create(workspace, { ...TASK, name: 'B', url: 'https://example.com/other' }).task, 'b_2');

    // restore: a file named as a part of a task would be, where parts are programs
    const folder = path.join(temporary(), '2026.01.02 - Round');
    fs.mkdirSync(folder);
    fs.writeFileSync(path.join(folder, 'b_checker.rs'), 'fn main() {}\n');
    fs.writeFileSync(path.join(folder, 'c_extra_tests.rs'), 'fn main() {}\n');
    fs.writeFileSync(path.join(folder, 'plain.rs'), 'fn main() {}\n');
    assert.throws(() => tasks.restore(workspace, path.join(folder, 'b_checker.rs')),
        new Error('a task cannot be called b_checker in this project: it is the name of the checker of a task b; rename the file'));
    // of two parts that fit, the first of them by name
    fs.writeFileSync(path.join(root, 'templates', 'parts', 'tests.rs'), 'fn main() {}\n');
    assert.ok(tasks.parts(workspace).indexOf('extra_tests') < tasks.parts(workspace).indexOf('tests'));
    assert.throws(() => tasks.restore(workspace, path.join(folder, 'c_extra_tests.rs')),
        new Error('a task cannot be called c_extra_tests in this project: it is the name of the extra_tests of a task c; rename the file'));
    assert.deepEqual(fs.readdirSync(workspace.tasks).sort(), ['a_sum', 'b', 'b_2']);
    assert.equal(fs.readFileSync(manifestFile, 'utf8').includes('checker'), false);
    // the description of a restored task: its interactor and its arguments for cargo came with the archive
    fs.writeFileSync(path.join(folder, 'plain.json'), JSON.stringify({ name: 'Plain', cargoArguments: '  --features "a b" ', tests: [] }));
    assert.deepEqual(tasks.restore(workspace, path.join(folder, 'plain.rs')),
        { task: 'plain', described: true, notices: ['the task has arguments for cargo of its own: --features "a b"'] });
    tasks.archive(workspace, 'plain', 'delete');
    fs.writeFileSync(path.join(folder, 'plain.json'), JSON.stringify({ name: 'Plain', cargoArguments: '--offline', externalInteractor: ' judge {input} ', tests: [] }));
    assert.deepEqual(tasks.restore(workspace, path.join(folder, 'plain.rs')).notices,
        ['the task runs a program of its own as its interactor: judge {input}', 'the task has arguments for cargo of its own: --offline']);
    tasks.archive(workspace, 'plain', 'delete');
    fs.writeFileSync(path.join(folder, 'plain.json'), JSON.stringify({ name: 'Plain', cargoArguments: ' \t', externalInteractor: '', tests: [] }));
    assert.deepEqual(tasks.restore(workspace, path.join(folder, 'plain.rs')).notices, []);
    // where the tester is a library a part is a module, and such a name is a name as any other
    const old = project('rust');
    fs.rmSync(path.join(old.root, 'tester', 'src', 'main.rs'));
    assert.equal(tasks.restore(old, path.join(folder, 'b_checker.rs')).task, 'b_checker');

    // the submitter of the project is a command line; the address, the language and the file follow it
    const address = 'https://codeforces.com/contest/1/problem/A';
    assert.deepEqual(submitterCommand(workspace, address, 'target/chelper/1/main.rs'), ['submitter', address, 'rust', 'target/chelper/1/main.rs']);
    workspace.settings.submitterCommand = 'wsl "my tools/submitter" --fast';
    assert.deepEqual(submitterCommand(workspace, address, 'a b.rs'), ['wsl', 'my tools/submitter', '--fast', address, 'rust', 'a b.rs']);
    workspace.settings.submitterCommand = '/opt/submitter';
    assert.deepEqual(submitterCommand(workspace, address, 'main.rs'), ['/opt/submitter', address, 'rust', 'main.rs']);
    workspace.settings.submitterCommand = '  ';
    assert.deepEqual(submitterCommand(workspace, address, 'main.rs'), ['submitter', address, 'rust', 'main.rs']);
    // a login ahead of a contest is the submitter's as well; the judge of the task that is open comes first
    const codechef = JUDGES.find(judge => judge.name === 'codechef')!;
    assert.deepEqual(loginCommand(workspace, codechef), ['submitter', 'login', 'codechef']);
    workspace.settings.submitterCommand = 'wsl --exec submitter';
    assert.deepEqual(loginCommand(workspace, codechef), ['wsl', '--exec', 'submitter', 'login', 'codechef']);
    workspace.settings.submitterCommand = '  ';
    assert.equal(new Set(JUDGES.map(judge => judge.name)).size, JUDGES.length);
    assert.deepEqual(judgesFor(''), JUDGES);
    assert.deepEqual(judgesFor('https://example.com/problem/1'), JUDGES);
    assert.equal(judgesFor('https://www.codechef.com/problems/FLOW001')[0], codechef);
    assert.equal(judgesFor('https://www.codechef.com/problems/FLOW001').length, JUDGES.length);
    // the three of Yandex are three logins: each is the judge of its own addresses
    assert.equal(judgeOf('https://contest.yandex.com/contest/1/problems/A')?.name, 'yandex');
    assert.equal(judgeOf('https://new.contest.yandex.ru/contests/1/problem?id=2')?.name, 'newyandex');
    assert.equal(judgeOf('https://coderun.yandex.ru/problem/x')?.name, 'coderun');
    assert.equal(judgeOf('not an address'), undefined);
    // the plugin has the same judges: its list is read here, so that neither goes its own way
    const plugin = [...fs.readFileSync(path.join(__dirname, '..', '..', '..', 'src', 'main', 'kotlin', 'net', 'egork', 'chelper', 'submit', 'Web.kt'), 'utf8')
        .matchAll(/Judge\("([^"]*)", "([^"]*)", "([^"]*)", "[^"]*"(?:, "([^"]*)")?\)/g)]
        .map(found => ({ title: found[1], name: found[2], site: found[3], ...(found[4] === undefined ? {} : { host: found[4] }) }));
    assert.deepEqual(plugin, JUDGES);
    // and every name is one `submitter login` takes, as its README lists them
    const taken = ['ac', 'atcoder', 'cf', 'codeforces', 'cc', 'codechef', 'ucup', 'uoj', 'yandex', 'ya', 'toph', 'kattis', 'eolymp', 'eol',
        'luogu', 'lg', 'coderun', 'cr', 'kep', 'kepuz', 'repovive', 'rv', 'doj', 'samcoding', 'sam', 'newyandex', 'ncy', 'yosupo', 'yj'];
    for (const judge of JUDGES) {
        assert.ok(taken.includes(judge.name), judge.name);
    }
    // every site a submission goes to can be logged in to
    for (const site of SUBMITTER_SITES) {
        assert.ok(JUDGES.some(judge => judge.site === site), site);
    }

    // an & of an address would end the command for the shell `wsl` runs its command line through: with
    // --exec it runs no shell, and without it the address is refused, with what to do said
    const query = 'https://codeforces.com/problemset/problem?a=1&b=2';
    const refusals = (command: string) => {
        workspace.settings.submitterCommand = command;
        return [submitterRefusal(workspace, query) !== null, submitterRefusal(workspace, address) !== null];
    };
    assert.deepEqual(refusals('wsl submitter'), [true, false]);
    assert.deepEqual(refusals('WSL.exe -d Ubuntu submitter'), [true, false]);
    assert.deepEqual(refusals('"C:\\Windows\\System32\\wsl.exe" submitter'), [true, false]);
    assert.deepEqual(refusals('/mnt/c/Windows/System32/wsl.exe submitter'), [true, false]);
    assert.deepEqual(refusals('wsl --exec submitter'), [false, false]);
    assert.deepEqual(refusals('wsl -d Ubuntu -e submitter'), [false, false]);
    assert.deepEqual(refusals('wsl -d Ubuntu --exec submitter'), [false, false]);
    assert.deepEqual(refusals('wsl --cd /tmp -e submitter'), [false, false]);
    assert.deepEqual(refusals('wsl --system -u root --shell-type login --exec submitter'), [false, false]);
    // an -e after the options of wsl is an option of the command, which a shell runs
    assert.deepEqual(refusals('wsl -- sh -e wrapper'), [true, false]);
    assert.deepEqual(refusals('wsl sh -e wrapper'), [true, false]);
    assert.deepEqual(refusals('wsl -d Ubuntu submitter --exec'), [true, false]);
    // and one that is the value of an option is no option
    assert.deepEqual(refusals('wsl -d -e submitter'), [true, false]);
    assert.deepEqual(refusals('submitter'), [false, false]);
    assert.deepEqual(refusals('/opt/wsl-tools/submitter'), [false, false]);
    // the other ways to a shell
    assert.deepEqual(refusals('ssh box submitter'), [true, false]);
    assert.deepEqual(refusals('cmd /c submitter'), [true, false]);
    assert.deepEqual(refusals('bash -lc submitter'), [true, false]);
    assert.deepEqual(refusals('PowerShell.exe -File submit.ps1'), [true, false]);
    assert.deepEqual(refusals('tools/submitter.CMD'), [true, false]);
    assert.deepEqual(refusals(''), [false, false]);
    workspace.settings.submitterCommand = 'wsl submitter';
    assert.match(submitterRefusal(workspace, query)!, /wsl --exec submitter/);
    workspace.settings.submitterCommand = '';

    // a submission has a file of its own, under what the build of the project makes: no two have the same
    const place = submissionPlace(workspace, 1000);
    assert.equal(place, path.join(root, 'target', 'chelper', '1000', 'main.rs'));
    assert.ok(fs.statSync(path.dirname(place)).isDirectory() && !fs.existsSync(place), 'the directory is made, the file is not');
    assert.equal(submissionPlace(workspace, 1000), path.join(root, 'target', 'chelper', '1001', 'main.rs'));
    fs.mkdirSync(path.join(root, 'target', 'chelper', 'mine'));
    const day = 24 * 60 * 60 * 1000;
    assert.equal(submissionCopy(workspace, 'fn main() {}\n', 1000 + day), `target/chelper/${1000 + day}/main.rs`);
    assert.equal(fs.readFileSync(path.join(root, 'target', 'chelper', String(1000 + day), 'main.rs'), 'utf8'), 'fn main() {}\n');
    assert.deepEqual(fs.readdirSync(path.join(root, 'target', 'chelper')).sort(), ['1000', '1001', String(1000 + day), 'mine'].sort());
    // the ones of earlier days go, and what is no such directory stays
    assert.equal(submissionCopy(workspace, 'fn main() {}\n', 1002 + day), `target/chelper/${1002 + day}/main.rs`);
    assert.deepEqual(fs.readdirSync(path.join(root, 'target', 'chelper')).sort(), [String(1000 + day), String(1002 + day), 'mine'].sort());
    const python = project('python');
    assert.equal(submissionPlace(python, 5), path.join(python.root, 'build', 'chelper', '5', 'main.py'));
    // whether a file was written since a build was started: by its time, less what a file system that keeps whole seconds drops
    assert.deepEqual([writtenSince(5000.5, 5000), writtenSince(5000.25, 5000.25), writtenSince(4999.5, 5000), writtenSince(4000.5, 5999)],
        [true, true, false, false]);
    assert.deepEqual([writtenSince(4000, 5999), writtenSince(5000, 5999), writtenSince(4000, 6001), writtenSince(2000, 6001)], [true, true, false, false]);

    // where the problem of a task is: said in the description as it is now, and one that cannot be read is not written over
    const described = path.join(workspace.taskDirectory('a_sum'), 'task.json');
    const loaded = tasks.load(workspace, 'a_sum')!;
    fs.writeFileSync(described, JSON.stringify({ ...loaded, timeLimit: 7000 }));
    tasks.setUrl(workspace, 'a_sum', 'https://codeforces.com/contest/2/problem/B');
    assert.deepEqual([tasks.load(workspace, 'a_sum')!.url, tasks.load(workspace, 'a_sum')!.timeLimit], ['https://codeforces.com/contest/2/problem/B', 7000]);
    fs.writeFileSync(described, '{"name": ');
    assert.throws(() => tasks.setUrl(workspace, 'a_sum', 'https://codeforces.com/'), /task\.json of a_sum cannot be read/);
    assert.equal(fs.readFileSync(described, 'utf8'), '{"name": ');
    fs.writeFileSync(described, JSON.stringify(loaded));

    // the build of a task is switched in its description, and one that cannot be read is not written over
    const description = path.join(workspace.taskDirectory('a_sum'), 'task.json');
    assert.deepEqual([tasks.toggleRelease(workspace, 'a_sum'), JSON.parse(fs.readFileSync(description, 'utf8')).release], [true, true]);
    assert.equal(JSON.parse(fs.readFileSync(description, 'utf8')).name, 'A. Sum', 'the rest of it stays');
    assert.deepEqual([tasks.toggleRelease(workspace, 'a_sum'), JSON.parse(fs.readFileSync(description, 'utf8')).release], [false, false]);
    for (const broken of ['{"name": "A. Sum", ', '[1, 2]', '']) {
        fs.writeFileSync(description, broken);
        assert.throws(() => tasks.toggleRelease(workspace, 'a_sum'),
            new Error('task.json of a_sum cannot be read: it is not valid JSON. Fix or delete it first'));
        assert.equal(fs.readFileSync(description, 'utf8'), broken);
    }
    fs.rmSync(description);
    assert.equal(tasks.toggleRelease(workspace, 'a_sum'), true);
    assert.deepEqual(JSON.parse(fs.readFileSync(description, 'utf8')), { release: true });
});

test('a part is untouched while its lines are those of its template', () => {
    const workspace = project('python');
    tasks.create(workspace, TASK);
    const file = tasks.createPart(workspace, 'a_sum', 'stress');
    const template = fs.readFileSync(file, 'utf8');
    assert.ok(tasks.isUntouched(workspace, 'a_sum', 'stress'));
    // the ends of the lines and the end of the file are an editor's, and a checkout's
    fs.writeFileSync(file, template.replace(/\r/g, '').split('\n').map(line => line + ' \t\r').join('\n') + '\n  \n\n');
    assert.ok(tasks.isUntouched(workspace, 'a_sum', 'stress'));
    fs.writeFileSync(file, template.replace(/\s+$/, ''));
    assert.ok(tasks.isUntouched(workspace, 'a_sum', 'stress'));
    // what is in a line is its writer's: the indentation, and the spaces inside
    fs.writeFileSync(file, ' ' + template);
    assert.ok(!tasks.isUntouched(workspace, 'a_sum', 'stress'));
    const spaced = template.replace(/(\S) (\S)/, '$1  $2');
    assert.notEqual(spaced, template);
    fs.writeFileSync(file, spaced);
    assert.ok(!tasks.isUntouched(workspace, 'a_sum', 'stress'));
    fs.writeFileSync(file, '\n' + template);
    assert.ok(!tasks.isUntouched(workspace, 'a_sum', 'stress'), 'a blank line that is not at the end is a line');
    fs.writeFileSync(file, template.replace(/\n/, '\n\n'));
    assert.ok(!tasks.isUntouched(workspace, 'a_sum', 'stress'));

    if (MODES) {
        // a description that cannot be saved: the interactor that was made for it goes again, one that was there stays
        const description = path.join(workspace.taskDirectory('a_sum'), 'task.json');
        const before = fs.readFileSync(description, 'utf8');
        const part = path.join(workspace.taskDirectory('a_sum'), 'interactor.py');
        fs.chmodSync(description, 0o444);
        try {
            assert.throws(() => tasks.setInteraction(workspace, 'a_sum', 'CUSTOM', ''), /EACCES|EPERM/);
            assert.ok(!fs.existsSync(part), 'the part that was made is gone again');
            fs.writeFileSync(part, '# mine\n');
            assert.throws(() => tasks.setInteraction(workspace, 'a_sum', 'CUSTOM', ''), /EACCES|EPERM/);
            assert.equal(fs.readFileSync(part, 'utf8'), '# mine\n');
        } finally {
            fs.chmodSync(description, 0o644);
        }
        assert.equal(fs.readFileSync(description, 'utf8'), before);
    }
});

test('a file a task is to read or write is a name and nothing more', () => {
    const streams = (input: unknown, output: unknown) => {
        const task = tasks.normalize({ ...TASK, input, output });
        return [task.input, task.output];
    };
    assert.deepEqual(streams({ type: 'file', fileName: 'in put.txt' }, { type: 'file', fileName: 'output.txt' }),
        [{ type: 'file', fileName: 'in put.txt', pattern: null }, { type: 'file', fileName: 'output.txt', pattern: null }]);
    for (const name of ['../input.txt', 'a/b.txt', 'a\\b.txt', 'C:input.txt', '..', '.', 'a..b', '', '  ', null, undefined]) {
        assert.deepEqual(streams({ type: 'file', fileName: name }, { type: 'file', fileName: name, pattern: 'kept' }),
            [{ type: 'stdin', fileName: null, pattern: null }, { type: 'stdout', fileName: null, pattern: 'kept' }], String(name));
    }
    // it is the file that is not opened: a stream of another kind is left as it is
    assert.deepEqual(streams({ type: 'regex', fileName: 'a/b', pattern: '.*\\.in' }, { type: 'stdout', fileName: '../x' }),
        [{ type: 'regex', fileName: 'a/b', pattern: '.*\\.in' }, { type: 'stdout', fileName: '../x', pattern: null }]);
    for (const name of ['a.txt', '.hidden', 'a b', 'ünï.txt']) {
        assert.ok(tasks.isBareFileName(name), name);
    }
});

// ---- the listener ----

function freePort(): Promise<number> {
    return new Promise((resolve, reject) => {
        const probe = net.createServer();
        probe.on('error', reject);
        probe.listen(0, '127.0.0.1', () => {
            const port = (probe.address() as net.AddressInfo).port;
            probe.close(() => resolve(port));
        });
    });
}

function send(port: number, method: string, origin: string | undefined, body: string, host?: string): Promise<number> {
    return new Promise((resolve, reject) => {
        const request = http.request({
            host: '127.0.0.1', port, method, path: '/', agent: false,
            headers: { Connection: 'close', ...(origin === undefined ? {} : { Origin: origin }), ...(host === undefined ? {} : { Host: host }) },
        }, response => {
            response.resume();
            response.on('end', () => resolve(response.statusCode ?? 0));
        });
        request.on('error', reject);
        request.end(method === 'GET' ? undefined : body);
    });
}

test('the listener takes a task that is posted, and none from a web page', async () => {
    for (const origin of [undefined, 'chrome-extension://abc', 'moz-extension://0a1b', 'safari-web-extension://x']) {
        assert.equal(answer('POST', origin), 200, String(origin));
    }
    for (const origin of ['', 'null', 'http://127.0.0.1:4243', 'https://evil.example', 'https://chrome-extension://x', 'file://']) {
        assert.equal(answer('POST', origin), 403, origin);
    }
    assert.deepEqual([answer('GET', undefined), answer('OPTIONS', 'https://evil.example'), answer('PUT', 'chrome-extension://x')], [405, 405, 405]);
    // the request is addressed to this machine by its loopback name, as the plugin has it
    for (const host of ['localhost', 'LocalHost:4243', '127.0.0.1', '127.0.0.1:4243', '[::1]', '[::1]:4243', ' localhost ']) {
        assert.ok(isLoopback(host), host);
        assert.equal(answer('POST', undefined, [host]), 200, host);
    }
    for (const host of ['evil.example', 'evil.example:4243', 'localhost.evil.example', '127.0.0.2', '::1', '[::2]:4243', '0.0.0.0', '', 'x[::1]']) {
        assert.ok(!isLoopback(host), host);
        assert.equal(answer('POST', 'chrome-extension://abc', [host]), 403, host);
    }
    assert.equal(answer('POST', undefined, ['localhost', 'evil.example']), 403, 'every Host it has');
    // as the plugin reads it: a bracket that is not closed is taken as closed
    assert.ok(isLoopback('[::1'));
    assert.equal(answer('GET', undefined, ['evil.example']), 405);
    const port = await freePort();
    const received: Record<string, unknown>[] = [];
    const listener = new Listener(task => received.push(task));
    const body = 'json\n' + JSON.stringify({ name: 'A' });
    try {
        assert.equal(await listener.start(port), true);
        assert.ok(listener.isListening);
        // as a program that is no browser posts it, and as the extensions of the browsers do
        assert.equal(await send(port, 'POST', undefined, body), 200);
        assert.equal(await send(port, 'POST', 'chrome-extension://cjnmckjndlpiamhfimnnjmnckgghkjbl', body), 200);
        assert.equal(await send(port, 'POST', 'moz-extension://5a3b0c1e-0000-4000-8000-000000000000', body), 200);
        assert.deepEqual(received, [{ name: 'A' }, { name: 'A' }, { name: 'A' }]);
        // a page, whatever it says of itself, and whatever is not a POST
        assert.equal(await send(port, 'POST', 'null', body), 403);
        assert.equal(await send(port, 'POST', 'https://evil.example', body), 403);
        assert.equal(await send(port, 'POST', 'http://localhost:' + port, body), 403);
        assert.equal(await send(port, 'GET', undefined, ''), 405);
        assert.equal(await send(port, 'GET', 'chrome-extension://cjnmckjndlpiamhfimnnjmnckgghkjbl', ''), 405);
        assert.equal(await send(port, 'PUT', undefined, body), 405);
        // a name of another site that resolves to this machine
        assert.equal(await send(port, 'POST', undefined, body, 'evil.example:' + port), 403);
        assert.equal(await send(port, 'POST', 'chrome-extension://cjnmckjndlpiamhfimnnjmnckgghkjbl', body, 'evil.example'), 403);
        assert.equal(received.length, 3, 'nothing came of those');
        assert.equal(await send(port, 'POST', undefined, body, 'localhost:' + port), 200);
        assert.equal(await send(port, 'POST', undefined, body, '[::1]:' + port), 200);
        received.length = 3;
        // what is no task makes none
        assert.equal(await send(port, 'POST', undefined, 'nothing'), 200);
        assert.equal(received.length, 3);
        // the port is taken: another listener stays off
        const other = new Listener(() => assert.fail('the other listener has no port'));
        assert.equal(await other.start(port), false);
        assert.ok(!other.isListening);
        assert.equal(await listener.start(port), true, 'one that is on stays on');
    } finally {
        listener.stop();
    }
    assert.ok(!listener.isListening);
    await assert.rejects(send(port, 'POST', undefined, body), 'nothing listens once it is stopped');
});

test('the listener: starts that overlap are one, and a stop while the port is being taken holds', async () => {
    const port = await freePort();
    const received: unknown[] = [];
    const listener = new Listener(task => received.push(task));
    try {
        const first = listener.start(port);
        const second = listener.start(port);
        assert.equal(first, second, 'the start that is under way is shared');
        // stopped before the port is taken: no server is left behind by the start
        listener.stop();
        assert.ok(!listener.isListening);
        assert.deepEqual(await Promise.all([first, second]), [false, false]);
        assert.ok(!listener.isListening);
        await assert.rejects(send(port, 'POST', undefined, '{"name": "A"}'), 'nothing listens');
        // stopped and started again at once: the new start is the one that holds
        const stopped = listener.start(port);
        listener.stop();
        const started = listener.start(port);
        assert.deepEqual(await Promise.all([stopped, started]), [false, true]);
        assert.ok(listener.isListening);
        assert.equal(await send(port, 'POST', undefined, '{"name": "A"}'), 200);
        assert.equal(received.length, 1);
        listener.stop();
        listener.stop();
        assert.ok(!listener.isListening);
        // and the port is free for the next one
        const other = new Listener(() => undefined);
        assert.equal(await other.start(port), true);
        other.stop();
    } finally {
        listener.stop();
    }
});

// ---- stopping a run ----

test('a run that was stopped is over when nothing of what it started is there', { skip: process.platform === 'win32' }, async () => {
    // (its children do not listen, and outlive it: they are gone when the group is ended for good)
    const child = cp.spawn('sh', ['-c', '(trap "" TERM; sleep 60) & echo ready; wait'], { detached: true, stdio: ['ignore', 'pipe', 'ignore'] });
    await new Promise<void>(resolve => child.stdout!.once('data', () => resolve()));
    await new Promise(resolve => setTimeout(resolve, 300));
    const exited = new Promise<void>(resolve => child.once('exit', () => resolve()));
    kill(child, 500);
    await exited;
    await gone(child);
    assert.throws(() => process.kill(-child.pid!, 0), 'nothing of its group is left');
});

test('a run that is stopped is asked to end, and killed if it does not', { skip: process.platform === 'win32' }, async () => {
    const mark = path.join(temporary(), 'asked');
    const start = (script: string) => {
        const child = cp.spawn('sh', ['-c', script, mark], { detached: true, stdio: ['ignore', 'pipe', 'ignore'] });
        const ready = new Promise<void>(resolve => child.stdout!.once('data', () => resolve()));
        const exited = new Promise<void>(resolve => child.once('exit', () => resolve()));
        const closed = new Promise<{ code: number | null; signal: NodeJS.Signals | null }>(resolve =>
            child.on('close', (code, signal) => resolve({ code, signal })));
        return { child, ready, exited, closed };
    };
    const groupIsGone = (pid: number) => {
        try {
            process.kill(-pid, 0);
            return false;
        } catch {
            return true;
        }
    };
    // one that cleans up when it is asked to end does, and is not killed: its own children it ends itself
    // (it says it is ready once its child is the program it runs: until then the child is a copy of the shell,
    // which takes the signal the way the shell does and goes on to run the program)
    const polite = start('trap \'echo asked > "$0"; kill $child; exit 7\' TERM; sleep 60 & child=$!; sleep 0.3; echo ready; wait');
    await polite.ready;
    let began = Date.now();
    kill(polite.child, 30000);
    assert.deepEqual(await polite.closed, { code: 7, signal: null });
    assert.ok(Date.now() - began < 10000, 'it did not wait for the grace period');
    assert.equal(fs.readFileSync(mark, 'utf8'), 'asked\n');
    // one that does not listen is killed after the grace period, with what it started
    const deaf = start('trap "" TERM; echo ready; while :; do sleep 1; done');
    await deaf.ready;
    began = Date.now();
    kill(deaf.child, 300);
    assert.deepEqual(await deaf.closed, { code: null, signal: 'SIGKILL' });
    assert.ok(Date.now() - began >= 250, 'it was given the grace period');
    for (let i = 0; i < 50 && !groupIsGone(deaf.child.pid!); i++) {
        await new Promise(resolve => setTimeout(resolve, 100));
    }
    assert.ok(groupIsGone(deaf.child.pid!), 'nothing of its group is left');
    // one that has ended, with all it started, is left alone
    kill(deaf.child);
    // one that has ended and left a program behind that has its output still: what is left of its group is ended
    const gone = start('sleep 60 & echo ready; exit 0');
    await gone.ready;
    await gone.exited;
    assert.ok(!groupIsGone(gone.child.pid!), 'a program of the group is still there');
    began = Date.now();
    kill(gone.child, 300);
    assert.deepEqual(await gone.closed, { code: 0, signal: null });
    assert.ok(Date.now() - began < 10000, 'the output was closed because the program that had it was ended');
    for (let i = 0; i < 50 && !groupIsGone(gone.child.pid!); i++) {
        await new Promise(resolve => setTimeout(resolve, 100));
    }
    assert.ok(groupIsGone(gone.child.pid!), 'nothing of its group is left');
});

test('a run that has ended with all it started is not signalled again', { skip: process.platform === 'win32' }, async () => {
    const sent: { to: number; signal: string | number | undefined }[] = [];
    const real = process.kill;
    process.kill = ((to: number, signal?: string | number) => {
        sent.push({ to, signal });
        return real.call(process, to, signal);
    }) as typeof process.kill;
    try {
        // it says it is ready once what it started is running: a program that is being started while its
        // group is signalled may be missed by the signal (macOS does that), is then still there when the
        // period is over, and is killed, as it should be
        const child = cp.spawn('sh', ['-c', 'sleep 60 & sleep 0.3; echo ready; wait'], { detached: true, stdio: ['ignore', 'pipe', 'ignore'] });
        await new Promise<void>(resolve => child.stdout!.once('data', () => resolve()));
        const exited = new Promise<void>(resolve => child.once('exit', () => resolve()));
        // what the shell started is ended with it, and is not gone at once on every system
        kill(child, 1500);
        await exited;
        // the grace period is long over: the number of the group may be another's by now
        await new Promise(resolve => setTimeout(resolve, 2500));
        assert.deepEqual(sent.filter(one => one.signal !== 0), [{ to: -child.pid!, signal: 'SIGTERM' }]);
        // and one that does not listen is still killed when the period is over
        const deaf = cp.spawn('sh', ['-c', 'trap "" TERM; echo ready; while :; do sleep 1; done'], { detached: true, stdio: ['ignore', 'pipe', 'ignore'] });
        await new Promise<void>(resolve => deaf.stdout!.once('data', () => resolve()));
        const killed = new Promise<NodeJS.Signals | null>(resolve => deaf.once('exit', (_, signal) => resolve(signal)));
        kill(deaf, 300);
        assert.equal(await killed, 'SIGKILL');
        assert.ok(sent.some(one => one.to === -deaf.pid! && one.signal === 'SIGKILL'));
    } finally {
        process.kill = real;
    }
});
