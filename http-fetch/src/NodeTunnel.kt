@file:OptIn(ExperimentalWasmJsInterop::class)

package http.fetch

// ws 8.23.4 has no public constructor for an established RFC 8441 stream.
// Keep the two private hooks together. RFC 6455, 5.3 requires client masking on HTTP/2 too.
internal fun nodeTunnel(): JsAny = js(
    """((WebSocket, stream, options, listen, response) => {
        const socket = new WebSocket(null, undefined, options);
        if (typeof socket.setSocket !== 'function' || socket._isServer !== true)
            throw new Error('HTTP/2 WebSockets require ws 8.23.4');
        if (response) {
            stream.respond(response);
        } else {
            socket._isServer = false;
            listen(socket);
        }
        socket.setSocket(stream, Buffer.alloc(0), options);
        if (response) listen(socket);
    })""",
)
