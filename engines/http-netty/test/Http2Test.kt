package http.netty

import testing.scenario

import arrow.fx.coroutines.resourceScope
import http.Content
import http.HttpHandler
import http.Method.GET
import http.Method.POST
import http.Request
import http.Response
import http.Status
import http.chunks
import http.connection
import http.decodeToString
import http.engine.TestCertificates
import http.toByteString
import http.webSocket
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.handler.codec.http2.DefaultHttp2Headers
import io.netty.handler.codec.http2.Http2Headers
import io.netty.handler.codec.http2.DefaultHttp2HeadersDecoder
import io.netty.handler.codec.http2.DefaultHttp2HeadersEncoder
import io.netty.handler.codec.http2.Http2CodecUtil
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient.Version
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString

private const val DATA = 0
private const val HEADERS = 1
private const val RESET = 3
private const val SETTINGS = 4
private const val PING = 6
private const val GOAWAY = 7
private const val WINDOW = 8
private const val END_STREAM = 1
private const val END_HEADERS = 4

private class Frame(val type: Int, val flags: Int, val stream: Int, val payload: ByteArray) {
    val ends get() = (type == DATA || type == HEADERS) && flags and END_STREAM != 0

    /** The number that a RST_STREAM, a WINDOW_UPDATE and a GOAWAY begin with. */
    val number get() = payload.take(4).fold(0) { n, byte -> (n shl 8) or (byte.toInt() and 0xff) }

    override fun toString() = "$type/$flags on $stream, ${payload.size} bytes"
}

/** A client that speaks frames (RFC 9113, 4.1), without TLS. */
private class Frames(port: Int, settings: List<Pair<Int, Int>> = [], private val observe: (Frame) -> Unit = {}) : AutoCloseable {
    val socket = Socket("127.0.0.1", port).apply { soTimeout = 10_000 }
    private val input = DataInputStream(socket.getInputStream())
    private val encoder = DefaultHttp2HeadersEncoder()
    private val decoder = DefaultHttp2HeadersDecoder(true)

    init {
        socket.getOutputStream().write("PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".toByteArray())
        send(SETTINGS, 0, 0, settings.flatMap { [id, value] -> [(id shr 8).toByte(), id.toByte()] + int(value).toList() }.toByteArray())
    }

    fun int(value: Int): ByteArray = [(value shr 24).toByte(), (value shr 16).toByte(), (value shr 8).toByte(), value.toByte()]

    fun send(type: Int, flags: Int, stream: Int, payload: ByteArray = ByteArray(0)) {
        val head: ByteArray = [(payload.size shr 16).toByte(), (payload.size shr 8).toByte(), payload.size.toByte(), type.toByte(), flags.toByte()]
        socket.getOutputStream().run { write(head + int(stream) + payload); flush() }
    }

    fun ask(stream: Int, method: String, path: String, vararg more: Pair<String, String>, ends: Boolean = method == "GET") {
        val headers = DefaultHttp2Headers(false).method(method).path(path).scheme("http").authority("127.0.0.1:1")
        for ([name, value] in more) headers.add(name, value)
        head(stream, headers, ends)
    }

    fun head(stream: Int, headers: Http2Headers, ends: Boolean) {
        val block = Unpooled.buffer()
        encoder.encodeHeaders(stream, headers, block)
        send(HEADERS, if (ends) END_HEADERS or END_STREAM else END_HEADERS, stream, ByteArray(block.readableBytes()).also(block::readBytes))
    }

    /** The next frame. Settings are acknowledged: until then the server holds the client to those of HTTP/2 (RFC 9113, 6.5.3). */
    fun next(): Frame = read().also(observe).also { if (it.type == SETTINGS && it.flags == 0) send(SETTINGS, 1, 0) }

    private fun read(): Frame {
        val length = (input.readUnsignedByte() shl 16) or input.readUnsignedShort()
        val type = input.readUnsignedByte()
        val flags = input.readUnsignedByte()
        return Frame(type, flags, input.readInt(), ByteArray(length).also(input::readFully))
    }

    /** The next frame of [stream] that is one of [types]. */
    fun next(stream: Int, vararg types: Int): Frame {
        while (true) next().let { if (it.stream == stream && it.type in types) return it }
    }

    fun headers(frame: Frame): Map<String, String> =
        decoder.decodeHeaders(frame.stream, Unpooled.wrappedBuffer(frame.payload)).associate { "${it.key}" to "${it.value}" }

    /** The status and the body of the response on [stream], which it reads to its end. */
    fun answer(stream: Int): Pair<String?, String> {
        val head = next(stream, HEADERS, RESET)
        assertEquals(HEADERS, head.type, "$head, ${head.number}")
        val status = headers(head)[":status"]
        val body = ByteArrayOutputStream()
        var last = head
        while (!last.ends) last = next(stream, DATA, RESET).also { assertEquals(DATA, it.type, "$it, ${it.number}"); body.write(it.payload) }
        return status to body.toString()
    }

