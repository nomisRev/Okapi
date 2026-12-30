package http.netty

import arrow.fx.coroutines.resourceScope
import http.Content
import http.HttpClient
import http.HttpHandler
import http.Method.GET
import http.Method.POST
import http.Port
import http.Request
import http.Response
import http.Status
import http.chunks
import http.connection
import http.decodeToString
import http.engine.TestCertificates
import http.engine.StreamRace
import http.engine.StreamTransfer
import io.netty.bootstrap.ServerBootstrap
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelInitializer
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.nio.NioIoHandler
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.nio.NioServerSocketChannel
import io.netty.handler.codec.http2.DefaultHttp2DataFrame
import io.netty.handler.codec.http2.DefaultHttp2Headers
import io.netty.handler.codec.http2.DefaultHttp2HeadersFrame
import io.netty.handler.codec.http2.DefaultHttp2ResetFrame
import io.netty.handler.codec.http2.Http2Error
import io.netty.handler.codec.http2.Http2FrameCodec
import io.netty.handler.codec.http2.Http2FrameCodecBuilder
import io.netty.handler.codec.http2.Http2HeadersFrame
import io.netty.handler.codec.http2.Http2FrameStream
import io.netty.util.ReferenceCountUtil
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertFailsWith
import http.ConnectionFailed
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.encodeToByteString

/** The client over HTTP/2: what it does with its connections. The server tells them apart by the port of the client. */
class Http2ClientTest {
    private fun live(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(30.seconds) { block() } }

