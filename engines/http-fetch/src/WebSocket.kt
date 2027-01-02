@file:OptIn(ExperimentalWasmJsInterop::class)

package http.fetch

import http.WebSocket
import http.WebSocketInbox
import http.ConnectionFailed
import http.WebSocketMessage
import http.WebSocketUpgrade
import kotlin.js.Promise
import kotlinx.coroutines.await
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.Channel

// The normal exchange sees an empty request body. Only a WebSocket answer takes over
// the socket or HTTP/2 stream. A refusal is an ordinary HTTP response, body included.
internal fun installWebSockets(
    server: JsAny,
    library: JsAny,
    http: JsAny,
    handler: (JsAny, String?, Int, String?, String?) -> Promise<JsAny?>,
    tunnel: JsAny = nodeTunnel(),
): Unit = js(
    """(() => {
        server.webSockets = new Set();
        server.upgrading = new Set();
        const handle = (req, stream, head, res) => {
            const h2 = req.httpVersionMajor === 2;
            const controller = new AbortController();
            server.upgrading.add(stream);
            stream.on('error', () => stream.destroy());
            stream.once('close', () => { server.upgrading.delete(stream); controller.abort(); });
            stream.pause();
            let switched = false;
            // An upgraded HTTP/1 socket allows a half-close. If the client cancels
            // while we're authenticating, nobody else will close the write side.
            if (!h2) stream.once('end', () => { if (!switched) stream.destroy(); });
            const reply = (status, headers, body) => {
                if (!h2) {
                    res = new http.ServerResponse(req);
                    res.assignSocket(stream);
                    res.shouldKeepAlive = false;
                    res.once('finish', () => stream.end());
                }
                res.statusCode = status;
                for (const [name, value] of headers) res.appendHeader(name, value);
                if (body) return body.pipeTo(process.getBuiltinModule('node:stream').Writable.toWeb(res));
                else res.end();
            };
            new Promise(answer => {
                if (server.stopping) return answer(reply(503, []));
                const headers = [];
                for (let i = 0; i < req.rawHeaders.length; i += 2)
                    if (!req.rawHeaders[i].startsWith(':')) headers.push([req.rawHeaders[i], req.rawHeaders[i+1]]);
                const hosts = headers.filter(([name]) => name.toLowerCase() === 'host');
                // RFC 8441, 4–5. A tunnel has no HTTP request body or HTTP/1.1 key exchange.
                if (h2 && req.headers[':protocol'] !== 'websocket') return answer(reply(501, []));
                if (h2 ? (!req.authority || req.scheme !== 'https' || !req.url || !req.url.startsWith('/') || stream.endAfterHeaders)
                       : (hosts.length !== 1 || req.httpVersion !== '1.1' || req.headers['transfer-encoding'] ||
                          Number(req.headers['content-length'] || 0) !== 0)) return answer(reply(400, []));
                const upgrade = (maxPayload, fields, closed, message) => {
                    const options = { noServer: true, maxPayload, clientTracking: false, closeTimeout: 5000,
                        perMessageDeflate: false, handleProtocols: () => false };
                    const wss = new library.WebSocketServer(options);
                    const extra = new Headers(fields);
                    for (const name of ['upgrade', 'sec-websocket-extensions', 'sec-websocket-protocol', 'sec-websocket-accept']) extra.delete(name);
                    let socket;
                    const bind = (ws) => {
                        socket = ws;
                        server.webSockets.add(ws);
                        ws.once('close', (code, reason) => { server.webSockets.delete(ws); closed(code, reason.toString()); });
                        ws.on('error', () => ws.terminate());
                        ws.on('message', (data, binary) => { ws.pause(); message(data, binary); });
                        stream.resume();
                    };
                    switched = true;
                    if (h2) {
                        tunnel(library.WebSocket, stream, wss.options, bind, { ...Object.fromEntries(extra), ':status': 200 });
                    } else {
                        // RFC 6455, 4.2. ws validates the handshake and writes the 101.
                        wss.on('headers', (lines) => { for (const [name, value] of extra) lines.push(name + ': ' + value); });
                        wss.handleUpgrade(req, stream, head, bind);
                    }
                    return socket || null;
                };
                const request = { method: req.method, typedHttpTarget: req.url, body: null, headers, signal: controller.signal, typedHttpUpgrade: upgrade };
                const address = req.socket.remoteAddress;
                answer(handler(request, address == null ? null : address, req.socket.remotePort || 0,
                    h2 ? req.authority : hosts[0][1], null).then(response => {
                    if (response === request) return;
                    if (switched || stream.destroyed) stream.destroy();
                    else return reply(response.status, response.headers, response.body);
                }));
            }).catch(() => {
                if (switched || (res && res.headersSent)) stream.destroy();
                else return reply(500, []);
            });
        };
        server.on('upgrade', (req, socket, head) => handle(req, socket, head));
        if (server.sessions) server.on('connect', (req, response) => {
            if (req.httpVersionMajor === 2) handle(req, req.stream, null, response);
            else response.destroy();
        });
    })()""",
)

internal fun canUpgrade(request: JsAny): Boolean = js("typeof request.typedHttpUpgrade === 'function'")

private fun open(request: JsAny, limit: Int, headers: JsAny, closed: (Int, String) -> Unit, message: (JsAny, Boolean) -> Unit): JsAny? =
    js("request.typedHttpUpgrade(limit, headers, closed, message)")

private fun send(socket: JsAny, bytes: JsAny, binary: Boolean): Promise<JsAny?> =
    js("new Promise((resolve, reject) => socket.send(bytes, { binary }, (error) => error ? reject(error) : resolve(null)))")

private fun text(bytes: JsAny): String = js("bytes.toString('utf8')")
private fun resume(socket: JsAny): Unit = js("socket.resume()")
private fun closeSocket(socket: JsAny): Unit = js("socket.close(1000)")
private fun terminate(socket: JsAny): Unit = js("socket.terminate()")

internal suspend fun serveWebSocket(request: JsAny, headers: JsAny, upgrade: WebSocketUpgrade, switched: () -> Unit) {
    // ws pauses its socket on each message. Only messages already read together can queue.
    var queued = 0
    lateinit var socket: JsAny
    val input = WebSocketInbox(Channel.UNLIMITED) { if (--queued == 0) resume(socket) }
    val closed = CompletableDeferred<Unit>()
    val peer = open(request, upgrade.maxMessageBytes, headers, { code, reason ->
        input.close(code, reason)
        closed.complete(Unit)
    }) { bytes, binary ->
        queued++
        input.messages.trySend(if (binary) WebSocketMessage.Binary(bytes.toByteString()) else WebSocketMessage.Text(text(bytes)))
    }
    switched()
    // handleUpgrade can refuse a malformed subprotocol list and answer the client itself.
    socket = peer ?: return
    val connection = object : WebSocket {
        override val inbox = input
        override suspend fun send(message: WebSocketMessage) {
            try {
                when (message) {
                    is WebSocketMessage.Binary -> send(socket, message.bytes.toJs(), true).await()
                    is WebSocketMessage.Text -> send(socket, message.text.toJsString(), false).await()
                }
            } catch (e: Throwable) {
                currentCoroutineContext().ensureActive()
                throw ConnectionFailed("The WebSocket write failed", e)
            }
        }
    }
    try {
        upgrade.handle(connection)
        closeSocket(socket)
        resume(socket)
        closed.await()
    } finally {
        terminate(socket)
    }
}
