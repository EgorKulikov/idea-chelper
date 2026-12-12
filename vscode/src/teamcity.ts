/**
 * The service messages the testers of a project report their tests with, when CHELPER_TEAMCITY is in
 * their environment: lines like `##teamcity[testFailed name='Test 1' message='Wrong Answer']`.
 */
export interface ServiceMessage {
    kind: string;
    attributes: Record<string, string>;
}

const START = '##teamcity[';

/** The message a line of output is, or null for a line that is just output. */
export function parseMessage(line: string): ServiceMessage | null {
    const from = line.indexOf(START);
    if (from === -1) {
        return null;
    }
    let at = from + START.length;
    const word = /^[A-Za-z0-9_]+/.exec(line.slice(at));
    if (word === null) {
        return null;
    }
    const kind = word[0];
    at += kind.length;
    const attributes: Record<string, string> = {};
    while (at < line.length) {
        while (line[at] === ' ') {
            at++;
        }
        if (line[at] === ']') {
            return { kind, attributes };
        }
        const key = /^([A-Za-z0-9_]+)='/.exec(line.slice(at));
        if (key === null) {
            return null;
        }
        at += key[0].length;
        let value = '';
        while (at < line.length && line[at] !== "'") {
            if (line[at] === '|' && at + 1 < line.length) {
                const next = line[at + 1];
                value += next === 'n' ? '\n' : next === 'r' ? '\r' : next;
                at += 2;
            } else {
                value += line[at++];
            }
        }
        if (at >= line.length) {
            return null;
        }
        at++;
        attributes[key[1]] = value;
    }
    return null;
}

/** The task and the test a stored test is reported with, `chelper-rust://<task>/<test>`. */
export function storedTest(locationHint: string | undefined): { task: string; test: string } | null {
    const found = /^chelper-rust:\/\/(?:\.\/)?(.*)\/([^/]+)$/.exec(locationHint ?? '');
    return found === null ? null : { task: found[1].split('/').pop()!, test: found[2] };
}

/** A line as it is shown: without the colours the testers print in. */
export function plain(line: string): string {
    return line.replace(/\u001B\[[0-9;]*m/g, '');
}

/**
 * How much of what a run printed is kept: this many of its first lines and of its last ones, and no more
 * than this many characters of either. A solution that never ends, and prints as it goes, is run until it
 * is stopped: what it has printed by then must not be all the memory there is.
 */
export const KEPT_LINES = 10000;
export const KEPT_CHARACTERS = 4 * 1024 * 1024;

/** How long a line of a run may be, in characters: what it has beyond that is left out. */
export const LONGEST_LINE = 1024 * 1024;

/**
 * What a run printed, as much of it as is kept: its first lines, and the last ones of the rest. What was
 * between them is counted, and said to have been left out.
 */
export class Printed {
    private readonly first: string[] = [];
    private firstSize = 0;
    /** Whether the first lines are all there will be of them: every line after that is one of the rest. */
    private full = false;
    /** The last lines of the rest, from `lastFrom` on: the ones before it were left out. */
    private last: string[] = [];
    private lastFrom = 0;
    private lastSize = 0;
    /** How many lines were left out. */
    leftOut = 0;

    constructor(private readonly lines = KEPT_LINES, private readonly characters = KEPT_CHARACTERS) {
    }

    /** Takes a line. Returns whether it is one of the first lines, which are kept whatever comes. */
    add(line: string): boolean {
        if (!this.full && this.first.length < this.lines && this.firstSize + line.length <= this.characters) {
            this.first.push(line);
            this.firstSize += line.length;
            return true;
        }
        this.full = true;
        this.last.push(line);
        this.lastSize += line.length;
        while (this.last.length - this.lastFrom > this.lines ||
            (this.lastSize > this.characters && this.last.length > this.lastFrom)) {
            this.lastSize -= this.last[this.lastFrom].length;
            this.last[this.lastFrom++] = '';
            this.leftOut++;
        }
        if (this.lastFrom > this.lines) {
            // the lines that were left out are not kept as empty ones either
            this.last = this.last.slice(this.lastFrom);
            this.lastFrom = 0;
        }
        return false;
    }

    /** The lines that came after the first ones and are kept. */
    rest(): string[] {
        return this.last.slice(this.lastFrom);
    }

    /** What stands for the lines that were left out, where they were; null if none was. */
    note(): string | null {
        return this.leftOut === 0 ? null
            : `... ${this.leftOut} ${this.leftOut === 1 ? 'line' : 'lines'} of the output left out: only the first and the last of what a run prints are kept ...`;
    }

    /** All that is kept, every line ended, with the note where lines were left out. */
    text(): string {
        const note = this.note();
        return [...this.first, ...(note === null ? [] : [note]), ...this.rest()].map(line => line + '\n').join('');
    }
}

/**
 * Makes lines of what a stream gives, piece by piece: `line` is called with every line that was ended,
 * without its `\n` or `\r\n`. A line longer than `longest` is given with what it has up to there and a
 * word that the rest was left out: the rest is not kept while its end is waited for, so a program that
 * prints without ever ending a line does not fill the memory. Returns what takes a piece, and what gives
 * the line that was not ended, once the stream has.
 */
export function lineReader(line: (text: string) => void, longest = LONGEST_LINE): { feed(chunk: string): void; flush(): void } {
    let rest = '';
    // how much of the line that is being read was left out
    let cut = 0;
    const give = () => {
        const text = rest.replace(/\r$/, '');
        const more = cut;
        rest = '';
        cut = 0;
        line(more === 0 ? text : `${text} ... (${more} more ${more === 1 ? 'character' : 'characters'} of this line left out)`);
    };
    return {
        feed(chunk: string): void {
            let from = 0;
            for (;;) {
                const end = chunk.indexOf('\n', from);
                const piece = end === -1 ? chunk.slice(from) : chunk.slice(from, end);
                const room = Math.max(0, longest - rest.length);
                if (piece.length > room) {
                    // the `\r` of a line end is not counted as left out
                    cut += piece.length - room - (end !== -1 && piece.endsWith('\r') ? 1 : 0);
                    rest += piece.slice(0, room);
                } else {
                    rest += piece;
                }
                if (end === -1) {
                    return;
                }
                give();
                from = end + 1;
            }
        },
        flush(): void {
            if (rest !== '' || cut > 0) {
                give();
            }
        },
    };
}
