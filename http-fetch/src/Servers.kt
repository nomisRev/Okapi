@file:OptIn(ExperimentalWasmJsInterop::class)

package http.fetch

import arrow.fx.coroutines.ResourceScope
import http.Certificate
import http.Connection
import http.HttpHandler
import http.Port
import http.Scheme
import http.Server
import http.Status
import http.originOrNull
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.js.Promise
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.await
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withTimeoutOrNull

// A server that listens, on the runtimes that can: the function of `fetchHandler`, and the socket of the runtime.

private fun import(module: String): Promise<JsAny?> = js("import(module)")

/**
 * Node has no server that takes a function of a `Request`: its own takes a request and a response that are streams.
 * This is the way between the two. The body of the request is read when the handler asks, and what the handler leaves of it is dropped.
 * The body of the response is written when the connection takes it. A connection that ends aborts the signal of the request.
 */
private fun listen(http: JsAny, handler: (JsAny, String?, Int, String?, String?) -> Promise<JsAny?>, port: Int, host: String, cert: String?, key: String?, options: JsAny?, configure: (JsAny) -> Unit): Promise<JsAny?> = js(
    """new Promise((resolve, reject) => {
        const listener = async (req, res) => {
            const controller = new AbortController();
            res.on('close', () => controller.abort());
            // What the handler leaves of the body of a request is dropped, so that the connection can go on. A megabyte of it, and no more.
            let dropping = false;
            const drop = () => {
                if (dropping || req.complete || req.destroyed) return;
                dropping = true;
                let dropped = 0;
                req.removeAllListeners('data');
                req.on('data', (chunk) => { dropped += chunk.length; if (dropped > 1048576) req.destroy(); });
                req.resume();
            };
            // Node hands on the target as it came. The absolute form is accepted, and it is the URL of the request, its scheme
            // and its host over those of the connection and of `Host` (RFC 9112, 3.2.2 and 3.3). The asterisk of `OPTIONS *`
            // (RFC 9112, 3.2.4), and any other target that is not a path, is not a request for the handler (S13).
            let target = req.url;
            let authority = null;
            let scheme = null;
            if (!target.startsWith('/')) {
                const absolute = /^([A-Za-z][A-Za-z0-9+.-]*):\/\/([^/?]*)(.*)$/.exec(target);
                if (absolute === null) {
                    res.statusCode = 400;
                    res.setHeader('Connection', 'close');
                    res.end();
                    return;
                }
                scheme = absolute[1];
                authority = absolute[2];
                target = absolute[3].startsWith('/') ? absolute[3] : '/' + absolute[3];
            }
            try {
                const headers = [];
                for (let i = 0; i < req.rawHeaders.length; i += 2) headers.push([req.rawHeaders[i], req.rawHeaders[i + 1]]);
                const bodied = req.method !== 'GET' && req.method !== 'HEAD'
                    && (req.headers['transfer-encoding'] !== undefined || Number(req.headers['content-length'] ?? 0) > 0);
                const body = !bodied ? undefined : new ReadableStream({
                    start(c) {
                        req.on('data', (chunk) => { req.pause(); c.enqueue(new Uint8Array(chunk.buffer, chunk.byteOffset, chunk.byteLength)); });
                        req.on('end', () => { if (!dropping) try { c.close(); } catch (e) { } });
                        req.on('error', (e) => { try { c.error(e); } catch (e) { } });
                        req.pause();
                    },
                    pull() { if (!dropping) req.resume(); },
                    cancel() { drop(); },
                }, { highWaterMark: 0 });
                const request = new Request('http://' + (authority ?? req.headers.host ?? 'localhost') + target, { method: req.method, headers, signal: controller.signal, body, duplex: 'half' });
                // Node answers a request of HTTP/1.1 that names no host by itself. One that names two, it lets in with the first.
                const hosts = headers.filter(([name]) => name.toLowerCase() === 'host');
                if (hosts.length > 1) throw new TypeError('The request names more than one host');
                const response = await handler(request, req.socket.remoteAddress ?? null, req.socket.remotePort ?? 0, authority ?? (hosts.length === 1 ? hosts[0][1] : null), scheme);
                res.statusCode = response.status;
                for (const [name, value] of response.headers) res.appendHeader(name, value);
                // A response that is written while the server stops says so, and Node closes its connection after it (S2).
                if (server.stopping) res.setHeader('Connection', 'close');
                if (req.method === 'HEAD' || response.body === null) { res.end(); return; }
                // The head goes out before the first chunk: a client of events waits for it. Not with `flushHeaders()`:
                // Node joins the head to the empty string that it sends and writes both as UTF-8, so `é` would go out as
                // C3 A9. With bytes it writes the head as Latin-1, one byte for each character (RFC 9110, 5.5).
                res.write(new Uint8Array(0));
                const reader = response.body.getReader();
                controller.signal.addEventListener('abort', () => reader.cancel().catch(() => {}));
                // A chunk is asked for when the one before it is with the connection: a slow client is a slow stream.
                const written = (chunk) => new Promise((done) => {
                    const finish = () => { res.off('close', finish); done(); };
                    res.once('close', finish);
                    res.write(chunk, finish);
                });
                for (;;) {
                    const { done, value } = await reader.read();
                    if (done) break;
                    await written(value);
                }
                res.end();
            } catch (e) {
                // A response that has begun cannot say that it failed. A connection that ends before the body does says it.
                if (res.headersSent) res.destroy(); else { res.statusCode = e instanceof TypeError ? 400 : 500; res.end(); }
            } finally {
                drop();
            }
        };
        // `http` is `node:https` when there is a certificate, and its server takes it first.
        const server = http.createServer(cert === null ? { ...options } : { ...options, cert, key }, listener);
        configure(server);
        server.once('error', reject);
        server.listen(port, host, () => resolve(server));
    })""",
)

