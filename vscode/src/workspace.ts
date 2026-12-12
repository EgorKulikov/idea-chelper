import * as fs from 'fs';
import * as path from 'path';
import { Properties } from './properties';

/**
 * The languages whose tasks the project itself builds and tests, with tools of its own: the editor
 * creates the files and starts one command.
 */
export interface Language {
    /** What chelper.properties calls it. */
    id: 'rust' | 'cpp' | 'python';
    title: string;
    /** Of its source files, without the dot. */
    extension: string;
    /** The file of a project that makes it a project of this language. */
    manifest: string;
    outputFile: string;
    submitLanguage: string;
    /** The key of chelper.properties with the arguments of its build; for Python, the command that runs it. */
    argumentsKey: string;
}

export const LANGUAGES: Language[] = [
    { id: 'rust', title: 'Rust', extension: 'rs', manifest: 'Cargo.toml', outputFile: 'main/src/main.rs',
        submitLanguage: 'rust', argumentsKey: 'cargoArguments' },
    { id: 'cpp', title: 'C++', extension: 'cpp', manifest: 'CMakeLists.txt', outputFile: 'output/main.cpp',
        submitLanguage: 'c++', argumentsKey: 'cmakeArguments' },
    { id: 'python', title: 'Python', extension: 'py', manifest: 'tools/chelper.py', outputFile: 'output/main.py',
        submitLanguage: 'pypy3', argumentsKey: 'pythonCommand' },
];

export function language(id: string): Language | undefined {
    return LANGUAGES.find(known => known.id === id.trim().toLowerCase());
}

export const SETTINGS_FILE = 'chelper.properties';
/**
 * How chelper.properties is read and written: as Latin-1, which is how Java, and so the IntelliJ plugin,
 * reads a .properties file, with `\uXXXX` for what Latin-1 has no byte for. Every byte is one character
 * and back, so a line that is not set is written with the bytes it had; read as UTF-8, a byte that is no
 * UTF-8 (an `\u00e9` written by hand in a key of another tool) would be written back as another.
 */
export const PROPERTIES_ENCODING: BufferEncoding = 'latin1';
/** 16 GB: the memory a solution may use where chelper.properties does not say. */
export const DEFAULT_MEMORY_LIMIT = 16384;

/**
 * Whether the text is a memory limit as chelper.properties has one: a number of megabytes written with
 * digits and nothing else, eight of them at most, 0 for no limit. The rule of the IntelliJ plugin, see
 * RustSettings.isMemoryLimit there: no sign, no fraction, and nothing a number of either cannot hold.
 */
export function isMemoryLimit(text: string): boolean {
    return /^[0-9]{1,8}$/.test(strippedOfAscii(text));
}

/**
 * The text without the ASCII white space around it: space, tab, line feed, carriage return, vertical tab
 * and form feed, the six the testers of the projects strip from a memory limit. `trim()` would take the
 * white space of Unicode too, which they leave: with a no-break space before it the number is none to
 * them, and settings that showed it as one would show a limit that no run has.
 */
function strippedOfAscii(text: string): string {
    return text.replace(/^[ \t\n\r\v\f]+|[ \t\n\r\v\f]+$/g, '');
}

/** A path as the settings keep it: forward slashes, none at the end. */
export function normalized(value: string): string {
    return value.trim().replace(/\\/g, '/').replace(/\/+$/, '');
}

/** Whether the path stays inside the project: relative, with no drive and no way up. */
export function isInside(value: string): boolean {
    const text = normalized(value);
    return text !== '' && !text.startsWith('/') && !text.includes(':') &&
        text.split('/').every(part => part !== '..' && part !== '.' && part !== '');
}

/** The settings of a project: what its chelper.properties says, the same file the IntelliJ plugin keeps. */
export class Settings {
    /** What the file says that cannot be: for each, the default is used. */
    problems: string[] = [];
    tasksDirectory: string;
    templatesDirectory: string;
    archiveDirectory: string;
    outputFile: string;
    enableUnitTests: boolean;
    testDirectory: string;
    inputExtension: string;
    answerExtension: string;
    /** How much memory a solution may use when it is run here, in megabytes; the tester stops one that uses more. 0: no limit. */
    memoryLimit: number;
    /** Extra arguments of the build; for Python, the command that runs Python. */
    arguments: string;
    submitterCommand: string;
    submitLanguage: string;

