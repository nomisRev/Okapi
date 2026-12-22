package http.okhttp

import arrow.fx.coroutines.resourceScope
import http.Content
import http.Method.POST
import http.Request
import http.Response
import http.Status
import http.decodeToString
import http.toByteString
import http.netty.nettyServer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.io.bytestring.encodeToByteString

/** What this engine adds to OkHttp: where it blocks, and duplex. */
class OkHttpTest {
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
