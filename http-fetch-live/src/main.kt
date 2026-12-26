@file:OptIn(ExperimentalWasmJsInterop::class)

import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resourceScope
import http.Certificate
import http.HttpClient
import http.Content
import http.Endpoint
import http.Field
import http.HttpHandler
import http.MediaType
import http.Method.GET
import http.Method.CONNECT
import http.Method.POST
import http.Multipart
import http.Pair
import http.Parts
import http.Request
import http.Response
import http.Scheme
import http.Section
import http.Status
import http.Upload
import http.decodeToString
import http.engine.BytesContract
import http.engine.WebSocketContract
import http.engine.EndpointsContract
import http.engine.SocketContract
import http.engine.TestCertificates
import http.engine.TlsContract
import http.fetch.denoServer
import http.fetch.fetchClient
import http.fetch.nodeServer
import http.form
import http.multipart
import http.multipartStream
import http.ok
import http.routes
import http.server
import http.text
import http.toByteString
import http.webSocket
import http.WebSocketMessage.Text
import kotlin.coroutines.CoroutineContext
import kotlin.js.Promise
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.await
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString
import kotlinx.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

// The tests of every engine with a network between the client and the server: `fetch`, and the server of the runtime that runs this.
// The toolchain runs the tests of a Wasm module in a browser, where nothing can listen. So this is a program:
//
//     ./kotlin build -m http-fetch-live
//     npm install --prefix build/tasks/_http-fetch-live_buildWasmJsAppWasmJsDebug --no-save --ignore-scripts ws@8.23.4
//     node build/tasks/_http-fetch-live_buildWasmJsAppWasmJsDebug/http-fetch-live.mjs
//     deno run --allow-net --allow-read build/tasks/_http-fetch-live_buildWasmJsAppWasmJsDebug/http-fetch-live.mjs
//
// Also exercise RFC 8441 through Deno's node:http2. Reading the test process's trusted CAs
// needs --allow-sys. The Node TLS API and ws each consult an environment variable.
//
//     deno run --node-modules-dir=manual --allow-sys --allow-env=NODE_USE_SYSTEM_CA,WS_NO_BUFFER_UTIL \
//       --allow-net --allow-read build/tasks/_http-fetch-live_buildWasmJsAppWasmJsDebug/http-fetch-live.mjs --node-http2

private fun runtime(): String = js("(typeof Deno !== 'undefined' ? 'Deno ' + Deno.version.deno : 'Node ' + process.versions.node)")

private fun isDeno(): Boolean = js("typeof Deno !== 'undefined'")

private fun exit(code: Int): Unit = js("void (typeof Deno !== 'undefined' ? Deno.exit(code) : process.exit(code))")

private val deno = isDeno()
private fun nodeHttp2(): Boolean = js("typeof Deno === 'undefined' || Deno.args.includes('--node-http2')")

private fun knownToNode(method: String): Boolean = js("process.getBuiltinModule('node:http').METHODS.includes(method)")

private class Engine : SocketContract() {
    // Node's parser (llhttp) knows a fixed list of methods, `http.METHODS`, and answers 400 to any other. Deno takes any token.
    override val methods = if (deno) super.methods else super.methods.filter { knownToNode(it.name) }
    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A =
        resourceScope {
            val server = if (deno) denoServer(handler, host = "127.0.0.1", context = context) else nodeServer(handler, host = "127.0.0.1", context = context)
            block(fetchClient("http://127.0.0.1:${server.port}"))
        }

    override suspend fun <A> toNobody(block: suspend (HttpClient) -> A): A {
        // A port that was free a moment ago: a server had it, and has stopped.
        val port = resourceScope { (if (deno) denoServer({ Response(Status.NoContent) }, host = "127.0.0.1") else nodeServer({ Response(Status.NoContent) }, host = "127.0.0.1")).port }
        return block(fetchClient("http://127.0.0.1:$port"))
    }
}

