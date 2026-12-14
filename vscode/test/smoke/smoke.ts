import * as assert from 'node:assert/strict';
import * as cp from 'child_process';
import * as fs from 'fs';
import * as os from 'os';
import * as path from 'path';
import { downloadAndUnzipVSCode } from '@vscode/test-electron';
import { Page, _electron as electron } from 'playwright-core';
import { defaultPython } from '../../src/commands';

/**
 * The extension as a person uses it, in a real Visual Studio Code that is driven through its window and
 * not through its commands: the command palette, the quick picks, the editor, the status bar and the
 * Testing view. One Python task is made, written, run and seen to pass. The scenario of ../integration
 * is the thorough one; this says that the things one clicks are there and do what they say.
 *
 * Without Python on the machine, under the name the extension starts it by, there is nothing to run: that
 * is said and the test is skipped, and with CHELPER_REQUIRE_TOOLS set to anything it fails instead.
 */
const REQUIRE_TOOLS = (process.env.CHELPER_REQUIRE_TOOLS ?? '') !== '';
const CACHE = path.join(os.homedir(), '.cache', 'chelper-vscode-test');
/**
 * The directory for temporary files by its real name: on macOS it is reached through a link, and on Windows
 * it may be given with a short name in it, and a debugger looks for a breakpoint by the name of the file
 * that the compiler wrote down, which is the real one.
 */
const TEMPORARY = fs.realpathSync.native(os.tmpdir());
fs.mkdirSync(CACHE, { recursive: true });
const SOLUTION = 'print(sum(map(int, input().split())))';

async function until(what: string, condition: () => boolean | Promise<boolean>, timeout = 30000): Promise<void> {
    const end = Date.now() + timeout;
    while (Date.now() < end) {
        if (await condition()) {
            return;
        }
        await new Promise(resolve => setTimeout(resolve, 100));
    }
    throw new Error('It did not happen: ' + what);
}

/** Runs a command by its title, from the command palette. */
async function command(window: Page, title: string): Promise<void> {
    const input = window.locator('.quick-input-widget .quick-input-box input');
    const row = window.locator('.quick-input-widget .quick-input-list .monaco-list-row.focused', { hasText: title });
    // The list is what the editor knew of when the title was typed: a command of an extension that has
    // not been read yet (the first thing asked of a window that just opened) is not in it, and does not
    // come into it later. So the palette is asked again, for as long as a step may take.
    const until = Date.now() + 90000;
    for (;;) {
        await window.keyboard.press('F1');
        await input.waitFor({ state: 'visible' });
        await input.fill('>' + title);
        const found = await row.waitFor({ timeout: 5000 }).then(() => true, () => false);
        if (found) {
            break;
        }
        await window.keyboard.press('Escape');
        if (Date.now() > until) {
            throw new Error(`the command palette does not have ${title}`);
        }
    }
    await window.keyboard.press('Enter');
}

/** Answers the quick pick or the input box that is asking for the thing the placeholder names. */
async function answer(window: Page, asked: string, text: string): Promise<void> {
    const input = window.locator('.quick-input-widget .quick-input-box input');
    await window.locator('.quick-input-widget', { hasText: asked }).or(window.locator(`.quick-input-widget:has(input[placeholder*="${asked}"])`))
        .first().waitFor({ state: 'visible' });
    await input.fill(text);
    if (await window.locator('.quick-input-widget .quick-input-list .monaco-list-row').count() > 0) {
        await window.locator('.quick-input-widget .quick-input-list .monaco-list-row.focused', { hasText: text }).waitFor();
    }
    await window.keyboard.press('Enter');
}