    constructor(readonly language: Language, properties = new Properties()) {
        const directory = (key: string, fallback: string) => {
            const value = normalized(properties.get(key, fallback));
            if (value !== '' && !isInside(value)) {
                this.problems.push(`${key} is not a path inside the project: ${value}`);
                return fallback;
            }
            return value || fallback;
        };
        const extension = (key: string, fallback: string) => {
            const value = properties.get(key, fallback).trim();
            if (!/^\.[A-Za-z0-9_.-]+$/.test(value) || value === '.out') {
                this.problems.push(`${key} is not a file extension such as ${fallback}: ${value}`);
                return fallback;
            }
            return value;
        };
        this.tasksDirectory = directory('defaultDirectory', 'tasks');
        this.templatesDirectory = directory('templatesDirectory', 'templates');
        this.archiveDirectory = directory('archiveDirectory', 'archive');
        this.outputFile = directory('outputFile', language.outputFile);
        this.enableUnitTests = properties.get('enableUnitTests', 'false').trim() === 'true';
        this.testDirectory = directory('testDirectory', '');
        this.inputExtension = extension('inputExtension', '.in');
        this.answerExtension = extension('answerExtension', '.ans');
        if (this.inputExtension === this.answerExtension) {
            this.problems.push('inputExtension and answerExtension are the same');
            this.inputExtension = '.in';
            this.answerExtension = '.ans';
        }
        const memory = properties.get('memoryLimit', String(DEFAULT_MEMORY_LIMIT));
        if (isMemoryLimit(memory)) {
            this.memoryLimit = Number(strippedOfAscii(memory));
        } else {
            this.problems.push(`memoryLimit is not a number of megabytes, 0 for no limit: ${strippedOfAscii(memory)}`);
            this.memoryLimit = DEFAULT_MEMORY_LIMIT;
        }
        this.arguments = properties.get(language.argumentsKey).trim();
        this.submitterCommand = properties.get('submitterCommand', 'submitter').trim();
        this.submitLanguage = properties.get(language.id + 'SubmitLanguage', language.submitLanguage).trim();
    }

    /**
     * Writes the settings to the chelper.properties of the project; what else the file holds stays. A file
     * that is there and cannot be read is not written over, as that would be the end of what it holds: it is
     * an error that says so, and the file is left as it is.
     */
    save(root: string): void {
        const file = path.join(root, SETTINGS_FILE);
        let existing = '';
        if (fs.existsSync(file)) {
            try {
                if (!fs.statSync(file).isFile()) {
                    throw new Error('it is not a file');
                }
                existing = fs.readFileSync(file, PROPERTIES_ENCODING);
            } catch (error) {
                throw new Error(`${SETTINGS_FILE} cannot be read (${(error as Error).message}), so the settings were not saved ` +
                    'and the file is as it was: make it a file that can be read, or delete it');
            }
        }
        const properties = new Properties(existing);
        properties.set('language', this.language.id);
        properties.set('defaultDirectory', this.tasksDirectory);
        properties.set('templatesDirectory', this.templatesDirectory);
        properties.set('archiveDirectory', this.archiveDirectory);
        properties.set('outputFile', this.outputFile);
        properties.set('enableUnitTests', String(this.enableUnitTests));
        properties.set('testDirectory', this.testDirectory);
        properties.set('inputExtension', this.inputExtension);
        properties.set('answerExtension', this.answerExtension);
        properties.set('memoryLimit', String(this.memoryLimit));
        properties.set(this.language.argumentsKey, this.arguments);
        properties.set('submitterCommand', this.submitterCommand);
        properties.set(this.language.id + 'SubmitLanguage', this.submitLanguage);
        // every line that is set is ASCII, see escape of properties.ts, and every other one has the
        // characters it was read as, one for a byte: written as Latin-1 they are the bytes they were
        replaceFile(file, properties.toString(), PROPERTIES_ENCODING);
    }
}

/**
 * Writes the file whole or not at all: to a file next to it, which is then moved over it. Written in
 * place the file would be emptied first, and a write that failed then (a full disk) would leave the
 * project without the settings it had, the ones of other tools among them. A rename over a file is atomic
 * where the system has such a rename; where it refuses one, the new text is copied over the file.
 */
export function replaceFile(file: string, content: string, encoding: BufferEncoding = 'utf8'): void {
    // a link stays a link: what it leads to is what is replaced
    const target = fs.existsSync(file) ? fs.realpathSync(file) : file;
    const staged = path.join(path.dirname(target), `.${path.basename(target)}.${process.pid}-${Date.now()}.tmp`);
    try {
        fs.writeFileSync(staged, content, encoding);
        try {
            fs.renameSync(staged, target);
        } catch {
            fs.copyFileSync(staged, target);
        }
    } finally {
        fs.rmSync(staged, { force: true });
    }
}

export function readOrNull(file: string, encoding: BufferEncoding = 'utf8'): string | null {
    try {
        return fs.statSync(file).isFile() ? fs.readFileSync(file, encoding) : null;
    } catch {
        return null;
    }
}

