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
