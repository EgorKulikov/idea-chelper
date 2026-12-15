import * as crypto from 'crypto';
import * as fs from 'fs';
import * as path from 'path';
import { Language, Settings, isFile, readOrNull } from './workspace';

/**
 * What a project needs before its first task, for a project that has none of it: the templates tasks are
 * made from and the tools that build and test them. All of it comes with the extension, in its `starter`
 * directory (the same files the IntelliJ plugin has), and belongs to the project once it is there:
 * nothing is written over.
 */
const RUST_CRATES = ['algo_lib', 'main', 'tester'];
const DIRECTORIES = ['library', 'tools'];

function resource(starter: string, language: Language, file: string): string {
    const content = readOrNull(path.join(starter, language.id, file));
    if (content === null) {
        throw new Error(`The extension has no ${file} for a new project`);
    }
    return content;
}

/** The files of the starter of a language, as paths in it. */
export function files(starter: string, language: Language): string[] {
    return resource(starter, language, 'files.txt').split(/\r?\n/).map(line => line.trim()).filter(line => line !== '');
}

/** Whether the project has no templates to make tasks from yet. */
export function isNeeded(root: string, settings: Settings): boolean {
    return !isFile(path.join(root, settings.templatesDirectory, 'main.' + settings.language.extension));
}

/** What about the settings the templates of the starter do not fit, if anything. */
export function layoutProblem(settings: Settings): string | null {
    if (settings.language.id !== 'rust') {
        // the tools of a C++ or Python project read the settings themselves
        return null;
    }
    if (settings.tasksDirectory.includes('/')) {
        return `the templates expect the tasks directory right in the project, not at ${settings.tasksDirectory}`;
    }
    if (settings.outputFile !== 'main/src/main.rs') {
        return `the build script of a task writes the submission to main/src/main.rs, not to ${settings.outputFile}`;
    }
    return null;
}

/**
 * Creates what the project does not have. Returns what was created, for the user to be told.
 *
 * @param starter the directory of the extension with the starters, one directory per language
 */
export function create(starter: string, root: string, settings: Settings): string[] {
    const language = settings.language;
    const rust = language.id === 'rust';
    const created: string[] = [];
    const manifestFile = path.join(root, 'Cargo.toml');
    const manifest = rust ? readOrNull(manifestFile) : null;
    if (manifest !== null) {
        // before anything is written: a manifest that members cannot be added to stops it all
        const all = manifest.split(/\r?\n/);
        if (all.some(line => line.trim() === '[workspace]') && !all.some(line => line.trimEnd() === 'members = [')) {
            throw new Error("the [workspace] of Cargo.toml has no line 'members = [' that tasks could be added after: " +
                'write its members one per line');
        }
    }
    const missing = (rust ? RUST_CRATES : DIRECTORIES).filter(name => !fs.existsSync(path.join(root, name)));
    let templates = 0;
    for (const file of files(starter, language)) {
        const top = file.split('/')[0];
        let target: string;
        if (file === 'Cargo.toml' || file === 'files.txt') {
            continue;
        } else if (file === 'CMakeLists.txt') {
            target = path.join(root, file);
        } else if (file === 'gitignore') {
            target = path.join(root, '.gitignore');
        } else if (top === 'templates') {
            target = path.join(root, settings.templatesDirectory, file.slice('templates/'.length));
        } else if (missing.includes(top)) {
            target = path.join(root, file);
        } else {
            continue;
        }
        if (fs.existsSync(target)) {
            continue;
        }
        let content = resource(starter, language, file);
        if (file === 'templates/build.rs') {
            content = content.split('../../templates/').join(`../../${settings.templatesDirectory}/`);
        }
        fs.mkdirSync(path.dirname(target), { recursive: true });
        fs.writeFileSync(target, content);
        if (top === 'templates') {
            templates++;
        } else if (file === 'CMakeLists.txt') {
            created.push('CMakeLists.txt');
        }
    }
    if (templates > 0) {
        created.push(`the templates in ${settings.templatesDirectory}`);
    }
    created.push(...missing.map(name => rust ? `the ${name} crate` : `the ${name} directory`));
    if (rust && cargoManifest(starter, root, language)) {
        created.unshift('Cargo.toml');
    }
    return created;
}

/**
 * Makes the manifest of a Rust project one of a workspace with the crates of the starter as members.
 * Returns whether the manifest was created.
 */
function cargoManifest(starter: string, root: string, language: Language): boolean {
    const file = path.join(root, 'Cargo.toml');
    const existing = readOrNull(file);
    if (existing === null) {
        if (fs.existsSync(file)) {
            throw new Error('Cargo.toml cannot be read');
        }
        fs.writeFileSync(file, resource(starter, language, 'Cargo.toml'));
        return true;
    }
    const lines = existing.split('\n').map(line => line.replace(/\r$/, ''));
    const crates = RUST_CRATES.filter(crate => isFile(path.join(root, crate, 'Cargo.toml')) &&
        !lines.some(line => line.trim().replace(/,$/, '') === `"${crate}"`));
    const members = lines.indexOf('members = [');
    if (members !== -1) {
        lines.splice(members + 1, 0, ...crates.map(crate => `    "${crate}",`));
    } else {
        // a package of its own, as `cargo init` makes it: it stays, and becomes the root of a workspace
        while (lines.length > 0 && lines[lines.length - 1] === '') {
            lines.pop();
        }
        lines.push('', '[workspace]', 'resolver = "2"', 'members = [', ...crates.map(crate => `    "${crate}",`), ']', '');
    }
    fs.writeFileSync(file, lines.join('\n'));
    return false;
}