    /** Reads until the server closes, and gives what came. */
    fun rest(): List<Frame> = buildList { try { while (true) add(next()) } catch (_: IOException) { } }

    override fun close() = socket.close()
}

/** HTTP/2 on the server, frame by frame. What it does as every engine is in [NettyHttp2Test]. */
class Http2Test {
    private fun live(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(30.seconds) { block() } }

    private val ok: HttpHandler = { request -> Response(Status.Ok, body = Content(request.path.joinToString("/"))) }

    private fun frames(handler: HttpHandler, idleTimeout: Duration = 75.seconds, settings: List<Pair<Int, Int>> = [], pipeline: io.netty.channel.ChannelPipeline.() -> Unit = {}, block: suspend CoroutineScope.(Frames) -> Unit) = live {
        withFrames(handler, idleTimeout, settings, pipeline, block)
    }

    private suspend fun withFrames(handler: HttpHandler, idleTimeout: Duration = 75.seconds, settings: List<Pair<Int, Int>> = [], pipeline: io.netty.channel.ChannelPipeline.() -> Unit = {}, block: suspend CoroutineScope.(Frames) -> Unit) = kotlinx.coroutines.coroutineScope {
        resourceScope {
            val server = nettyServer(handler, host = "127.0.0.1", context = CoroutineExceptionHandler { _, _ -> }, h2c = true, idleTimeout = idleTimeout, pipeline = pipeline)
            Frames(server.port.number, settings).use { block(it) }
        }
    }

    @Test
    fun `a connection says its limits`() = frames(ok) { client ->
        val settings = client.next(0, SETTINGS).payload
        val said = settings.toList().chunked(6).associate { (it[0].toInt() shl 8) + it[1] to Frame(0, 0, 0, it.drop(2).toByteArray()).number }
        // RFC 9113, 6.5.2: SETTINGS_MAX_CONCURRENT_STREAMS and SETTINGS_MAX_HEADER_LIST_SIZE.
        assertEquals(100 to 8192, said[3] to said[6])
        // RFC 8441, 3. SETTINGS_ENABLE_CONNECT_PROTOCOL.
        assertEquals(1, said[8])
        // SETTINGS_INITIAL_WINDOW_SIZE.
        assertEquals(512 * 1024, said[4])
        // Netty's: twice what a stream has over the 65,535 bytes of HTTP/2.
        assertEquals(2 * (512 * 1024 - 65_535), client.next(0, WINDOW).number)
    }

    @Test
    fun `a WebSocket uses one stream and leaves its connection open`() = frames({ request ->
        if (request.path == ["chat"] && request.method == http.Method.CONNECT) webSocket {
            incoming.collect { send(it) }
        } else ok(request)
    }) { client ->
        client.next(0, SETTINGS)
        client.ask(1, "CONNECT", "/chat", ":protocol" to "websocket", "sec-websocket-version" to "13")
        val response = client.next(1, HEADERS, RESET)
        assertEquals(HEADERS, response.type, response.toString())
        val fields = client.headers(response)
        assertEquals("200", fields[":status"])
        assertEquals([":status", "date"], fields.keys.toList())
        assertTrue(!response.ends)
        // Masked "hi" split across HTTP/2 frames. A GET proceeds between the pieces.
        client.send(DATA, 0, 1, [-127, -126, 1])
        client.ask(3, "GET", "/other")
        assertEquals("200" to "other", client.answer(3))
        client.send(DATA, 0, 1, [2, 3, 4, 105, 107])
        val echo: List<Byte> = [-127, 2, 104, 105]
        assertEquals(echo, client.next(1, DATA, RESET).payload.toList())
        client.send(DATA, 0, 1, [-120, -128, 1, 2, 3, 4])
        val close: List<Byte> = [-120, 0]
        assertEquals(close, client.next(1, DATA, RESET).payload.toList())
        assertTrue(client.next(1, DATA, RESET).ends)
        client.send(DATA, END_STREAM, 1)
        client.ask(5, "GET", "/after")
        assertEquals("200" to "after", client.answer(5))
    }

