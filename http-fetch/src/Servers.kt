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
private fun listen(http: JsAny, h2: Boolean, webSockets: Boolean, handler: (JsAny, String?, Int, String?, String?) -> Promise<JsAny?>, port: Int, host: String, cert: String?, key: String?, options: JsAny?, configure: (JsAny) -> Unit): Promise<JsAny?> = js(
    """new Promise((resolve, reject) => {
        const listener = (req, res) => {
            // A request of HTTP/2 is a stream of its connection: it says its host in `:authority`, and a `Connection` is not its to say.
            const v2 = req.httpVersionMajor === 2;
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
            // Node hands on the target as it came, and `requestOrNull` reads it, as on Netty: the absolute form, whose scheme and
            // host are the request's over those of the connection and of `Host` (RFC 9112, 3.2.2 and 3.3), or a path. The asterisk
            // of `OPTIONS *` (RFC 9112, 3.2.4), and any other target, is not a request for the handler (S13): `Request` or the reader refuses it.
            const target = req.url;
            // Install the request listeners synchronously, before yielding to the event loop.
            new Promise(answer => {
                const headers = [];
                // The pseudo-headers of HTTP/2 are not fields of the request (RFC 9113, 8.3).
                for (let i = 0; i < req.rawHeaders.length; i += 2) if (!req.rawHeaders[i].startsWith(':')) headers.push([req.rawHeaders[i], req.rawHeaders[i + 1]]);
                // A request of HTTP/2 has a body when its HEADERS do not end its stream, whatever it says of a length (RFC 9113, 8.1).
                const bodied = req.method !== 'GET' && req.method !== 'HEAD' && (v2 ? !req.stream.endAfterHeaders
                    : req.headers['transfer-encoding'] !== undefined || Number(req.headers['content-length'] || 0) > 0);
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
                const named = v2 ? req.authority : undefined;
                const authority = named != null ? named : (req.headers.host != null ? req.headers.host : 'localhost');
                const request = new Request(target.startsWith('/') ? 'http://' + authority + target : target, { method: req.method, headers, signal: controller.signal, body, duplex: 'half' });
                // The URL of a `Request` is WHATWG's: it drops dot segments and a fragment, and makes a backslash a `/` (issue 41, layer 4).
                request.typedHttpTarget = target;
                // Node answers a request of HTTP/1.1 that names no host by itself. One that names two, it lets in with the first.
                const hosts = headers.filter(([name]) => name.toLowerCase() === 'host');
                if (hosts.length > 1) throw new TypeError('The request names more than one host');
                const address = req.socket.remoteAddress;
                answer(handler(request, address == null ? null : address, req.socket.remotePort || 0,
                    named != null ? named : (hosts.length === 1 ? hosts[0][1] : null), null));
            }).then(response => {
                res.statusCode = response.status;
                for (const [name, value] of response.headers) res.appendHeader(name, value);
                // A response that is written while the server stops says so, and Node closes its connection after it (S2).
                // A connection of HTTP/2 says it with a GOAWAY, when the server begins to stop.
                if (server.stopping && !v2) res.setHeader('Connection', 'close');
                if (req.method === 'HEAD' || response.body === null) { res.end(); return; }
                // The head goes out before the first chunk: a client of events waits for it. Not with `flushHeaders()`:
                // Node joins the head to the empty string that it sends and writes both as UTF-8, so `é` would go out as
                // C3 A9. With bytes it writes the head as Latin-1, one byte for each character (RFC 9110, 5.5).
                res.write(new Uint8Array(0));
                // A chunk is asked for when the one before it is with the connection: a slow client is a slow stream.
                return response.body.pipeTo(new WritableStream({
                    write(chunk) {
                        return new Promise(done => {
                            const finish = () => { res.off('close', finish); done(); };
                            res.once('close', finish);
                            res.write(chunk, finish);
                        });
                    },
                    close() { res.end(); }
                }), { signal: controller.signal });
            }).catch(e => {
                // A response that has begun cannot say that it failed. A connection that ends before the body does says it.
                // Over HTTP/2 the stream is reset with INTERNAL_ERROR: one that ends with NO_ERROR would be a response that is whole (RFC 9113, 8.1).
                if (res.headersSent) { if (v2) res.stream.close(2); else res.destroy(); } else { res.statusCode = e instanceof TypeError ? 400 : 500; res.end(); }
            }).finally(drop);
        };
        // `http` is `node:https` when there is a certificate, and its server takes it first. It is `node:http2` for both versions over TLS,
        // and then its server hands a connection of HTTP/1.1 to `node:http`, as `allowHTTP1` says.
        const given = options || {};
        const server = cert === null ? http.createServer({ ...options }, listener)
            : h2 ? http.createSecureServer({ allowHTTP1: true, ...options, cert, key,
                settings: webSockets ? { enableConnectProtocol: true, ...given.settings } : given.settings }, listener)
            : http.createServer({ ...options, cert, key }, listener);
        if (h2) {
            // Node takes the limits of HTTP/1.1 on such a server from its properties, and not from its options, and it has no keepAliveTimeout:
            // they are those of `node:http`, and what the options say.
            server.keepAliveTimeout = given.keepAliveTimeout != null ? given.keepAliveTimeout : 5000;
            for (const name of ['headersTimeout', 'requestTimeout', 'connectionsCheckingInterval']) if (given[name] !== undefined) server[name] = given[name];
            // The connections, so that they can be closed: a session of HTTP/2, or a socket of HTTP/1.1.
            server.sessions = new Set();
            server.on('session', (session) => {
                server.sessions.add(session);
                session.on('close', () => server.sessions.delete(session));
                if (server.stopping) session.close();
            });
            server.sockets = new Set();
            server.on('secureConnection', (socket) => {
                server.sockets.add(socket);
                socket.on('close', () => server.sockets.delete(socket));
            });
        }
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
private fun stopListening(server: JsAny): Promise<JsAny?> = js(
    // A session of HTTP/2 is closed with a GOAWAY: the streams that it has go on, and no other is taken (RFC 9113, 6.8).
    """new Promise(resolve => {
        server.stopping = true;
        if (server.webSockets) server.webSockets.forEach(ws => ws.close(1001));
        if (server.sessions) server.sessions.forEach(session => session.close());
        server.close(() => resolve(null));
    })""",
)

private fun closeConnections(server: JsAny): Unit = js(
    """(() => {
        if (server.upgrading) server.upgrading.forEach(socket => socket.destroy());
        if (server.sessions) {
            server.sessions.forEach(session => session.destroy());
            server.sockets.forEach(socket => socket.destroy());
        } else server.closeAllConnections();
    })()""",
)

/**
 * Serves [handler] on Node, until the scope ends: the function of [fetchHandler] behind the server of `node:http`.
 *
 * An exchange is one coroutine, as it is for [fetchHandler]. A client that goes away cancels it.
 * Where the scope ends, the server takes no new connection, waits [grace] for the exchanges it is in, and cancels the ones that are left.
 * A [Job] in [context] is refused: the exchanges are the server's own, so that they end where the scope ends and not before.
 *
 * Here [http.connection] knows the peer, and [http.Request.origin] is the host that the request named.
 * The request is still one that the runtime read first: see [fetchHandler] for what that takes away.
 * With [tls] the server speaks only `https`, as the [Certificate] says it is, and HTTP/2 with a client that offers it with ALPN, besides
 * HTTP/1.1: it is one of `node:http2` with `allowHTTP1`, and one of `node:https` with `http2 = false`. Without TLS it speaks HTTP/1.1 only:
 * Node's server of HTTP/2 without TLS (h2c) speaks nothing else.
 *
 * ### A client that takes long
 *
 * Node has limits of its own, and they hold here. They are on by default, and [options] changes them:
 *
 * | Setting of Node | By default | Then |
 * |---|---|---|
 * | `headersTimeout`: the head of a request | 60 seconds, and never more than `requestTimeout` | 408, and the connection is closed |
 * | `requestTimeout`: a whole request, **an upload that goes on included** | 5 minutes | the same |
 * | `keepAliveTimeout`: between two requests | 5 seconds on Node 22; 65 in the alpha of Node 27 | the connection is closed |
 *
 * Node looks every 30 seconds (`connectionsCheckingInterval`), so a 408 can be that much later. It has no limit for a client that does not read its response.
 * They hold for HTTP/1.1 over TLS too, where Node's server of HTTP/2 hands it to `node:http`: this function gives them to that server as Node reads
 * them there, from its properties. Over HTTP/2 Node has none of them. Its `timeout` (or `setTimeout`) closes a session without traffic, and is off.
 *
 * For uploads that take longer than 5 minutes, give both: `js("({ requestTimeout: 0, headersTimeout: 60000 })")`.
 * `requestTimeout: 0` alone turns the limit of the head off too.
 *
 * `timeout`, or `setTimeout` on the server, is another thing: it sees bytes and not requests, so it also ends a client that
 * waits for a slow handler, or for the next event of a stream that is quiet. Leave it off, as it is by default.
 *
 * @param port `null` for any port that is free: [Server.port] says which.
 * @param http2 whether a server with [tls] speaks HTTP/2 too, with a client that offers it.
 * @param options what `http.createServer` takes, or `http2.createSecureServer` with [tls] (`https.createServer` with `http2 = false`), as Node documents it. Node reads it, and not this library:
 *   a name that Node does not know does nothing, and nobody says so. With [tls] its `cert` and `key` are those of [tls], over yours.
 * @param webSockets install WebSocket handling on HTTP/1.1 and HTTP/2. Node must be able to import
 *   the npm package `ws` (tested with 8.23.4). Only a server that asks for this needs the dependency.
 * @param configure called once with the `http.Server`, before it listens, for what is not an option: `maxConnections`, or an event.
 *   A listener of `request` that is added here is called besides the one of this function, for the same request: it must not answer.
 */
context(resources: ResourceScope)
suspend fun nodeServer(
    handler: HttpHandler,
    port: Port? = null,
    host: String = "0.0.0.0",
    context: CoroutineContext = EmptyCoroutineContext,
    grace: Duration = 5.seconds,
    tls: Certificate? = null,
    http2: Boolean = true,
    options: JsAny? = null,
    webSockets: Boolean = false,
    configure: (JsAny) -> Unit = {},
): Server {
    require(context[Job] == null) { JOB_IN_CONTEXT }
    val scheme = if (tls != null) Scheme.Https else Scheme.Http
    val exchanges = SupervisorJob()
    val scope = CoroutineScope(exchanges + context)
    val server = resources.install({
        val h2 = tls != null && http2
        val http = import(if (h2) "node:http2" else if (tls != null) "node:https" else "node:http").await()!!
        val listener = { request: JsAny, address: String?, from: Int, authority: String?, said: String? -> named(scope, handler, request, peer(address, from), authority, scheme, said) }
        val ws = if (webSockets) import("ws").await()!! else null
        val plain = if (webSockets) import("node:http").await()!! else null
        listen(http, h2, webSockets, listener, port?.number ?: 0, host, tls?.chain, tls?.privateKey, options) { server ->
            if (ws != null && plain != null) installWebSockets(server, ws, plain, listener)
            configure(server)
        }.await()!!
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
            const address = info.remoteAddr.hostname;
            return handler(request, address == null ? null : address, info.remoteAddr.port || 0, host === null && cert === null ? null : url.host, url.protocol.slice(0, -1));
        },
    )""",
)

