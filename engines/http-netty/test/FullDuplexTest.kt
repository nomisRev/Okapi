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
import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelPromise
import io.netty.handler.codec.http.HttpContent
import io.netty.handler.codec.http.LastHttpContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString
import testing.scenario

/** Issue 17: what the Netty client does with a request that is still being sent when its response arrives. SocketContract has the rest. */
class FullDuplexTest {
    private val echo: HttpHandler = { request -> Response(Status.Ok, body = Content(request.body.chunks())) }

    private fun <A> served(tls: Boolean, block: suspend (http.HttpClient) -> A): A = runBlocking(Dispatchers.Default) {
        withTimeout(20.seconds) {
            resourceScope {
                val server = nettyServer(echo, host = "127.0.0.1", tls = if (tls) TestCertificates.localhost else null)
                val scheme = if (tls) "https" else "http"
                block(nettyClient("$scheme://127.0.0.1:${server.port}", trust = [TestCertificates.authority]))
            }
        }
    }

    @Test
    fun `a request that is sent slowly over TLS is echoed whole`() = served(tls = true) { http ->
        scenario {
            val read = event("response head received")
            val first = ByteString(ByteArray(64 * 1024) { it.toByte() })
            val rest = "and the rest".encodeToByteString()
            val body = Content(flow { emit(first); read.await(); emit(rest) })
            val size = http.exchange(Request(POST, ["echo"], body = body)) { response ->
                read.signal()
                response.body.toByteString().size
            }
            assertEquals(first.size + rest.size, size)
        }
    }

    /** A body that never ends, and says when its sending began and when it was stopped. */
    private fun endless(started: CompletableDeferred<Unit>, stopped: CompletableDeferred<Unit>) = Content(flow {
        started.complete(Unit)
        try {
            emit(ByteString(ByteArray(1024)))
            awaitCancellation()
        } finally {
            stopped.complete(Unit)
        }
    })

    @Test
    fun `a request is stopped when its response is all here`() {
        // Hold caller continuations after the first body write until the whole early response arrives.
        for (held in [false, true]) for (close in [false, true]) runBlocking(Dispatchers.Default) {
            val dispatcher = HeldDispatcher()
            val received = CompletableDeferred<Unit>()
            val written = CompletableDeferred<Unit>()
            withTimeout(20.seconds) {
                resourceScope {
                    // The answer waits until the body has begun. One that comes before is right too, but then the body is
                    // never collected, and has nothing that could say it was stopped.
                    val started = CompletableDeferred<Unit>()
                    val server = nettyServer({ request ->
                        if (request.path == ["early"]) {
                            started.await()
                            if (held) written.await()
                            Response(Status.ContentTooLarge, if (close) ["Connection" to "close"] else [], Content("no"))
                        } else Response(Status.Ok, body = Content("yes"))
                    }, host = "127.0.0.1")
                    val http = nettyClient("http://127.0.0.1:${server.port}", pipeline = {
                        if (held) addBefore("http", "hold-upload", object : ChannelDuplexHandler() {
                            override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
                                val body = msg is HttpContent && msg.content().isReadable
                                if (!received.isCompleted && body) dispatcher.hold()
                                ctx.write(msg, promise)
                                if (body) written.complete(Unit)
                            }
                            override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
                                val last = msg is LastHttpContent
                                ctx.fireChannelRead(msg)
                                if (last) received.complete(Unit)
                            }
                        })
                    })
                    val stopped = CompletableDeferred<Unit>()
                    val response = try {
                        val call = async(dispatcher) { http(Request(POST, ["early"], body = endless(started, stopped))) }
                        if (held) received.await()
                        dispatcher.release()
                        call.await()
                    } finally { dispatcher.release() }
                    assertEquals(Status.ContentTooLarge, response.status)
                    stopped.await()
                    // The connection was in the middle of a request: the next one goes over another.
                    assertEquals("yes", http(Request(POST, ["next"], body = Content("x"))).body.toByteString().toByteArray().decodeToString())
                }
            }
        }
    }
}
