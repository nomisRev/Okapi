package http.netty

import arrow.fx.coroutines.resourceScope
import http.Content
import http.Endpoint
import http.Headers
import http.HttpHandler
import http.Method.GET
import http.Method.POST
import http.Request
import http.Response
import http.Status
import http.bytes
import http.ok
import http.routes
import http.server
import http.stream
import http.text
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.handler.codec.http.HttpContent
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.ByteString

private val app: HttpHandler = routes(
    Endpoint(GET, "ping", ok(text())).server { "pong" },
    Endpoint(POST, "whole", ok(text())) { bytes() }.server { "${it.size}" },
    Endpoint(POST, "stream", ok(stream())) { stream() }.server { it },
)

/** A server in a process of its own, with a heap that its clients can fill. */
internal object SmallHeap {
    @JvmStatic
    fun main(args: Array<String>) = runBlocking<Unit> {
        resourceScope {
            println("port ${nettyServer(app, host = "127.0.0.1").port}")
            awaitCancellation()
        }
    }
}

class BodyMemoryTest {
    private fun live(test: suspend () -> Unit) = runBlocking { withTimeout(1.minutes) { withContext(Dispatchers.IO) { test() } } }

    private fun open(port: Int) = Socket().apply { connect(InetSocketAddress("127.0.0.1", port), 2_000); soTimeout = 5_000 }

    private fun Socket.head(path: String, length: Int) =
        getOutputStream().write("POST /$path HTTP/1.1\r\nHost: a\r\nContent-Type: application/octet-stream\r\nContent-Length: $length\r\n\r\n".toByteArray())

    /** The first line of the answer to a request that is never whole. */
    private fun Socket.status(): String = getInputStream().bufferedReader().readLine().orEmpty()

    /** Holds [bytes] of a body on a server, and does not send its last one. */
    private fun holding(port: Int, path: String, bytes: Int): Socket = open(port).apply {
        head(path, bytes + 1)
        getOutputStream().write(ByteArray(bytes))
    }

    /** What a client sends arrives a little later. */
    private suspend fun eventually(what: String, done: suspend () -> Boolean) {
        repeat(100) { if (done()) return else Thread.sleep(50) }
        throw AssertionError(what)
    }

    private fun full(path: String, bytes: Int) = live {
        resourceScope {
            val server = nettyServer(app, host = "127.0.0.1", bodyMemory = 100_000)
            val port = server.port.number
            val http = nettyClient("http://127.0.0.1:$port")
            suspend fun send(path: String, size: Int) = http(Request(POST, [path], headers = ["Content-Type" to "application/octet-stream"], body = Content(ByteString(ByteArray(size)))))
            assertEquals(Status.Ok, send("whole", 90_000).status)
            val holders = List(3) { holding(port, path, bytes) }
            try {
                eventually("a body was let in while the memory was full") { send("whole", 90_000).status == Status.ServiceUnavailable }
                // The rest of the server goes on, and so does a body that is not held.
                assertEquals("pong", http(Request(GET, ["ping"])).body.let { (it as Content.Bytes).bytes.toByteArray().decodeToString() })
                assertEquals(200_000L, (send("stream", 200_000).body as Content.Bytes).bytes.size.toLong())
            } finally {
                holders.forEach(Socket::close)
            }
            eventually("the memory was not given back") { send("whole", 90_000).status == Status.Ok }
        }
    }

    @Test
    fun `short bodies that never end fill the memory and it is given back when their clients go`() = full("whole", 40_000)

    @Test
    fun `long bodies that never end fill the memory and it is given back when their clients go`() = full("whole", 80_000)

    @Test
    fun `a short body for which there is no room is answered with 503 before it is whole`() = live {
        resourceScope {
            val port = nettyServer(app, host = "127.0.0.1", bodyMemory = 50_000).port.number
            holding(port, "whole", 60_000).use { assertEquals("HTTP/1.1 503 Service Unavailable", it.status()) }
        }
    }

    /** How much of an endless body is read for a handler that asks for none of it. */
    private suspend fun readAhead(bodyMemory: Long): Long = resourceScope {
        val read = AtomicLong()
        val counting = {
            object : ChannelInboundHandlerAdapter() {
                override fun channelRead(ctx: ChannelHandlerContext, message: Any) {
                    if (message is HttpContent) read.addAndGet(message.content().readableBytes().toLong())
                    ctx.fireChannelRead(message)
                }
            }
        }
        val port = nettyServer({ awaitCancellation() }, host = "127.0.0.1", bodyMemory = bodyMemory, pipeline = { addBefore("http", "counting", counting()) }).port.number
        open(port).use { socket ->
            socket.head("x", Int.MAX_VALUE)
            socket.getOutputStream().write(ByteArray(80_000))
            delay(500.milliseconds)
        }
        read.get()
    }