private fun peer(address: String?, port: Int): Connection? = if (address != null && Port.valid(port)) Connection(address, Port(port)) else null

/**
 * The origin is read from the host that the request named, and not from its URL: the runtime gives a request that named none
 * the URL of the address that the server listens on. Its scheme is what the server speaks.
 */
private fun named(scope: CoroutineScope, handler: HttpHandler, request: JsAny, peer: Connection?, authority: String?, scheme: Scheme, said: String?): Promise<JsAny?> {
    // A target in the absolute form says its scheme, and that is the one of the request (RFC 9112, 3.3).
    val of = if (said == null) scheme else Scheme.of(said) ?: return refused(Status.BadRequest)
    val origin = authority?.let { originOrNull(of, it.trim()) }
    return if (authority != null && origin == null) refused(Status.BadRequest) else exchange(scope, handler, request, peer, origin)
}

private fun refused(status: Status): Promise<JsAny?> = Promise { resolve, _ -> resolve(newResponse(null, status.code, newPairs())) }

private fun portOf(server: JsAny): Int = js("server.address().port")

/**
 * No new connection is taken, and the ones that wait for a request are closed. A response that is written from now on
 * closes its connection. The answer is kept when every connection has closed.
 */
private fun stopListening(server: JsAny): Promise<JsAny?> = js("new Promise((resolve) => { server.stopping = true; server.close(() => resolve(null)); })")

private fun closeConnections(server: JsAny): Unit = js("void server.closeAllConnections()")

/**
 * Serves [handler] on Node, until the scope ends: the function of [fetchHandler] behind the server of `node:http`.
 *
 * An exchange is one coroutine, as it is for [fetchHandler]. A client that goes away cancels it.
 * Where the scope ends, the server takes no new connection, waits [grace] for the exchanges it is in, and cancels the ones that are left.
 *
 * Here [http.connection] knows the peer, and [http.Request.origin] is the host that the request named.
 * The request is still one that the runtime read first: see [fetchHandler] for what that takes away.
 * With [tls] the server is one of `node:https`: it speaks only `https`, as the [Certificate] says it is.
 *
 * Node has limits of its own for a client that takes long, and they hold here: 60 seconds for the head of a request, **5 minutes for
 * a whole request, an upload that goes on included**, and 5 seconds between two requests. [options] changes them.
 *
 * @param port `null` for any port that is free: [Server.port] says which.
 * @param options what `http.createServer` takes, or `https.createServer` with [tls], as Node documents it: `js("({ requestTimeout: 0 })")`.
 *   The `cert` and the `key` are those of [tls].
 * @param configure called with the `http.Server` before it listens, for what is not an option: `maxConnections`, or an event.
 */