// What the client trusts, for the tests of TLS. Node's `fetch` trusts the CAs of the process, so they are changed for a test
// and back; Deno's takes a client of its own, which trusts the CA of the tests besides the system's.
private fun trustOnNode(ca: String?): Unit = js(
    """void (() => {
        const tls = process.getBuiltinModule('node:tls');
        // What the process trusted at first: 'default' says what it trusts now, the CA of a test included.
        globalThis.trustedAtFirst ??= tls.getCACertificates('default');
        tls.setDefaultCACertificates(ca === null ? globalThis.trustedAtFirst : [...globalThis.trustedAtFirst, ca]);
    })()""",
)

private fun fetchTrustingOnDeno(ca: String): JsAny = js(
    "(() => { const client = Deno.createHttpClient({ caCerts: [ca] }); return (input, init) => fetch(input, { ...init, client }); })()",
)

private class Tls : TlsContract() {
    override suspend fun <A> servedOverTls(handler: HttpHandler, certificate: Certificate, trusted: Boolean, block: suspend (HttpClient) -> A): A =
        resourceScope {
            val server = if (deno) denoServer(handler, host = "127.0.0.1", tls = certificate) else nodeServer(handler, host = "127.0.0.1", tls = certificate)
            val origin = "https://127.0.0.1:${server.port}"
            if (deno) block(fetchClient(origin, if (trusted) fetchTrustingOnDeno(TestCertificates.authority) else null))
            else try {
                trustOnNode(if (trusted) TestCertificates.authority else null)
                block(fetchClient(origin))
            } finally {
                trustOnNode(null)
            }
        }
}

/**
 * A `fetch` over `node:http2`, for the tests: Node's own speaks HTTP/1.1 only. One session to [origin], which trusts the CA of the tests;
 * it fails a request when the server does not speak HTTP/2. It is full duplex: the response is handed over while the request is sent.
 */
private fun http2Fetch(origin: String, ca: String): JsAny = js(
    """(() => {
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
    })()""",
)

private fun closeFetch(fetch: JsAny): Unit = js("fetch.close()")

/** All that an engine does, with Node's server over HTTP/2: TLS, a client that offers only `h2`, and a server that offers `http/1.1` too. */
private class Http2 : SocketContract() {
    override val scheme: Scheme = Scheme.Https
    override val methods = super.methods.filter { knownToNode(it.name) }

    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A = resourceScope {
        val server = nodeServer(handler, host = "127.0.0.1", context = context, tls = TestCertificates.localhost)
        val origin = "https://127.0.0.1:${server.port}"
        val fetch = install({ http2Fetch(origin, TestCertificates.authority) }) { fetch, _ -> closeFetch(fetch) }
        block(fetchClient(origin, fetch))
    }

    override suspend fun <A> toNobody(block: suspend (HttpClient) -> A): A = resourceScope {
        val port = resourceScope { nodeServer({ Response(Status.NoContent) }, host = "127.0.0.1", tls = TestCertificates.localhost).port }
        val origin = "https://127.0.0.1:$port"
        val fetch = install({ http2Fetch(origin, TestCertificates.authority) }) { fetch, _ -> closeFetch(fetch) }
        block(fetchClient(origin, fetch))
    }
}

/** Writes [bytes], one byte for each character, to a connection to [port], and reads until the server closes it, one character for each byte. */
private fun rawBytes(port: Int, bytes: String): Promise<JsString> = js(
    """(async () => {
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
    })()""",
)

/** Bytes that no client of ours sends, on a socket of its own (issue 41, layer 4). */
private class Bytes : BytesContract() {
    override suspend fun <A> listening(handler: HttpHandler, block: suspend (port: Int) -> A): A = resourceScope {
        block((if (deno) denoServer(handler, host = "127.0.0.1").port else nodeServer(handler, host = "127.0.0.1").port).number)
    }

    override suspend fun exchange(port: Int, bytes: String): String = rawBytes(port, bytes).await<JsString>().toString()

    // docs/engines.md, 8.1: Node's parser refuses a byte past ASCII in a target. Deno hands on its WHATWG URL alone.
    override val differences: Map<String, String> = if (!deno) mapOf(
        "raw UTF-8 in the path" to "refused 400",
        "raw UTF-8 in the query" to "refused 400",
    ) else mapOf(
        "a fragment" to "[a] ? http://x.example",
        "a dot segment" to "[a, b] ? http://x.example",
        "a dot-dot segment" to "[b] ? http://x.example",
        "an escaped dot-dot segment" to "[b] ? http://x.example",
        "a backslash" to "[a, b] ? http://x.example",
        "an IDN host as UTF-8" to "[] ? http://xn--caf-dma.example",
        "a host with userinfo" to "[] ? http://x.example",
        "no host" to "[] ? null",
    )
}

