@file:OptIn(ExperimentalWasmJsInterop::class)

package http.fetch

// Give the caller the function that sends the handshake once we can accept a proof.
// Opening a tunnel is cancellable while imports, TLS, SETTINGS or the signer are pending.
internal fun connectNode(
    url: String,
    limit: Int,
    http2: Boolean,
    ready: (JsAny) -> Unit,
    listen: (JsAny) -> Unit,
    fail: (String) -> Unit,
    refused: (Int, JsAny) -> Unit,
    accepted: (JsAny) -> Unit,
    tunnel: JsAny = nodeTunnel(),
): JsAny = js(
    """(() => {
        // A literal import makes bundlers require ws in browser and Worker applications too.
        const load = name => import(name);
        let cancelled = false;
        let session;
        let connected = false;
        const stop = () => {
            cancelled = true;
            if (!connected && session) session.destroy();
        };
        // RFC 9110, 5.2. Preserve repeated fields, omitting HTTP/2 pseudo-headers.
        const fields = raw => {
            const pairs = [];
            for (let i = 0; i < raw.length; i += 2)
                if (!raw[i].startsWith(':')) pairs.push([raw[i], raw[i+1]]);
            return pairs;
        };
        load('ws').catch(e => {
            throw Error('This WebSocket requires ws@8.23.4: ' + e.message);
        }).then(library => {
            if (cancelled) return;
            const WebSocket = library.WebSocket;
            const options = { maxPayload: limit, perMessageDeflate: false, closeTimeout: 5000 };
            if (!http2) {
                return ready(headers => {
                    if (cancelled) return;
                    const socket = new WebSocket(url, { ...options, headers, followRedirects: false });
                    // ws emits upgrade before validating the 101 (RFC 6455, 4.1).
                    let raw;
                    socket.once('upgrade', res => { raw = res.rawHeaders; });
                    socket.once('open', () => accepted(fields(raw)));
                    socket.once('unexpected-response', (req, res) => {
                        // Installing this listener transfers cleanup from ws to us.
                        refused(res.statusCode, fields(res.rawHeaders));
                        res.destroy();
                        socket.terminate();
                    });
                    listen(socket);
                });
            }
            return load('node:http2').then(h2 => open(h2, library, options));
        }).catch(e => fail(e.message));
        function open(h2, library, options) {
            if (cancelled) return;
            const target = new URL(url);
            const scheme = target.protocol === 'wss:' ? 'https' : 'http';
            session = h2.connect(scheme + '://' + target.host);
            session.on('error', e => fail(e.message));
            session.once('close', () => { if (!connected && !cancelled) fail('HTTP/2 closed during the handshake'); });
            // RFC 8441, 3–5. Wait for SETTINGS_ENABLE_CONNECT_PROTOCOL before preparing CONNECT.
            session.once('remoteSettings', settings => {
                if (cancelled) return;
                if (!settings.enableConnectProtocol) return fail('Peer does not support extended CONNECT');
                ready(send);
            });
            function send(headers) {
                if (cancelled) return;
                const stream = session.request({
                    ...headers, ':method': 'CONNECT', ':protocol': 'websocket',
                    ':authority': target.host, ':scheme': scheme, ':path': target.pathname + target.search,
                    'sec-websocket-version': '13'
                }, { endStream: false });
                stream.on('error', e => fail(e.message));
                stream.once('close', () => {
                    if (!connected && !cancelled) fail('HTTP/2 stream closed during the handshake');
                    session.close();
                });
                stream.once('response', (response, flags, raw) => {
                    if (cancelled) return;
                    const status = response[':status'];
                    if (status < 200 || status >= 300) {
                        refused(status, fields(raw));
                        stop();
                        return;
                    }
                    if (flags & h2.constants.NGHTTP2_FLAG_END_STREAM)
                        return fail('Peer ended extended CONNECT before opening the WebSocket');
                    if ('sec-websocket-protocol' in response || 'sec-websocket-extensions' in response)
                        return fail('Peer selected an unoffered WebSocket protocol or extension');
                    try {
                        const config = new library.WebSocketServer({ noServer: true, clientTracking: false, ...options }).options;
                        accepted(fields(raw));
                        tunnel(library.WebSocket, stream, config, listen);
                        connected = true;
                    } catch (e) { fail(e.message); }
                });
            }
        }
        return stop;
    })()""",
)

internal fun sendHandshake(send: JsAny, fields: JsAny): Unit = js("send(Object.fromEntries(new Headers(fields)))")

internal fun cancelPending(stop: JsAny): Unit = js("stop()")