suspend fun ResourceScope.nodeServer(
    handler: HttpHandler,
    port: Port? = null,
    host: String = "0.0.0.0",
    context: CoroutineContext = EmptyCoroutineContext,
    grace: Duration = 5.seconds,
    tls: Certificate? = null,
    options: JsAny? = null,
    configure: (JsAny) -> Unit = {},
): Server {
    val scheme = if (tls != null) Scheme.Https else Scheme.Http
    val exchanges = SupervisorJob()
    val scope = CoroutineScope(exchanges + context)
    val server = install({
        val http = import(if (tls != null) "node:https" else "node:http").await()!!
        val listener = { request: JsAny, address: String?, from: Int, authority: String?, said: String? -> named(scope, handler, request, peer(address, from), authority, scheme, said) }
        listen(http, listener, port?.number ?: 0, host, tls?.chain, tls?.privateKey, options, configure).await()!!
    }) { server, _ ->
        val closed = stopListening(server)
        // Until every connection has closed, each after the response it was in, and every exchange has ended. An exchange
        // that began during grace, for a request that came after another on its connection, is waited for too.
        withTimeoutOrNull(grace) {
            closed.await()
            exchanges.joinChildren()
        }
        exchanges.cancelAndJoin()
        closeConnections(server)
        closed.await()
    }
    return Server(Port(portOf(server)))
}

private fun serve(handler: (JsAny, String?, Int, String?, String?) -> Promise<JsAny?>, port: Int, host: String, cert: String?, key: String?, options: JsAny?): JsAny = js(
    """Deno.serve(
        { onListen() {}, ...options, port, hostname: host, ...(cert === null ? {} : { cert, key }) },
        // Over TLS Deno speaks HTTP/2 with a client that offers it, and a request of HTTP/2 names its host in `:authority`,
        // which is in its URL and not in a `Host`.
        (request, info) => {
            const host = request.headers.get('host');
            // Deno builds the URL of a request from its target when that is in the absolute form, and from its `Host`
            // otherwise: its scheme and its host are the ones to take (RFC 9112, 3.2.2 and 3.3).
            const url = new URL(request.url);
            return handler(request, info.remoteAddr.hostname ?? null, info.remoteAddr.port ?? 0, host === null && cert === null ? null : url.host, url.protocol.slice(0, -1));
        },
    )""",
)

private fun denoPortOf(server: JsAny): Int = js("server.addr.port")

private fun shutdown(server: JsAny): Promise<JsAny?> = js("server.shutdown()")

/**
 * Serves [handler] on Deno, until the scope ends: `Deno.serve` takes the function of [fetchHandler] as it is.
 * Where the scope ends, the exchanges that are left after [grace] are cancelled.
 *
 * Here [http.connection] knows the peer, and [http.Request.origin] is the host that the request named:
 * Deno lets in a request of HTTP/1.1 that names none, and that one has no origin.
 * With [tls] the server speaks only `https`, as the [Certificate] says it is.
 *
 * Deno has no limit for a client that takes long, and no option for one: a server that the internet reaches needs a proxy in front.
 *
 * @param options what `Deno.serve` takes, as Deno documents it: `js("({ tcpBacklog: 1024 })")`. The port, the host and the certificate are those of this function.
 */
suspend fun ResourceScope.denoServer(
    handler: HttpHandler,
    port: Port? = null,
    host: String = "0.0.0.0",
    context: CoroutineContext = EmptyCoroutineContext,
    grace: Duration = 5.seconds,
    tls: Certificate? = null,
    options: JsAny? = null,
): Server {
    val scheme = if (tls != null) Scheme.Https else Scheme.Http
    val exchanges = SupervisorJob()
    val scope = CoroutineScope(exchanges + context)
    val server = install({
        serve({ request, address, from, authority, said -> named(scope, handler, request, peer(address, from), authority, scheme, said) }, port?.number ?: 0, host, tls?.chain, tls?.privateKey, options)
    }) { server, _ ->
        val stopped = shutdown(server)
        withTimeoutOrNull(grace) { exchanges.joinChildren() }
        exchanges.cancelAndJoin()
        stopped.await()
    }
    return Server(Port(denoPortOf(server)))
}

/** Waits for the children of this job, the ones that begin while it waits included. */
private suspend fun Job.joinChildren() {
    while (true) {
        val running = children.toList()
        if (running.isEmpty()) return
        running.joinAll()
    }
}
