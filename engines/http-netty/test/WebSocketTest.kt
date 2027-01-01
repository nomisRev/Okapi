package http.netty

import arrow.fx.coroutines.resourceScope
import http.Response
import http.Status
import http.SocketClose
import http.webSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.net.http.WebSocketHandshakeException
import java.nio.ByteBuffer
import java.util.concurrent.CompletionStage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WebSocketTest {
    private class Listener : WebSocket.Listener {
        val text = CompletableDeferred<String>()
        val binary = CompletableDeferred<List<Byte>>()
        val pong = CompletableDeferred<Byte>()
        val close = CompletableDeferred<Int>()

        override fun onOpen(webSocket: WebSocket) = webSocket.request(16)
        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            text.complete(data.toString())
            return null
        }
        override fun onBinary(webSocket: WebSocket, data: ByteBuffer, last: Boolean): CompletionStage<*>? {
            binary.complete(buildList { while (data.hasRemaining()) add(data.get()) })
            return null
        }
        override fun onPong(webSocket: WebSocket, message: ByteBuffer): CompletionStage<*>? {
            pong.complete(message.get())
            return null
        }
        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
            close.complete(statusCode)
            return null
        }
    }

    @Test
    fun `a JDK peer exchanges whole messages and control frames on an HTTP port`() = runBlocking(Dispatchers.Default) {
        withTimeout(15000) {
            resourceScope {
                val done = CompletableDeferred<SocketClose?>()
                val server = nettyServer({ request ->
                    if (request.path != ["chat"]) Response(Status.NotFound)
                    else webSocket {
                        try {
                            incoming.collect { send(it) }
                        } finally {
                            done.complete(termination?.peer)
                        }
                    }
                }, host = "127.0.0.1")
                val url = URI("ws://127.0.0.1:${server.port.number}/chat")
                HttpClient.newHttpClient().use { client ->
                    val listener = Listener()
                    val peer = client.newWebSocketBuilder().buildAsync(url, listener).await()
                    peer.sendText("hé", false).await()
                    peer.sendText("llo", true).await()
                    assertEquals("héllo", listener.text.await())
                    peer.sendPing(ByteBuffer.wrap(byteArrayOf(7))).await()
                    assertEquals(7.toByte(), listener.pong.await())
                    val bytes: List<Byte> = [0, -1, 1]
                    peer.sendBinary(ByteBuffer.wrap(bytes.toByteArray()), true).await()
                    assertEquals(bytes, listener.binary.await())
                    peer.sendClose(4001, "done 🌎").await()
                    assertEquals(4001, listener.close.await())
                    assertEquals(SocketClose(4001, "done 🌎"), done.await())
                }
            }
        }
    }

    @Test
    fun `a peer close cancels a suspended handler and fragments share one limit`() = runBlocking(Dispatchers.Default) {
        withTimeout(15000) {
            resourceScope {
                val started = CompletableDeferred<Unit>()
                val stopped = CompletableDeferred<Unit>()
                val server = nettyServer({ request ->
                    webSocket(maxMessageBytes = 8) {
                        if (request.path.isEmpty()) {
                            started.complete(Unit)
                            try {
                                awaitCancellation()
                            } finally {
                                stopped.complete(Unit)
                            }
                        } else receive()
                    }
                }, host = "127.0.0.1", context = Dispatchers.Default)
                val base = "ws://127.0.0.1:${server.port.number}"
                HttpClient.newHttpClient().use { client ->
                    val peer = client.newWebSocketBuilder().buildAsync(URI("$base/"), Listener()).await()
                    started.await()
                    peer.sendClose(1000, "").await()
                    stopped.await()
                    val listener = Listener()
                    val sender = client.newWebSocketBuilder().buildAsync(URI("$base/limit"), listener).await()
                    sender.sendText("12345", false).await()
                    sender.sendText("6789", true).await()
                    assertEquals(1009, listener.close.await())
                }
            }
        }
    }

    @Test
    fun `origin and application checks happen before the upgrade`() = runBlocking(Dispatchers.Default) {
        withTimeout(15000) {
            resourceScope {
                val server = nettyServer({ request ->
                    if (request.path.isEmpty()) Response(Status.Unauthorized)
                    else webSocket { error("Refused before the handshake") }
                }, host = "127.0.0.1")
                val base = "ws://127.0.0.1:${server.port.number}"
                HttpClient.newHttpClient().use { client ->
                    for ([path, status] in listOf("/" to 401, "/chat" to 403)) {
                        val failure = assertFailsWith<WebSocketHandshakeException> {
                            client.newWebSocketBuilder().header("Origin", "https://foreign.example")
                                .buildAsync(URI(base + path), Listener()).await()
                        }
                        assertEquals(status, failure.response.statusCode())
                    }
                }
            }
        }
    }
}
