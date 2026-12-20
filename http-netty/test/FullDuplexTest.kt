package http.netty

import arrow.fx.coroutines.resourceScope
import http.Content
import http.HttpHandler
import http.Method.POST
import http.Request
import http.Response
import http.Status
import http.chunks
import http.engine.TestCertificates
import http.toByteString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString

/** Issue 17: what the Netty client does with a request that is still being sent when its response arrives. SocketContract has the rest. */
class FullDuplexTest {
    private val echo: HttpHandler = { request -> Response(Status.Ok, body = Content(request.body.chunks())) }

    private fun <A> served(tls: Boolean, block: suspend (http.HttpClient) -> A): A = runBlocking(Dispatchers.Default) {
        withTimeout(20.seconds) {
            resourceScope {
                val server = nettyServer(echo, host = "127.0.0.1", tls = if (tls) TestCertificates.localhost else null)
                val scheme = if (tls) "https" else "http"
                block(nettyClient("$scheme://127.0.0.1:${server.port}", trust = listOf(TestCertificates.authority)))
            }
        }
    }

    @Test
    fun `a request that is sent slowly over TLS is echoed whole`() = served(tls = true) { http ->
        // TLS is slower than the server's answer: the head of the response is back before the request is all sent.
        val first = ByteString(ByteArray(64 * 1024) { it.toByte() })
        val rest = "and the rest".encodeToByteString()
        val body = Content(flow { emit(first); delay(300.milliseconds); emit(rest) })
        assertEquals(first.size + rest.size, http(Request(POST, ["echo"], body = body)).body.toByteString().size)
    }

    /** A body that never ends, and says when its sending was stopped. */
    private fun endless(stopped: CompletableDeferred<Unit>) = Content(flow {
        try {
            while (true) {
                emit(ByteString(ByteArray(1024)))
                delay(5.milliseconds)
            }
        } finally {
            stopped.complete(Unit)
        }
    })

    @Test
    fun `a request is stopped when its response is all here`() {
        for (close in [false, true]) runBlocking(Dispatchers.Default) {
            withTimeout(20.seconds) {
                resourceScope {
                    val server = nettyServer({ request ->
                        if (request.path == ["early"]) Response(Status.ContentTooLarge, if (close) ["Connection" to "close"] else [], Content("no"))
                        else Response(Status.Ok, body = Content("yes"))
                    }, host = "127.0.0.1")
                    val http = nettyClient("http://127.0.0.1:${server.port}")
                    val stopped = CompletableDeferred<Unit>()
                    val response = http(Request(POST, ["early"], body = endless(stopped)))
                    assertEquals(Status.ContentTooLarge, response.status)
                    stopped.await()
                    // The connection was in the middle of a request: the next one goes over another.
                    assertEquals("yes", http(Request(POST, ["next"], body = Content("x"))).body.toByteString().toByteArray().decodeToString())
                }
            }
        }
    }

    @Test
    fun `a request whose stream fails after its response began fails the response`() = served(tls = false) { http ->
        val failure = assertFailsWith<IllegalStateException> {
            http.exchange(Request(POST, ["echo"], body = Content(flow {
                emit("first".encodeToByteString())
                delay(200.milliseconds)
                error("the stream of the request broke")
            }))) { response -> response.body.toByteString() }
        }
        assertEquals("the stream of the request broke", failure.message)
    }
}
