package http.netty

import arrow.fx.coroutines.resourceScope
import http.Content
import http.HttpClient
import http.Method.POST
import http.Request
import http.Status
import http.chunks
import http.decodeToString
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString

/** Issue 17, the end: the response is all here and the request is not all sent (RFC 9112, 9.5). The server is a socket, which says when it answers, reads and closes. */
class EarlyAnswerTest {
    private val taken = "HTTP/1.1 202 Accepted\r\nContent-Length: 2\r\n\r\nok"
    private val streamed = "HTTP/1.1 202 Accepted\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nok\r\n0\r\n\r\n"

    /** Reads to the end of the next head, and gives it. */
    private fun Socket.head(): String {
        val read = ByteArrayOutputStream()
        while (!read.toString().endsWith("\r\n\r\n")) read.write(getInputStream().read().also { if (it < 0) throw IOException("The client left") })
        return read.toString()
    }

    private fun Socket.say(text: String) = getOutputStream().run { write(text.toByteArray()); flush() }

    private fun <A> talking(server: (Socket) -> Unit, linger: Duration = 10.seconds, block: suspend (HttpClient, connections: AtomicInteger) -> A): A =
        ServerSocket(0).use { listening ->
            val connections = AtomicInteger()
            thread(isDaemon = true) {
                try {
                    while (true) {
                        val socket = listening.accept()
                        connections.incrementAndGet()
                        thread(isDaemon = true) { try { socket.use(server) } catch (_: IOException) { } }
                    }
                } catch (_: IOException) {
                }
            }
            runBlocking(Dispatchers.Default) {
                withTimeout(20.seconds) { resourceScope { block(nettyClient("http://127.0.0.1:${listening.localPort}", lingerTimeout = linger), connections) } }
            }
        }

    private fun upload(body: Content) = Request(POST, ["upload"], body = body)

    /** A hundred bytes, ten at a time, with pauses that are together longer than the 300 ms that the tests linger. */
    private val slowly = Content(flow { repeat(10) { emit("0123456789".encodeToByteString()); delay(60.milliseconds) } }, 100)

    @Test
    fun `an upload that was accepted before it was all sent is sent to its end`() {
        for (answer in [taken, streamed]) {
            val got = CompletableDeferred<Int>()
            talking({ socket ->
                socket.head()
                socket.say(answer)
                got.complete(socket.getInputStream().readNBytes(100).size)
                socket.head()
                socket.say(taken)
                socket.head()
            }, linger = 300.milliseconds) { http, connections ->
                val response = http(upload(slowly))
                assertEquals(Status.Accepted to "ok", response.status to response.body.decodeToString())
                assertEquals(100, got.await())
                // The connection carried a whole request, so it carries the next one.
                assertEquals(Status.Accepted, http(upload(Content.Empty)).status)
                assertEquals(1, connections.get())
            }
        }
    }

    @Test
    fun `the end of a streamed response waits for the request and its chunks do not`() = talking({ socket ->
        socket.head()
        // The end comes later than the chunk: an answer that comes at once is handed over whole.
        socket.say(streamed.removeSuffix("0\r\n\r\n"))
        Thread.sleep(200)
        socket.say("0\r\n\r\n")
        socket.getInputStream().readNBytes(100)
        socket.head()
    }) { http, _ ->
        val heard = CompletableDeferred<Unit>()
        val body = Content(flow { emit(ByteString(ByteArray(50))); heard.await(); emit(ByteString(ByteArray(50))) }, 100)
        http.exchange(upload(body)) { response ->
            response.body.chunks().collect { heard.complete(Unit) }
        }
    }

    @Test
    fun `an upload that was refused is not sent to its end`() {
        for (status in ["303 See Other", "413 Content Too Large"]) talking({ socket ->
            socket.head()
            socket.say("HTTP/1.1 $status\r\nContent-Length: 2\r\n\r\nno")
            socket.getInputStream().readAllBytes()
        }) { http, _ ->
            val body = Content(flow { emit(ByteString(1)); awaitCancellation() })
            assertEquals("no", withTimeout(5.seconds) { http(upload(body)).body.decodeToString() })
        }
    }

    @Test
    fun `an upload that stands still after its answer is given up after the time to linger`() {
        val quiet = Content(flow { emit(ByteString(1)); awaitCancellation() })
        val large = Content(ByteString(ByteArray(50_000_000)))
        for (answer in [taken, streamed]) for (body in [quiet, large]) for (linger in [Duration.ZERO, 400.milliseconds]) {
            val over = CompletableDeferred<Unit>()
            // It answers, and then it neither reads nor closes.
            talking({ socket -> socket.head(); socket.say(answer); runBlocking { over.await() } }, linger) { http, _ ->
                val began = TimeSource.Monotonic.markNow()
                assertEquals("ok", http(upload(body)).body.decodeToString())
                val took = began.elapsedNow()
                assertTrue(took >= linger && took < linger + 5.seconds, "$linger: $took")
                over.complete(Unit)
            }
        }
    }

    @Test
    fun `one large write that goes on does not stand still`() {
        val size = 40_000_000
        val got = CompletableDeferred<Int>()
        talking({ socket ->
            socket.head()
            socket.say(taken)
            var read = 0
            // It takes about 1.2 s in all.
            while (read < size) { Thread.sleep(30); read += socket.getInputStream().readNBytes(minOf(1_000_000, size - read)).size }
            got.complete(read)
            socket.head()
        }, linger = 400.milliseconds) { http, _ ->
            assertEquals(Status.Accepted, http(upload(Content(ByteString(ByteArray(size))))).status)
            assertEquals(size, withTimeout(5.seconds) { got.await() })
        }
    }

    @Test
    fun `a server that answers and closes has its answer handed over`() {
        for (answer in [taken, streamed]) talking({ socket -> socket.head(); socket.say(answer); Thread.sleep(200) }) { http, _ ->
            val body = Content(flow { emit(ByteString(1)); awaitCancellation() })
            assertEquals("ok", withTimeout(5.seconds) { http(upload(body)).body.decodeToString() })
        }
    }

    @Test
    fun `a stream of the request that fails after the whole answer fails the call`() {
        for (answer in [taken, streamed]) talking({ socket -> socket.head(); socket.say(answer); socket.getInputStream().readAllBytes() }) { http, _ ->
            val body = Content(flow { emit(ByteString(1)); delay(200.milliseconds); error("the stream of the request broke") })
            assertEquals("the stream of the request broke", assertFailsWith<IllegalStateException> { http(upload(body)) }.message)
        }
    }

    @Test
    fun `a time to linger below zero is refused`() {
        runBlocking { resourceScope { assertFailsWith<IllegalArgumentException> { nettyClient(lingerTimeout = (-1).seconds) } } }
    }
}
