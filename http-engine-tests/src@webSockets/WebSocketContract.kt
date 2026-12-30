package http.engine

import http.Authentication
import http.Security
import http.SocketClose
import http.SocketEnd
import http.SocketResult.Value
import http.json
import http.messages
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlinx.coroutines.flow.toList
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.awaitCancellation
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
    fun `a cancelled child cannot write to its still active session`() = live {
        served({ webSocket {
            send(receive())
            receive()
        } }) { client ->
            val result = client.webSocket(request) {
                kotlinx.coroutines.coroutineScope {
                    launch {
                        currentCoroutineContext().job.cancel()
                        send(Text("cancelled"))
                    }.join()
                }
                send(Text("active"))
                receive()
            }
            assertEquals(Value(Text("active")), result)
        }
    }

    @Test
    fun `a bound token signs each handshake and retries one nonce challenge`() = live { proveSocket() }

    @Test
    fun `a socket carries text and binary messages in both directions`() = live {
        val seen = CompletableDeferred<Request>()
        served({ incoming ->
            seen.complete(incoming)
            webSocket {
                repeat(3) { send(receive()) }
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
                assertEquals(SocketClose(1000, ""), assertIs<SocketEnd>(read()).peer)
                answer
            }
            assertEquals(Value(Text("")), last)
        }
    }

    @Test
    fun `a typed socket authenticates before accepting a room`() = live {
        val bearer = Security.bearer()
        val chat = WebSocketEndpoint("rooms" / Path.int("id")).secured(bearer)
        val auth = Authentication(bearer) { token -> if (token == "abc") "Ada" else raise(Status.Unauthorized) }
        val app = routes(chat.server(auth) { user, room -> send(Text("$user in $room")) })
        served(app) { client ->
            assertFailsWith<IOException> {
                chat.client(client.with(bearer) { "wrong" }, 7) { fail("opened") }
            }
            assertEquals(Value(Text("Ada in 7")), chat.client(client.with(bearer) { "abc" }, 7) { receive() })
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
        served({ webSocket { receive(); send(Text("🌎")) } }) { client ->
            val result = client.webSocket(request, maxMessageBytes = 3) {
                send(Text("go"))
                receive()
            }
            assertNotNull(assertIs<SocketEnd>(result).failure)
        }
    }

    @Test
    fun `a client close finishes the pending server read before releasing the handler`() = live {
        val result = CompletableDeferred<String>()
        served({ webSocket {
            try {
                send(Text("ready"))
                result.complete(if ((read() as? SocketEnd)?.peer?.code == 1000) "closed" else "data")
            } finally {
                result.complete("interrupted")
            }
        } }) { client ->
            client.webSocket(request) { assertEquals(Text("ready"), receive()) }
            assertEquals("closed", result.await())
        }
    }

    @Test
    fun `a dropped transport cannot appear as a normal close`() = live {
        served({
            val exchange = currentCoroutineContext().job
            webSocket {
                receive()
                exchange.cancel()
                awaitCancellation()
            }
        }) { client ->
            val result = client.webSocket(request) {
                send(Text("go"))
                receive()
            }
            val end = assertIs<SocketEnd>(result)
            assertNull(end.peer)
            assertNotNull(end.failure)
        }
    }

    @Test
    fun `a late write has a consistent failure after the final message`() = live {
        served({ webSocket { send(Text("last")) } }) { client ->
            lateinit var closed: SocketEnd
            val result = client.webSocket(request) {
                assertEquals(Text("last"), receive())
                closed = assertIs<SocketEnd>(read())
                send(Text("late"))
            }
            assertSame(closed, result)
            assertEquals(SocketClose(1000, ""), closed.peer)
        }
    }

    @Test
    fun `a peer close interrupts unrelated client work`() = live {
        served({ webSocket { receive() } }) { client ->
            val result = client.webSocket<Unit>(request) {
                send(Text("go"))
                awaitCancellation()
            }
            assertEquals(SocketClose(1000, ""), assertIs<SocketEnd>(result).peer)
        }
    }

    @Test
    fun `a nullable JSON message survives a round trip and a normal flow completion`() = live {
        val chat = WebSocketEndpoint("nullable").messages(json<Int?>(), json<Int?>())
        served(routes(chat.server { repeat(2) { send(receive()) } })) { client ->
            val result = chat.client(client) {
                send(null)
                send(42)
                incoming.toList()
            }
            val expected: List<Int?> = [null, 42]
            assertEquals(Value(expected), result)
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
