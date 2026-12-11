import * as fs from 'fs';
import * as os from 'os';
import * as path from 'path';
import { runTests } from '@vscode/test-electron';
import { Settings, language } from '../../src/workspace';
import * as starter from '../../src/starter';

/**
 * Starts a real Visual Studio Code with the extension on a new Python project, and runs suite.ts in
 * it. The editor is downloaded the first time, to ~/.cache/chelper-vscode-test.
 */
async function main(): Promise<void> {
    const extension = path.resolve(__dirname, '..', '..', '..');
    const root = fs.mkdtempSync(path.join(os.tmpdir(), 'chelper-vscode-it-'));
    const settings = new Settings(language('python')!);
    settings.save(root);
    starter.create(path.join(extension, 'starter'), root, settings);
    fs.mkdirSync(path.join(root, '.vscode'));
    // a port of its own: the one of CHelper may be taken by an IDE that is open
    fs.writeFileSync(path.join(root, '.vscode', 'settings.json'), '{"chelper.port": 14243}\n');
    await runTests({
        extensionDevelopmentPath: extension,
        extensionTestsPath: path.join(__dirname, 'suite.js'),
        launchArgs: [root, '--disable-extensions', '--disable-gpu', '--no-sandbox', '--disable-workspace-trust',
            '--user-data-dir', path.join(os.tmpdir(), 'chelper-vscode-it-user')],
        cachePath: path.join(os.homedir(), '.cache', 'chelper-vscode-test'),
    });
}

main().catch(error => {
    console.error(error);
    process.exit(1);
});
