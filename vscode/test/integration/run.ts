import * as cp from 'child_process';
import * as fs from 'fs';
import * as os from 'os';
import * as path from 'path';
import { downloadAndUnzipVSCode, resolveCliPathFromVSCodeExecutablePath, runTests } from '@vscode/test-electron';
import { defaultPython } from '../../src/commands';

/**
 * Runs the scenario of ../e2e, see suite.ts, in a real Visual Studio Code: for Python, C++ and Rust, each
 * in a window of its own on an empty folder. The editor is downloaded the first time, to
 * ~/.cache/chelper-vscode-test, where the debugger extensions it is given and what cargo builds are kept
 * too. A language whose tools are not on this machine is skipped, and so is what needs a debugger extension
 * that could not be installed, each with a line that says so; with CHELPER_REQUIRE_TOOLS set to anything,
 * as where everything is meant to be there, all of that fails the run instead, and so does a window that
 * reported nothing.
 *
 * CHELPER_E2E_LANGUAGES=python,cpp runs only those; a list that names none, or one that is not of these, fails
 * the run before anything is started. CHELPER_E2E_CPP_DEBUGGER=cpptools debugs C++ with the
 * C/C++ extension, in an editor that has no CodeLLDB, which is what the extension takes when it is there.
 */
const CACHE = path.join(os.homedir(), '.cache', 'chelper-vscode-test');
/**
 * The directory for temporary files by its real name: on macOS it is reached through a link, and on Windows
 * it may be given with a short name in it, and a debugger looks for a breakpoint by the name of the file
 * that the compiler wrote down, which is the real one.
 */
const TEMPORARY = fs.realpathSync.native(os.tmpdir());
fs.mkdirSync(CACHE, { recursive: true });
const LANGUAGES = ['python', 'cpp', 'rust'];
const REQUIRE_TOOLS = (process.env.CHELPER_REQUIRE_TOOLS ?? '') !== '';

/** The debugger extension the session of a language needs: CodeLLDB debugs C++ as well as Rust. */
const DEBUGGERS: Record<string, string> = { python: 'ms-python.debugpy', cpp: 'vadimcn.vscode-lldb', rust: 'vadimcn.vscode-lldb' };

interface Step {
    step: string;
    status: string;
    note?: string;
    /** Of a step that was skipped: that it is not one a machine with all the tools would have run. */
    allowed?: boolean;
}

function isThere(command: string): boolean {
    return cp.spawnSync(command, ['--version'], { stdio: 'ignore' }).error === undefined;
}

/**
 * What of the tools of a language is not here, or null. Python is looked for under the name the extension
 * starts it by; the C++ compiler is cmake's to find on Windows, where it is not on the PATH, and what the
 * walk does with the compiler itself is left out there, see suite.ts.
 */
function missing(language: string): string | null {
    const needed = language === 'rust' ? ['cargo'] : language === 'cpp' ? (process.platform === 'win32' ? ['cmake'] : ['cmake', 'c++'])
        : [defaultPython()];
    const absent = needed.filter(command => !isThere(command));
    return absent.length === 0 ? null : absent.join(', ');
}

/** Installs an extension into the directory of extensions, unless it is there. Returns what went wrong, or null. */
function install(executable: string, extensions: string, id: string): string | null {
    const installed = () => fs.existsSync(extensions) && fs.readdirSync(extensions).some(name => name.toLowerCase().startsWith(id.toLowerCase() + '-'));
    if (installed()) {
        return null;
    }
    console.log(`[chelper e2e] installing ${id}`);
    const done = cp.spawnSync(resolveCliPathFromVSCodeExecutablePath(executable), ['--extensions-dir=' + extensions,
        '--user-data-dir=' + path.join(CACHE, 'install-user'), '--install-extension', id, '--force'], {
        encoding: 'utf8', shell: process.platform === 'win32', timeout: 10 * 60 * 1000,
        // under WSL the command line of the editor asks whether it is the one that is meant
        env: { ...process.env, DONT_PROMPT_WSL_INSTALL: '1' },
    });
    return installed() ? null : `${id} could not be installed: ${(done.stdout ?? '') + (done.stderr ?? '') + (done.error?.message ?? '')}`.trim();
}

