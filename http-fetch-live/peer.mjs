// Native peers used by the same Kotlin/JS and WasmJS tests.

export function exit(code) {
    if (typeof Deno !== 'undefined') Deno.exit(code)
    else process.exit(code)
}

export function closePeer(server) {
    server.close()
}

let connections = 0
export function mark(server) {
    server.on('connection', () => { connections++ })
}

export function marked() {
    return connections
}

export function trustOnNode(ca) {
    const tls = process.getBuiltinModule('node:tls');
    // What the process trusted at first: 'default' says what it trusts now, the CA of a test included.
    globalThis.trustedAtFirst ??= tls.getCACertificates('default');
    tls.setDefaultCACertificates(ca === null ? globalThis.trustedAtFirst : [...globalThis.trustedAtFirst, ca]);
}

export function http2Fetch(origin, ca) {
    const http2 = process.getBuiltinModule('node:http2');
    // A session for each origin: a request can say where it goes.
    const sessions = new Map();
    const connected = (to) => {
        let session = sessions.get(to);
        if (session === undefined || session.closed || session.destroyed) {
            session = http2.connect(to, { ca });
            session.on('error', () => {});
            sessions.set(to, session);
        }
        return session;
    };
    const fetch = (url, init) => new Promise((resolve, reject) => {
        const target = new URL(url);
        const headers = { ':method': init.method, ':path': target.pathname + target.search, ':authority': target.host };
        const given = Array.isArray(init.headers) ? init.headers : [...new Headers(init.headers)];
        for (const [name, value] of given) {
            const key = name.toLowerCase();
            headers[key] = headers[key] === undefined ? value : [].concat(headers[key], value);
        }
        const body = init.body ?? null;
        let stream;
        try { stream = connected(target.origin).request(headers, { endStream: body === null }); } catch (e) { reject(new TypeError(e.message)); return; }
        let answered = false;
        const abort = () => { stream.close(http2.constants.NGHTTP2_CANCEL); if (!answered) reject(new DOMException('aborted', 'AbortError')); };
        if (init.signal) { if (init.signal.aborted) { abort(); return; } init.signal.addEventListener('abort', abort); }
        stream.on('error', (e) => { if (!answered) reject(new TypeError(e.message)); });
        stream.on('close', () => { if (!answered) reject(new TypeError('The stream closed before its response: ' + stream.rstCode)); });
        if (body instanceof Uint8Array) stream.end(body);
        else if (body !== null) (async () => {
            const reader = body.getReader();
            try {
                for (;;) {
                    const { done, value } = await reader.read();
                    if (done) break;
                    if (!stream.write(value)) await new Promise((drained) => stream.once('drain', drained));
                }
                stream.end();
            } catch (e) { stream.close(http2.constants.NGHTTP2_CANCEL); }
        })();
        stream.on('response', (fields) => {
            answered = true;
            const status = fields[':status'];
            const pairs = [];
            for (const [name, value] of Object.entries(fields)) if (!name.startsWith(':')) for (const one of [].concat(value)) pairs.push([name, String(one)]);
            const none = init.method === 'HEAD' || status === 204 || status === 205 || status === 304;
            const readable = none ? null : new ReadableStream({
                start(c) {
                    let left = false;
                    stream.on('data', (chunk) => { if (left) return; stream.pause(); c.enqueue(new Uint8Array(chunk.buffer, chunk.byteOffset, chunk.byteLength)); });
                    // Whole only when the stream closes without an error: Node ends a stream that is reset too.
                    stream.on('close', () => {
                        if (left) return;
                        try { if (stream.rstCode === 0) c.close(); else c.error(new TypeError('The stream was reset: ' + stream.rstCode)); } catch (e) { }
                    });
                    stream.pause();
                    this.leave = () => { left = true; stream.close(http2.constants.NGHTTP2_CANCEL); };
                },
                pull() { stream.resume(); },
                cancel() { this.leave(); },
            }, { highWaterMark: 0 });
            if (none) stream.resume();
            resolve(new Response(readable, { status, headers: pairs }));
        });
    });
    return { fetch, close: () => { for (const session of sessions.values()) session.close(); } };
}

export async function rawBytes(port, bytes) {
    const out = new Uint8Array(bytes.length);
    for (let i = 0; i < bytes.length; i++) out[i] = bytes.charCodeAt(i);
    const text = (chunk) => { let s = ''; for (const b of chunk) s += String.fromCharCode(b); return s; };
    if (typeof Deno !== 'undefined') {
        const connection = await Deno.connect({ hostname: '127.0.0.1', port });
        await connection.write(out);
        const buffer = new Uint8Array(65536);
        let read = '';
        for (;;) {
            const n = await connection.read(buffer).catch(() => null);
            if (n === null) break;
            read += text(buffer.subarray(0, n));
        }
        try { connection.close(); } catch (e) { }
        return read;
    }
    const net = process.getBuiltinModule('node:net');
    return new Promise((resolve) => {
        const socket = net.connect(port, '127.0.0.1', () => socket.write(out));
        let read = '';
        socket.on('data', (chunk) => read += text(chunk));
        socket.on('close', () => resolve(read));
        socket.on('error', () => resolve(read));
    });
}

