@file:OptIn(ExperimentalWasmJsInterop::class)

import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resourceScope
import http.Certificate
import http.HttpClient
import http.Content
import http.HttpHandler
import http.Method.GET
import http.Request
import http.Response
import http.Status
import http.engine.EndpointsContract
import http.engine.SocketContract
import http.engine.TestCertificates
import http.engine.TlsContract
import http.fetch.denoServer
import http.fetch.fetchClient
import http.fetch.nodeServer
import kotlin.coroutines.CoroutineContext
import kotlin.js.Promise
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest

// The tests of every engine with a network between the client and the server: `fetch`, and the server of the runtime that runs this.
// The toolchain runs the tests of a Wasm module in a browser, where nothing can listen. So this is a program:
//
//     ./kotlin build -m http-fetch-live
//     node build/tasks/_http-fetch-live_buildWasmJsAppWasmJsDebug/http-fetch-live.mjs
//     deno run --allow-net --allow-read build/tasks/_http-fetch-live_buildWasmJsAppWasmJsDebug/http-fetch-live.mjs

private fun runtime(): String = js("(typeof Deno !== 'undefined' ? 'Deno ' + Deno.version.deno : 'Node ' + process.versions.node)")

private fun isDeno(): Boolean = js("typeof Deno !== 'undefined'")

private fun exit(code: Int): Unit = js("void (typeof Deno !== 'undefined' ? Deno.exit(code) : process.exit(code))")

private val deno = isDeno()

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
    val expected = listOf(listOf("x") to "http://elsewhere.example", listOf("x") to "https://elsewhere.example") +
        (if (deno) listOf(listOf("*") to "http://x") else emptyList()) + listOf(listOf("x") to "http://x")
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

/** There is no page here, so a client without an origin has none. */
private fun refusesWithoutAnOrigin(): TestResult = runTest {
    val refused = runCatching { fetchClient()(Request(GET, listOf("x"))) }.exceptionOrNull()
    check(refused is IllegalArgumentException && "origin" in refused.message!!) { "$refused" }
}

