// Copies the starters, what a new project is made from, into the extension: they are the files of the
// IntelliJ plugin, ../src/main/resources/starter, and the two are to hand out the same ones.
const fs = require('fs');
const path = require('path');

const from = path.join(__dirname, '..', '..', 'src', 'main', 'resources', 'starter');
const to = path.join(__dirname, '..', 'starter');
fs.rmSync(to, { recursive: true, force: true });
for (const language of ['rust', 'cpp', 'python']) {
    const files = fs.readFileSync(path.join(from, language, 'files.txt'), 'utf8').split(/\r?\n/).filter(line => line.trim() !== '');
    for (const file of [...files, 'files.txt']) {
        const target = path.join(to, language, file);
        fs.mkdirSync(path.dirname(target), { recursive: true });
        fs.copyFileSync(path.join(from, language, file), target);
    }
}
// every version of every one of them a project was ever given, see starter.ts: what Update Project Files goes by
fs.copyFileSync(path.join(from, 'history.txt'), path.join(to, 'history.txt'));
