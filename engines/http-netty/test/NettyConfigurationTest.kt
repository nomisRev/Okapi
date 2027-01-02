package http.netty

import arrow.fx.coroutines.resourceScope
import http.ConnectionFailed
import http.Content
import http.HttpHandler
import http.Method.GET
import http.Method.POST
import http.Origin
import http.Request
import http.Response
import http.Status
import http.decodeToString
import http.engine.TestCertificates
import http.toByteString
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelOption
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.nio.NioIoHandler
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.HttpResponse
import io.netty.handler.ssl.ClientAuth
import io.netty.handler.ssl.util.InsecureTrustManagerFactory
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.INFINITE
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString

/** Netty configured with its own types, and the two limits that it has no correct handler for. */
class NettyConfigurationTest {
    private fun live(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(30.seconds) { block() } }

    private val ok: HttpHandler = { request -> Response(Status.Ok, body = Content("<${request.body.decodeToString()}>")) }

    /** Counts the messages of [type] that pass. */
    private class Counting(private val type: Class<*>, private val seen: AtomicInteger) : ChannelInboundHandlerAdapter() {
        override fun channelRead(ctx: ChannelHandlerContext, message: Any) {
            if (type.isInstance(message)) seen.incrementAndGet()
            ctx.fireChannelRead(message)
        }
    }

