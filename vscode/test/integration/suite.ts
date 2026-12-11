import * as assert from 'node:assert/strict';
import * as fs from 'fs';
import * as http from 'http';
import * as path from 'path';
import * as vscode from 'vscode';

const TASK = {
    name: 'A. Sum', group: 'Codeforces - Probe Round', url: 'https://example.com/contest/1/problem/A',
    interactive: false, timeLimit: 2000, tests: [{ input: '2\n1 2\n-3 4\n', output: '3\n1\n' }],
    testType: 'multiNumber', input: { type: 'stdin' }, output: { type: 'stdout' },
};

async function until(what: string, condition: () => boolean | Promise<boolean>): Promise<void> {
    for (let i = 0; i < 200; i++) {
        if (await condition()) {
            return;
        }
        await new Promise(resolve => setTimeout(resolve, 100));
    }
    throw new Error('It did not happen: ' + what);
}

function post(port: number, body: string): Promise<number> {
    return new Promise((resolve, reject) => {
        const request = http.request({ host: '127.0.0.1', port, method: 'POST', path: '/' }, response => {
            response.resume();
            response.on('end', () => resolve(response.statusCode ?? 0));
        });
        request.on('error', reject);
        request.end(body);
    });
}

/** What Visual Studio Code calls in the window it has started with the extension. */
export async function run(): Promise<void> {
    const root = vscode.workspace.workspaceFolders![0].uri.fsPath;
    const extension = vscode.extensions.all.find(candidate => candidate.packageJSON.name === 'chelper')!;
    assert.ok(extension, 'the extension is there');
    await extension.activate();
    const all = await vscode.commands.getCommands(true);
    for (const command of extension.packageJSON.contributes.commands) {
        assert.ok(all.includes(command.command), command.command + ' is registered');
    }

    // a task comes from the browser: it is made, and its solution is open with the caret in it
    const main = path.join(root, 'tasks', 'a_sum', 'main.py');
    let status = 0;
    await until('the listener takes a task', async () => {
        try {
            status = await post(14243, 'json\n' + JSON.stringify(TASK));
            return true;
        } catch {
            return false;
        }
    });
    assert.equal(status, 200);
    await until('the solution is open', () => vscode.window.activeTextEditor?.document.uri.fsPath === main);
    const editor = vscode.window.activeTextEditor!;
    assert.equal(editor.document.lineAt(editor.selection.active.line).text, '    ');
    assert.equal(editor.selection.active.character, 4);

    // written where the caret is, it passes its test
    await editor.edit(edit => edit.insert(editor.selection.active, 'print(sum(map(int, input().split())))'));
    assert.equal(await vscode.commands.executeCommand('chelper.run'), true);
    assert.equal(fs.readFileSync(path.join(root, 'tasks', 'a_sum', 'tests', '1.out'), 'utf8').replace(/\r/g, ''), '3\n1\n');
    assert.ok(fs.readFileSync(main, 'utf8').includes('print(sum(map('), 'the solution was saved before the run');

    // the submission goes to the clipboard
    await vscode.commands.executeCommand('chelper.copySubmission');
    assert.equal(await vscode.env.clipboard.readText(), fs.readFileSync(path.join(root, 'output', 'main.py'), 'utf8'));
    assert.ok((await vscode.env.clipboard.readText()).includes('print(sum(map('));

    // a wrong answer is a failed run
    fs.writeFileSync(path.join(root, 'tasks', 'a_sum', 'tests', '1.ans'), '3\n2\n');
    assert.equal(await vscode.commands.executeCommand('chelper.run'), false);

    // a new test opens its two files; the stress test asks for the stress set first
    await vscode.commands.executeCommand('chelper.addTest');
    assert.ok(fs.existsSync(path.join(root, 'tasks', 'a_sum', 'tests', '2.in')));
    await vscode.commands.executeCommand('workbench.action.closeAllEditors');
    await vscode.window.showTextDocument(vscode.Uri.file(main));
    assert.equal(await vscode.commands.executeCommand('chelper.stress'), false);
    await until('the stress set is open', () => vscode.window.activeTextEditor?.document.uri.fsPath === path.join(root, 'tasks', 'a_sum', 'stress.py'));
}