private fun denoPortOf(server: JsAny): Int = js("server.addr.port")

private fun shutdown(server: JsAny): Promise<JsAny?> = js("server.shutdown()")

/**
 * Serves [handler] on Deno, until the scope ends: `Deno.serve` takes the function of [fetchHandler] as it is.
 * Where the scope ends, the exchanges that are left after [grace] are cancelled.
 * A [Job] in [context] is refused: the exchanges are the server's own, so that they end where the scope ends and not before.
 *
 * Here [http.connection] knows the peer, and [http.Request.origin] is the host that the request named:
 * Deno lets in a request of HTTP/1.1 that names none, and that one has no origin.
 * With [tls] the server speaks only `https`, as the [Certificate] says it is.
 * WebSockets use `Deno.upgradeWebSocket` on HTTP/1.1. For WebSockets over HTTP/2 on Deno,
 * use [nodeServer] with `tls` and `webSockets = true` through Deno's Node compatibility layer.
 *
 * Deno has no limit for a client that takes long, and no option for one: a client that sends nothing, or half a request, holds its
 * connection for as long as it likes. A server that the internet reaches needs a proxy in front.
 *
 * @param options what `Deno.serve` takes, as Deno documents it: `js("({ tcpBacklog: 1024 })")`. Deno reads it, and not this library: a name that
 *   Deno does not know does nothing. The port and the host are those of this function, over yours, and so is the certificate with [tls].
 *   A `signal` that aborts stops the server before its scope ends. With `automaticCompression` a response is not the bytes and the headers that the handler gave.
 */