export async function raw(port, text) {
    if (typeof Deno !== 'undefined') {
        const connection = await Deno.connect({ hostname: '127.0.0.1', port });
        await connection.write(new TextEncoder().encode(text));
        const buffer = new Uint8Array(65536);
        let read = '';
        for (;;) {
            const n = await connection.read(buffer).catch(() => null);
            if (n === null) break;
            read += new TextDecoder().decode(buffer.subarray(0, n));
        }
        try { connection.close(); } catch (e) { }
        return read;
    }
    const net = process.getBuiltinModule('node:net');
    return new Promise((resolve) => {
        const socket = net.connect(port, '127.0.0.1', () => socket.write(text));
        let read = '';
        socket.on('data', (chunk) => read += chunk);
        socket.on('close', () => resolve(read));
        socket.on('error', () => resolve(read));
    });
}

export async function rawTwice(port, first, second, gap) {
    const later = () => new Promise((resolve) => setTimeout(resolve, gap));
    if (typeof Deno !== 'undefined') {
        const connection = await Deno.connect({ hostname: '127.0.0.1', port });
        await connection.write(new TextEncoder().encode(first));
        const writing = later().then(() => connection.write(new TextEncoder().encode(second))).catch(() => {});
        const buffer = new Uint8Array(65536);
        let read = '';
        for (;;) {
            const n = await connection.read(buffer).catch(() => null);
            if (n === null) break;
            read += new TextDecoder().decode(buffer.subarray(0, n));
        }
        await writing;
        try { connection.close(); } catch (e) { }
        return read;
    }
    const net = process.getBuiltinModule('node:net');
    return new Promise((resolve) => {
        const socket = net.connect(port, '127.0.0.1', () => { socket.write(first); later().then(() => { if (!socket.destroyed) socket.write(second); }); });
        let read = '';
        socket.on('data', (chunk) => read += chunk);
        socket.on('close', () => resolve(read));
        socket.on('error', () => resolve(read));
    });
}

export async function formOfTheRuntime(title) {
    const form = new FormData();
    form.append('file', new Blob([new Uint8Array([0, 255, 13, 10, 128])], { type: 'application/octet-stream' }), 'a.bin');
    form.append('title', title);
    form.append('file', new Blob([], { type: 'text/plain' }), 'empty.txt');
    const response = new Response(form);
    let text = response.headers.get('content-type') + '\n';
    for (const b of new Uint8Array(await response.arrayBuffer())) text += String.fromCharCode(b);
    return text;
}

export async function readByTheRuntime(type, bytes) {
    const body = Uint8Array.from(bytes, (c) => c.charCodeAt(0));
    const form = await new Response(body, { headers: { 'content-type': type } }).formData();
    const read = [];
    for (const [name, value] of form) {
        read.push(typeof value === 'string' ? name + '=' + value
            : name + '=' + value.name + ' ' + value.type + ' [' + new Uint8Array(await value.arrayBuffer()).join() + ']');
    }
    return read.join('\n');
}

export async function checkFiles(port) {
    const assert = await import('node:assert/strict');
    const base = 'http://127.0.0.1:' + port + '/public/';
    const page = await fetch(base + 'index.html');
    assert.equal(page.headers.get('content-type'), 'text/html');
    assert.equal(await page.text(), 'héllo'.repeat(30000));
    assert.equal((await fetch(base + 'missing')).status, 404);
}

