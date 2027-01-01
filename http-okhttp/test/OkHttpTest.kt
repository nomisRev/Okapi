package http.okhttp

import arrow.fx.coroutines.resourceScope
import http.ConnectionFailed
import http.Content
import http.HttpClient
import http.Method.POST
import http.Request
import http.Response
import http.Security
import http.Status
import http.WebSocketCredential
import http.WebSocketEndpoint
import http.WebSocketRefused
import http.client
import http.decodeToString
import http.toByteString
import http.netty.nettyServer
import http.webSocket
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.encodeToByteString
import okhttp3.Protocol
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer

/** What this engine adds to OkHttp: where it blocks, and duplex. */
class OkHttpTest {
    private val security = Security.bearer()
    private val room = WebSocketEndpoint("room").secured(security)

    private suspend fun open(client: HttpClient, accepted: () -> Unit = { fail("opened") }) {
        val signed = client.sending(security, {
            WebSocketCredential("token") { it.headers + ("Proof" to "once") }
        }) { fail("unexpected HTTP call") }
        room.client(signed) { accepted() }
    }

    @Test
    fun `a signed WebSocket releases an unfinished 401 before the next handshake`() = runBlocking {
        withTimeout(10000) {
            resourceScope {
                val stopped = CompletableDeferred<Unit>()
                val attempts = AtomicInteger()
                val server = nettyServer({
                    if (attempts.incrementAndGet() == 1) {
                        Response(Status.Unauthorized, [
                            "WWW-Authenticate" to "DPoP error=\"use_dpop_nonce\"", "DPoP-Nonce" to "again",
                        ], Content(flow {
                            try {
                                emit("refused".encodeToByteString())
                                awaitCancellation()
                            } finally {
                                stopped.complete(Unit)
                            }
                        }))
                    } else webSocket { receive() }
                }, host = "127.0.0.1")
                val dispatcher = okhttp3.Dispatcher()
                val client = okHttpClient("http://127.0.0.1:${server.port}") { dispatcher(dispatcher) }
                val proof = object : http.WebSocketHandshake {
                    override suspend fun prepare(request: Request) = request.headers
                    override suspend fun challenge(status: Status, headers: http.Headers): Boolean {
                        assertEquals(Status.Unauthorized, status)
                        assertTrue(dispatcher.runningCalls().all { it.isCanceled() })
                        stopped.await()
                        return headers["DPoP-Nonce"] == "again"
                    }
                }
                val signed = client.sending(security, { WebSocketCredential("token", proof) }) { fail("HTTP request") }
                room.client(signed) {}
                assertEquals(2, attempts.get())
            }
        }
    }

    @Test
    fun `a signed WebSocket accepts only a negotiated protocol and supported extensions`() = runBlocking {
        resourceScope {
            val attempts = AtomicInteger()
            val server = nettyServer({
                val field = when (attempts.incrementAndGet()) {
                    1 -> "Sec-WebSocket-Protocol" to "unoffered"
                    2 -> "Sec-WebSocket-Extensions" to "unoffered"
                    3 -> "Sec-WebSocket-Extensions" to "permessage-deflate; client_max_window_bits=9"
                    else -> "Sec-WebSocket-Extensions" to "permessage-deflate; server_no_context_takeover"
                }
                webSocket { receive() }.copy(headers = [field])
            }, host = "127.0.0.1")
            val client = okHttpClient("http://127.0.0.1:${server.port}")
            repeat(3) { assertFailsWith<ConnectionFailed> { open(client) } }
            open(client) {}
            assertEquals(4, attempts.get())
        }
    }