private class Endpoints : EndpointsContract() {
    override suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A = resourceScope {
        val server = if (deno) denoServer(handler, host = "127.0.0.1") else nodeServer(handler, host = "127.0.0.1")
        block(fetchClient("http://127.0.0.1:${server.port}"))
    }
}

/** Writes [text] to a connection to [port], and reads until the server closes it. */
private fun raw(port: Int, text: String): Promise<JsString> = js(
    """(async () => {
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
    })()""",
)

/** Writes [first] to a connection to [port], and [second] [gap] milliseconds later, and reads until the server closes it. */
private fun rawTwice(port: Int, first: String, second: String, gap: Int): Promise<JsString> = js(
    """(async () => {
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
    })()""",
)

/**
 * A request that arrives on a kept connection while the server stops is answered, or is not taken: it is not cut off
 * after the exchanges that were there when the server began to stop (S2).
 */
@OptIn(DelicateCoroutinesApi::class)
private fun givesGraceToARequestThatArrivesWhileStopping(): TestResult = runTest {
    val first = CompletableDeferred<Unit>()
    // Out of the virtual time of `runTest`, where the grace of the server would pass at once.
    val answer = withContext(Dispatchers.Default) { resourceScope {
        val port = serve({ request ->
            if (request.path.last() == "1") first.complete(Unit)
            delay(300.milliseconds)
            Response(Status.Ok, body = Content("<${request.path.last()}>"))
        }).port.number
        val answer = rawTwice(port, "GET /n/1 HTTP/1.1\r\nHost: x\r\n\r\n", "GET /n/2 HTTP/1.1\r\nHost: x\r\n\r\n", 150)
        first.await()
        answer
        // The server stops here, with the first request being answered and the second one on its way.
    } }.await<JsString>().toString()
    check("<1>" in answer) { answer }
    check(" 503 " !in answer) { answer }
}

private suspend fun ResourceScope.serve(handler: HttpHandler) =
    if (deno) denoServer(handler, host = "127.0.0.1") else nodeServer(handler, host = "127.0.0.1")

/**
 * A target in the absolute form is read with its own scheme and host (RFC 9112, 3.2.2 and 3.3). Any other target that is not a path does not reach the handler (S13). Deno gives `OPTIONS *` a URL whose
 * path is an asterisk, which cannot be told from a request for that path: on Deno it reaches the handler, as the path `["*"]`.
 */
private fun readsTheAbsoluteFormAndRefusesOtherTargets(): TestResult = runTest {
    val called = ArrayList<Pair<List<String>, String?>>()
    resourceScope {
        val port = serve({ request -> called += request.path to request.origin?.toString(); Response(Status.Ok) }).port.number
        val absolute = raw(port, "GET http://elsewhere.example/x HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n").await<JsString>().toString()
        check(absolute.startsWith("HTTP/1.1 200")) { absolute }
        val secure = raw(port, "GET https://elsewhere.example/x HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n").await<JsString>().toString()
        check(secure.startsWith("HTTP/1.1 200")) { secure }
        val asterisk = raw(port, "OPTIONS * HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n").await<JsString>().toString()
        if (!deno) check(asterisk.startsWith("HTTP/1.1 400")) { asterisk }
        val path = raw(port, "GET /x HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n").await<JsString>().toString()
        check(path.startsWith("HTTP/1.1 200")) { path }
    }
    val expected = [["x"] to "http://elsewhere.example", ["x"] to "https://elsewhere.example"] +
        (if (deno) listOf(["*"] to "http://x") else emptyList()) + listOf(["x"] to "http://x")
    check(called == expected) { "$called" }
}

private fun impatient(): JsAny = js("({ headersTimeout: 200, requestTimeout: 200, connectionsCheckingInterval: 50 })")

private fun mark(server: JsAny): Unit = js("void (server.on('connection', () => { globalThis.connectionsSeen = (globalThis.connectionsSeen ?? 0) + 1; }))")