export async function exercise(port, secure, ca) {
    const { once } = await import('node:events');
    const assert = (await import('node:assert')).strict;
    assert.equal((await fetch('http://127.0.0.1:' + port + '/echo')).status, 400);
    const waiting = new WebSocket('ws://127.0.0.1:' + port + '/wait');
    await once(waiting, 'open');
    waiting.close(1000);
    await once(waiting, 'close');
    const client = new WebSocket('ws://127.0.0.1:' + port + '/echo');
    client.binaryType = 'arraybuffer';
    await once(client, 'open');
    client.send('hello');
    assert.equal((await once(client, 'message'))[0].data, 'hello');
    client.send(new Uint8Array([0, 255, 1]));
    assert.deepEqual([...new Uint8Array((await once(client, 'message'))[0].data)], [0, 255, 1]);
    client.close(1000);
    assert.equal((await once(client, 'close'))[0].code, 1000);

    const http = await import('node:http');
    const refusal = async (path, origin) => {
        const req = http.get({ host: '127.0.0.1', port, path, headers: {
            Upgrade: 'websocket', Connection: 'Upgrade', 'Sec-WebSocket-Version': '13',
            'Sec-WebSocket-Key': 'dGhlIHNhbXBsZSBub25jZQ==', Origin: origin
        } });
        const [res] = await once(req, 'response');
        let body = '';
        for await (const chunk of res) body += chunk;
        return [res.statusCode, body];
    };
    assert.deepEqual(await refusal('/echo', 'https://other.example'), [403, '']);
    assert.deepEqual(await refusal('/secret', 'https://other.example'), [401, 'refused']);

    const http2 = await import('node:http2');
    const session = http2.connect('https://127.0.0.1:' + secure, { ca });
    try {
        const [settings] = await once(session, 'remoteSettings');
        assert.equal(settings.enableConnectProtocol, true);
        const headers = { ':method': 'CONNECT', ':protocol': 'websocket', ':scheme': 'https',
            ':authority': '127.0.0.1:' + secure, ':path': '/echo', 'sec-websocket-version': '13' };
        const rejected = session.request({ ...headers, origin: 'https://other.example' });
        assert.equal((await once(rejected, 'response'))[0][':status'], 403);
        rejected.close();
        const secret = session.request({ ...headers, ':path': '/secret' });
        assert.equal((await once(secret, 'response'))[0][':status'], 401);
        let denial = '';
        for await (const chunk of secret) denial += chunk;
        assert.equal(denial, 'refused');
        secret.end();
        const stream = session.request(headers);
        const [response] = await once(stream, 'response');
        assert.equal(response[':status'], 200);
        assert.equal(response['sec-websocket-accept'], undefined);
        // RFC 6455, 5.2–5.5. Client frames are masked even inside an HTTP/2 stream.
        const frame = (type, data) => {
            const mask = [1, 2, 3, 4];
            return Buffer.from([type, 128 + data.length, ...mask, ...data.map((b, i) => b ^ mask[i % 4])]);
        };
        const check = async (out, expected) => {
            stream.write(out);
            let bytes = [];
            while (bytes.length < expected.length) bytes.push(...(await once(stream, 'data'))[0]);
            assert.deepEqual(bytes, expected);
        };
        await check(Buffer.concat([frame(1, [97]), frame(128, [98])]), [129, 2, 97, 98]);
        await check(frame(130, [0, 255]), [130, 2, 0, 255]);
        await check(frame(137, [42]), [138, 1, 42]);
        const other = session.request({ ':path': '/method' });
        let body = '';
        for await (const chunk of other) body += chunk;
        assert.equal(body, 'GET');
        await check(frame(136, [3, 232]), [136, 2, 3, 232]);
        stream.end();
    } finally {
        session.destroy();
    }
}

export async function refusingPeer(http2) {
    const { once } = await import('node:events');
    const server = http2
        ? (await import('node:http2')).createServer({ settings: { enableConnectProtocol: true } })
        : (await import('node:http')).createServer();
    if (http2) server.on('stream', stream => {
        stream.on('error', () => stream.destroy());
        stream.respond({ ':status': 401, 'dpop-nonce': ['one', 'two'] });
    });
    else server.on('upgrade', (req, socket) => {
        socket.on('error', () => socket.destroy());
        socket.on('end', () => socket.destroy());
        const code = req.url === '/invalid' ? 600 : 401;
        socket.write('HTTP/1.1 ' + code + ' Refused\r\nDPoP-Nonce: one\r\nDPoP-Nonce: two\r\n\r\n');
    });
    server.listen(0, '127.0.0.1');
    await once(server, 'listening');
    return server;
}

export async function rawServer(enabled) {
    const { createServer } = await import('node:http2');
    const { once } = await import('node:events');
    const server = createServer({ settings: { enableConnectProtocol: enabled } });
    server.on('stream', (stream, headers) => {
        stream.on('error', () => stream.destroy());
        if (headers[':method'] !== 'CONNECT' || headers[':protocol'] !== 'websocket')
            return stream.close();
        const name = headers[':path'].slice(1);
        if (name !== 'mask') {
            stream.respond({ ':status': 200, [name]: 'not-offered' });
            return stream.end();
        }
        stream.respond({ ':status': 200 });
        const bytes = [];
        stream.on('data', chunk => {
            bytes.push(...chunk);
            if (bytes.length >= 2 && (bytes[0] !== 129 || bytes[1] !== 129)) return stream.close();
            if (bytes.length < 7) return;
            if ((bytes[2] ^ bytes[6]) !== 97) return stream.close();
            stream.removeAllListeners('data');
            stream.end(Buffer.from([129, 2, 111, 107, 136, 2, 3, 232]));
        });
    });
    server.listen(0, '127.0.0.1');
    await once(server, 'listening');
    return server;
}
