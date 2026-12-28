package probe

import arrow.fx.coroutines.resourceScope
import http.*
import http.java.javaClient
import http.netty.*
import http.okhttp.okHttpClient
import java.io.File
import java.net.URI
import java.net.http.WebSocket as JdkSocket
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

class LifetimeTest {
    @Test fun `a successful nullable receive and an empty closed channel have distinct results`() = runBlocking {
        val values = Channel<String?>(2)
        values.send(null)
        values.send("next")
        values.close()
        val first = values.receiveCatching()
        assertTrue(first.isSuccess)
        assertNull(first.getOrThrow())
        assertEquals("next", values.receiveCatching().getOrThrow())
        val last = values.receiveCatching()
        assertTrue(last.isClosed)
        assertNull(last.exceptionOrNull())
        assertNull(last.getOrNull())
        assertFailsWith<kotlinx.coroutines.channels.ClosedSendChannelException> { values.send(null) }
        val single = Channel<Int?>(2)
        single.send(null)
        single.send(2)
        single.close()
        val stream = single.receiveAsFlow()
        assertNull(stream.first())
        assertEquals([2], stream.toList())
        assertTrue(stream.toList().isEmpty())
    }

    // Observe the exact exit of a receive, including cancellation of the surrounding job.
    private suspend fun WebSocket.observe(result: CompletableDeferred<String>) {
        try {
            result.complete(if (receive() == null) "end" else "data")
        } catch (e: Throwable) {
            result.complete(if (e is CancellationException) "cancelled" else e::class.simpleName!!)
            throw e
        }
    }

    @Test fun `compare exits on a loopback socket`() = runBlocking(Dispatchers.Default) {
        val lines = mutableListOf<String>()
        for (engine in ["netty", "h2c", "jdk", "okhttp"]) resourceScope {
            val cases = Channel<CompletableDeferred<String>>(1)
            val h2c = engine == "h2c"
            val server = nettyServer({ request -> webSocket {
                when (request.path.single()) {
                    "peer" -> observe(cases.receive())
                    "limit" -> send(WebSocketMessage.Text("long"))
                    "drop" -> throw CancellationException("end the handler without sending Close")
                    "normal" -> Unit
                }
            } }, host = "127.0.0.1", h2c = h2c)
            val origin = "http://127.0.0.1:${server.port}"
            if (engine == "jdk") {
                java.net.http.HttpClient.newHttpClient().use { jdk ->
                    for (path in ["normal", "drop"]) {
                        val status = CompletableDeferred<String>()
                        val listener = object : JdkSocket.Listener {
                            override fun onClose(socket: JdkSocket, code: Int, reason: String): Nothing? {
                                status.complete("onClose $code")
                                return null
                            }
                            override fun onError(socket: JdkSocket, error: Throwable) {
                                status.complete("onError ${error::class.simpleName}")
                            }
                        }
                        jdk.newWebSocketBuilder().buildAsync(URI("ws://127.0.0.1:${server.port}/$path"), listener).join()
                        lines += "raw JDK $path ${withTimeout(12000) { status.await() }}"
                    }
                }
            }
            val client = when (engine) {
                "jdk" -> javaClient(origin)
                "okhttp" -> okHttpClient(origin)
                else -> nettyClient(origin, h2c = h2c)
            }
            for (scenario in ["peer", "normal", "limit", "drop"]) {
                val counts = mutableMapOf<String, Int>()
                repeat(8) {
                    val result = CompletableDeferred<String>()
                    val outcome = withTimeout(12000) {
                        if (scenario == "peer") cases.send(result)
                        val exit = try {
                            client.webSocket(Request(Method.GET, [scenario]), maxMessageBytes = 3) {
                                if (scenario != "peer") observe(result)
                            }
                            "returned"
                        } catch (e: ConnectionFailed) { "ConnectionFailed" }
                        "${result.await()}/$exit"
                    }
                    counts[outcome] = (counts[outcome] ?: 0) + 1
                }
                lines += "$engine $scenario $counts"
            }
        }
        File(System.getenv("PROBE_DIR"), "results.txt").writeText(lines.joinToString("\n") + "\n")
    }
}