/** A file of the starter in a project: where it is there, and what it is today. */
export interface Item {
    file: string;
    target: string;
    text: string;
}

/**
 * What of a project is not what a new project is given today, see `outdated`: `stale` are the files that
 * are as an earlier version of the extension made them, `added` the files a new version has more, in a
 * directory whose other files are as they were made, and `changed` the files somebody changed or wrote,
 * with the ones that work only together with one of those, the others of their crate.
 */
export interface Outdated {
    stale: Item[];
    added: Item[];
    changed: Item[];
}

/** The text as it is compared: with the line ends of the starter. */
function plain(text: string): string {
    return text.split('\r\n').join('\n');
}

function digest(text: string): string {
    return crypto.createHash('sha256').update(plain(text), 'utf8').digest('hex');
}

/** Every version of every starter file a project was ever given, see starter/history.txt. */
function history(starter: string): Map<string, Set<string>> {
    const read = new Map<string, Set<string>>();
    for (const line of (readOrNull(path.join(starter, 'history.txt')) ?? '').split(/\r?\n/)) {
        const parts = line.trim().split(' ');
        if (parts.length === 2 && !line.startsWith('#')) {
            if (!read.has(parts[0])) {
                read.set(parts[0], new Set());
            }
            read.get(parts[0])!.add(parts[1]);
        }
    }
    return read;
}

/** Whether the text is a version of that starter file that a project was given once. */
export function wasGiven(starter: string, language: Language, file: string, text: string): boolean {
    return history(starter).get(`${language.id}/${file}`)?.has(digest(text)) === true;
}

/**
 * The files that are updated together or not at all: a crate of a Rust project, the tools of another one
 * with the CMakeLists.txt that uses them. A template, and any other file, is a group of its own.
 */
function group(language: Language, file: string): string {
    const top = file.split('/')[0];
    if (language.id === 'rust') {
        return RUST_CRATES.includes(top) ? top : file;
    }
    return top === 'tools' || file === 'CMakeLists.txt' ? 'tools' : file;
}

/**
 * Compares the project with what a new project is given today. A project keeps what it was given, and
 * its owner may have changed any of it: only a file that is still, to the letter (line ends aside), a
 * version the extension once gave is taken for one that can be replaced.
 *
 * The workspace manifest of a Rust project, .gitignore and the file the submission is written to are not
 * looked at: they are the project's.
 *
 * @param given says whether a text is an earlier version of a starter file; the tests have their own
 */
export function outdated(starter: string, root: string, settings: Settings,
                         given?: (file: string, text: string) => boolean): Outdated {
    const language = settings.language;
    const rust = language.id === 'rust';
    const known = history(starter);
    const was = given ?? ((file: string, text: string) => known.get(`${language.id}/${file}`)?.has(digest(text)) === true);
    // 0 as today, 1 stale, 2 missing, 3 changed
    const seen: { item: Item; state: number }[] = [];
    for (const file of files(starter, language)) {
        if (file === 'files.txt' || file === 'gitignore' || (rust && (file === 'Cargo.toml' || file === 'main/src/main.rs'))) {
            continue;
        }
        const target = file.startsWith('templates/')
            ? path.join(root, settings.templatesDirectory, file.slice('templates/'.length))
            : path.join(root, file);
        const today = plain(resource(starter, language, file));
        // the build script of a task names the templates directory, see `create`
        const moved = rust && file === 'templates/build.rs' && settings.templatesDirectory !== 'templates';
        const written = moved ? today.split('../../templates/').join(`../../${settings.templatesDirectory}/`) : today;
        const item = { file, target, text: written };
        const there = isFile(target) ? readOrNull(target) : null;
        if (there === null) {
            seen.push({ item, state: fs.existsSync(target) ? 3 : 2 });
            continue;
        }
        const text = plain(there);
        const original = moved ? text.split(`../../${settings.templatesDirectory}/`).join('../../templates/') : text;
        seen.push({ item, state: text === written ? 0 : was(file, original) ? 1 : 3 });
    }
    const result: Outdated = { stale: [], added: [], changed: [] };
    const groups = new Map<string, { item: Item; state: number }[]>();
    for (const one of seen) {
        const name = group(language, one.item.file);
        groups.set(name, [...(groups.get(name) ?? []), one]);
    }
    for (const members of groups.values()) {
        // nothing of it is there: it is not of this project, or `create` makes it
        if (members.every(member => member.state === 2)) {
            continue;
        }
        const touched = members.some(member => member.state === 3);
        for (const member of members) {
            if (member.state === 3) {
                result.changed.push(member.item);
            } else if (touched) {
                // what is with a changed file is to fit that one, not the one of today
                if (member.state === 1) {
                    result.changed.push(member.item);
                }
            } else if (member.state === 1) {
                result.stale.push(member.item);
            } else if (member.state === 2) {
                result.added.push(member.item);
            }
        }
    }
    return result;
}

/**
 * Replaces the files that nobody changed and adds the new ones, see `outdated`. Returns the files that
 * were written, as the starter names them.
 */
export function update(starter: string, root: string, settings: Settings,
                       given?: (file: string, text: string) => boolean): string[] {
    const found = outdated(starter, root, settings, given);
    const written: string[] = [];
    for (const item of [...found.stale, ...found.added]) {
        fs.mkdirSync(path.dirname(item.target), { recursive: true });
        fs.writeFileSync(item.target, item.text);
        written.push(item.file);
    }
    return written;
}

/** What stands for the starter of a language as it is today: another one means there is something new to offer. */
export function version(starter: string, language: Language): string {
    return digest(files(starter, language).map(file => `${file} ${digest(resource(starter, language, file))}`).join('\n'));
}
