package http

import arrow.core.raise.recover
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest

class SocketLifetimeTest {
    private val chat = WebSocketEndpoint("room").messages(json<Int?>(), json<Int?>())

    private class Peer : WebSocket {
        override val inbox = WebSocketInbox(4)
        val sent = mutableListOf<WebSocketMessage>()
        var write: suspend (WebSocketMessage) -> Unit = { sent.add(it) }
        override suspend fun send(message: WebSocketMessage) = write(message)
        val client = HttpClient(WebSocketClient { _, _, block -> block(this) }) { fail("unexpected HTTP") }
        fun offer(text: String) { inbox.messages.trySend(WebSocketMessage.Text(text)).getOrThrow() }
    }

    @Test fun `a nullable payload is data in every view of the same stream`() = runTest {
        val peer = Peer()
        peer.offer("null")
        peer.offer("42")
        peer.offer("null")
        peer.offer("3")
        val result = chat.client(peer.client) {
            send(null)
            assertNull(receive())
            assertEquals(SocketResult.Value(42), read())
            peer.inbox.close(1000, "done")
            assertEquals(listOf<Int?>(null, 3), incoming.toList())
            assertEquals(SocketClose(1000, "done"), (read() as SocketEnd).peer)
            receive()
        }
        assertEquals(WebSocketMessage.Text("null"), peer.sent.single())
        assertEquals(SocketClose(1000, "done"), assertIs<SocketEnd>(result).peer)
    }

    @Test fun `discarding unread data releases a blocked engine callback`() = runTest {
        val inbox = WebSocketInbox(1)
        val message = WebSocketMessage.Text("pending")
        inbox.messages.send(message)
        val blocked = launch(start = CoroutineStart.UNDISPATCHED) { inbox.messages.send(message) }
        assertTrue(blocked.isActive)
        inbox.discard()
        blocked.join()
        assertTrue(blocked.isCancelled)
        assertTrue(inbox.messages.trySend(message).isClosed)
    }

    @Test fun `a cancelled child write failing with IO does not end its parent session`() = runTest {
        val peer = Peer()
        peer.write = {
            currentCoroutineContext().cancel()
            throw ConnectionFailed("cancelled write")
        }
        peer.offer("42")
        val result = chat.client(peer.client) {
            coroutineScope { launch { send(1) }.join() }
            assertNull(termination)
            receive()
        }
        assertEquals(SocketResult.Value(42), result)
    }

    @Test fun `a raw session preserves frames and exposes a peer end during cleanup`() = runTest {
        val peer = Peer()
        peer.offer("hello")
        val hello = WebSocketMessage.Text("hello")
        var observed: SocketEnd? = null
        val result = peer.client.webSocket(Request(Method.GET, ["echo"])) {
            send(receive())
            peer.inbox.close(4001, "done")
            try { receive() } finally { observed = termination }
        }
        assertEquals(hello, peer.sent.single())
        assertSame(observed, assertIs<SocketEnd>(result))
        assertEquals(SocketClose(4001, "done"), observed?.peer)
    }

    @Test fun `a failed write and every later read or write see the same end`() = runTest {
        val peer = Peer()
        val failure = ConnectionFailed("lost")
        peer.write = { throw failure }
        val result = chat.client(peer.client) {
            val end = recover({ send(42); fail() }) { reason: SocketEnd -> reason }
            assertSame(end, read())
            assertSame(failure, end.failure)
            peer.inbox.close(1000, "late")
            send(null)
        }
        assertSame(failure, assertIs<SocketEnd>(result).failure)
    }

    @Test fun `a failed transport raises after queued data and preserves the cause`() = runTest {
        val peer = Peer()
        val failure = ConnectionFailed("lost")
        val seen = mutableListOf<Int?>()
        peer.offer("null")
        val result = chat.client(peer.client) {
            peer.inbox.fail(failure)
            incoming.toList(seen)
        }
        assertEquals(listOf<Int?>(null), seen)
        assertSame(failure, assertIs<SocketEnd>(result).failure)
    }

    @Test fun `a flow owns the reader only during collection and expires with the session`() = runTest {
        val peer = Peer()
        peer.offer("1")
        peer.offer("2")
        lateinit var escaped: Flow<Int?>
        val result = chat.client(peer.client) {
            escaped = incoming
            incoming.take(1).collect {
                assertEquals(1, it)
                assertFailsWith<IllegalStateException> { read() }
                assertFailsWith<IllegalStateException> { incoming.first() }
            }
            receive()
        }
        assertEquals(SocketResult.Value(2), result)
        assertFailsWith<StreamOver> { escaped.first() }
    }

