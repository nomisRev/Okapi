package http.engine

import http.Authentication
import http.Security
import http.WebSocketEndpoint
import http.client
import http.div
import http.Path
import http.routes
import http.server
import http.HttpClient
import http.HttpHandler
import http.Method
import http.Request
import http.Response
import http.Status
import http.WebSocketMessage.Binary
import http.WebSocketMessage.Text
import http.webSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.fail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.io.IOException
import kotlinx.io.bytestring.ByteString

/** Run on each combination of client, listener and handshake an engine supports. */
abstract class WebSocketContract {
    abstract suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A

    // RFC 6455, 4.1 and RFC 8441, 5. The client presents the same API on both transports.
    open val method: Method = Method.GET
    open val supportsProofs: Boolean = true
    private val request = Request(Method.GET, ["chat", "a/b", "東京"], ["q" to "a+b & c"])

    @Test
    fun `a bound token signs each handshake and retries one nonce challenge`() = live { proveSocket() }

    @Test
    fun `a socket carries text and binary messages in both directions`() = live {
        val seen = CompletableDeferred<Request>()
        served({ incoming ->
            seen.complete(incoming)
            webSocket {
                repeat(3) { send(checkNotNull(receive())) }
            }
        }) { client ->
            val last = client.webSocket(request) {
                val arrived = seen.await()
                assertEquals(method, arrived.method)
                assertEquals(request.path, arrived.path)
                assertEquals(request.query, arrived.query)
                val text = Text("hello 🌎")
                val binary = Binary(ByteString(ByteArray(32768) { it.toByte() }))
                send(text)
                assertEquals(text, receive())
                send(binary)
                assertEquals(binary, receive())
                send(Text(""))
                val answer = receive()
                assertNull(receive())
                answer
            }
            assertEquals(Text(""), last)
        }
    }

    @Test
    fun `a typed socket authenticates before accepting a room`() = live {
        val bearer = Security.bearer()
        val chat = WebSocketEndpoint("rooms" / Path.int("id")).secured(bearer)
        val auth = Authentication(bearer) { token -> if (token == "abc") "Ada" else raise(Unit) }
        val app = routes(chat.server(auth) { user, room -> send(Text("$user in $room")) })
        served(app) { client ->
            assertFailsWith<IOException> {
                chat.client(client.with(bearer) { "wrong" }, 7) { fail("opened") }
            }
            assertEquals(Text("Ada in 7"), chat.client(client.with(bearer) { "abc" }, 7) { receive() })
        }
    }

    @Test
    fun `a refused handshake never opens the socket`() = live {
        served({ Response(Status.Forbidden) }) { client ->
            assertFailsWith<IOException> {
                client.webSocket(request) { fail("connected despite refusal") }
            }
        }
    }

    @Test
    fun `a client enforces its incoming message limit`() = live {
        served({ webSocket { if (receive() != null) send(Text("🌎")) } }) { client ->
            client.webSocket(request, maxMessageBytes = 3) {
                send(Text("go"))
                assertFailsWith<IOException> { receive() }
            }
        }
    }

    private fun waiting(stopped: CompletableDeferred<Unit>): HttpHandler = {
        webSocket {
            try {
                send(Text("ready"))
                receive()
            } finally {
                stopped.complete(Unit)
            }
        }
    }

    @Test
    fun `cancelling a client releases its peer`() = live {
        val stopped = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        served(waiting(stopped)) { client ->
            val call = launch {
                client.webSocket(request) {
                    assertEquals(Text("ready"), receive())
                    started.complete(Unit)
                    receive()
                }
            }
            started.await()
            call.cancelAndJoin()
            stopped.await()
        }
    }

    @Test
    fun `a failed block releases its peer and keeps its failure`() = live {
        val stopped = CompletableDeferred<Unit>()
        val failure = IllegalStateException("failed inside the socket")
        served(waiting(stopped)) { client ->
            assertSame(failure, assertFailsWith<IllegalStateException> {
                client.webSocket(request) {
                    assertEquals(Text("ready"), receive())
                    throw failure
                }
            })
            stopped.await()
        }
    }
}