@OptIn(DelicateCoroutinesApi::class)
fun main() {
    val engine = Engine()
    val endpoints = Endpoints()
    val tls = Tls()
    val tests: List<Pair<String, () -> TestResult>> = listOf(
        "a request arrives as it was sent" to engine::`a request arrives as it was sent`,
        "a request with awkward parts arrives as it was sent" to engine::`a request with awkward parts arrives as it was sent`,
        "a response arrives as it was sent" to engine::`a response arrives as it was sent`,
        "a response with awkward parts arrives as it was sent" to engine::`a response with awkward parts arrives as it was sent`,
        "every method arrives and a response to HEAD has no body" to engine::`every method arrives and a response to HEAD has no body`,
        "a body of megabytes arrives whole in both directions" to engine::`a body of megabytes arrives whole in both directions`,
        "a stream arrives in its order in both directions" to engine::`a stream arrives in its order in both directions`,
        "a body arrives whole however it is cut in both directions" to engine::`a body arrives whole however it is cut in both directions`,
        "a stream is sent as it is produced" to engine::`a stream is sent as it is produced`,
        "a reader that waits holds the writer back" to engine::`a reader that waits holds the writer back`,
        "a client that goes away cancels the handler" to engine::`a client that goes away cancels the handler`,
        "a client that goes away while its body is unread cancels the handler" to engine::`a client that goes away while its body is unread cancels the handler`,
        "a stream of a response that is not as long as it says ends the response" to engine::`a stream of a response that is not as long as it says ends the response`,
        "a stream of a request that is not as long as it says fails the call" to engine::`a stream of a request that is not as long as it says fails the call`,
        "an empty body on a GET or a HEAD is no body" to engine::`an empty body on a GET or a HEAD is no body`,
        "a response of 205 has no content whatever the handler answered" to engine::`a response of 205 has no content whatever the handler answered`,
        "a handler that answers 1xx is answered with 500" to engine::`a handler that answers 1xx is answered with 500`,
        "a request body that is collected after its response was sent fails" to engine::`a request body that is collected after its response was sent fails`,
        "a handler runs on the dispatcher in the context of its server" to engine::`a handler runs on the dispatcher in the context of its server`,
        "a context that a handler sets covers its call and not the stream of its response" to engine::`a context that a handler sets covers its call and not the stream of its response`,
        "a handler that times out by itself is answered with 500" to engine::`a handler that times out by itself is answered with 500`,
        "a body of at most 64 KiB whose length is said arrives whole" to engine::`a body of at most 64 KiB whose length is said arrives whole`,
        "a streamed body is collected once" to engine::`a streamed body is collected once`,
        "a response of 204 or 304 has no body whatever the handler answered" to engine::`a response of 204 or 304 has no body whatever the handler answered`,
        "a stream that its reader leaves is stopped" to engine::`a stream that its reader leaves is stopped`,
        "a stream that its block does not read is given back when the block ends" to engine::`a stream that its block does not read is given back when the block ends`,
        "a stream that is carried out of its block is over" to engine::`a stream that is carried out of its block is over`,
        "a block that is cancelled gives its stream back" to engine::`a block that is cancelled gives its stream back`,
        "a response that is asked for whole is read to its end" to engine::`a response that is asked for whole is read to its end`,
        "a streamed response that is let go of is given back at once" to engine::`a streamed response that is let go of is given back at once`,
        "the stream of a response is collected in the coroutine that called the handler" to engine::`the stream of a response is collected in the coroutine that called the handler`,
        "a handler that fails is answered with 500 and the server goes on" to engine::`a handler that fails is answered with 500 and the server goes on`,
        "a stream that fails ends the response and the client is told" to engine::`a stream that fails ends the response and the client is told`,
        "the headers of the framing are the engine's" to engine::`the headers of the framing are the engine's`,
        "a header that is sent twice arrives with both of its values" to engine::`a header that is sent twice arrives with both of its values`,
        "a CR or an LF or a NUL in a header never makes another header" to engine::`a CR or an LF or a NUL in a header never makes another header`,
        "a header value of Latin-1 arrives as it was sent" to engine::`a header value of Latin-1 arrives as it was sent`,
        "requests at the same time are each answered" to engine::`requests at the same time are each answered`,
        "a handler is told where its request was sent" to engine::`a handler is told where its request was sent`,
        "a handler can ask who is calling" to engine::`a handler can ask who is calling`,
        "a request that says where it goes is sent there and not where its client was told" to engine::`a request that says where it goes is sent there and not where its client was told`,
        "a connection is used again for a request after the one it was opened for" to engine::`a connection is used again for a request after the one it was opened for`,
        "nobody who listens is a connection that failed" to engine::`nobody who listens is a connection that failed`,
        "a request that is sent slowly is echoed whole" to engine::`a request that is sent slowly is echoed whole`,
        "a request goes on as its response is read" to engine::`a request goes on as its response is read`,
        "a request whose stream fails before its response fails the call with its exception" to engine::`a request whose stream fails before its response fails the call with its exception`,
        "a request whose stream fails after its response began fails the response with its exception" to engine::`a request whose stream fails after its response began fails the response with its exception`,
        "a client that was given no origin refuses a request that does not say where it goes" to ::refusesWithoutAnOrigin,
        "a target in the absolute form is read with its own host and any other that is not a path is refused" to ::readsTheAbsoluteFormAndRefusesOtherTargets,
        "a request that arrives while the server stops is answered or not taken" to ::givesGraceToARequestThatArrivesWhileStopping,
        "the options of the runtime reach it" to ::takesTheOptionsOfTheRuntime,
        "the client of the server of a function is that function" to endpoints::`the client of the server of a function is that function`,
        "a query and a header that is a list arrive as they were given" to endpoints::`a query and a header that is a list arrive as they were given`,
        "a HEAD is answered by the route of a GET without a body and a DELETE by 405" to endpoints::`a HEAD is answered by the route of a GET without a body and a DELETE by 405`,
        "a stream of values arrives while it is produced" to endpoints::`a stream of values arrives while it is produced`,
        "a stream of bytes is an upload" to endpoints::`a stream of bytes is an upload`,
        "a secured endpoint lets in who its authentication lets in" to endpoints::`a secured endpoint lets in who its authentication lets in`,
        "a body over its limit is refused and the server goes on" to endpoints::`a body over its limit is refused and the server goes on`,
        "a request that cannot be read is told why" to endpoints::`a request that cannot be read is told why`,
        "a request over TLS arrives as it was sent and its origin says https" to tls::`a request over TLS arrives as it was sent and its origin says https`,
        "a client does not believe a server whose CA it does not trust" to tls::`a client does not believe a server whose CA it does not trust`,
        "a client does not believe a certificate of another host" to tls::`a client does not believe a certificate of another host`,
    )
    GlobalScope.launch {
        println("${runtime()}: fetch, and the server of the runtime")
        var failed = 0
        for ((name, test) in tests) {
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