export function isFile(file: string): boolean {
    try {
        return fs.statSync(file).isFile();
    } catch {
        return false;
    }
}

export function isDirectory(file: string): boolean {
    try {
        return fs.statSync(file).isDirectory();
    } catch {
        return false;
    }
}

/**
 * A project of tasks: a directory per task, templates the tasks are made from, and a file the
 * submission of a task is written to. Where those are is in the chelper.properties of the project.
 */
export class Workspace {
    constructor(readonly root: string, readonly settings: Settings) {
    }

    get language(): Language {
        return this.settings.language;
    }

    /** The extension of the source files, with its dot. */
    get sourceExtension(): string {
        return '.' + this.language.extension;
    }

    get tasks(): string {
        return path.join(this.root, this.settings.tasksDirectory);
    }

    get templates(): string {
        return path.join(this.root, this.settings.templatesDirectory);
    }

    get archive(): string {
        return path.join(this.root, this.settings.archiveDirectory);
    }

    get submissionFile(): string {
        return path.join(this.root, this.settings.outputFile);
    }

    /** The directory where a task archived "with tests" becomes a test, or null if that is switched off. */
    get libraryTests(): string | null {
        return this.settings.enableUnitTests && this.settings.testDirectory !== ''
            ? path.join(this.root, this.settings.testDirectory) : null;
    }

    /** A task as the manifest of a cargo workspace names it among its members. */
    member(task: string): string {
        return `${this.settings.tasksDirectory}/${task}`;
    }

    taskDirectory(task: string): string {
        return path.join(this.tasks, task);
    }

    /** Where the source files of a task are: the src of its crate, or its directory itself. */
    sourceDirectory(task: string): string {
        return this.language.id === 'rust' ? path.join(this.taskDirectory(task), 'src') : this.taskDirectory(task);
    }

    mainFile(task: string): string {
        return path.join(this.sourceDirectory(task), 'main' + this.sourceExtension);
    }

    hasTask(task: string): boolean {
        return task !== '' && isFile(this.mainFile(task));
    }

    /**
     * Whether the tester of a Rust project is a program that runs a solution as a process of its own, on
     * the standard streams, as the testers of the other languages do. The parts of a task are programs
     * too then. In an older project, and in one of the command line tool, the tester is a library the
     * task calls, with its parts as modules.
     */
    get processTester(): boolean {
        return this.language.id === 'rust' && isFile(path.join(this.root, 'tester', 'src', 'main.rs'));
    }

    /** The names of the tasks, in alphabetical order. */
    taskNames(): string[] {
        if (!isDirectory(this.tasks)) {
            return [];
        }
        return fs.readdirSync(this.tasks).filter(name => this.hasTask(name)).sort();
    }

    /** The name of the task whose directory the file is in, if any. */
    taskOf(file: string): string | null {
        const relative = path.relative(this.tasks, file);
        if (relative === '' || relative.startsWith('..') || path.isAbsolute(relative)) {
            return null;
        }
        const task = relative.split(path.sep)[0];
        return this.hasTask(task) ? task : null;
    }

    /** The task and the name of the test an input file is of, `<tasks>/<task>/tests/<test>.in`. */
    testOf(file: string): { task: string; test: string } | null {
        const task = this.taskOf(file);
        const name = path.basename(file);
        if (task === null || path.dirname(file) !== path.join(this.taskDirectory(task), 'tests') ||
            !name.endsWith(this.settings.inputExtension)) {
            return null;
        }
        const test = name.slice(0, -this.settings.inputExtension.length);
        return test === '' || test.startsWith('.') ? null : { task, test };
    }

    /**
     * The project a directory is, or null. One with `language=rust`, `language=cpp` or `language=python`
     * in its chelper.properties is a project of that language, if it has the manifest of one. One
     * without that file is taken for a Rust project, with the default settings, if it is laid out as
     * those say.
     */
    static detect(root: string): Workspace | null {
        const text = readOrNull(path.join(root, SETTINGS_FILE), PROPERTIES_ENCODING);
        if (text === null) {
            const manifest = readOrNull(path.join(root, 'Cargo.toml'));
            const settings = new Settings(LANGUAGES[0]);
            return manifest !== null && manifest.includes('[workspace]') &&
                isFile(path.join(root, settings.templatesDirectory, 'main.rs')) ? new Workspace(root, settings) : null;
        }
        const properties = new Properties(text);
        const named = language(properties.get('language'));
        if (named === undefined || !isFile(path.join(root, named.manifest))) {
            return null;
        }
        return new Workspace(root, new Settings(named, properties));
    }
}