    @Test
    fun `nothing is read ahead while the memory is full`() = live {
        assertTrue(readAhead(Long.MAX_VALUE) >= 64 * 1024)
        // One read, which is what made it full.
        assertTrue(readAhead(1) <= 4 * 1024)
    }

    // Every way in which an exchange ends gives back what it held: with a leak of any of them the last body has no room.
    @Test
    fun `the memory is given back however an exchange ends`() = live {
        for (h2c in [false, true]) resourceScope {
            val handler: HttpHandler = { request ->
                when (request.path) {
                    ["early"] -> Response(Status.Ok)
                    ["fails"] -> throw IOException("no")
                    ["first"] -> { (request.body as? Content.Stream)?.chunks?.let { chunks -> runCatching { chunks.collect { throw IOException("enough") } } }; Response(Status.Ok) }
                    else -> app(request)
                }
            }
            val quiet = CoroutineExceptionHandler { _, _ -> }
            val port = nettyServer(handler, host = "127.0.0.1", context = quiet, h2c = h2c, bodyMemory = 1_000_000).port.number
            val http = nettyClient("http://127.0.0.1:$port", h2c = h2c)
            val headers: Headers = ["Content-Type" to "application/octet-stream"]
            val part = ByteString(ByteArray(30_000))
            repeat(50) {
                for (path in ["whole", "stream", "early", "fails", "first"]) {
                    http(Request(POST, [path], headers = headers, body = Content(part)))
                    http(Request(POST, [path], headers = headers, body = Content.Stream(null, flowOf(part, part, part))))
                }
                // Two requests in one write, and a client that goes.
                if (!h2c) open(port).use { socket ->
                    val request = "POST /whole HTTP/1.1\r\nHost: a\r\nContent-Type: application/octet-stream\r\nContent-Length: 20000\r\n\r\n".toByteArray() + ByteArray(20_000)
                    socket.getOutputStream().write(request + request)
                }
                if (!h2c) holding(port, "whole", 70_000).close()
            }
            // Well under the limit: a chunk is counted twice while it goes from the engine to the endpoint that holds it.
            eventually("not all of the memory was given back, h2c = $h2c") {
                http(Request(POST, ["whole"], headers = headers, body = Content.Stream(null, flowOf(ByteString(ByteArray(400_000)))))).status == Status.Ok
            }
        }
    }

    @Test
    fun `a limit that is not more than zero is refused`() = live {
        resourceScope { assertFailsWith<IllegalArgumentException> { nettyServer(app, host = "127.0.0.1", bodyMemory = 0) } }
    }

    // Each of these ended the event loops with an OutOfMemoryError, and nothing answered from then on.
    @Test
    fun `clients that send bodies and take nothing do not end a server with a small heap`() {
        for ([path, bytes] in ["whole" to 60_000, "whole" to 900_000, "stream" to 900_000]) {
            val java = File(System.getProperty("java.home"), "bin/java").path
            val log = File.createTempFile("memory", ".log")
            val process = ProcessBuilder(java, "-Xmx48m", "-cp", System.getProperty("java.class.path"), SmallHeap::class.java.name).redirectError(log).start()
            val clients = ArrayList<SocketChannel>()
            try {
                val port = generateSequence { process.inputStream.bufferedReader().readLine() }.first { it.startsWith("port ") }.removePrefix("port ").toInt()
                val request = "POST /$path HTTP/1.1\r\nHost: a\r\nContent-Type: application/octet-stream\r\nContent-Length: ${bytes + 1}\r\n\r\n".toByteArray() + ByteArray(bytes)
                val left = ArrayList<Pair<SocketChannel, ByteBuffer>>()
                while (left.size < 1_500) {
                    // The queue of the system can be full before the server is: a connection that is refused is tried again.
                    val client = try { SocketChannel.open(InetSocketAddress("127.0.0.1", port)) } catch (_: IOException) { Thread.sleep(20); continue }
                    client.configureBlocking(false)
                    clients += client
                    left += client to ByteBuffer.wrap(request)
                }
                val until = System.nanoTime() + 5_000_000_000
                while (System.nanoTime() < until) {
                    left.removeAll { [client, rest] -> try { client.write(rest); !rest.hasRemaining() } catch (_: IOException) { true } }
                    Thread.sleep(10)
                }
                val answer = open(port).use { socket ->
                    socket.getOutputStream().write("GET /ping HTTP/1.1\r\nHost: a\r\nConnection: close\r\n\r\n".toByteArray())
                    socket.status()
                }
                assertEquals("HTTP/1.1 200 OK", answer, "$path with $bytes bytes: ${log.readText().take(2000)}")
                assertTrue("OutOfMemoryError" !in log.readText(), "$path with $bytes bytes: ${log.readText().take(2000)}")
            } finally {
                clients.forEach { it.close() }
                process.destroyForcibly().waitFor()
                log.delete()
            }
        }
    }
}