    @Test fun `a close releases a suspended writer and its children`() = runTest {
        val peer = Peer()
        val stopped = CompletableDeferred<Unit>()
        peer.write = {
            peer.inbox.close(1001, "going away")
            awaitCancellation()
        }
        val result = chat.client(peer.client) {
            coroutineScope {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { stopped.complete(Unit) }
                }
                send(1)
            }
        }
        assertTrue(stopped.isCompleted)
        assertEquals(SocketClose(1001, "going away"), assertIs<SocketEnd>(result).peer)
    }

    @Test fun `a peer close interrupts a collector suspended outside the socket`() = runTest {
        val peer = Peer()
        peer.offer("42")
        val result = withTimeout(1000) {
            chat.client(peer.client) {
                incoming.collect {
                    peer.inbox.close(1000, "done")
                    awaitCancellation()
                }
            }
        }
        assertEquals(SocketClose(1000, "done"), assertIs<SocketEnd>(result).peer)
    }

    @Test fun `no status is a Close frame and no frame is a failure`() = runTest {
        for (code in [1005, 1006]) {
            val peer = Peer()
            val result = chat.client(peer.client) {
                peer.inbox.close(code, "")
                peer.inbox.close(1000, "second close")
                receive()
            }
            val end = assertIs<SocketEnd>(result)
            if (code == 1005) {
                assertEquals(SocketClose(null, ""), end.peer)
                assertNull(end.failure)
            } else {
                assertNull(end.peer)
                assertNotNull(end.failure)
            }
        }
    }

    @Test fun `external cancellation wins even when a close is already queued`() = runTest {
        val peer = Peer()
        val started = CompletableDeferred<Unit>()
        var returned = false
        val call = launch {
            chat.client(peer.client) {
                started.complete(Unit)
                receive()
            }
            returned = true
        }
        started.await()
        peer.inbox.close(1000, "")
        call.cancelAndJoin()
        assertFalse(returned)
    }

    @Test fun `application cancellation and codec errors escape the session`() = runTest {
        val peer = Peer()
        peer.offer("bad")
        assertFailsWith<Rejected> { chat.client(peer.client) { incoming.toList() } }
        assertFailsWith<CancellationException> { chat.client(peer.client) { throw CancellationException("owner") } }
    }

    @Test fun `a cancelled writer stops before the next write even if the engine never suspends`() = runTest {
        val peer = Peer()
        val call = launch {
            chat.client(peer.client) {
                currentCoroutineContext().cancel()
                send(42)
            }
        }
        call.join()
        assertTrue(call.isCancelled)
        assertTrue(peer.sent.isEmpty(), "writes after cancellation ${peer.sent}")
    }

    @Test fun `a cancelled reader leaves its queued input for the next reader`() = runTest {
        val peer = Peer()
        peer.offer("42")
        val result = chat.client(peer.client) {
            coroutineScope {
                launch {
                    currentCoroutineContext().cancel()
                    receive()
                }.join()
            }
            peer.inbox.close(1000, "")
            receive()
        }
        assertEquals(SocketResult.Value(42), result)
    }

    @Test fun `a collector cancelled during emit leaves the next queued message untouched`() = runTest {
        val peer = Peer()
        peer.offer("1")
        peer.offer("42")
        val result = chat.client(peer.client) {
            coroutineScope {
                launch {
                    incoming.collect {
                        assertEquals(1, it)
                        currentCoroutineContext().cancel()
                    }
                }.join()
            }
            peer.inbox.close(1000, "")
            receive()
        }
        assertEquals(SocketResult.Value(42), result)
    }

    @Test fun `cancellation during handoff returns demand to the engine exactly once`() = runTest {
        var requests = 0
        val inbox = WebSocketInbox(1) { requests++ }
        val reader = launch(start = CoroutineStart.UNDISPATCHED) { inbox.next() }
        inbox.messages.trySend(WebSocketMessage.Text("first")).getOrThrow()
        reader.cancelAndJoin()
        assertEquals(1, requests)
        val second = WebSocketMessage.Text("second")
        inbox.messages.trySend(second).getOrThrow()
        assertEquals(second, inbox.next())
        assertEquals(2, requests)
    }

    @Test fun `a cancelled sibling cannot disturb the active reader`() = runTest {
        val peer = Peer()
        val result = chat.client(peer.client) {
            coroutineScope {
                val reader = async(start = CoroutineStart.UNDISPATCHED) { receive() }
                launch {
                    currentCoroutineContext().cancel()
                    receive()
                }.join()
                peer.offer("42")
                reader.await()
            }
        }
        assertEquals(SocketResult.Value(42), result)
    }

    @Test fun `a cancelled pending read releases ownership for another reader`() = runTest {
        val peer = Peer()
        val result = chat.client(peer.client) {
            coroutineScope {
                val reader = launch(start = CoroutineStart.UNDISPATCHED) { receive() }
                assertFailsWith<IllegalStateException> { read() }
                reader.cancelAndJoin()
            }
            peer.offer("42")
            receive()
        }
        assertEquals(SocketResult.Value(42), result)
    }

    @Test fun `a collector exception takes precedence over concurrent peer close`() = runTest {
        val peer = Peer()
        val failure = IllegalStateException("application")
        peer.offer("42")
        val thrown = assertFailsWith<IllegalStateException> {
            chat.client(peer.client) {
                incoming.collect {
                    peer.inbox.close(1000, "")
                    throw failure
                }
            }
        }
        assertSame(failure, thrown)
    }

    @Test fun `a direct collector already waiting sees the last two messages`() = runTest {
        val peer = Peer()
        val started = CompletableDeferred<Unit>()
        val result = async {
            chat.client(peer.client) {
                incoming.onStart { started.complete(Unit) }.toList()
            }
        }
        started.await()
        peer.offer("null")
        peer.offer("42")
        peer.inbox.close(1000, "done")
        val expected: List<Int?> = [null, 42]
        assertEquals(SocketResult.Value(expected), result.await())
    }

    @Test fun `channelFlow forwards nullable messages beyond the session`() = runTest {
        val peer = Peer()
        peer.offer("null")
        peer.offer("42")
        peer.inbox.close(1000, "done")
        val numbers = channelFlow<Int?> {
            val output = this
            val result = chat.client(peer.client) { incoming.collect { output.send(it) } }
            assertEquals(SocketResult.Value(Unit), result)
        }
        val expected: List<Int?> = [null, 42]
        assertEquals(expected, numbers.buffer(2).toList())
    }
}
