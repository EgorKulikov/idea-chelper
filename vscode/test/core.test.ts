import { test } from 'node:test';
import * as assert from 'node:assert/strict';
import * as cp from 'child_process';
import * as fs from 'fs';
import * as http from 'http';
import * as net from 'net';
import * as os from 'os';
import * as path from 'path';
import { Properties } from '../src/properties';
import { LANGUAGES, Settings, Workspace, language } from '../src/workspace';
import * as starter from '../src/starter';
import * as tasks from '../src/tasks';
import { debugConfiguration, kill, pythonCommand, runCommand, splitArguments, submissionCommand, testerEnvironment,
    testsCommand } from '../src/commands';
import { parseMessage, plain, storedTest } from '../src/teamcity';
import { Listener, answer, parseTask } from '../src/listener';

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
const PYTHON = available('python3');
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
        fs.appendFileSync(path.join(root, 'templates', 'main.' + known.extension), '// mine\n');
        fs.rmSync(path.join(root, 'templates', 'snippets.' + known.extension));
        assert.deepEqual(starter.create(STARTER, root, settings), ['the templates in templates']);
        assert.ok(fs.readFileSync(path.join(root, 'templates', 'main.' + known.extension), 'utf8').endsWith('// mine\n'));
    });
}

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
    // and the archive has the solution with its part under its own name, to restore the task from
    const archived = files(workspace.archive);
    assert.deepEqual(archived.map(file => path.basename(file)), ['a_sum.json', 'a_sum.rs', 'a_sum_stress.rs']);
    assert.throws(() => tasks.restore(workspace, path.join(workspace.archive, archived[2])), /it is the stress of the task a_sum: restore a_sum.rs/);
    assert.deepEqual(tasks.restore(workspace, path.join(workspace.archive, archived[1])), { task: 'a_sum', described: true });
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
    const again = files(workspace.archive);
    assert.deepEqual(again.map(file => path.basename(file)), ['a_sum.json', 'a_sum.rs', 'a_sum_checker.rs', 'a_sum_helper.rs', 'a_sum_stress.rs']);
    tasks.restore(workspace, path.join(workspace.archive, again[1]));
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
    const archived = files(workspace.archive);
    assert.deepEqual(archived.map(file => path.basename(file)), ['a_sum.json', 'a_sum.rs', 'a_sum_stress.rs']);
    // the stress set is restored only if the solution names it as its module
    tasks.restore(workspace, path.join(workspace.archive, archived[1]));
    assert.deepEqual(files(path.join(workspace.taskDirectory('a_sum'), 'src')), ['main.rs']);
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
    assert.deepEqual(testerEnvironment(workspace, 'a_sum', { stress: true, report: false }), { CHELPER_STRESS: '1' });

    // archived as it is with its tests, and restored from the archive
    workspace.settings.enableUnitTests = true;
    workspace.settings.testDirectory = 'library_tests';
    fs.writeFileSync(path.join(workspace.taskDirectory('a_sum'), 'tests', '1.out'), 'left by a run\n');
    tasks.archive(workspace, 'a_sum', 'solutionAndTests');
    assert.ok(!fs.existsSync(workspace.taskDirectory('a_sum')));
    const kept = files(path.join(workspace.root, 'library_tests', 'a_sum'));
    assert.ok(kept.includes('main.cpp') && kept.includes('stress.cpp') && kept.includes('tests/1.ans') && !kept.includes('tests/1.out'), kept.join());
    const archived = files(workspace.archive);
    assert.deepEqual(archived.map(name => path.basename(name)), ['a_sum.cpp', 'a_sum.json', 'a_sum_stress.cpp']);
    assert.match(archived[0], /^\d{4}\/\d{2}\/\d{4}\.\d{2}\.\d{2} - Codeforces - Probe Round\/a_sum\.cpp$/);
    assert.throws(() => tasks.restore(workspace, path.join(workspace.archive, archived[2])), /it is the stress of the task a_sum: restore a_sum.cpp/);
    assert.deepEqual(tasks.restore(workspace, path.join(workspace.archive, archived[0])), { task: 'a_sum', described: true });
    assert.equal(fs.readFileSync(workspace.mainFile('a_sum'), 'utf8'), main);
    assert.ok(fs.existsSync(stress));
    assert.deepEqual(tasks.testNames(workspace, 'a_sum'), ['1', '2', '10', '11', '_2', '_10', 'big']);
    assert.throws(() => tasks.archive(workspace, 'a_sum', 'solutionAndTests'), /there is a test called a_sum already/);
    assert.throws(() => tasks.restore(workspace, path.join(workspace.archive, archived[0])), /there is a task a_sum already/);
    tasks.archive(workspace, 'a_sum', 'delete');
    assert.ok(!workspace.hasTask('a_sum'));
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
    const debugpy = debugConfiguration(python, 'a', null, false, 'linux');
    assert.deepEqual([debugpy.type, debugpy.args, debugpy.cwd], ['debugpy', [], python.root]);
    assert.deepEqual(pythonCommand(python, 'win32'), ['python']);
    python.settings.arguments = 'py -3';
    assert.deepEqual(runCommand(python, 'a', null, true, 'linux'), ['py', '-3', 'tools/chelper.py', 'run', 'a']);
});