    // RFC 9110, 6.6.1, and 5.6.7 for its text: the day has two digits.
    @Test
    fun `a response says the time of the clock in Date unless its handler did`() = live {
        var now = Instant.parse("1994-11-06T08:49:37.9Z")
        val clock = object : Clock { override fun now(): Instant = now }
        val own = "Mon, 01 Jan 2024 00:00:00 GMT"
        val handler: HttpHandler = { request ->
            when (request.path) {
                ["own"] -> Response(Status.Ok, ["Date" to own])
                ["fails"] -> error("no")
                else -> Response(Status.Ok)
            }
        }
        resourceScope {
            val quiet = kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }
            val server = nettyServer(handler, host = "127.0.0.1", context = quiet, clock = clock, h2c = true)
            fun dates(request: String): List<String> = Socket("127.0.0.1", server.port.number).use { socket ->
                socket.getOutputStream().apply { write(request.toByteArray()); flush() }
                socket.getInputStream().readBytes().decodeToString().lines().filter { it.startsWith("date:", ignoreCase = true) }.map { it.substringAfter(':').trim() }
            }
            fun get(path: String) = "GET /$path HTTP/1.1\r\nHost: a\r\nConnection: close\r\n\r\n"
            withContext(Dispatchers.IO) {
                val first = "Sun, 06 Nov 1994 08:49:37 GMT"
                assertEquals([first], dates(get("x")))
                assertEquals([own], dates(get("own")))
                assertEquals([first], dates(get("fails")))
                // Refused by the engine: no `Host`.
                assertEquals([first], dates("GET /x HTTP/1.1\r\n\r\n"))
                now += 1.seconds
                assertEquals(["Sun, 06 Nov 1994 08:49:38 GMT"], dates(get("x")))
            }
            val http = nettyClient("http://127.0.0.1:${server.port}", h2c = true)
            assertEquals("Sun, 06 Nov 1994 08:49:38 GMT", http(Request(GET, ["x"])).headers["Date"])
        }
    }

    @Test
    fun `the limits of the parser and the handlers of a connection are those that were given`() = live {
        resourceScope {
            val asked = AtomicInteger()
            val answered = AtomicInteger()
            val long = "v".repeat(20_000)
            val echo: HttpHandler = { request -> Response(Status.Ok, ["X-Long" to request.headers["X-Long"].orEmpty()]) }
            val strict = nettyServer(echo, host = "127.0.0.1")
            val server = nettyServer(
                echo, host = "127.0.0.1",
                decoder = { setMaxHeaderSize(64 * 1024) },
                pipeline = { addBefore("http", "counting", Counting(HttpRequest::class.java, asked)) },
            )
            val http = nettyClient(
                decoder = { setMaxHeaderSize(64 * 1024) },
                pipeline = { addBefore("http", "counting", Counting(HttpResponse::class.java, answered)) },
            )
            fun request(port: Any) = Request(GET, ["x"], headers = ["X-Long" to long], origin = Origin("http://127.0.0.1:$port"))
            assertEquals(Status(431), http(request(strict.port)).status)
            assertEquals(long, http(request(server.port)).headers["X-Long"])
            assertEquals(1 to 2, asked.get() to answered.get())
        }
    }

    @Test
    fun `a group that was given is used and is not shut down and AUTO_READ stays off`() = live {
        val group = MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory())
        try {
            val reads = ArrayList<Boolean>()
            val threads = java.util.concurrent.ConcurrentHashMap.newKeySet<Thread>()
            resourceScope {
                val server = nettyServer(
                    { threads += Thread.currentThread(); Response(Status.Ok, body = Content("yes")) }, host = "127.0.0.1",
                    bootstrap = { group(group).childOption(ChannelOption.AUTO_READ, true) },
                    pipeline = { reads += channel().config().isAutoRead },
                )
                val http = nettyClient("http://127.0.0.1:${server.port}", bootstrap = { group(group).option(ChannelOption.AUTO_READ, true) }, pipeline = { reads += channel().config().isAutoRead })
                assertEquals("yes", http(Request(GET, ["x"])).body.decodeToString())
            }
            assertEquals([false, false], reads)
            assertEquals(1, threads.size)
            assertFalse(group.isShuttingDown)
        } finally {
            group.shutdownGracefully(0, 0, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `a server that asks for a certificate of its client takes the one that is given`() = live {
        // The certificates of the tests are for servers only, so this server takes any, and insists on one.
        resourceScope {
            val server = nettyServer(ok, host = "127.0.0.1", tls = TestCertificates.localhost, ssl = { trustManager(InsecureTrustManagerFactory.INSTANCE).clientAuth(ClientAuth.REQUIRE) })
            val origin = "https://127.0.0.1:${server.port}"
            val trust = [TestCertificates.authority]
            val known = nettyClient(origin, trust, ssl = {
                keyManager(TestCertificates.localhost.chain.byteInputStream(), TestCertificates.localhost.privateKey.byteInputStream())
            })
            assertEquals(Status.Ok, known(Request(GET, ["x"])).status)
            assertFailsWith<ConnectionFailed> { nettyClient(origin, trust)(Request(GET, ["x"])) }
        }
    }

    @Test
    fun `a configuration that cannot be is refused before the server listens`() = live {
        resourceScope {
            assertFailsWith<IllegalArgumentException> { nettyServer(ok, ssl = { }) }
            assertFailsWith<IllegalArgumentException> { nettyServer(ok, headersTimeout = Duration.ZERO) }
            assertFailsWith<IllegalArgumentException> { nettyServer(ok, idleTimeout = Duration.ZERO) }
        }
    }

    /** What a client gets that writes [parts], [gap] apart, and then nothing, and how long after its first byte the server closed. `null` when it did not in 2 s. */
    private suspend fun talk(handler: HttpHandler, head: Duration, idle: Duration, vararg parts: String, gap: Duration = 60.milliseconds): Pair<String, Duration>? = resourceScope {
        val server = nettyServer(handler, host = "127.0.0.1", headersTimeout = head, idleTimeout = idle)
        withContext(Dispatchers.IO) {
            val began = TimeSource.Monotonic.markNow()
            Socket("127.0.0.1", server.port.number).use { socket ->
                socket.soTimeout = 2_000
                // It reads as it writes: what a server said before it closed is lost to a client that writes on and reads later.
                val writing = launch {
                    try {
                        for ([index, part] in parts.withIndex()) {
                            if (index > 0) delay(gap)
                            socket.getOutputStream().apply { write(part.toByteArray()); flush() }
                        }
                    } catch (_: SocketException) {
                    }
                }
                val text = StringBuilder()
                try {
                    while (true) text.append(socket.getInputStream().read().takeIf { it >= 0 }?.toChar() ?: break)
                    text.toString() to began.elapsedNow()
                } catch (_: SocketTimeoutException) {
                    null
                } catch (_: SocketException) {
                    text.toString() to began.elapsedNow()
                } finally {
                    writing.cancel()
                }
            }
        }
    }

    private val get = "GET /x HTTP/1.1\r\nHost: x\r\n\r\n"

    @Test
    fun `a client that does nothing has 75 seconds when nothing else is said`() = live {
        resourceScope {
            val limits = ArrayList<Duration>()
            val server = nettyServer(ok, host = "127.0.0.1", pipeline = { limits += (get("http") as ServerConnection).idleTimeout })
            assertEquals(Status.Ok, nettyClient("http://127.0.0.1:${server.port}")(Request(GET, ["x"])).status)
            assertEquals([75.seconds], limits)
        }
    }

    @Test
    fun `without a limit a client may take as long as it likes`() = live {
        assertEquals(null, talk(ok, INFINITE, INFINITE, "GET /x HTTP/1.1\r\n"))
    }

    @Test
    fun `a head that does not come in time is answered with 408`() = live {
        // It goes on arriving, a little at a time, so it is never idle.
        val slow = Array(40) { if (it == 0) "GET /x HTTP/1.1\r\n" else "X-$it: y\r\n" }
        val [first, took] = talk(ok, 400.milliseconds, 5.seconds, *slow)!!
        assertTrue(first.startsWith("HTTP/1.1 408 ") && "connection: close" in first.lowercase(), first)
        assertTrue(took >= 400.milliseconds, "$took")
        // The second head on a connection has its own time, from its first byte.
        val [second, _] = talk(ok, 400.milliseconds, 5.seconds, get, *slow)!!
        assertTrue(second.startsWith("HTTP/1.1 200 ") && "HTTP/1.1 408 " in second, second)
        // One that sent nothing is told nothing.
        assertEquals("", talk(ok, 200.milliseconds, INFINITE)!!.first)
    }

    @Test
    fun `the time of a head is not for a connection between two requests nor for a body`() = live {
        val [text, _] = talk(ok, 200.milliseconds, 1200.milliseconds, get, get, gap = 500.milliseconds)!!
        assertEquals(2, text.split("HTTP/1.1 200 ").size - 1, text)
        val [body, _] = talk(ok, 200.milliseconds, 1200.milliseconds, "POST /x HTTP/1.1\r\nHost: x\r\nContent-Length: 2\r\n\r\na", "b", gap = 500.milliseconds)!!
        assertTrue(body.startsWith("HTTP/1.1 200 ") && "<ab>" in body, body)
    }

    @Test
    fun `a client that does nothing for the idle time is closed`() = live {
        val [between, took] = talk(ok, INFINITE, 300.milliseconds, get)!!
        assertTrue(between.startsWith("HTTP/1.1 200 ") && "408" !in between, between)
        assertTrue(took >= 300.milliseconds, "$took")
        // Half a short body: the handler was not called yet, so the client can be told.
        val [whole, _] = talk(ok, INFINITE, 300.milliseconds, "POST /x HTTP/1.1\r\nHost: x\r\nContent-Length: 10\r\n\r\nabc")!!
        assertTrue(whole.startsWith("HTTP/1.1 408 "), whole)
        // Half a stream, which the handler is reading.
        val [stream, _] = talk(ok, INFINITE, 300.milliseconds, "POST /x HTTP/1.1\r\nHost: x\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n")!!
        assertEquals("", stream)
    }

    @Test
    fun `a slow handler and a quiet stream and an upload that moves are not idle`() = live {
        resourceScope {
            val server = nettyServer({ request ->
                when (request.path.single()) {
                    "slow" -> { delay(1.seconds); Response(Status.Ok, body = Content("slow")) }
                    // It stops waiting for the body, and is slow by itself after that.
                    "gives-up" -> { withTimeoutOrNull(50.milliseconds) { request.body.toByteString() }; delay(1.seconds); Response(Status.Ok, body = Content("gave up")) }
                    "quiet" -> Response(Status.Ok, body = Content(flow { emit("a".encodeToByteString()); delay(1.seconds); emit("b".encodeToByteString()) }))
                    else -> Response(Status.Ok, body = Content("${request.body.toByteString().size}"))
                }
            }, host = "127.0.0.1", idleTimeout = 300.milliseconds)
            val http = nettyClient("http://127.0.0.1:${server.port}")
            suspend fun ask(path: String, body: Content = Content.Empty) = http(Request(POST, [path], body = body)).body.toByteString().toByteArray().decodeToString()
            assertEquals("slow", ask("slow"))
            assertEquals("ab", ask("quiet"))
            assertEquals("gave up", ask("gives-up", Content(flow { emit(ByteString(1)); awaitCancellation() })))
            assertEquals("10", ask("upload", Content(flow { repeat(10) { emit(ByteString(1)); delay(100.milliseconds) } })))
        }
    }

    @Test
    fun `a client that stops reading its response is closed and one that reads slowly is not`() = live {
        val size = 24_000_000
        resourceScope {
            for (whole in [true, false]) {
                val closures = Channel<CompletableDeferred<Unit>>(Channel.UNLIMITED)
                val server = nettyServer({
                    val piece = ByteString(ByteArray(1_000_000))
                    Response(Status.Ok, body = if (whole) Content(ByteString(ByteArray(size))) else Content(flow { repeat(24) { emit(piece) } }))
                }, host = "127.0.0.1", idleTimeout = 400.milliseconds, pipeline = {
                    val closed = CompletableDeferred<Unit>()
                    check(closures.trySend(closed).isSuccess)
                    addBefore("http", "closed-observer", object : ChannelInboundHandlerAdapter() {
                        override fun channelInactive(ctx: ChannelHandlerContext) {
                            ctx.fireChannelInactive()
                            closed.complete(Unit)
                        }
                    })
                })
                suspend fun read(pause: suspend (Int) -> Unit): Int = withContext(Dispatchers.IO) {
                    Socket().use { socket ->
                        socket.receiveBufferSize = 64 * 1024
                        socket.connect(java.net.InetSocketAddress("127.0.0.1", server.port.number))
                        socket.getOutputStream().apply { write(get.replace("\r\n\r\n", "\r\nConnection: close\r\n\r\n").toByteArray()); flush() }
                        val buffer = ByteArray(1_000_000)
                        var got = 0
                        try {
                            while (true) {
                                pause(got)
                                val n = socket.getInputStream().readNBytes(buffer, 0, buffer.size)
                                if (n == 0) break
                                got += n
                            }
                        } catch (_: SocketException) {
                        }
                        got
                    }
                }
                val stopped = read { got -> if (got == 0) closures.receive().await() }
                assertTrue(stopped < size, "whole=$whole: a client that stopped got $stopped")
                // It takes 1.4 s in all, and is never still for 400 ms.
                val slow = read { delay(60.milliseconds) }
                assertTrue(slow >= size, "whole=$whole: a slow client got $slow")
            }
        }
    }
}
