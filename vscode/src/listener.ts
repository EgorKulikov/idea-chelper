import * as http from 'http';

/**
 * Listens on a local port for tasks sent by the browser. Competitive Companion
 * (https://github.com/jmerle/competitive-companion) posts them to the port of CHelper out of the box.
 */
export class Listener {
    private server: http.Server | undefined;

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
        return new Promise(resolve => {
            const server = http.createServer((request, response) => {
                const chunks: Buffer[] = [];
                let size = 0;
                request.on('data', (chunk: Buffer) => {
                    size += chunk.length;
                    if (size > 16 * 1024 * 1024) {
                        request.destroy();
                    } else {
                        chunks.push(chunk);
                    }
                });
                request.on('end', () => {
                    response.writeHead(200);
                    response.end();
                    const task = parseTask(Buffer.concat(chunks).toString('utf8'));
                    if (task !== null) {
                        this.receive(task);
                    }
                });
                request.on('error', () => undefined);
            });
            server.once('error', () => resolve(false));
            server.listen(port, '127.0.0.1', () => {
                this.server = server;
                resolve(true);
            });
        });
    }

    stop(): void {
        this.server?.close();
        this.server?.closeAllConnections?.();
        this.server = undefined;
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