async function main(): Promise<void> {
    const extension = path.resolve(__dirname, '..', '..', '..');
    const scenario = path.resolve(extension, '..', 'e2e', 'scenario.json');
    const asked = (process.env.CHELPER_E2E_LANGUAGES ?? LANGUAGES.join(',')).split(',').map(name => name.trim()).filter(name => name !== '');
    // a list that names nothing, or something that is no language of the walk, would run nothing and end well
    const unknown = asked.filter(name => !LANGUAGES.includes(name));
    if (asked.length === 0 || unknown.length > 0) {
        console.log(`[chelper e2e] CHELPER_E2E_LANGUAGES is ${JSON.stringify(process.env.CHELPER_E2E_LANGUAGES)}: ` +
            (asked.length === 0 ? 'it names no language' : `${unknown.join(', ')} is no language of the walk`) +
            `. It is a list of ${LANGUAGES.join(', ')}, with commas between them`);
        console.log('[chelper e2e] FAILED');
        process.exit(1);
    }
    const executable = await downloadAndUnzipVSCode({ cachePath: CACHE });
    const cpptools = process.env.CHELPER_E2E_CPP_DEBUGGER === 'cpptools';
    const results = new Map<string, Step[]>();
    for (const language of asked) {
        const absent = missing(language);
        if (absent !== null) {
            console.log(`[chelper e2e] ${language} ${REQUIRE_TOOLS ? 'FAILS' : 'IS SKIPPED'}: ${absent} not found on this machine`);
            results.set(language, [{ step: 'everything', status: REQUIRE_TOOLS ? 'failed' : 'skipped',
                note: `${absent} not found on this machine` + (REQUIRE_TOOLS ? ', and CHELPER_REQUIRE_TOOLS is set' : '') }]);
            continue;
        }
        const other = cpptools && language === 'cpp';
        const extensions = path.join(CACHE, other ? 'extensions-cpptools' : 'extensions');
        fs.mkdirSync(extensions, { recursive: true });
        const problem = install(executable, extensions, other ? 'ms-vscode.cpptools' : DEBUGGERS[language]);
        if (problem !== null) {
            console.log(`[chelper e2e] ${problem}`);
        }
        // a short name: the window listens on a socket inside, and the path of one may be 103 characters at most
        const work = fs.mkdtempSync(path.join(TEMPORARY, `ch-it-${language}-`));
        const root = path.join(work, 'project');
        const result = path.join(work, 'result.json');
        fs.mkdirSync(path.join(root, '.vscode'), { recursive: true });
        // a port of its own: the one of CHelper may be taken by an IDE that is open
        fs.writeFileSync(path.join(root, '.vscode', 'settings.json'), '{"chelper.port": 14243}\n');
        let error: unknown;
        try {
            await runTests({
                vscodeExecutablePath: executable,
                extensionDevelopmentPath: extension,
                extensionTestsPath: path.join(__dirname, 'suite.js'),
                launchArgs: [root, '--disable-gpu', '--no-sandbox', '--disable-workspace-trust', '--skip-welcome',
                    '--skip-release-notes', '--extensions-dir=' + extensions, '--user-data-dir=' + path.join(work, 'user')],
                extensionTestsEnv: {
                    CHELPER_E2E_LANGUAGE: language,
                    CHELPER_E2E_SCENARIO: scenario,
                    CHELPER_E2E_PORT: '14243',
                    CHELPER_E2E_WORK: work,
                    CHELPER_E2E_RESULT: result,
                    CHELPER_E2E_EXTENSIONS: problem ?? '',
                    CHELPER_REQUIRE_TOOLS: process.env.CHELPER_REQUIRE_TOOLS ?? '',
                    // a new project builds its crates anew: with one place for all the runs, only the first is long
                    ...(language === 'rust' ? { CARGO_TARGET_DIR: process.env.CARGO_TARGET_DIR ?? path.join(CACHE, 'cargo-target') } : {}),
                },
            });
        } catch (thrown) {
            error = thrown;
        }
        let steps: Step[] = [];
        try {
            steps = JSON.parse(fs.readFileSync(result, 'utf8'));
        } catch {
            // nothing was written: the window did not get to the first step
        }
        if (error !== undefined && !steps.some(step => step.status === 'failed')) {
            steps.push({ step: 'the window', status: 'failed', note: String(error) });
        }
        if (steps.length === 0) {
            // a window that ended well and said nothing ran nothing
            steps.push({ step: 'everything', status: REQUIRE_TOOLS ? 'failed' : 'skipped', note: 'the window reported no steps' });
        }
        if (problem !== null && REQUIRE_TOOLS) {
            steps.push({ step: 'the debugger extension', status: 'failed', note: problem });
        }
        results.set(language, steps);
        if (!steps.some(step => step.status === 'failed')) {
            try {
                fs.rmSync(work, { recursive: true, force: true, maxRetries: 8, retryDelay: 250 });
            } catch (error) {
                // Windows keeps what a window that has just closed wrote for a while: what is left is not a failure
                console.log(`[chelper e2e] ${language}: ${work} was not removed: ${error}`);
            }
        } else {
            console.log(`[chelper e2e] ${language} failed: its project is left in ${root}`);
        }
    }
    console.log('\n[chelper e2e] the scenario in Visual Studio Code:');
    let failed = false;
    for (const [language, steps] of results) {
        for (const step of steps) {
            // where the tools are required, a step that was left out is a step that did not pass
            failed = failed || step.status === 'failed' || (REQUIRE_TOOLS && step.status !== 'passed' && step.allowed !== true);
            console.log(`[chelper e2e] ${language.padEnd(6)} ${step.step.padEnd(26)} ${step.status.toUpperCase()}` +
                (step.note === undefined ? '' : ': ' + step.note.split('\n').slice(0, step.status === 'failed' ? 30 : 1).join('\n    ')));
        }
    }
    console.log(failed ? '[chelper e2e] FAILED' : '[chelper e2e] OK');
    process.exit(failed ? 1 : 0);
}

main().catch(error => {
    console.error(error);
    process.exit(1);
});
