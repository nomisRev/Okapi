package http.netty

import arrow.fx.coroutines.resourceScope
import http.ConnectionFailed
import http.Method.GET
import http.Port
import http.Request
import http.Response
import http.Status
import http.connection
import http.engine.TestCertificates
import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelPromise
import io.netty.channel.socket.nio.NioSocketChannel
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.LastHttpContent
import io.netty.handler.ssl.ClientAuth
import io.netty.handler.ssl.util.InsecureTrustManagerFactory
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import testing.scenario

class ClientClosedTest {
    /** Hold TLS activation until the caller has suspended, then hold caller dispatch until channelInactive. */
    private fun rejected(clientTrustedByServer: Boolean) = runBlocking(Dispatchers.Default) {
        resourceScope {
            val server = nettyServer({ error("No request should reach this server") }, host = "127.0.0.1",
                tls = TestCertificates.localhost,
                ssl = { if (!clientTrustedByServer) trustManager(InsecureTrustManagerFactory.INSTANCE).clientAuth(ClientAuth.REQUIRE) })
            repeat(5) { scenario {
                val inactive = event("client observed channelInactive")
                val active = CompletableDeferred<ChannelHandlerContext>()
                val dispatcher = HeldDispatcher(held = true)
                val http = nettyClient("https://127.0.0.1:${server.port}",
                    trust = if (clientTrustedByServer) [] else [TestCertificates.authority],
                    bootstrap = {
                        channelFactory { NioSocketChannel().apply {
                            pipeline().addLast(object : ChannelInboundHandlerAdapter() {
                                override fun channelActive(ctx: ChannelHandlerContext) { active.complete(ctx) }
                                override fun channelInactive(ctx: ChannelHandlerContext) {
                                    ctx.fireChannelInactive()
                                    inactive.signal()
                                }
                            })
                        } }
                    })
                try {
                    val request = async(dispatcher, start = CoroutineStart.UNDISPATCHED) {
                        assertFailsWith<ConnectionFailed> { http(Request(GET, ["x"])) }
                    }
                    val ctx = active.await()
                    ctx.executor().execute { ctx.fireChannelActive() }
                    inactive.await()
                    dispatcher.release()
                    request.await()
                } finally { dispatcher.release() }
            } }
        }
    }

    @Test
    fun `a rejected client certificate remains a connection failure when setup resumes late`() = rejected(false)

    @Test
    fun `a server that is not believed is a connection that failed`() = rejected(true)

    @Test
    fun `a connection is used again after its response arrives before its caller resumes`() = runBlocking(Dispatchers.Default) { scenario {
        val received = List(5) { event("response $it received") }
        val dispatcher = HeldDispatcher()
        val ports = CopyOnWriteArrayList<Port?>()
        var responseIndex = 0
        resourceScope {
            val server = nettyServer({ ports += connection()?.port; Response(Status.Ok) }, host = "127.0.0.1")
            val http = nettyClient("http://127.0.0.1:${server.port}", pipeline = {
                addBefore("http", "hold-caller", object : ChannelDuplexHandler() {
                    override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
                        if (msg is HttpRequest) dispatcher.hold()
                        ctx.write(msg, promise)
                    }
                    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
                        val last = msg is LastHttpContent
                        ctx.fireChannelRead(msg)
                        if (last) received[responseIndex++].signal()
                    }
                })
            })
            try {
                repeat(5) { index ->
                    val call = async(dispatcher) { http(Request(GET, ["x"])) }
                    received[index].await()
                    dispatcher.release()
                    call.await()
                }
            } finally { dispatcher.release() }
        }
        assertEquals(1, ports.toSet().size, "$ports")
    } }
}