    @Test
    fun `a WebSocket close on the last DATA gets a close and an orderly end`() = frames({ request ->
        if (request.path == ["chat"]) webSocket { receive() } else ok(request)
    }) { client ->
        client.next(0, SETTINGS)
        client.ask(1, "CONNECT", "/chat", ":protocol" to "websocket", "sec-websocket-version" to "13")
        assertEquals("200", client.headers(client.next(1, HEADERS))[":status"])
        client.send(DATA, END_STREAM, 1, [-120, -128, 1, 2, 3, 4])
        val close: List<Byte> = [-120, 0]
        assertEquals(close, client.next(1, DATA, RESET).payload.toList())
        assertTrue(client.next(1, DATA, RESET).ends)
        client.ask(3, "CONNECT", "/page", ":protocol" to "websocket", "sec-websocket-version" to "13")
        assertEquals("400" to "", client.answer(3))
        client.send(DATA, END_STREAM, 3)
    }

    @Test
    fun `an extended handshake checks the origin and version before switching`() = frames({ webSocket { error("refused") } }) { client ->
        client.next(0, SETTINGS)
        client.ask(1, "CONNECT", "/chat", ":protocol" to "websocket", "sec-websocket-version" to "13", "origin" to "https://other.example")
        assertEquals("403" to "", client.answer(1))
        client.send(DATA, END_STREAM, 1)
        client.ask(3, "CONNECT", "/chat", ":protocol" to "websocket")
        assertEquals("400" to "", client.answer(3))
        client.send(DATA, END_STREAM, 3)
        client.ask(5, "GET", "/chat", "x-http2-protocol" to "websocket", "sec-websocket-version" to "13")
        assertEquals("400" to "", client.answer(5))
    }

    @Test
    fun `a request goes on as its response is read`() = frames({ Response(Status.Ok, body = Content(it.body.chunks())) }) { client ->
        client.ask(1, "POST", "/echo")
        assertEquals("200", client.headers(client.next(1, HEADERS))[":status"])
        repeat(5) {
            client.send(DATA, 0, 1, "$it".toByteArray())
            assertEquals("$it", client.next(1, DATA).payload.decodeToString())
        }
        client.send(DATA, END_STREAM, 1)
        assertTrue(client.next(1, DATA).ends)
    }

    @Test
    fun `a request that is answered before it is all here is dropped and then told that it need not go on`() = frames(ok) { client ->
        client.ask(1, "POST", "/early")
        assertEquals("200" to "early", client.answer(1))
        var window = STREAM_WINDOW
        var sent = 0
        while (true) {
            val size = minOf(window, 16_384)
            if (size > 0) { client.send(DATA, 0, 1, ByteArray(size)); window -= size; sent += size; continue }
            // The client has sent all that it may, and only then the reset comes.
            val frame = client.next(1, WINDOW, RESET)
            if (frame.type == WINDOW) { window += frame.number; continue }
            // RFC 9113, 8.1: NO_ERROR, after the whole response.
            assertEquals(0, frame.number)
            break
        }
        assertTrue(sent > 1 shl 20, "$sent bytes were taken")
        client.ask(3, "GET", "/after")
        assertEquals("200" to "after", client.answer(3))
    }

    @Test
    fun `the client of the JDK gets the answer to an upload that nobody read`() = live {
        resourceScope {
            val ports = ConcurrentLinkedQueue<Any>()
            val server = nettyServer({ connection()?.port?.let { if (it !in ports) ports += it }; ok(it) }, host = "127.0.0.1", tls = TestCertificates.localhost)
            val http = jdkClient(server.port.number)
            // At about the 54th Netty ended the connection, when streams were reset with parts of them on their way.
            repeat(100) { assertEquals("early", http(Request(POST, ["early"], body = Content(ByteString(ByteArray(3_000_000))))).body.decodeToString(), "$it") }
            assertEquals(1, ports.size)
        }
    }

    @Test
    fun `a server that stops does not wait for a request that it answered`() = live {
        lateinit var client: Frames
        val began = TimeSource.Monotonic.markNow()
        resourceScope {
            val server = nettyServer(ok, host = "127.0.0.1", h2c = true, grace = 10.seconds)
            client = Frames(server.port.number)
            client.ask(1, "POST", "/early")
            assertEquals("200" to "early", client.answer(1))
        }
        assertTrue(began.elapsedNow() < 5.seconds, "It waited for grace: ${began.elapsedNow()}")
        client.close()
    }

