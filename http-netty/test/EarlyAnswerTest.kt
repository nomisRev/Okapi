package http.netty

import testing.scenario

import arrow.fx.coroutines.resourceScope
import http.Content
import http.HttpClient
import http.Method.POST
import http.Request
import http.Status
import http.decodeToString
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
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
        // On this address only: on all of them, another program that has the same port on 127.0.0.1 would get the request.
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { listening ->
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
                withTimeout(20.seconds) { resourceScope { block(nettyClient("http://127.0.0.1:${listening.localPort}", lingeringTimeout = linger), connections) } }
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
    fun `a chunked response ends after the trailers and the next response starts cleanly`() {
        // RFC 9112, 7.1.2. The trailer section follows the zero-sized chunk.
        talking({ socket ->
            socket.head()
            socket.say("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nTrailer: X-Parts\r\n\r\n" +
                "2\r\nok\r\n0\r\nX-Parts: 1\r\nX-Unannounced: yes\r\n\r\n")
            socket.head()
            socket.say(taken)
            socket.head()
        }) { http, connections ->
            val first = http(upload(Content.Empty))
            assertEquals(Status.Ok to "ok", first.status to first.body.decodeToString())
            assertEquals(null, first.headers["X-Parts"])
            assertEquals("1", first.trailers.await()["X-Parts"])
            assertEquals("yes", first.trailers.await()["X-Unannounced"])
            val next = http(upload(Content.Empty))
            assertEquals(Status.Accepted to "ok", next.status to next.body.decodeToString())
            assertEquals(null, next.headers["X-Parts"])
            assertEquals(1, connections.get())
        }
    }

    @Test
    fun `a block that feeds its own request has the whole response first and the call ends after the request`() {
        // In one piece, and with an end that comes after the head was handed over: then the response is a stream.
        for (cut in [taken.length, streamed.length - 5]) {
            val answer = if (cut == taken.length) taken else streamed
            val got = CompletableDeferred<Int>()
            val headRead = CompletableDeferred<Unit>()
            talking({ socket ->
                socket.head()
                socket.say(answer.take(cut))
                runBlocking { withTimeout(10.seconds) { headRead.await() } }
                socket.say(answer.drop(cut))
                got.complete(socket.getInputStream().readNBytes(100).size)
                socket.head()
            }) { http, _ ->
                val heard = CompletableDeferred<String>()
                val body = Content(flow { emit(ByteString(ByteArray(50))); heard.await(); emit(ByteString(ByteArray(50))) }, 100)
                val text = withTimeout(5.seconds) { http.exchange(upload(body)) { response -> headRead.complete(Unit); response.body.decodeToString().also(heard::complete) } }
                assertEquals("ok" to 100, text to got.await())
            }
        }
    }

    @Test
    fun `a block that does not read an accepted answer sends its request too and one that fails does not`() {
        for (fails in [false, true]) {
            val got = CompletableDeferred<Int>()
            talking({ socket -> socket.head(); socket.say(taken); got.complete(socket.getInputStream().readNBytes(100).size) }) { http, _ ->
                if (fails) assertFailsWith<IllegalStateException> { http.exchange(upload(slowly)) { error("no") } }
                else assertEquals(Status.Accepted, http.exchange(upload(slowly)) { it.status })
                assertEquals(!fails, got.await() == 100)
            }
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
        for (answer in [taken, streamed]) talking({ socket -> socket.head(); socket.say(answer) }) { http, _ ->
            val body = Content(flow { emit(ByteString(1)); awaitCancellation() })
            assertEquals("ok", withTimeout(5.seconds) { http(upload(body)).body.decodeToString() })
        }
    }

    @Test
    fun `a stream of the request that fails after the whole answer fails the call`() {
        for (answer in [taken, streamed]) talking({ socket -> socket.head(); socket.say(answer); socket.getInputStream().readAllBytes() }) { http, _ ->
            scenario {
                val read = event("whole response read")
                val body = Content(flow {
                    emit(ByteString(1))
                    read.await()
                    error("the stream of the request broke")
                })
                val failure = assertFailsWith<IllegalStateException> {
                    http.exchange(upload(body)) { response ->
                        assertEquals("ok", response.body.decodeToString())
                        read.signal()
                    }
                }
                assertEquals("the stream of the request broke", failure.message)
            }
        }
    }

    @Test
    fun `a time to linger below zero is refused`() {
        runBlocking { resourceScope { assertFailsWith<IllegalArgumentException> { nettyClient(lingeringTimeout = (-1).seconds) } } }
    }
}
