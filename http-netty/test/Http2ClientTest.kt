package http.netty

import arrow.fx.coroutines.resourceScope
import http.Content
import http.HttpClient
import http.HttpHandler
import http.Method.GET
import http.Port
import http.Request
import http.Response
import http.Status
import http.chunks
import http.connection
import http.decodeToString
import http.engine.TestCertificates
import io.netty.handler.codec.http2.Http2FrameCodecBuilder
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.encodeToByteString

/** The client over HTTP/2: what it does with its connections. The server tells them apart by the port of the client. */
class Http2ClientTest {
    private fun live(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(30.seconds) { block() } }

    /** A handler that answers when [count] requests are in, so that they are all open at once, and tells from which ports they came. */
    private class AllAtOnce(private val count: Int) {
        val ports: MutableSet<Port> = ConcurrentHashMap.newKeySet()
        private val arrived = java.util.concurrent.atomic.AtomicInteger()
        private val all = CompletableDeferred<Unit>()
        val handler: HttpHandler = { request ->
            ports += connection()!!.port
            if (request.path != ["first"]) {
                if (arrived.incrementAndGet() == count) all.complete(Unit)
                all.await()
            }
            Response(Status.Ok, body = Content("ok"))
        }
    }

    private suspend fun calls(http: HttpClient, count: Int) = kotlinx.coroutines.coroutineScope {
        List(count) { async { http(Request(GET, ["x"])).body.decodeToString() } }.awaitAll()
    }

    @Test
    fun `requests at once to one origin share one connection`() = live {
        val all = AllAtOnce(20)
        resourceScope {
            val server = nettyServer(all.handler, host = "127.0.0.1", tls = TestCertificates.localhost)
            val http = nettyClient("https://127.0.0.1:${server.port}", trust = [TestCertificates.authority])
            assertEquals(List(20) { "ok" }, calls(http, 20))
        }
        assertEquals(1, all.ports.size)
    }

    @Test
    fun `a server that takes fewer streams at once is given a second connection`() = live {
        val all = AllAtOnce(8)
        resourceScope {
            val server = nettyServer(all.handler, host = "127.0.0.1", tls = TestCertificates.localhost, http2 = { initialSettings().maxConcurrentStreams(5) })
            val http = nettyClient("https://127.0.0.1:${server.port}", trust = [TestCertificates.authority])
            // The first request makes the connection and learns the limit, so that the others do not wait for it.
            http(Request(GET, ["first"]))
            calls(http, 8)
        }
        assertEquals(2, all.ports.size)
    }

    @Test
    fun `a server of HTTP 1_1 over TLS is spoken to in HTTP 1_1`() = live {
        val all = AllAtOnce(3)
        resourceScope {
            val server = nettyServer(all.handler, host = "127.0.0.1", tls = TestCertificates.localhost, http2 = null)
            val http = nettyClient("https://127.0.0.1:${server.port}", trust = [TestCertificates.authority])
            calls(http, 3)
        }
        assertEquals(3, all.ports.size)
    }

    @Test
    fun `a client without HTTP 2 speaks HTTP 1_1 over TLS`() = live {
        val all = AllAtOnce(3)
        resourceScope {
            val server = nettyServer(all.handler, host = "127.0.0.1", tls = TestCertificates.localhost)
            val http = nettyClient("https://127.0.0.1:${server.port}", trust = [TestCertificates.authority], http2 = null)
            calls(http, 3)
        }
        assertEquals(3, all.ports.size)
    }

    @Test
    fun `a response that is not read to its end ends its stream and not the connection`() = live {
        val ports: MutableSet<Port> = ConcurrentHashMap.newKeySet()
        val handler: HttpHandler = { request ->
            ports += connection()!!.port
            if (request.path == ["endless"]) Response(Status.Ok, body = Content(flow { while (true) emit("tick".encodeToByteString()) }))
            else Response(Status.Ok, body = Content("after"))
        }
        resourceScope {
            val server = nettyServer(handler, host = "127.0.0.1", tls = TestCertificates.localhost)
            val http = nettyClient("https://127.0.0.1:${server.port}", trust = [TestCertificates.authority])
            http.exchange(Request(GET, ["endless"])) { response -> response.body.chunks().first() }
            assertEquals("after", http(Request(GET, ["after"])).body.decodeToString())
        }
        assertEquals(1, ports.size)
    }
}
