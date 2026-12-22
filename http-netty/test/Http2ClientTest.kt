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
import io.netty.bootstrap.ServerBootstrap
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelInitializer
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.nio.NioIoHandler
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.nio.NioServerSocketChannel
import io.netty.handler.codec.http2.DefaultHttp2Headers
import io.netty.handler.codec.http2.DefaultHttp2HeadersFrame
import io.netty.handler.codec.http2.DefaultHttp2ResetFrame
import io.netty.handler.codec.http2.Http2Error
import io.netty.handler.codec.http2.Http2FrameCodec
import io.netty.handler.codec.http2.Http2FrameCodecBuilder
import io.netty.handler.codec.http2.Http2HeadersFrame
import io.netty.util.ReferenceCountUtil
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertFailsWith
import http.ConnectionFailed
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

    /**
     * A server of h2c that does [first] with the first [times] requests it is sent, and answers the others with 200 and the number of their connection.
     * It counts the requests that reach it.
     */
    private suspend fun <A> odd(first: (ChannelHandlerContext, Http2HeadersFrame, Http2FrameCodec) -> Unit, times: Int = 1, block: suspend (port: Int, seen: AtomicInteger) -> A): A {
        val group = MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory())
        val seen = AtomicInteger()
        val connections = AtomicInteger()
        try {
            val channel = ServerBootstrap().group(group).channel(NioServerSocketChannel::class.java).childHandler(object : ChannelInitializer<SocketChannel>() {
                override fun initChannel(channel: SocketChannel) {
                    val number = connections.incrementAndGet()
                    val codec = Http2FrameCodecBuilder.forServer().build()
                    channel.pipeline().addLast(codec, object : ChannelInboundHandlerAdapter() {
                        override fun channelRead(ctx: ChannelHandlerContext, message: Any) {
                            if (message is Http2HeadersFrame) {
                                if (seen.incrementAndGet() <= times) first(ctx, message, codec)
                                else ctx.writeAndFlush(DefaultHttp2HeadersFrame(DefaultHttp2Headers().status("200").add("connection-number", "$number"), true).stream(message.stream()))
                            }
                            ReferenceCountUtil.release(message)
                        }
                    })
                }
            }).bind("127.0.0.1", 0).sync().channel()
            return block((channel.localAddress() as InetSocketAddress).port, seen)
        } finally {
            group.shutdownGracefully(0, 0, java.util.concurrent.TimeUnit.SECONDS).sync()
        }
    }

    @Test
    fun `a request that the server refuses is sent again`() = live {
        odd({ ctx, frame, _ -> ctx.writeAndFlush(DefaultHttp2ResetFrame(Http2Error.REFUSED_STREAM).stream(frame.stream())) }) { port, seen ->
            resourceScope {
                val http = nettyClient("http://127.0.0.1:$port", h2c = true)
                assertEquals(Status.Ok, http(Request(GET, ["x"])).status)
            }
            assertEquals(2, seen.get())
        }
    }

    @Test
    fun `a request after the last that a server took is sent again on a new connection`() = live {
        odd({ ctx, _, codec -> codec.goAway(ctx, 0, Http2Error.NO_ERROR.code(), io.netty.buffer.Unpooled.EMPTY_BUFFER, ctx.newPromise()); ctx.flush() }) { port, seen ->
            resourceScope {
                val http = nettyClient("http://127.0.0.1:$port", h2c = true)
                val response = http(Request(GET, ["x"]))
                assertEquals("2", response.headers["connection-number"])
            }
            assertEquals(2, seen.get())
        }
    }

    @Test
    fun `a request that the server cancels is not sent again`() = live {
        odd({ ctx, frame, _ -> ctx.writeAndFlush(DefaultHttp2ResetFrame(Http2Error.CANCEL).stream(frame.stream())) }) { port, seen ->
            resourceScope {
                val http = nettyClient("http://127.0.0.1:$port", h2c = true)
                val failure = assertFailsWith<ConnectionFailed> { http(Request(GET, ["x"])) }
                assertEquals("The stream ended with CANCEL before the response began", failure.message)
            }
            assertEquals(1, seen.get())
        }
    }

    @Test
    fun `a request is sent again once only`() = live {
        odd({ ctx, frame, _ -> ctx.writeAndFlush(DefaultHttp2ResetFrame(Http2Error.REFUSED_STREAM).stream(frame.stream())) }, times = 5) { port, seen ->
            resourceScope {
                val http = nettyClient("http://127.0.0.1:$port", h2c = true)
                val failure = assertFailsWith<ConnectionFailed> { http(Request(GET, ["x"])) }
                assertEquals("The stream ended with REFUSED_STREAM before the response began", failure.message)
            }
            assertEquals(2, seen.get())
        }
    }

    @Test
    fun `requests that wait for the first connection to an origin fail with it`() = live {
        // A socket that closes each connection that it accepts, before the handshake of TLS: the connect fails, and the attempts are counted.
        val socket = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val accepted = AtomicInteger()
        val acceptor = Thread { runCatching { while (true) socket.accept().use { accepted.incrementAndGet() } } }.apply { isDaemon = true; start() }
        try {
            resourceScope {
                val http = nettyClient("https://127.0.0.1:${socket.localPort}", trust = [TestCertificates.authority])
                val failures = kotlinx.coroutines.coroutineScope { List(20) { async { runCatching { http(Request(GET, ["x"])) }.exceptionOrNull() } }.awaitAll() }
                assertEquals(List(20) { true }, failures.map { it is ConnectionFailed })
            }
            assertEquals(1, accepted.get())
        } finally {
            socket.close()
            acceptor.join()
        }
    }
}