    @Test
    fun `a signed WebSocket disables OkHttp follow ups even on an immediate 503 retry`() = runBlocking {
        resourceScope {
            val attempts = AtomicInteger()
            val server = nettyServer({ request ->
                assertEquals("once", request.headers["Proof"])
                assertEquals("trace", request.headers["X-Trace"])
                when (attempts.incrementAndGet()) {
                    1 -> Response(Status.ServiceUnavailable, ["Retry-After" to "0"])
                    2 -> Response(Status.Found, ["Location" to "/another"])
                    else -> Response(Status.Unauthorized, ["WWW-Authenticate" to "Basic"])
                }
            }, host = "127.0.0.1")
            val client = okHttpClient("http://127.0.0.1:${server.port}", request = { header("X-Trace", "trace") }) {
                followRedirects(true)
                authenticator { _, _ -> fail("the engine attempted to authenticate again") }
            }
            for (status in [Status.ServiceUnavailable, Status.Found, Status.Unauthorized]) {
                assertEquals(status, assertFailsWith<WebSocketRefused> { open(client) }.status)
            }
            assertEquals(3, attempts.get())
        }
    }

    @Test
    fun `a hook or interceptor cannot change a signed WebSocket request`() = runBlocking {
        resourceScope {
            val attempts = AtomicInteger()
            val server = nettyServer({ attempts.incrementAndGet(); Response(Status.Unauthorized) }, host = "127.0.0.1")
            val origin = "http://127.0.0.1:${server.port}"
            val changed = okHttpClient(origin, request = { url("$origin/another") })
            val altered = okHttpClient(origin, request = { header("Proof", "other") })
            val host = okHttpClient(origin, request = { header("Host", "other.example") })
            val duplicate = okHttpClient(origin, request = { addHeader("authorization", "another") })
            val intercepted = okHttpClient(origin) { addInterceptor { it.proceed(it.request()) } }
            for (client in [changed, altered, host, duplicate, intercepted]) assertFailsWith<IllegalStateException> { open(client) }
            assertEquals(0, attempts.get())
        }
    }

    @Test
    fun `a read interrupted by cancellation keeps the cancellation`() = runBlocking {
        withTimeout(10_000) {
            resourceScope {
                val reading = CompletableDeferred<Unit>()
                val release = CountDownLatch(1)
                val client = okHttpClient("https://example.com") {
                    addInterceptor { chain ->
                        val source = object : ForwardingSource(Buffer()) {
                            override fun read(sink: Buffer, byteCount: Long): Long {
                                reading.complete(Unit)
                                release.await()
                                throw IOException("stream reset")
                            }
                        }
                        okhttp3.Response.Builder().request(chain.request()).protocol(Protocol.HTTP_2)
                            .code(200).message("OK").body(source.buffer().asResponseBody()).build()
                    }
                }
                val request = Request(POST, ["x"])
                val call = async { client.exchange(request) { it.body.toByteString() } }
                try {
                    reading.await()
                    call.cancel()
                } finally {
                    release.countDown()
                }
                assertFailsWith<CancellationException> { call.await() }
                val failure = assertFailsWith<ConnectionFailed> { client.exchange(request) { it.body.toByteString() } }
                assertTrue("stream reset" in failure.message.orEmpty(), failure.message)
            }
        }
    }

    @Test
    fun `the reads of a response block where the client was told`() = runBlocking {
        val dispatched = AtomicInteger()
        val counted = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatched.incrementAndGet()
                Dispatchers.IO.dispatch(context, block)
            }
        }
        resourceScope {
            val server = nettyServer({ Response(Status.Ok, body = Content("a body")) }, host = "127.0.0.1")
            val http = okHttpClient("http://127.0.0.1:${server.port}", blocking = counted)
            assertEquals("a body", http(Request(POST, ["x"])).body.decodeToString())
        }
        assertTrue(dispatched.get() > 0)
    }

    @Test
    fun `a duplex request to a server of HTTP 1_1 fails as OkHttp says`() = runBlocking {
        resourceScope {
            val server = nettyServer({ request -> Response(Status.Ok, body = Content(request.body.toByteString())) }, host = "127.0.0.1")
            val http = okHttpClient("http://127.0.0.1:${server.port}", duplex = true)
            val failure = assertFailsWith<http.ConnectionFailed> { http(Request(POST, ["x"], body = Content(flowOf("a".encodeToByteString())))) }
            assertTrue("Duplex connections are not supported for HTTP/1" in failure.message.orEmpty(), failure.message)
        }
    }
}
