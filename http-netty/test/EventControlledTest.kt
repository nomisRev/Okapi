package http.netty

import arrow.fx.coroutines.resourceScope
import http.*
import http.Method.GET
import http.Method.POST
import http.engine.TestCertificates
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.io.bytestring.encodeToByteString
import testing.scenario

/** Pilot tests: each iteration has fresh events and real Netty event loops. */
class EventControlledTest {
    private val repeats = (System.getenv("EVENT_TEST_REPEATS")?.toInt() ?: 10).also { require(it > 0) }

    @Test fun `closure is observed before the first HTTP2 reservation`() = runBlocking(Dispatchers.Default) {
        for (tls in [false, true]) repeat(repeats) { iteration ->
            scenario {
                val reservation = gate("first reservation")
                val inactive = event("client observed channelInactive")
                val channel = CompletableDeferred<Channel>()
                resourceScope {
                    val server = nettyServer({ error("No request may be sent") }, host = "127.0.0.1",
                        tls = if (tls) TestCertificates.localhost else null, h2c = !tls)
                    val scheme = if (tls) "https" else "http"
                    val http = nettyClient("$scheme://127.0.0.1:${server.port}",
                        trust = [TestCertificates.authority], h2c = !tls)
                    val probe = BeforeReservation { connected ->
                        // Last in the parent pipeline: Http2ClientConnection has handled inactivity before we signal.
                        connected.pipeline().addLast(object : ChannelInboundHandlerAdapter() {
                            override fun channelInactive(ctx: ChannelHandlerContext) {
                                ctx.fireChannelInactive()
                                inactive.signal()
                            }
                        })
                        channel.complete(connected)
                        reservation.pause()
                    }
                    val request = async(probe) {
                        assertFailsWith<ConnectionFailed> { http(Request(GET, ["never"])) }
                    }
                    reservation.awaitArrival()
                    // Vary scheduling without relying on elapsed time for correctness.
                    repeat(iteration % 7) { yield() }
                    val connected = channel.await()
                    assertTrue(connected.isActive)
                    connected.close()
                    inactive.await()
                    assertFalse(connected.isActive)
                    reservation.release()
                    assertContains(request.await().message!!, "No stream is available on the new HTTP/2 connection")
                }
            }
        }
    }

    @Test fun `upload failure happens after the response block begins`() = runBlocking(Dispatchers.Default) {
        repeat(repeats) { iteration ->
            scenario {
                val responseStarted = event("response block entered")
                resourceScope {
                    val server = nettyServer({ request -> Response(Status.Ok, body = Content(request.body.chunks())) }, host = "127.0.0.1")
                    val http = nettyClient("http://127.0.0.1:${server.port}")
                    val body = Content(flow {
                        emit("first".encodeToByteString())
                        responseStarted.await()
                        repeat(iteration % 7) { yield() }
                        error("the stream of the request broke")
                    })
                    val failure = assertFailsWith<IllegalStateException> {
                        http.exchange(Request(POST, ["echo"], body = body)) { response ->
                            responseStarted.signal()
                            response.body.toByteString()
                        }
                    }
                    assertEquals("the stream of the request broke", failure.message)
                }
            }
        }
    }

    @Test fun `shutdown starts while a handler is held and lets it finish`() = runBlocking(Dispatchers.Default) {
        repeat(repeats) {
            scenario {
                val handler = gate("handler response")
                val shutdown = event("listener closed")
                val stop = event("stop server")
                val port = CompletableDeferred<Port>()
                val owner = launch {
                    resourceScope {
                        val server = nettyServer({ handler.pause(); Response(Status.Ok, body = Content("done")) },
                            host = "127.0.0.1", bootstrap = {
                                handler(object : ChannelInboundHandlerAdapter() {
                                    override fun channelInactive(ctx: ChannelHandlerContext) {
                                        ctx.fireChannelInactive()
                                        shutdown.signal()
                                    }
                                })
                            })
                        port.complete(server.port)
                        stop.await()
                    }
                }
                resourceScope {
                    val http = nettyClient("http://127.0.0.1:${port.await()}")
                    val answer = async { http(Request(GET, ["slow"])).body.decodeToString() }
                    handler.awaitArrival()
                    stop.signal()
                    shutdown.await()
                    assertFalse(owner.isCompleted)
                    handler.release()
                    assertEquals("done", answer.await())
                    owner.join()
                    assertFailsWith<ConnectionFailed> { http(Request(GET, ["after"])) }
                }
            }
        }
    }
}