private fun marked(): Int = js("globalThis.connectionsSeen ?? 0")

private fun listening(): JsAny = js("({ port: 1, onListen() { globalThis.listenedByOption = true; } })")

private fun listened(): Boolean = js("globalThis.listenedByOption === true")

/** The options of the runtime reach it, and the port stays the one that the function was given. */
private fun takesTheOptionsOfTheRuntime(): TestResult = runTest {
    resourceScope {
        val handler: HttpHandler = { Response(Status.Ok) }
        if (deno) {
            val server = denoServer(handler, host = "127.0.0.1", options = listening())
            check(listened() && server.port.number != 1) { "${listened()} ${server.port}" }
        } else {
            val port = nodeServer(handler, host = "127.0.0.1", options = impatient(), configure = ::mark).port.number
            val answer = raw(port, "GET /x HTTP/1.1\r\nHost: x\r\n").await<JsString>().toString()
            check(answer.startsWith("HTTP/1.1 408")) { answer }
            check(marked() == 1) { "${marked()}" }
        }
    }
}

/**
 * Writes [text] to a connection of TLS to [port] that offers only HTTP/1.1, and reads until the server closes it. The answer is what was read,
 * a space, and how many milliseconds after the write the connection closed.
 */
private fun rawTls(port: Int, text: String): Promise<JsString> = js(
    """new Promise((resolve) => {
        const tls = process.getBuiltinModule('node:tls');
        let read = '';
        let wrote = 0;
        const socket = tls.connect({ host: '127.0.0.1', port, rejectUnauthorized: false, ALPNProtocols: ['http/1.1'] }, () => { socket.write(text); wrote = Date.now(); });
        socket.on('data', (chunk) => read += chunk);
        socket.on('close', () => resolve(read + ' ' + (Date.now() - wrote)));
        socket.on('error', () => {});
    })""",
)

private fun idleFor(milliseconds: Int): JsAny = js("({ keepAliveTimeout: milliseconds })")

/**
 * Node's server of HTTP/2 hands a client of HTTP/1.1 over TLS to `node:http`, and takes its limits from its properties: they are given there, the
 * one between requests included, which it does not have by itself.
 */
private fun holdsAClientOfHttp1OverTlsToTheLimitsOfNode(): TestResult = runTest {
    withContext(Dispatchers.Default) {
        resourceScope {
            val handler: HttpHandler = { Response(Status.Ok, body = Content("ok")) }
            val slow = nodeServer(handler, host = "127.0.0.1", tls = TestCertificates.localhost, options = impatient()).port.number
            val half = rawTls(slow, "GET /x HTTP/1.1\r\nHost: x\r\n").await<JsString>().toString()
            check(half.startsWith("HTTP/1.1 408")) { half }
            val idle = nodeServer(handler, host = "127.0.0.1", tls = TestCertificates.localhost, options = idleFor(300)).port.number
            val after = rawTls(idle, "GET /x HTTP/1.1\r\nHost: x\r\n\r\n").await<JsString>().toString()
            check(after.startsWith("HTTP/1.1 200") && after.substringAfterLast(' ').toInt() < 3000) { after }
            var kept: JsAny? = null
            nodeServer(handler, host = "127.0.0.1", tls = TestCertificates.localhost, configure = { kept = it })
            check(keepAliveOf(kept!!) == 5000) { "${keepAliveOf(kept!!)}" }
        }
    }
}

private fun keepAliveOf(server: JsAny): Int = js("server.keepAliveTimeout")

/** There is no page here, so a client without an origin has none. */
private fun refusesWithoutAnOrigin(): TestResult = runTest {
    val refused = runCatching { fetchClient()(Request(GET, ["x"])) }.exceptionOrNull()
    check(refused is IllegalArgumentException && "origin" in refused.message!!) { "$refused" }
}

// ───────────── forms, against the `URLSearchParams` and `FormData` of the runtime ─────────────

private const val label = "Café + A&B=~*"
private val binary = ByteString(byteArrayOf(0, -1, 13, 10, -128))