context(resources: ResourceScope)
suspend fun denoServer(
    handler: HttpHandler,
    port: Port? = null,
    host: String = "0.0.0.0",
    context: CoroutineContext = EmptyCoroutineContext,
    grace: Duration = 5.seconds,
    tls: Certificate? = null,
    options: JsAny? = null,
): Server {
    require(context[Job] == null) { JOB_IN_CONTEXT }
    val scheme = if (tls != null) Scheme.Https else Scheme.Http
    val exchanges = SupervisorJob()
    val scope = CoroutineScope(exchanges + context)
    val server = resources.install({
        serve({ request, address, from, authority, said -> named(scope, handler, request, peer(address, from), authority, scheme, said) }, port?.number ?: 0, host, tls?.chain, tls?.privateKey, options)
    }) { server, _ ->
        val stopped = shutdown(server)
        withTimeoutOrNull(grace) { exchanges.joinChildren() }
        exchanges.cancelAndJoin()
        stopped.await()
    }
    return Server(Port(denoPortOf(server)))
}

/**
 * As `flowOn` refuses one. A job in the context of a server would be the parent of its exchanges in place of the server's supervisor: cancelling it
 * ends them without their grace, the server does not wait for them as it stops, and one handler that fails cancels it and with it every exchange after.
 */
private const val JOB_IN_CONTEXT =
    "context has a Job. A server ends where its scope ends, and its exchanges get their grace first: give the context without it, context.minusKey(Job)."

/** Waits for the children of this job, the ones that begin while it waits included. */
private suspend fun Job.joinChildren() {
    while (true) {
        val running = children.toList()
        if (running.isEmpty()) return
        running.joinAll()
    }
}