    /** A handler that answers when [count] requests are in, so that they are all open at once, and tells from which ports they came. */
    private class AllAtOnce(private val count: Int) {
        /** For each port, the requests that came from it and waited for the others. */
        val waited = ConcurrentHashMap<Port, java.util.concurrent.atomic.AtomicInteger>()
        val ports: Set<Port> get() = waited.keys
        private val arrived = java.util.concurrent.atomic.AtomicInteger()
        private val all = CompletableDeferred<Unit>()
        val handler: HttpHandler = { request ->
            val port = connection()!!.port
            waited.computeIfAbsent(port) { java.util.concurrent.atomic.AtomicInteger() }
            if (request.path != ["first"]) {
                waited.getValue(port).incrementAndGet()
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
            // Requests at once to an origin without a connection make one each.
            http(Request(GET, ["first"]))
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
        // The three that the first connection has no stream for make a connection each, unless one of them is made in time for the others.
        val carried = all.waited.values.map { it.get() }
        assertEquals(8, carried.sum())
        assertEquals(5, carried.max())
        kotlin.test.assertTrue(all.ports.size in 2..4, "${all.ports.size} connections")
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
    fun `a chunk yield budget must be positive`() = live {
        for (budget in [0, -1]) resourceScope {
            assertFailsWith<IllegalArgumentException> {
                nettyServer({ Response(Status.Ok) }, chunksPerYield = budget)
            }
        }
    }

    @Test
    fun `a producer of immediate chunks lets the event loop run`() = live {
        for (h2c in [false, true]) for (text in ["", "tick"]) resourceScope {
            val loop = CompletableDeferred<io.netty.channel.EventLoop>()
            val queued = CompletableDeferred<Int>()
            var produced = 0
            val server = nettyServer({
                Response(Status.Ok, body = Content(flow {
                    loop.await().execute { queued.complete(produced) }
                    repeat(1024) {
                        emit(text.encodeToByteString())
                        produced++
                    }
                }))
            }, host = "127.0.0.1", h2c = h2c, chunksPerYield = 7, pipeline = { loop.complete(channel().eventLoop()) })
            val http = nettyClient("http://127.0.0.1:${server.port}", h2c = h2c)
            assertEquals(text.repeat(1024), http(Request(GET, ["immediate"])).body.decodeToString())
            assertTrue(queued.await() < 1024, "The producer exhausted all chunks before a queued event-loop task ran: '$text'")
        }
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

    @Test
    fun `a cancelled reader leaves window space for a sibling and the next request`() = live {
        val ports: MutableSet<Port> = ConcurrentHashMap.newKeySet()
        val races = List(16, ::StreamRace)
        val transfer = StreamTransfer(512 * 1024L + 17)
        resourceScope {
            val server = nettyServer({ request ->
                ports += checkNotNull(connection()).port
                when (request.path.first()) {
                    "race" -> races[request.path.last().toInt()].handler(request)
                    "give" -> transfer.handler(request)
                    else -> Response(Status.Ok, body = Content("after"))
                }
            }, host = "127.0.0.1", h2c = true)
            val client = nettyClient("http://127.0.0.1:${server.port}", h2c = true,
                http2 = { initialSettings().initialWindowSize(16_384) })
            for ([seed, race] in races.withIndex()) {
                race.exercise(client) {
                    val started = CompletableDeferred<Unit>()
                    launch {
                        client.exchange(Request(GET, ["give"])) { response ->
                            started.complete(Unit)
                            transfer.verify(response.body, "sibling of seed $seed")
                        }
                    }
                    started.await()
                }
                assertEquals("after", client(Request(GET, ["after"])).body.decodeToString())
                assertEquals(1, ports.size, "seed $seed: $ports")
            }
        }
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
    fun `response trailers finish the stream and leave the connection open`() = live {
        // RFC 9113, 8.1. Only the trailing HEADERS carry END_STREAM.
        odd({ ctx, frame, _ ->
            val stream = frame.stream()
            ctx.write(DefaultHttp2HeadersFrame(DefaultHttp2Headers().status("200").add("trailer", "x-parts")).stream(stream))
            ctx.write(DefaultHttp2DataFrame(Unpooled.wrappedBuffer("ok".toByteArray())).stream(stream))
            ctx.writeAndFlush(DefaultHttp2HeadersFrame(DefaultHttp2Headers().add("x-parts", "1"), true).stream(stream))
        }) { port, seen ->
            resourceScope {
                val http = nettyClient("http://127.0.0.1:$port", h2c = true)
                val first = http(Request(GET, ["first"]))
                assertEquals(Status.Ok to "ok", first.status to first.body.decodeToString())
                assertEquals(null, first.headers["X-Parts"])
                assertEquals("1", first.trailers.await()["X-Parts"])
                val next = http(Request(GET, ["next"]))
                assertEquals("1", next.headers["connection-number"])
                assertEquals(null, next.headers["X-Parts"])
            }
            assertEquals(2, seen.get())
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
    fun `GOAWAY finishes the accepted sibling and retries only the unprocessed request`() = live {
        // RFC 9113, 6.8 and 8.7. Neither response has begun when GOAWAY arrives.
        val accepted = CompletableDeferred<Unit>()
        var stream: Http2FrameStream? = null
        odd({ ctx, frame, codec ->
            val first = stream
            if (first == null) {
                stream = frame.stream()
                accepted.complete(Unit)
            } else {
                codec.goAway(ctx, first.id(), Http2Error.NO_ERROR.code(), io.netty.buffer.Unpooled.EMPTY_BUFFER, ctx.newPromise())
                ctx.writeAndFlush(DefaultHttp2HeadersFrame(DefaultHttp2Headers().status("204"), true).stream(first))
            }
        }, times = 2) { port, seen ->
            resourceScope {
                val client = nettyClient("http://127.0.0.1:$port", h2c = true)
                val first = async { client(Request(GET, ["first"])) }
                accepted.await()
                val retry = client(Request(GET, ["retry"]))
                assertEquals(Status.NoContent, first.await().status)
                assertEquals("2", retry.headers["connection-number"])
                assertEquals(3, seen.get())
                assertEquals("2", client(Request(GET, ["next"])).headers["connection-number"])
                assertEquals(4, seen.get())
            }
        }
    }

    @Test
    fun `a refused stream cannot replay an upload that already started`() = live {
        val subscribed = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val body = Content(flow {
            try {
                emit("one".encodeToByteString())
                check(subscribed.complete(Unit))
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        })
        odd({ ctx, frame, _ ->
            val stream = frame.stream()
            subscribed.invokeOnCompletion {
                ctx.writeAndFlush(DefaultHttp2ResetFrame(Http2Error.REFUSED_STREAM).stream(stream))
            }
        }) { port, seen ->
            resourceScope {
                val client = nettyClient("http://127.0.0.1:$port", h2c = true)
                assertFailsWith<ConnectionFailed> { client(Request(POST, ["once"], body = body)) }
                stopped.await()
                assertEquals(1, seen.get())
                assertEquals("1", client(Request(GET, ["after"])).headers["connection-number"])
                assertEquals(2, seen.get())
            }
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
}