async function main(): Promise<void> {
    const python = defaultPython();
    if (cp.spawnSync(python, ['--version'], { stdio: 'ignore' }).error !== undefined) {
        if (REQUIRE_TOOLS) {
            console.error(`[chelper smoke] FAILED: ${python} not found on this machine, and CHELPER_REQUIRE_TOOLS is set`);
            process.exit(1);
        }
        console.log(`[chelper smoke] SKIPPED: ${python} not found on this machine`);
        return;
    }
    const extension = path.resolve(__dirname, '..', '..', '..');
    const executable = await downloadAndUnzipVSCode({ cachePath: CACHE });
    const work = fs.mkdtempSync(path.join(TEMPORARY, 'ch-smoke-'));
    const root = path.join(work, 'project');
    fs.mkdirSync(path.join(root, '.vscode'), { recursive: true });
    // a port of its own, and an editor that leaves what is typed as it is typed
    fs.writeFileSync(path.join(root, '.vscode', 'settings.json'), JSON.stringify({
        'chelper.port': 14244,
        'editor.autoClosingBrackets': 'never',
        'editor.autoClosingQuotes': 'never',
        'editor.quickSuggestions': { other: 'off', comments: 'off', strings: 'off' },
        'editor.suggestOnTriggerCharacters': false,
        'editor.wordBasedSuggestions': 'off',
        'editor.inlineSuggest.enabled': false,
        'editor.autoIndent': 'none',
    }, null, 2));
    const app = await electron.launch({
        executablePath: executable,
        args: [root, '--extensionDevelopmentPath=' + extension, '--disable-extensions', '--disable-gpu', '--no-sandbox',
            '--disable-workspace-trust', '--skip-welcome', '--skip-release-notes', '--disable-updates',
            '--extensions-dir=' + path.join(work, 'extensions'), '--user-data-dir=' + path.join(work, 'user')],
        timeout: 120000,
    });
    const steps: string[] = [];
    const step = async (name: string, body: () => Promise<void>): Promise<void> => {
        await body();
        steps.push(name);
        console.log(`[chelper smoke] ${name}: passed`);
    };
    let window: Page | undefined;
    try {
        window = await app.firstWindow();
        const page = window;
        page.setDefaultTimeout(30000);
        await page.locator('.monaco-workbench').waitFor();
        const tab = (name: string) => page.locator('.tabs-container .tab.active', { hasText: name });
        const main = path.join(root, 'tasks', 'sum', 'main.py');

        await step('1. the command palette sets the project up', async () => {
            await command(page, 'CHelper: Set Up Project');
            await answer(page, 'The language of the tasks of this project', 'Python');
            await tab('chelper.properties').waitFor();
            assert.ok(fs.existsSync(path.join(root, 'tools', 'chelper.py')));
        });

        await step('2. the status bar says that tasks are taken from the browser', async () => {
            const listening = page.locator('.statusbar-item[aria-label*="CHelper takes tasks from the browser"]');
            await listening.waitFor();
            assert.match(await listening.innerText(), /CHelper/);
        });

        await step('3. CHelper: New Task asks its questions and opens the solution', async () => {
            await command(page, 'CHelper: New Task');
            await answer(page, 'The name of the task', 'Sum');
            await answer(page, 'How the tests are read', 'Single test');
            await answer(page, 'The interactor of the task', 'None');
            await tab('main.py').waitFor();
            assert.ok(fs.existsSync(main));
        });

        await step('4. the solution is typed, and the task in the status bar runs it', async () => {
            fs.writeFileSync(path.join(root, 'tasks', 'sum', 'tests', '1.in'), '1 2\n');
            fs.writeFileSync(path.join(root, 'tasks', 'sum', 'tests', '1.ans'), '3\n');
            // the caret is where the solution goes
            await page.locator('.editor-instance .monaco-editor.focused').first().waitFor();
            await page.keyboard.type(SOLUTION);
            await page.locator('.statusbar-item', { hasText: /^\s*sum\s*$/ }).locator('a').click();
            const out = path.join(root, 'tasks', 'sum', 'tests', '1.out');
            await until('the run writes what the solution printed', () => fs.existsSync(out) && fs.readFileSync(out, 'utf8').trim() === '3');
            assert.ok(fs.readFileSync(main, 'utf8').includes(SOLUTION), 'what was typed was saved by the run');
        });

        await step('5. the Testing view shows the task and its test as passed', async () => {
            await command(page, 'Testing: Focus on Test Explorer View');
            const rows = page.locator('.test-explorer .monaco-list-row');
            await rows.filter({ hasText: 'sum' }).first().waitFor();
            const task = page.locator('.test-explorer .monaco-list-row[aria-label*="sum" i][aria-label*="Passed"]');
            await task.first().waitFor();
            // the test of the task is under it
            await task.first().click();
            await page.keyboard.press('ArrowRight');
            await page.locator('.test-explorer .monaco-list-row[aria-label*="Test 1"][aria-label*="Passed"]').first().waitFor();
        });
        console.log(`[chelper smoke] OK: ${steps.length} steps`);
    } catch (error) {
        // kept where the logs of a run in the container are, if that is where this runs: the directory of
        // the run is gone with the container
        const logs = path.join(os.homedir(), '.cache', 'chelper-e2e', 'out');
        const shot = path.join(fs.existsSync(logs) ? logs : work, 'vscode-smoke-failure.png');
        await window?.screenshot({ path: shot }).catch(() => undefined);
        if (fs.existsSync(logs)) {
            // and what the editor wrote of itself: why an extension did not load is there
            try {
                fs.cpSync(path.join(work, 'user', 'logs'), path.join(logs, 'vscode-smoke-logs'), { recursive: true });
            } catch {
                // nothing to add to the failure
            }
        }
        const rows = await window?.locator('.test-explorer .monaco-list-row').evaluateAll(all => all.map(row => row.getAttribute('aria-label'))).catch(() => undefined);
        console.error(`[chelper smoke] the rows of the Testing view: ${JSON.stringify(rows)}`);
        console.error(`[chelper smoke] FAILED after ${steps.length} steps; the window as it was: ${shot}`);
        throw error;
    } finally {
        await app.close().catch(() => undefined);
    }
    try {
        fs.rmSync(work, { recursive: true, force: true, maxRetries: 8, retryDelay: 250 });
    } catch (error) {
        console.log(`[chelper smoke] ${work} was not removed: ${error}`);
    }
}

main().catch(error => {
    console.error(error);
    process.exit(1);
});
