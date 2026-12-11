/**
 * A .properties file, the format of chelper.properties: read the way Java reads one, and changed in
 * place, so that what else the file holds (a comment, a key of another tool) stays as it is.
 */
export class Properties {
    private lines: string[];
    private values = new Map<string, string>();
    private where = new Map<string, number>();
    private until = new Map<string, number>();

    constructor(text = '') {
        this.lines = text.split(/\r?\n/);
        if (this.lines.length > 0 && this.lines[this.lines.length - 1] === '') {
            this.lines.pop();
        }
        for (let i = 0; i < this.lines.length; i++) {
            const start = i;
            let line = this.lines[i].replace(/^[ \t\f]+/, '');
            if (line === '' || line[0] === '#' || line[0] === '!') {
                continue;
            }
            // a line that ends with an odd number of backslashes goes on in the next one
            while (/(^|[^\\])(\\\\)*\\$/.test(line) && i + 1 < this.lines.length) {
                line = line.slice(0, -1) + this.lines[++i].replace(/^[ \t\f]+/, '');
            }
            let at = 0;
            while (at < line.length && !/[=: \t\f]/.test(line[at])) {
                at += line[at] === '\\' ? 2 : 1;
            }
            const key = unescape(line.slice(0, at));
            const rest = line.slice(at).replace(/^[ \t\f]*[=:]?[ \t\f]*/, '');
            this.values.set(key, unescape(rest));
            this.where.set(key, start);
            this.until.set(key, i);
        }
    }

    has(key: string): boolean {
        return this.values.has(key);
    }

    get(key: string, fallback = ''): string {
        return this.values.get(key) ?? fallback;
    }

    set(key: string, value: string): void {
        this.values.set(key, value);
        const line = escape(key, true) + '=' + escape(value, false);
        const at = this.where.get(key);
        if (at === undefined) {
            this.where.set(key, this.lines.length);
            this.lines.push(line);
        } else {
            this.lines[at] = line;
            // the lines it went on in are gone
            for (let rest = at + 1; rest <= (this.until.get(key) ?? at); rest++) {
                this.lines[rest] = '\u0000';
            }
            this.until.set(key, at);
        }
    }

    toString(): string {
        return this.lines.filter(line => line !== '\u0000').map(line => line + '\n').join('');
    }
}

function unescape(text: string): string {
    return text.replace(/\\(u[0-9a-fA-F]{4}|.)/g, (_, what: string) => {
        if (what.length === 5) {
            return String.fromCharCode(parseInt(what.slice(1), 16));
        }
        return ({ t: '\t', n: '\n', r: '\r', f: '\f' } as Record<string, string>)[what] ?? what;
    });
}

function escape(text: string, key: boolean): string {
    let result = '';
    for (let i = 0; i < text.length; i++) {
        const c = text[i];
        const code = c.charCodeAt(0);
        if (c === '\\') {
            result += '\\\\';
        } else if (c === '\n') {
            result += '\\n';
        } else if (c === '\r') {
            result += '\\r';
        } else if (c === '\t') {
            result += '\\t';
        } else if (c === ' ' && (key || i === 0)) {
            result += '\\ ';
        } else if (key && /[=:#!]/.test(c)) {
            result += '\\' + c;
        } else if (code < 0x20 || code > 0x7e) {
            // Java reads the file as Latin-1
            result += '\\u' + code.toString(16).padStart(4, '0');
        } else {
            result += c;
        }
    }
    return result;
}
