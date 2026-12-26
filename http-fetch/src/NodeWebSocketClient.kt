@file:OptIn(ExperimentalWasmJsInterop::class)

package http.fetch

// Opening a tunnel is cancellable even while the imports, TLS or SETTINGS are pending.
// After the switch ws owns the stream. Closing that stream releases this call's session.
internal fun connectNode(
    url: String,
    fields: JsAny,
    limit: Int,
    http2: Boolean,
    listen: (JsAny) -> Unit,
    fail: (String) -> Unit,
): JsAny = js(
    """(() => {
        let cancelled = false;
        let session;
        let connected = false;
        const stop = () => {
            cancelled = true;
            if (!connected) session?.destroy();
        };
        (async () => {
            const { WebSocket, WebSocketServer } = await import('ws');
            if (cancelled) return;
            const headers = Object.fromEntries(new Headers(fields));
            const options = { headers, maxPayload: limit, perMessageDeflate: false, closeTimeout: 5000 };
            if (!http2) {
                listen(new WebSocket(url, options));
                return;
            }
            const h2 = await import('node:http2');
            if (cancelled) return;
            const target = new URL(url);
            const scheme = target.protocol === 'wss:' ? 'https' : 'http';
            session = h2.connect(scheme + '://' + target.host);
            session.on('error', e => fail(e.message));
            session.once('close', () => { if (!connected && !cancelled) fail('HTTP/2 closed during the handshake'); });
            // RFC 8441, 3–5. Wait for SETTINGS_ENABLE_CONNECT_PROTOCOL before extended CONNECT.
            session.once('remoteSettings', settings => {
                if (cancelled) return;
                if (!settings.enableConnectProtocol) return fail('Peer does not support extended CONNECT');
                let stream;
                try {
                    stream = session.request({
                        ...headers, ':method': 'CONNECT', ':protocol': 'websocket',
                        ':authority': target.host, ':scheme': scheme, ':path': target.pathname + target.search,
                        'sec-websocket-version': '13'
                    }, { endStream: false });
                } catch (e) { return fail(e.message); }
                stream.on('error', e => fail(e.message));
                stream.once('close', () => {
                    if (!connected && !cancelled) fail('HTTP/2 stream closed during the handshake');
                    session.close();
                });
                stream.once('response', response => {
                    if (cancelled) return;
                    const status = response[':status'];
                    if (status < 200 || status >= 300) return fail('WebSocket CONNECT returned ' + status);
                    if (response['sec-websocket-protocol'] || response['sec-websocket-extensions'])
                        return fail('Peer selected an unoffered WebSocket protocol or extension');
                    try {
                        // ws 8.23.4 has no public tunnel constructor. As in the Node listener,
                        // attach its frame codec here, in client mode to mask frames (RFC 6455, 5.3).
                        const config = new WebSocketServer({ noServer: true, clientTracking: false, ...options }).options;
                        const socket = new WebSocket(null, undefined, config);
                        socket._isServer = false;
                        listen(socket);
                        socket.setSocket(stream, Buffer.alloc(0), config);
                        connected = true;
                    } catch (e) { fail(e.message); }
                });
            });
        })().catch(e => fail(e.message));
        return stop;
    })()""",
)

internal fun cancelPending(stop: JsAny): Unit = js("void stop()")
