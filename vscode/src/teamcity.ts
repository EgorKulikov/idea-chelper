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
