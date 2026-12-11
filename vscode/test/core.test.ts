import { test } from 'node:test';
import * as assert from 'node:assert/strict';
import * as cp from 'child_process';
import * as fs from 'fs';
import * as os from 'os';
import * as path from 'path';
import { Properties } from '../src/properties';
import { LANGUAGES, Settings, Workspace, language } from '../src/workspace';
import * as starter from '../src/starter';
import * as tasks from '../src/tasks';
import { debugConfiguration, pythonCommand, runCommand, splitArguments, submissionCommand, testerEnvironment,
    testsCommand } from '../src/commands';
import { parseMessage, plain, storedTest } from '../src/teamcity';
import { parseTask } from '../src/listener';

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
    assert.deepEqual(runCommand(workspace, 'a_sum', { release: true, cargoArguments: '--features "a b" --release' }),
        ['cargo', 'run', '--release', '--features', 'a b', '--package', 'a_sum', '--bin', 'a_sum']);
    assert.deepEqual(runCommand(workspace, 'a_sum', { release: true }, false), ['cargo', 'run', '--package', 'a_sum', '--bin', 'a_sum']);
    assert.deepEqual(submissionCommand(workspace, 'a_sum', null), ['cargo', 'build', '--package', 'a_sum']);
    // a part is a module of the crate; archived with tests the task is one file made from the template
    tasks.createPart(workspace, 'a_sum', 'stress');
    assert.ok(fs.existsSync(path.join(workspace.taskDirectory('a_sum'), 'src', 'stress.rs')));
    assert.ok(!tasks.canArchiveWithTests(workspace));
    workspace.settings.enableUnitTests = true;
    workspace.settings.testDirectory = 'algo_lib/tests';
    assert.ok(tasks.canArchiveWithTests(workspace));
    const alone = tasks.standaloneSource(workspace, 'a_sum');
    assert.ok(!/cfg\s*\(\s*feature/.test(alone) && !/^\s*mod stress;/m.test(alone), alone);
    tasks.archive(workspace, 'a_sum', 'solutionAndTests');
    assert.ok(!fs.existsSync(workspace.taskDirectory('a_sum')));
    assert.ok(!fs.readFileSync(path.join(root, 'Cargo.toml'), 'utf8').includes('a_sum'));
    assert.ok(fs.existsSync(path.join(root, 'algo_lib/tests/a_sum.rs')) && fs.existsSync(path.join(root, 'algo_lib/tests/a_sum/1.in')));
    const archived = files(workspace.archive).map(file => path.basename(file));
    assert.deepEqual(archived, ['a_sum.json', 'a_sum.rs', 'a_sum_stress.rs']);
    const restored = tasks.restore(workspace, path.join(workspace.archive, files(workspace.archive)[1]));
    assert.deepEqual(restored, { task: 'a_sum', described: true });
    assert.equal(fs.readFileSync(workspace.mainFile('a_sum'), 'utf8'), main);
    assert.ok(fs.readFileSync(path.join(root, 'Cargo.toml'), 'utf8').includes('    "tasks/a_sum",\n'));
    assert.equal(fs.readFileSync(path.join(workspace.taskDirectory('a_sum'), 'tests', '1.ans'), 'utf8'), '3\n1\n');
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
    assert.deepEqual(tasks.parts(workspace), ['brute', 'checker', 'extra_tests', 'interactor', 'stress']);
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

test('Python: a task is run for real, by the command the extension starts', { skip: !available('python3') }, () => {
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