    @Test
    fun `a request body that is collected after its response was sent fails however its stream ended`() {
        val kept = ConcurrentLinkedQueue<Content>()
        val jobs = ConcurrentLinkedQueue<kotlinx.coroutines.Job>()
        val channels = ConcurrentLinkedQueue<io.netty.channel.Channel>()
        frames({ jobs += kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]!!; kept += it.body; ok(it) }, pipeline = { channels += channel() }) { client ->
            // The stream ends as the last of its response is sent, which can be before the exchange knows that it was.
            for (i in 0..<300) {
                val stream = 1 + 2 * i
                client.ask(stream, "POST", "/x")
                client.send(DATA, END_STREAM, stream, "body".toByteArray())
                assertEquals("200" to "x", client.answer(stream))
            }
            jobs.forEach { it.join() }
            // Job completion precedes queued onLoop cleanup: fence the event loops too.
            channels.map { it.eventLoop() }.distinct().forEach { it.submit { }.done() }
            assertEquals(300, kept.size)
            val streamed = kept.filter { it is Content.Stream }
            assertTrue(streamed.isNotEmpty())
            for (body in streamed) assertFailsWith<IllegalStateException> { body.toByteString() }
        }
    }

    @Test
    fun `a handler sees the headers that were sent and none of the codec`() {
        val seen = CompletableDeferred<List<String>>()
        frames({ request ->
            seen.complete(buildList { request.headers.forEach { name, value -> add("$name: $value") } })
            Response(Status.Ok, ["Connection" to "close", "Transfer-Encoding" to "chunked", "X-Kept" to "1"])
        }) { client ->
            client.ask(1, "POST", "/", "x-a" to "1", "cookie" to "a=1", "cookie" to "b=2")
            client.send(DATA, END_STREAM, 1, "body".toByteArray())
            // RFC 9113, 8.2.2: a response has no header of a connection. RFC 9113, 8.2.3: the cookies are one header again.
            assertEquals([":status", "date", "content-length", "x-kept"], client.headers(client.next(1, HEADERS)).keys)
            assertEquals(["cookie: a=1; b=2", "host: 127.0.0.1:1", "x-a: 1"], seen.await().sorted())
        }
    }

    @Test
    fun `a client that expects 100 is told to go on`() = frames({ Response(Status.Ok, body = Content(it.body.decodeToString())) }) { client ->
        client.ask(1, "POST", "/", "expect" to "100-continue")
        val head = client.next(1, HEADERS)
        assertEquals("100" to false, client.headers(head)[":status"] to head.ends)
        client.send(DATA, END_STREAM, 1, "rest".toByteArray())
        assertEquals("200" to "rest", client.answer(1))
    }

    @Test
    fun `a malformed request ends its stream and the others go on`() = frames(ok) { client ->
        // RFC 9113, 8.3.1 and 8.2.1: two hosts that are not one, a name in upper case. 8.1.1: a stream error of PROTOCOL_ERROR.
        client.ask(1, "GET", "/", "host" to "elsewhere.example")
        assertEquals(1, client.next(1, RESET).number)
        client.ask(3, "GET", "/", "X-Upper" to "1")
        assertEquals(1, client.next(3, RESET).number)
        client.ask(5, "GET", "/after")
        assertEquals("200" to "after", client.answer(5))
    }

    @Test
    fun `a request without a method ends its stream and the others go on`() = frames(ok) { client ->
        // RFC 9113, 8.3.1: a request has a `:method`. Netty takes this head for trailers, as it ends the stream.
        client.head(1, DefaultHttp2Headers(false).path("/").scheme("http").authority("127.0.0.1:1"), ends = true)
        assertEquals(1, client.next(1, RESET).number)
        client.ask(3, "GET", "/after")
        assertEquals("200" to "after", client.answer(3))
    }

    @Test
    fun `a second head on a stream ends the stream and the others go on`() {
        // RFC 9113, 5.1: a HEADERS frame on a stream that is half-closed (remote) or closed is an error of STREAM_CLOSED (5).
        // After the response the stream is closed, and Netty says so.
        frames(ok) { client ->
            client.ask(1, "GET", "/first")
            assertEquals("200" to "first", client.answer(1))
            client.ask(1, "GET", "/second")
            assertEquals(5, client.next(1, RESET).number)
            client.ask(3, "GET", "/after")
            assertEquals("200" to "after", client.answer(3))
        }
        // Before the response Netty counts the head as one too many: the stream ends as well, with PROTOCOL_ERROR (1). Why is in tools/review/upstream-issues/netty.
        // h2spec's 5.1/6 does not wait for the response, so it passes or fails by which of the two came first: see `H2specTest`.
        frames({ request -> if (request.path == ["first"]) awaitCancellation() else ok(request) }) { client ->
            client.ask(1, "GET", "/first")
            client.ask(1, "GET", "/second")
            val reset = client.next(1, RESET, HEADERS)
            assertEquals(RESET to 1, reset.type to reset.number)
            client.ask(3, "GET", "/after")
            assertEquals("200" to "after", client.answer(3))
        }
        // And so for a request whose body is not all here: there the head is its trailers, which have no `:method` (8.1).
        frames({ request -> Response(Status.Ok, body = Content(request.body.decodeToString())) }) { client ->
            client.ask(1, "POST", "/first")
            client.send(DATA, 0, 1, "test".toByteArray())
            client.ask(1, "GET", "/second")
            val reset = client.next(1, RESET, HEADERS)
            assertEquals(RESET to 1, reset.type to reset.number)
            client.ask(3, "GET", "/after")
            assertEquals("200" to "", client.answer(3))
        }
    }

    @Test
    fun `a request without a scheme or a path ends its stream`() = frames(ok) { client ->
        // RFC 9113, 8.3.1. Netty checks it when it is told to.
        client.head(1, DefaultHttp2Headers(false).method("GET").path("/").authority("127.0.0.1:1"), ends = true)
        assertEquals(1, client.next(1, RESET).number)
        client.head(3, DefaultHttp2Headers(false).method("GET").scheme("http").authority("127.0.0.1:1"), ends = true)
        assertEquals(1, client.next(3, RESET).number)
        client.ask(5, "GET", "/after")
        assertEquals("200" to "after", client.answer(5))
    }

    @Test
    fun `a request with trailers is read to its end and answered`() =
        frames({ request -> Response(Status.Ok, body = Content(request.body.decodeToString())) }) { client ->
            // RFC 9113, 8.1: a HEADERS frame that ends the stream after the body holds its trailers.
            client.ask(1, "POST", "/x", "trailer" to "x-test")
            client.send(DATA, 0, 1, "test".toByteArray())
            client.head(1, DefaultHttp2Headers(false).add("x-test", "ok"), ends = true)
            assertEquals("200" to "test", client.answer(1))
        }

    @Test
    fun `a head that is too large is answered with 431`() = frames(ok) { client ->
        client.ask(1, "GET", "/", "x-large" to "v".repeat(9000))
        assertEquals("431", client.headers(client.next(1, HEADERS))[":status"])
        client.ask(3, "GET", "/after")
        assertEquals("200" to "after", client.answer(3))
    }

    @Test
    fun `a response whose stream fails ends its stream and the others go on`() =
        frames({ if (it.path == ["fails"]) Response(Status.Ok, body = Content(flow { emit("one".encodeToByteString()); error("broken") })) else ok(it) }) { client ->
            client.ask(1, "GET", "/fails")
            // Each block of headers is decoded, also one that nobody looks at: the next one refers to it (RFC 7541, 2.2).
            client.headers(client.next(1, HEADERS))
            assertEquals("one", client.next(1, DATA).payload.decodeToString())
            assertEquals(2, client.next(1, RESET, DATA).also { assertEquals(RESET, it.type) }.number)
            client.ask(3, "GET", "/after")
            assertEquals("200" to "after", client.answer(3))
        }

    @Test
    fun `a client that gives a stream up cancels its handler and no other`() {
        val cancelled = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        frames({ request ->
            if (request.path == ["gone"]) try { awaitCancellation() } finally { cancelled.complete(Unit) }
            go.await()
            ok(request)
        }) { client ->
            // More than is read ahead of the handler, which reads nothing: 64 KiB are here, and the rest waits.
            client.next(0, SETTINGS)
            client.ask(1, "POST", "/gone")
            client.ask(3, "GET", "/stays")
            repeat(4) { client.send(DATA, 0, 1, ByteArray(16_000)) }
            repeat(20) { client.send(DATA, 0, 1, ByteArray(16_000)) }
            client.send(RESET, 0, 1, client.int(8))
            cancelled.await()
            go.complete(Unit)
            assertEquals("200" to "stays", client.answer(3))
        }
    }

    @Test
    fun `an upload that its handler leaves holds up no other stream`() = frames({ if (it.path == ["left"]) awaitCancellation() else Response(Status.Ok, body = Content("${it.body.toByteString().size}")) }) { client ->
        client.next(0, SETTINGS)
        client.ask(1, "POST", "/left")
        // What the stream lets a client send: its window, and what is opened again as 64 KiB are read ahead.
        var window = STREAM_WINDOW
        var sent = 0
        client.socket.soTimeout = 500
        while (true) {
            val size = minOf(window, 16_384)
            if (size > 0) { client.send(DATA, 0, 1, ByteArray(size)); window -= size; sent += size; continue }
            window += try { client.next(1, WINDOW).number } catch (_: IOException) { break }
        }
        assertTrue(sent in STREAM_WINDOW..2 * STREAM_WINDOW, "$sent bytes were taken")
        client.socket.soTimeout = 10_000
        client.ask(3, "POST", "/read")
        repeat(3) { client.send(DATA, 0, 3, ByteArray(16_000)) }
        client.send(DATA, END_STREAM, 3)
        assertEquals("200" to "48000", client.answer(3))
    }

    @Test
    fun `a reset frees a writer with no window while another stream makes progress`() {
        val stopped = CompletableDeferred<Unit>()
        val block = ByteString(ByteArray(16_384) { it.toByte() })
        frames({ request ->
            if (request.path != ["held"]) ok(request)
            else Response(Status.Ok, body = Content(flow {
                try { while (true) emit(block) } finally { stopped.complete(Unit) }
            }))
        }, settings = [4 to 31]) { client ->
            // RFC 9113, 6.9. Only stream 1 runs out of credit. Its next bytes must
            // follow the first 31 even after an entire response on another stream.
            client.ask(1, "GET", "/held")
            assertEquals("200", client.headers(client.next(1, HEADERS))[":status"])
            assertContentEquals(ByteArray(31) { it.toByte() }, client.next(1, DATA).payload)
            client.ask(3, "GET", "/other")
            assertEquals("200" to "other", client.answer(3))
            client.send(WINDOW, 0, 1, client.int(17))
            assertContentEquals(ByteArray(17) { (it + 31).toByte() }, client.next(1, DATA).payload)
            assertTrue(!stopped.isCompleted)
            client.send(RESET, 0, 1, client.int(8))
            stopped.await()
            client.ask(5, "GET", "/after")
            assertEquals("200" to "after", client.answer(5))
        }
    }

    @Test
    fun `a client that stops reading a response loses its stream and keeps its connection`() {
        val ended = CompletableDeferred<Unit>()
        // SETTINGS_INITIAL_WINDOW_SIZE: 10 bytes of each response are asked for.
        frames({ request ->
            if (request.path != ["long"]) ok(request)
            else Response(Status.Ok, body = Content(flow { try { while (true) emit(ByteString(ByteArray(1000))) } finally { ended.complete(Unit) } }))
        }, idleTimeout = 1.seconds, settings = [4 to 10]) { client ->
            client.ask(1, "GET", "/long")
            assertEquals(10, client.next(1, DATA).payload.size)
            assertEquals(RESET, client.next(1, RESET).type)
            ended.await()
            client.ask(3, "GET", "/after")
            assertEquals("200" to "after", client.answer(3))
        }
    }

    @Test
    fun `a slow handler and a slow reader are not idle`() = frames({ request ->
        if (request.path == ["slow"]) delay(1.seconds)
        Response(Status.Ok, body = Content(ByteString(ByteArray(3 * 16 * 1024))))
    }, idleTimeout = 400.milliseconds, settings = [4 to 16 * 1024]) { client ->
        client.ask(1, "GET", "/slow")
        assertEquals("200", client.headers(client.next(1, HEADERS))[":status"])
        // The server sees the reader move once for each piece of 16 KiB that it takes: one that is slower than that is cut.
        repeat(3) {
            var got = 0
            while (got < 16 * 1024) got += client.next(1, DATA).payload.size
            delay(200.milliseconds)
            if (it < 2) client.send(WINDOW, 0, 1, client.int(16 * 1024))
        }
    }

    @Test
    fun `refused uploads do not end their connection`() = frames(ok) { client ->
        // 400 for each, while what they send is on its way. Netty answers each frame after a reset with one of its own, and ends the connection
        // at more than 200 of those in 30 seconds.
        for (id in 1..15 step 2) {
            // No `:authority` and no `host`: RFC 9113, 8.3.1.
            client.head(id, DefaultHttp2Headers(false).method("POST").path("/").scheme("http"), ends = false)
            assertEquals("400", client.headers(client.next(id, HEADERS))[":status"])
            repeat(30) { client.send(DATA, if (it == 29) END_STREAM else 0, id, ByteArray(2000)) }
        }
        client.ask(17, "GET", "/after")
        assertEquals("200" to "after", client.answer(17))
    }

    @Test
    fun `a response that its client takes nothing more of loses its stream`() =
        frames({ Response(Status.Ok, body = Content(ByteString(ByteArray(100_000)))) }, idleTimeout = 500.milliseconds, settings = [4 to 10]) { client ->
            client.ask(1, "GET", "/big")
            // CANCEL: RFC 9113, 7.
            assertEquals(8, client.next(1, RESET).number)
            client.ask(3, "GET", "/after")
            assertEquals(HEADERS, client.next(3, HEADERS).type)
        }

    @Test
    fun `a client that reads nothing of its connection loses it`() = live { scenario {
        val closed = event("connection closed")
        val stopped = event("unfinished response producer stopped")
        val endless: HttpHandler = {
            Response(Status.Ok, body = Content(flow {
                try { while (true) emit(ByteString(ByteArray(64 * 1024))) }
                finally { stopped.signal() }
            }))
        }
        withFrames(endless, idleTimeout = 1.seconds, settings = [4 to Int.MAX_VALUE], pipeline = {
            channel().parent().pipeline().addLast(object : ChannelInboundHandlerAdapter() {
                override fun channelInactive(ctx: ChannelHandlerContext) {
                    ctx.fireChannelInactive()
                    closed.signal()
                }
            })
        }) { client ->
            client.send(WINDOW, 0, 0, client.int(Int.MAX_VALUE - 65_535))
            client.ask(1, "GET", "/endless")
            // Do not read until the server closes. An endless producer fills the connection
            // regardless of when it starts; there is no guessed time to socket saturation.
            closed.await()
            stopped.await()
            val frames = client.rest().filter { it.stream == 1 }
            assertTrue(frames.none { it.ends }, frames.toString())
        }
    } }

    @Test
    fun `a stream that its client resets is not reset again`() = live { scenario {
        val entered = event("handler entered")
        val cancelled = event("reset cancelled handler")
        withFrames({ if (it.path == ["waits"]) { try { entered.signal(); awaitCancellation() } finally { cancelled.signal() } } else ok(it) }) { client ->
            client.ask(1, "POST", "/waits")
            client.send(DATA, 0, 1, ByteArray(10))
            entered.await()
            client.send(RESET, 0, 1, client.int(8))
            cancelled.await()
            client.ask(3, "GET", "/after")
            val seen = ArrayList<Frame>()
            while (true) {
                val frame = client.next()
                seen += frame
                if (frame.stream == 3 && frame.ends) break
            }
            // RFC 9113, 5.4.2: an endpoint MUST NOT send a RST_STREAM in response to a RST_STREAM frame.
            assertTrue(seen.none { it.stream == 1 && it.type == RESET }, seen.toString())
        }
    } }

    @Test
    fun `a connection that ends cancels a handler whose upload waits unread`() = live {
        scenario {
            val started = event("handler entered")
            val cancelled = event("handler cancelled")
            withFrames({ try { started.signal(); awaitCancellation() } finally { cancelled.signal() } }) { client ->
                client.next(0, SETTINGS)
                client.ask(1, "POST", "/x")
                // More than is read ahead, so that what is left waits in Netty.
                repeat(24) { client.send(DATA, 0, 1, ByteArray(16_000)) }
                started.await()
                client.close()
                cancelled.await()
            }
        }
    }

    @Test
    fun `a client of HTTP 1_1 on a port that has h2c is not told 408 between requests`() = live {
        resourceScope {
            val server = nettyServer(ok, host = "127.0.0.1", h2c = true, idleTimeout = 800.milliseconds, headersTimeout = 400.milliseconds)
            Socket("127.0.0.1", server.port.number).use { socket ->
                socket.soTimeout = 5_000
                socket.getOutputStream().apply { write("GET /a HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()); flush() }
                val said = withContext(Dispatchers.IO) { socket.getInputStream().readAllBytes().decodeToString() }
                assertTrue(said.startsWith("HTTP/1.1 200") && "408" !in said, said)
            }
        }
    }

    @Test
    fun `a connection without a stream is closed after idleTimeout`() = frames(ok, idleTimeout = 500.milliseconds) { client ->
        client.ask(1, "GET", "/x")
        assertEquals("200" to "x", client.answer(1))
        val began = TimeSource.Monotonic.markNow()
        val goaway = client.rest().single { it.type == GOAWAY }
        assertEquals(1, goaway.number)
        assertTrue(began.elapsedNow() in 300.milliseconds..3.seconds, "${began.elapsedNow()}")
    }

    @Test
    fun `a server that stops says so and ends what it is in`() = live {
        val arrived = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        val began = TimeSource.Monotonic.markNow()
        lateinit var client: Frames
        val handled = ConcurrentLinkedQueue<String>()
        val reading = async(start = kotlinx.coroutines.CoroutineStart.LAZY, context = Dispatchers.IO) {
            client.use {
                // RFC 9113, 6.8. Simulate a request crossing GOAWAY in flight.
                // Keep stream 1 open until the peer has processed the bytes after stream 3.
                val away = client.next(0, GOAWAY)
                assertContentEquals(client.int(1) + client.int(0), away.payload.take(8).toByteArray())
                client.ask(3, "GET", "/late")
                val marker = client.int(3) + client.int(1)
                client.send(PING, 0, 0, marker)
                val ack = client.next(0, PING)
                assertEquals(1, ack.flags)
                assertContentEquals(marker, ack.payload)
                go.complete(Unit)
                assertEquals("200" to "last", client.answer(1))
                client.rest()
            }
        }
        resourceScope {
            val server = nettyServer({
                handled.add(it.path.single())
                arrived.complete(Unit)
                go.await()
                ok(it)
            }, host = "127.0.0.1", h2c = true, grace = 10.seconds)
            client = Frames(server.port.number) { frame ->
                if (frame.type == HEADERS || frame.type == DATA) assertEquals(1, frame.stream, "$frame")
            }
            client.ask(1, "GET", "/last")
            arrived.await()
            reading.start()
        }
        reading.await()
        assertEquals(["last"], handled.toList())
        assertTrue(began.elapsedNow() < 5.seconds, "It waited for grace: ${began.elapsedNow()}")
    }

    @Test
    fun `one that ignores the limit of streams is refused the one too many`() {
        val go = CompletableDeferred<Unit>()
        frames({ go.await(); ok(it) }) { client ->
            for (i in 0..100) client.ask(1 + 2 * i, "GET", "/$i")
            // RFC 9113, 5.1.2: REFUSED_STREAM or PROTOCOL_ERROR.
            assertTrue(client.next(201, RESET).number in [1, 7])
            go.complete(Unit)
            assertEquals("200", client.answer(1).first)
        }
    }

    @Test
    fun `the handlers of the user are those of each stream and the codec is configured`() = live {
        val pipelines = AtomicInteger()
        val seen = ConcurrentLinkedQueue<String>()
        resourceScope {
            val server = nettyServer(ok, host = "127.0.0.1", h2c = true, http2 = { initialSettings().maxConcurrentStreams(7) }) {
                pipelines.incrementAndGet()
                addBefore("http", "mine", object : ChannelInboundHandlerAdapter() {
                    override fun channelRead(ctx: ChannelHandlerContext, message: Any) {
                        if (message is io.netty.handler.codec.http.HttpRequest) seen += message.uri()
                        ctx.fireChannelRead(message)
                    }
                })
            }
            Frames(server.port.number).use { client ->
                val expected: List<Byte> = [0, 3, 0, 0, 0, 7]
                assertTrue(client.next(0, SETTINGS).payload.toList().chunked(6).any { it == expected })
                for (stream in [1, 3]) { client.ask(stream, "GET", "/$stream"); assertEquals("200" to "$stream", client.answer(stream)) }
            }
            // The same port speaks HTTP/1.1, and its connection has the handlers once.
            val http = nettyClient("http://127.0.0.1:${server.port}")
            for (path in ["a", "b"]) assertEquals(path, http(Request(GET, [path])).body.decodeToString())
        }
        assertEquals(["/1", "/3", "/a", "/b"], seen.toList())
        assertEquals(3, pipelines.get())
    }

    @Test
    fun `without TLS the server speaks HTTP 2 only when it is told to`() = live {
        resourceScope {
            val server = nettyServer(ok, host = "127.0.0.1")
            Socket("127.0.0.1", server.port.number).use { socket ->
                socket.soTimeout = 5_000
                socket.getOutputStream().write(Http2CodecUtil.connectionPrefaceBuf().let { buf -> ByteArray(buf.readableBytes()).also(buf::readBytes) })
                assertTrue(socket.getInputStream().readAllBytes().decodeToString().startsWith("HTTP/1.1 "))
            }
            assertFailsWith<IllegalArgumentException> { nettyServer(ok, host = "127.0.0.1", tls = TestCertificates.localhost, h2c = true) }
            assertFailsWith<IllegalArgumentException> { nettyServer(ok, host = "127.0.0.1", http2 = null, h2c = true) }
        }
    }

    @Test
    fun `over TLS the client chooses the version unless HTTP 2 is off`() = live {
        for ([asked, http2, spoken] in [Triple(Version.HTTP_2, true, Version.HTTP_2), Triple(Version.HTTP_1_1, true, Version.HTTP_1_1), Triple(Version.HTTP_2, false, Version.HTTP_1_1)]) resourceScope {
            val server = nettyServer(ok, host = "127.0.0.1", tls = TestCertificates.localhost, http2 = if (http2) ({}) else null)
            val jdk = java.net.http.HttpClient.newBuilder().sslContext(trusting()).version(asked).build()
            val answer = jdk.send(HttpRequest.newBuilder(URI("https://127.0.0.1:${server.port}/x")).build(), BodyHandlers.ofString())
            assertEquals(spoken to "x", answer.version() to answer.body())
        }
    }

    @Test
    fun `a client that does not say its version is closed`() = live {
        for (tls in [null, TestCertificates.localhost]) for (said in ["", if (tls == null) "PRI * HT" else "\u0016\u0003\u0001"]) resourceScope {
            val server = nettyServer(ok, host = "127.0.0.1", tls = tls, h2c = tls == null, headersTimeout = 300.milliseconds)
            Socket("127.0.0.1", server.port.number).use { socket ->
                socket.soTimeout = 5_000
                socket.getOutputStream().run { write(said.toByteArray(Charsets.ISO_8859_1)); flush() }
                assertEquals("", socket.getInputStream().readAllBytes().decodeToString(), "after '$said'")
            }
        }
    }
}