private fun paramsOfTheRuntime(title: String): String =
    js("new URLSearchParams([['title', title], ['tag', ''], ['tag', 'x,y']]).toString()")

/** A form of the runtime: its content type, a line feed, and its body with one character for each byte. */
private fun formOfTheRuntime(title: String): Promise<JsString> = js(
    """(async () => {
        const form = new FormData();
        form.append('file', new Blob([new Uint8Array([0, 255, 13, 10, 128])], { type: 'application/octet-stream' }), 'a.bin');
        form.append('title', title);
        form.append('file', new Blob([], { type: 'text/plain' }), 'empty.txt');
        const response = new Response(form);
        let text = response.headers.get('content-type') + '\n';
        for (const b of new Uint8Array(await response.arrayBuffer())) text += String.fromCharCode(b);
        return text;
    })()""",
)

/** What the runtime reads in a form of [type], whose [bytes] are one character each. A file is its name, its type and its bytes. */
private fun readByTheRuntime(type: String, bytes: String): Promise<JsString> = js(
    """(async () => {
        const body = Uint8Array.from(bytes, (c) => c.charCodeAt(0));
        const form = await new Response(body, { headers: { 'content-type': type } }).formData();
        const read = [];
        for (const [name, value] of form) {
            read.push(typeof value === 'string' ? name + '=' + value
                : name + '=' + value.name + ' ' + value.type + ' [' + new Uint8Array(await value.arrayBuffer()).join() + ']');
        }
        return read.join('\n');
    })()""",
)

/** Our reader and writer could be wrong in the same way, so the other side here is not ours. */
private fun writesTheFormOfUrlSearchParams(): TestResult = runTest {
    val save = Endpoint(POST, "drafts", ok(text())) { form(Parts.Pair(Field.string("title"), Field.string("tag").list())) }
    val written = save.encode(label to ["", "x,y"]).body.decodeToString()
    val expected = paramsOfTheRuntime(label)
    check(written == expected) { "$written is not $expected" }
}

private fun exchangesUploadsWithFormData(): TestResult = runTest {
    val whole = Endpoint(POST, "upload", ok(text())) { multipart(Parts.Pair(Field.string("title"), Field.file("file").list())) }
    val streamed = Endpoint(POST, "upload", ok(text())) { multipartStream() }
    val files = [
        Upload("a.bin", MediaType.Application.OctetStream, binary),
        Upload("empty.txt", MediaType.Text.Plain, ByteString()),
    ]

    // Written by the runtime and read by us, as a record and one section at a time.
    val [type, sent] = formOfTheRuntime(label).await<JsString>().toString().split('\n', limit = 2)
    val request = Request(POST, ["upload"], headers = ["Content-Type" to type], body = Content(ByteString(ByteArray(sent.length) { sent[it].code.toByte() })))
    var record: Pair<String, List<Upload>>? = null
    val answer = HttpClient(routes(whole.server { record = it; "read" }))(request)
    check(answer.status == Status.Ok) { "${answer.status}: ${answer.body.decodeToString()}" }
    check(record == label to files) { "$record" }
    val sections = ArrayList<Upload>()
    val each = HttpClient(routes(streamed.server { parts ->
        parts.forEachPart { sections += Upload(it.filename ?: it.name, it.mediaType, Content(it.bytes).toByteString()) }
        "read"
    }))(request)
    check(each.status == Status.Ok) { "${each.status}: ${each.body.decodeToString()}" }
    check(sections == [files[0], Upload("title", null, label.encodeToByteString()), files[1]]) { "$sections" }

    // Written by us, both ways, and read by the runtime.
    suspend fun read(request: Request): Set<String> {
        val body = request.body.toByteString()
        val bytes = CharArray(body.size) { (body[it].toInt() and 0xff).toChar() }.concatToString()
        return readByTheRuntime(request.headers["Content-Type"]!!, bytes).await<JsString>().toString().lines().toSet()
    }
    val expected: Set<String> = ["title=$label", "file=a.bin application/octet-stream [0,255,13,10,128]", "file=empty.txt text/plain []"]
    val fromRecord = read(whole.encode(label to files))
    check(fromRecord == expected) { "$fromRecord" }
    val fromStream = read(streamed.encode(Multipart(
        Section("file", files[0].filename, files[0].mediaType, flowOf(binary)),
        Section("title", null, null, flowOf(label.encodeToByteString())),
        Section("file", files[1].filename, files[1].mediaType, flowOf(ByteString())),
    )))
    check(fromStream == expected) { "$fromStream" }
}

