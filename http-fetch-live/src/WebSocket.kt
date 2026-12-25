@file:OptIn(ExperimentalWasmJsInterop::class)

import arrow.fx.coroutines.resourceScope
import http.Content
import http.HttpHandler
import http.Response
import http.Status
import http.engine.TestCertificates
import http.fetch.nodeServer
import http.webSocket
import kotlin.js.Promise
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.await
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest

internal fun nodeWebSockets(): TestResult = runTest {
    resourceScope {
        val stopped = CompletableDeferred<Unit>()
        val echo: HttpHandler = { request ->
            when (request.path.singleOrNull()) {
                "echo" -> webSocket { while (true) send(receive() ?: break) }
                "wait" -> webSocket {
                    try {
                        awaitCancellation()
                    } finally {
                        stopped.complete(Unit)
                    }
                }
                "method" -> Response(Status.Ok, body = Content(request.method.name))
                else -> Response(Status.Unauthorized, body = Content("refused"))
            }
        }
        val server = nodeServer(echo, host = "127.0.0.1", webSockets = true)
        val secure = nodeServer(echo, host = "127.0.0.1", webSockets = true, tls = TestCertificates.localhost)
        exercise(server.port.number, secure.port.number, TestCertificates.authority).await()
        stopped.await()
    }
}

// Use Node's WebSocket client for HTTP/1.1 and raw bytes on node:http2 as the other peer.
private fun exercise(port: Int, secure: Int, ca: String): Promise<JsAny?> = js(
    """(async () => {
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
            await check(frame(136, [3, 232]), [136, 2, 3, 232]);
            stream.end();
            const other = session.request({ ':path': '/method' });
            let body = '';
            for await (const chunk of other) body += chunk;
            assert.equal(body, 'GET');
        } finally {
            session.destroy();
        }
    })()""",
)
