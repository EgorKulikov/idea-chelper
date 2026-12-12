import * as http from 'http';

/** A request is not read past this. */
const MAX_BODY = 16 * 1024 * 1024;

/** What an extension of a browser calls itself: a page cannot. */
const EXTENSION_ORIGINS = ['chrome-extension://', 'moz-extension://', 'safari-web-extension://'];

/**
 * Whether a Host header names this machine by its loopback name: `localhost`, `127.0.0.1` or `[::1]`, with
 * or without a port. A page of another site that has its own name resolve to this machine says that name.
 */
export function isLoopback(host: string): boolean {
    const value = host.trim();
    const bracket = value.indexOf(']');
    const colon = value.indexOf(':');
    const name = value.startsWith('[') ? (bracket === -1 ? value : value.slice(0, bracket)) + ']' : colon === -1 ? value : value.slice(0, colon);
    return name.toLowerCase() === 'localhost' || name === '127.0.0.1' || name === '[::1]';
}

/**
 * What a request is answered with, by its method and its Origin header: 200 if it may hand a task over.
 * A task is posted: any other method is answered 405. A browser says where a request of a page comes
 * from, and a page is not to make tasks: any site that is open could write files into the project that
 * way. So the request has no Origin at all, as one of a program that is not a browser has not, or the
 * Origin of an extension; any other is answered 403. "null", which a page with no origin of its own says,
 * is the Origin of a page. And the request is addressed to this machine by its loopback name: every Host
 * header it has is one, see [isLoopback], or it has none; any other is answered 403 too.
 */
export function answer(method: string | undefined, origin: string | undefined, hosts: string[] = []): 200 | 403 | 405 {
    if (method !== 'POST') {
        return 405;
    }
    if (!hosts.every(isLoopback)) {
        return 403;
    }
    return origin === undefined || EXTENSION_ORIGINS.some(scheme => origin.startsWith(scheme)) ? 200 : 403;
}

/** Every Host header of a request, as they were sent. */
function hostsOf(request: http.IncomingMessage): string[] {
    const result: string[] = [];
    for (let i = 0; i + 1 < request.rawHeaders.length; i += 2) {
        if (request.rawHeaders[i].toLowerCase() === 'host') {
            result.push(request.rawHeaders[i + 1]);
        }
    }
    return result;
}

/**
 * Listens on a local port for tasks sent by the browser. Competitive Companion
 * (https://github.com/jmerle/competitive-companion) posts them to the port of CHelper out of the box.
 * A request that is not a POST (405), or that a web page made or that is addressed to another name than
 * the loopback one of this machine (403), makes nothing: see [answer].
 */
export class Listener {
    /** The server that listens, or the one that is taking the port: there is never more than one. */
    private server: http.Server | undefined;
    /** The start that is under way, shared by all who ask for one meanwhile. */
    private starting: Promise<boolean> | undefined;
    /** Ends when a server that was stopped while it was taking the port has let go of it. */
    private released: Promise<unknown> = Promise.resolve();

    constructor(private readonly receive: (task: Record<string, unknown>) => void) {
    }

    get isListening(): boolean {
        return this.server?.listening === true;
    }

    /** Resolves to whether the listener is on now: the port may be taken, by another window for one. */
    start(port: number): Promise<boolean> {
        if (this.isListening) {
            return Promise.resolve(true);
        }
        if (this.starting !== undefined) {
            return this.starting;
        }
        const server = http.createServer((request, response) => this.serve(request, response));
        // known from this moment, so that stop() has something to stop
        this.server = server;
        const starting: Promise<boolean> = this.released.then(() => new Promise<boolean>(resolve => {
            if (this.server !== server) {
                // stopped before it began
                resolve(false);
                return;
            }
            server.on('error', () => {
                if (this.server === server) {
                    this.server = undefined;
                }
                resolve(false);
            });
            server.listen(port, '127.0.0.1', () => {
                if (this.server === server) {
                    resolve(true);
                } else {
                    // stopped while it was taking the port: it lets go of it, and no task is taken
                    server.close(() => resolve(false));
                }
            });
        })).finally(() => {
            if (this.starting === starting) {
                this.starting = undefined;
            }
        });
        this.starting = starting;
        return starting;
    }

    stop(): void {
        const server = this.server;
        this.server = undefined;
        if (this.starting !== undefined) {
            // the start that is under way ends by itself, see above; the next one waits for the port to be free
            this.released = this.starting.catch(() => undefined);
            this.starting = undefined;
        }
        if (server?.listening) {
            server.close();
            server.closeAllConnections?.();
        }
    }

    private serve(request: http.IncomingMessage, response: http.ServerResponse): void {
        const status = answer(request.method, request.headers.origin, hostsOf(request));
        const allowed = status === 200;
        const chunks: Buffer[] = [];
        let size = 0;
        request.on('data', (chunk: Buffer) => {
            size += chunk.length;
            if (size > MAX_BODY) {
                request.destroy();
            } else if (allowed) {
                chunks.push(chunk);
            }
        });
        request.on('error', () => undefined);
        if (!allowed) {
            // said at once; what the request still sends is read and dropped
            response.writeHead(status, { Connection: 'close', ...(status === 405 ? { Allow: 'POST' } : {}) });
            response.end();
            return;
        }
        request.on('end', () => {
            response.writeHead(200);
            response.end();
            const task = parseTask(Buffer.concat(chunks).toString('utf8'));
            if (task !== null) {
                this.receive(task);
            }
        });
    }
}

/** The task in what the browser sent: Competitive Companion may put a line saying "json" before it. */
export function parseTask(body: string): Record<string, unknown> | null {
    const start = body.indexOf('{');
    if (start === -1) {
        return null;
    }
    try {
        const task = JSON.parse(body.slice(start));
        return typeof task === 'object' && task !== null && !Array.isArray(task) ? task : null;
    } catch {
        return null;
    }
}