/** The tests of [SocketContract] with [e], each named with [prefix]. */
private fun contract(e: SocketContract, prefix: String): List<Pair<String, () -> TestResult>> = [
        "events arrive before the next event is produced" to e::`events arrive before the next event is produced`,
        "leaving an event stream cancels its producer" to e::`leaving an event stream cancels its producer`,
        "a request arrives as it was sent" to e::`a request arrives as it was sent`,
        "a form keeps its text separate from the query of the same name" to e::`a form keeps its text separate from the query of the same name`,
        "bounded and streaming uploads carry the same binary file across engine buffers" to e::`bounded and streaming uploads carry the same binary file across engine buffers`,
        "a multipart file is read before its producer finishes" to e::`a multipart file is read before its producer finishes`,
        "a request with awkward parts arrives as it was sent" to e::`a request with awkward parts arrives as it was sent`,
        "a response arrives as it was sent" to e::`a response arrives as it was sent`,
        "a response with awkward parts arrives as it was sent" to e::`a response with awkward parts arrives as it was sent`,
        "every method arrives and a response to HEAD has no body" to e::`every method arrives and a response to HEAD has no body`,
        "a body of megabytes arrives whole in both directions" to e::`a body of megabytes arrives whole in both directions`,
        "a stream arrives in its order in both directions" to e::`a stream arrives in its order in both directions`,
        "a body arrives whole however it is cut in both directions" to e::`a body arrives whole however it is cut in both directions`,
        "a stream is sent as it is produced" to e::`a stream is sent as it is produced`,
        "a reader that waits holds the writer back" to e::`a reader that waits holds the writer back`,
        "a client that goes away cancels the handler" to e::`a client that goes away cancels the handler`,
        "a client that goes away while its body is unread cancels the handler" to e::`a client that goes away while its body is unread cancels the handler`,
        "a stream of a response that is not as long as it says ends the response" to e::`a stream of a response that is not as long as it says ends the response`,
        "a stream of a request that is not as long as it says fails the call" to e::`a stream of a request that is not as long as it says fails the call`,
        "an empty body on a GET or a HEAD is no body" to e::`an empty body on a GET or a HEAD is no body`,
        "a response of 205 has no content whatever the handler answered" to e::`a response of 205 has no content whatever the handler answered`,
        "a handler that answers 1xx is answered with 500" to e::`a handler that answers 1xx is answered with 500`,
        "a request body that is collected after its response was sent fails" to e::`a request body that is collected after its response was sent fails`,
        "a handler runs on the dispatcher in the context of its server" to e::`a handler runs on the dispatcher in the context of its server`,
        "a context that a handler sets covers its call and not the stream of its response" to e::`a context that a handler sets covers its call and not the stream of its response`,
        "a handler that times out by itself is answered with 500" to e::`a handler that times out by itself is answered with 500`,
        "a body of at most 64 KiB whose length is said arrives whole" to e::`a body of at most 64 KiB whose length is said arrives whole`,
        "a streamed body is collected once" to e::`a streamed body is collected once`,
        "a response of 204 or 304 has no body whatever the handler answered" to e::`a response of 204 or 304 has no body whatever the handler answered`,
        "a stream that its reader leaves is stopped" to e::`a stream that its reader leaves is stopped`,
        "a stream that its block does not read is given back when the block ends" to e::`a stream that its block does not read is given back when the block ends`,
        "a stream that is carried out of its block is over" to e::`a stream that is carried out of its block is over`,
        "a block that is cancelled gives its stream back" to e::`a block that is cancelled gives its stream back`,
        "a response that is asked for whole is read to its end" to e::`a response that is asked for whole is read to its end`,
        "a streamed response that is let go of is given back at once" to e::`a streamed response that is let go of is given back at once`,
        "the stream of a response is collected in the coroutine that called the handler" to e::`the stream of a response is collected in the coroutine that called the handler`,
        "a handler that fails is answered with 500 and the server goes on" to e::`a handler that fails is answered with 500 and the server goes on`,
        "a stream that fails ends the response and the client is told" to e::`a stream that fails ends the response and the client is told`,
        "the headers of the framing are the engine's" to e::`the headers of the framing are the engine's`,
        "a header that is sent twice arrives with both of its values" to e::`a header that is sent twice arrives with both of its values`,
        "a CR or an LF or a NUL in a header never makes another header" to e::`a CR or an LF or a NUL in a header never makes another header`,
        "a header value of Latin-1 arrives as it was sent" to e::`a header value of Latin-1 arrives as it was sent`,
        "requests at the same time are each answered" to e::`requests at the same time are each answered`,
        "a handler is told where its request was sent" to e::`a handler is told where its request was sent`,
        "a handler can ask who is calling" to e::`a handler can ask who is calling`,
        "a request that says where it goes is sent there and not where its client was told" to e::`a request that says where it goes is sent there and not where its client was told`,
        "a connection is used again for a request after the one it was opened for" to e::`a connection is used again for a request after the one it was opened for`,
        "nobody who listens is a connection that failed" to e::`nobody who listens is a connection that failed`,
        "a request that is sent slowly is echoed whole" to e::`a request that is sent slowly is echoed whole`,
        "a request goes on as its response is read" to e::`a request goes on as its response is read`,
        "a request whose stream fails before its response fails the call with its exception" to e::`a request whose stream fails before its response fails the call with its exception`,
        "a request whose stream fails after its response began fails the response with its exception" to e::`a request whose stream fails after its response began fails the response with its exception`,
        "the stream of a request is read in the context of its call" to e::`the stream of a request is read in the context of its call`,
        "a server refuses a job in its context" to e::`a server refuses a job in its context`,
].map { [name, test] -> prefix + name to test }