test('small things', () => {
    assert.equal(tasks.taskName('A. Sum of Two'), 'a_sum_of_two');
    assert.equal(tasks.taskName('1234'), 'task_1234');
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
    // a wrong answer is a failed test, and a stress run keeps the test that failed: the scenario of ../../e2e
    const scenario = JSON.parse(fs.readFileSync(path.join(__dirname, '..', '..', '..', 'e2e', 'scenario.json'), 'utf8'));
    const answer = path.join(workspace.taskDirectory(task), 'tests', '1.ans');
    fs.writeFileSync(answer, scenario.wrong.answer);
    const failed = run(runCommand(workspace, task, null), testerEnvironment(workspace, task, { tests: ['1'] }));
    assert.notEqual(failed.status, 0);
    const failure = failed.stdout.split('\n').map(parseMessage).find(message => message?.kind === 'testFailed')!;
    assert.deepEqual([failure.attributes.type, failure.attributes.expected, failure.attributes.actual], ['comparisonFailure', '3\n2\n', '3\n1\n']);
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
    needs(PYTHON, 'python3');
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
    fs.writeFileSync(path.join(workspace.taskDirectory(made.task), 'tests', '1.ans'), '3\n2\n');
    const failed = run(runCommand(workspace, made.task, null), testerEnvironment(workspace, made.task, { tests: ['1'] }));
    assert.notEqual(failed.status, 0);
    const failure = failed.stdout.split('\n').map(parseMessage).find(message => message?.kind === 'testFailed')!;
    assert.deepEqual([failure.attributes.type, failure.attributes.expected, failure.attributes.actual], ['comparisonFailure', '3\n2\n', '3\n1\n']);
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
        needs(PYTHON, 'python3');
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
        // that cannot be deleted is not a member without its files
        fs.chmodSync(workspace.tasks, 0o555);
        try {
            assert.throws(() => tasks.archive(workspace, 'a_sum', 'delete'), /EACCES|EPERM/);
        } finally {
            fs.chmodSync(workspace.tasks, 0o755);
        }
        assert.equal(fs.readFileSync(path.join(root, 'Cargo.toml'), 'utf8'), manifest);
    }
});

