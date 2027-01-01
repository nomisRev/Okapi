package http.netty

import arrow.fx.coroutines.resourceScope
import http.*
import http.Method.GET
import http.Method.POST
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