private class Sockets(private val http2: Boolean) : WebSocketContract() {
    override val method = if (http2) CONNECT else GET

    override suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A = resourceScope {
        val server = if (deno && !http2) denoServer(handler, host = "127.0.0.1")
        else nodeServer(handler, host = "127.0.0.1", webSockets = true, tls = if (http2) TestCertificates.localhost else null)
        if (http2) trustOnNode(TestCertificates.authority)
        try {
            val scheme = if (http2) "https" else "http"
            block(fetchClient("$scheme://127.0.0.1:${server.port}", nodeHttp2WebSockets = http2))
        } finally {
            if (http2) trustOnNode(null)
        }
    }

    fun cancelHandshake(): TestResult = runTest {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        served({
            started.complete(Unit)
            try { awaitCancellation() } finally { stopped.complete(Unit) }
        }) { client ->
            val call = launch { client.webSocket(Request(GET, ["pending"])) { error("Unexpected handshake") } }
            started.await()
            call.cancelAndJoin()
            stopped.await()
        }
    }

    fun headers(): TestResult = runTest {
        val visited = mutableListOf<String>()
        served({ request ->
            visited.add(request.path.single())
            when {
                request.headers["Authorization"] != "Bearer test" -> Response(Status.Unauthorized)
                request.path == ["redirect"] -> Response(Status.Found, ["Location" to "/echo"])
                else -> webSocket { send(Text("ok")) }
            }
        }) { client ->
            val request = Request(GET, ["echo"], headers = ["Authorization" to "Bearer test"])
            assertEquals(Text("ok"), client.webSocket(request) { receive() })
            assertFailsWith<IOException> { client.webSocket(request.copy(path = ["redirect"])) { error("Redirected") } }
            assertEquals(["echo", "redirect"], visited)
        }
    }
}

private fun sockets(e: Sockets, prefix: String): List<Pair<String, () -> TestResult>> = listOf(
    *(if (nodeHttp2()) ["DPoP proof and nonce retry" to e::`a bound token signs each handshake and retries one nonce challenge`] else emptyArray()),
    "headers reach the peer and redirects are refused" to e::headers,
    "a typed socket authenticates before accepting a room" to e::`a typed socket authenticates before accepting a room`,
    "cancelling during the handshake releases the peer" to e::cancelHandshake,
    "a socket carries text and binary messages in both directions" to e::`a socket carries text and binary messages in both directions`,
    "a refused handshake never opens the socket" to e::`a refused handshake never opens the socket`,
    "a client enforces its incoming message limit" to e::`a client enforces its incoming message limit`,
    "cancelling a client releases its peer" to e::`cancelling a client releases its peer`,
    "a failed block releases its peer and keeps its failure" to e::`a failed block releases its peer and keeps its failure`,
).map { [name, test] -> prefix + name to test }