test('archive: a module and a part of one name, and the files of an external interactor', () => {
    const workspace = project('rust');
    const root = workspace.root;
    workspace.settings.enableUnitTests = true;
    workspace.settings.testDirectory = 'algo_lib/tests';
    assert.equal(tasks.create(workspace, TASK, 'EXTERNAL', 'python3 tool.py {solution}').task, 'a_sum');
    const directory = workspace.taskDirectory('a_sum');
    const main = fs.readFileSync(workspace.mainFile('a_sum'), 'utf8');

    // a module called as a part: both would be a_sum_stress.rs of the archive
    fs.writeFileSync(workspace.mainFile('a_sum'), 'mod stress;\n' + main);
    fs.writeFileSync(path.join(directory, 'src', 'stress.rs'), 'pub fn mine() {}\n');
    tasks.createPart(workspace, 'a_sum', 'stress');
    for (const mode of ['solution', 'solutionAndTests'] as tasks.ArchiveMode[]) {
        assert.throws(() => tasks.archive(workspace, 'a_sum', mode),
            /^Error: it has both the module src\/stress\.rs and the part a_sum_stress\.rs, which would be archived under one name: rename the module$/);
    }
    assert.ok(workspace.hasTask('a_sum') && !fs.existsSync(workspace.archive) && !fs.existsSync(path.join(root, 'algo_lib', 'examples')),
        'nothing was written');
    fs.rmSync(path.join(directory, 'src', 'stress.rs'));

    // the program of the setters is files of the task: they are archived, and kept with the task as a test
    const binary = Buffer.from([0, 1, 13, 10, 255, 10]);
    fs.writeFileSync(workspace.mainFile('a_sum'), 'mod helper;\n' + main);
    fs.writeFileSync(path.join(directory, 'src', 'helper.rs'), 'pub fn help() {}\n');
    fs.writeFileSync(path.join(directory, 'tool.py'), 'print("tool")\r\n');
    fs.writeFileSync(path.join(directory, 'data.bin'), binary);
    // one whose name in the archive is that of the module is not kept, nor is a directory
    fs.writeFileSync(path.join(directory, 'helper.rs'), 'not the module\n');
    fs.mkdirSync(path.join(directory, 'samples'));
    fs.writeFileSync(path.join(directory, 'samples', 'one.txt'), '1\n');
    tasks.archive(workspace, 'a_sum', 'solutionAndTests');
    const archived = files(workspace.archive);
    const folder = path.dirname(path.join(workspace.archive, archived[0]));
    assert.deepEqual(archived.map(file => path.basename(file)),
        ['a_sum.json', 'a_sum.rs', 'a_sum_data.bin', 'a_sum_helper.rs', 'a_sum_stress.rs', 'a_sum_tool.py']);
    const described = JSON.parse(fs.readFileSync(path.join(folder, 'a_sum.json'), 'utf8'));
    assert.deepEqual([described.files, described.externalInteractor], [['data.bin', 'tool.py'], 'python3 tool.py {solution}']);
    assert.deepEqual(fs.readFileSync(path.join(folder, 'a_sum_data.bin')), binary);
    assert.equal(fs.readFileSync(path.join(folder, 'a_sum_tool.py'), 'utf8'), 'print("tool")\r\n');
    assert.equal(fs.readFileSync(path.join(folder, 'a_sum_helper.rs'), 'utf8'), 'pub fn help() {}\n');
    // the tester runs the command next to the description of the kept task
    assert.deepEqual(files(path.join(root, 'algo_lib', 'tests', 'a_sum')), ['data.bin', 'task.json', 'tests/1.ans', 'tests/1.in', 'tool.py']);
    assert.deepEqual(fs.readFileSync(path.join(root, 'algo_lib', 'tests', 'a_sum', 'data.bin')), binary);

    // restored, the files are back under their names, and the list is not in the task
    assert.deepEqual(tasks.restore(workspace, path.join(folder, 'a_sum.rs')), { task: 'a_sum', described: true });
    assert.deepEqual(files(directory), ['Cargo.toml', 'build.rs', 'data.bin', 'src/bin/a_sum_stress.rs', 'src/helper.rs', 'src/main.rs',
        'task.json', 'tests/1.ans', 'tests/1.in', 'tool.py']);
    assert.deepEqual(fs.readFileSync(path.join(directory, 'data.bin')), binary);
    const restored = JSON.parse(fs.readFileSync(path.join(directory, 'task.json'), 'utf8'));
    assert.deepEqual(['files' in restored, restored.externalInteractor], [false, 'python3 tool.py {solution}']);

    // a name of the list that is not just a name is not followed, and what is there is not written over
    tasks.archive(workspace, 'a_sum', 'delete');
    described.files = ['../evil', 'sub/evil', 'sub\\evil', '..', '.', '', 42, null, 'gone.txt', 'Cargo.toml', 'tool.py'];
    fs.writeFileSync(path.join(folder, 'a_sum.json'), JSON.stringify(described));
    fs.writeFileSync(path.join(folder, 'evil'), 'evil\n');
    fs.writeFileSync(path.join(folder, 'a_sum_Cargo.toml'), 'evil\n');
    fs.mkdirSync(path.join(folder, 'a_sum_sub'));
    fs.writeFileSync(path.join(folder, 'a_sum_sub', 'evil'), 'evil\n');
    tasks.restore(workspace, path.join(folder, 'a_sum.rs'));
    assert.deepEqual(files(directory), ['Cargo.toml', 'build.rs', 'src/bin/a_sum_stress.rs', 'src/helper.rs', 'src/main.rs',
        'task.json', 'tests/1.ans', 'tests/1.in', 'tool.py']);
    assert.ok(fs.readFileSync(path.join(directory, 'Cargo.toml'), 'utf8').includes('name = "a_sum"'));
    assert.deepEqual(fs.readdirSync(workspace.tasks), ['a_sum']);

    // C++ and Python: the solution and the parts are archived as ever, the rest of the directory as the files
    const python = project('python');
    tasks.create(python, TASK, 'EXTERNAL', 'python3 tool.py {solution}');
    const task = python.taskDirectory('a_sum');
    tasks.createPart(python, 'a_sum', 'checker');
    fs.writeFileSync(path.join(task, 'tool.py'), 'print("tool")\r\n');
    fs.writeFileSync(path.join(task, 'notes.txt'), 'notes\n');
    tasks.archive(python, 'a_sum', 'solution');
    const kept = files(python.archive);
    const place = path.dirname(path.join(python.archive, kept[0]));
    assert.deepEqual(kept.map(file => path.basename(file)), ['a_sum.json', 'a_sum.py', 'a_sum_checker.py', 'a_sum_notes.txt', 'a_sum_tool.py']);
    assert.deepEqual(JSON.parse(fs.readFileSync(path.join(place, 'a_sum.json'), 'utf8')).files, ['notes.txt', 'tool.py']);
    assert.equal(fs.readFileSync(path.join(place, 'a_sum_tool.py'), 'utf8'), 'print("tool")\r\n');
    tasks.restore(python, path.join(place, 'a_sum.py'));
    assert.deepEqual(files(task), ['checker.py', 'main.py', 'notes.txt', 'task.json', 'tests/1.ans', 'tests/1.in', 'tool.py']);
    assert.ok(!fs.readFileSync(path.join(task, 'task.json'), 'utf8').includes('"files"'));
    // with no external interactor the directory is the solution and its parts, as it was
    fs.rmSync(python.archive, { recursive: true });
    assert.deepEqual(tasks.setInteraction(python, 'a_sum', 'NONE', ''), []);
    tasks.archive(python, 'a_sum', 'solution');
    assert.deepEqual(files(python.archive).map(file => path.basename(file)), ['a_sum.json', 'a_sum.py', 'a_sum_checker.py', 'a_sum_tool.py']);
    assert.ok(!fs.readFileSync(path.join(python.archive, files(python.archive)[0]), 'utf8').includes('"files"'));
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

function send(port: number, method: string, origin: string | undefined, body: string): Promise<number> {
    return new Promise((resolve, reject) => {
        const request = http.request({
            host: '127.0.0.1', port, method, path: '/', agent: false,
            headers: { Connection: 'close', ...(origin === undefined ? {} : { Origin: origin }) },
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
        assert.equal(received.length, 3, 'nothing came of those');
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

test('a run that is stopped is asked to end, and killed if it does not', { skip: process.platform === 'win32' }, async () => {
    const mark = path.join(temporary(), 'asked');
    const start = (script: string) => {
        const child = cp.spawn('sh', ['-c', script, mark], { detached: true, stdio: ['ignore', 'pipe', 'ignore'] });
        const ready = new Promise<void>(resolve => child.stdout!.once('data', () => resolve()));
        const closed = new Promise<{ code: number | null; signal: NodeJS.Signals | null }>(resolve =>
            child.on('close', (code, signal) => resolve({ code, signal })));
        return { child, ready, closed };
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
    const polite = start('trap \'echo asked > "$0"; kill $child; exit 7\' TERM; sleep 60 & child=$!; echo ready; wait');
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
    // one that has ended is left alone
    kill(deaf.child);
});
