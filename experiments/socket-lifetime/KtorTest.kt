package probe

import arrow.fx.coroutines.resourceScope
import http.netty.nettyServer
import http.webSocket
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.websocket.*
import java.io.File
import kotlin.test.Test
import kotlinx.coroutines.*

class KtorTest {
    private suspend fun outcome(block: suspend () -> Any?): String = try {
        block().toString()
    } catch (e: Throwable) {
        currentCoroutineContext().ensureActive()
        e::class.simpleName ?: "unknown"
    }

    @Test fun `Ktor observes a peer close and a local close`() = runBlocking(Dispatchers.Default) {
        val lines = mutableListOf<String>()
        resourceScope {
            val server = nettyServer({ request -> webSocket {
                when (request.path.single()) {
                    "local" -> receive()
                    "drop" -> throw CancellationException("end the handler without sending Close")
                    else -> Unit
                }
            } }, host = "127.0.0.1")
            val client = HttpClient(CIO) { install(WebSockets) }
            try {
                for (scenario in ["peer", "local", "drop"]) repeat(4) {
                    withTimeout(12000) {
                        val exit = outcome {
                            client.webSocket("ws://127.0.0.1:${server.port}/$scenario") {
                                if (scenario == "local") close(CloseReason(1000, "done"))
                                val first = outcome { incoming.receive() }
                                val caught = outcome { incoming.receiveCatching().isClosed }
                                val code = outcome { closeReason.await()?.code }
                                val sent = outcome { outgoing.send(Frame.Text("late")) }
                                lines += "$scenario receive=$first receiveCatching.closed=$caught close=$code send=$sent"
                            }
                        }
                        if (exit != "kotlin.Unit") lines += "$scenario session=$exit"
                    }
                }
            } finally {
                client.close()
            }
        }
        File(System.getenv("PROBE_DIR"), "ktor.txt").writeText(lines.joinToString("\n") + "\n")
    }
}