@OptIn(DelicateCoroutinesApi::class)
fun main() {
    val engine = Engine()
    val endpoints = Endpoints()
    val tls = Tls()
    val bytes = Bytes()
    val tests: List<Pair<String, () -> TestResult>> = listOf(
        "gzip Brotli and Zstandard" to ::compressionTests,
        *sockets(Sockets(false), "WebSocket: ").toTypedArray(),
        *(if (nodeHttp2()) sockets(Sockets(true), "WebSocket over HTTP/2: ").toTypedArray() else emptyArray()),
        *(if (nodeHttp2()) ["HTTP/2 client against a raw peer" to ::rawSocketPeer] else emptyArray()),
        *(if (deno) emptyArray() else ["WebSockets on HTTP/1.1 and HTTP/2" to ::nodeWebSockets]),
        *(if (deno) emptyArray() else ["public files through KotlinX IO" to ::nodeFiles]),
        *contract(engine, "").toTypedArray(),
        *(if (deno) emptyArray() else contract(Http2(), "over HTTP/2: ").toTypedArray()),
        "a client that was given no origin refuses a request that does not say where it goes" to ::refusesWithoutAnOrigin,
        "a form is written as URLSearchParams writes it" to ::writesTheFormOfUrlSearchParams,
        "an upload is exchanged with FormData in both directions" to ::exchangesUploadsWithFormData,
        "a target in the absolute form is read with its own host and any other that is not a path is refused" to ::readsTheAbsoluteFormAndRefusesOtherTargets,
        "a request that arrives while the server stops is answered or not taken" to ::givesGraceToARequestThatArrivesWhileStopping,
        "the options of the runtime reach it" to ::takesTheOptionsOfTheRuntime,
        *(if (deno) emptyArray() else ["a client of HTTP/1.1 over TLS is held to the limits of Node" to ::holdsAClientOfHttp1OverTlsToTheLimitsOfNode]),
        "the client of the server of a function is that function" to endpoints::`the client of the server of a function is that function`,
        "a query and a header that is a list arrive as they were given" to endpoints::`a query and a header that is a list arrive as they were given`,
        "a HEAD is answered by the route of a GET without a body and a DELETE by 405" to endpoints::`a HEAD is answered by the route of a GET without a body and a DELETE by 405`,
        "a stream of values arrives while it is produced" to endpoints::`a stream of values arrives while it is produced`,
        "a stream of bytes is an upload" to endpoints::`a stream of bytes is an upload`,
        "a secured endpoint lets in who its authentication lets in" to endpoints::`a secured endpoint lets in who its authentication lets in`,
        "a body over its limit is refused and the server goes on" to endpoints::`a body over its limit is refused and the server goes on`,
        "a request that cannot be read is told why" to endpoints::`a request that cannot be read is told why`,
        "every engine reads the same bytes the same way" to bytes::`every engine reads the same bytes the same way`,
        "a request over TLS arrives as it was sent and its origin says https" to tls::`a request over TLS arrives as it was sent and its origin says https`,
        "a client does not believe a server whose CA it does not trust" to tls::`a client does not believe a server whose CA it does not trust`,
        "a client does not believe a certificate of another host" to tls::`a client does not believe a certificate of another host`,
    )
    GlobalScope.launch {
        println("${runtime()}: fetch, and the server of the runtime")
        var failed = 0
        for ([name, test] in tests) {
            try {
                test().unsafeCast<Promise<JsAny?>>().await()
                println("passed  $name")
            } catch (e: Throwable) {
                failed++
                println("FAILED  $name\n        ${e.message ?: e}")
            }
        }
        println("${tests.size - failed} passed, $failed failed")
        exit(if (failed == 0) 0 else 1)
    }
}
