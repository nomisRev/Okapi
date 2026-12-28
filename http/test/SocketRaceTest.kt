package http

import kotlin.random.Random
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest

class SocketRaceTest {
    private enum class Event { Data, Close, Drop, Write, Cancel }

    // One suspended write and one pending pull. Vary both the order of callbacks and
    // whether the session gets a turn between callbacks. Every seed is replayable.
    @Test fun `competing socket ends agree with the reader and the writer`() = runTest {
        repeat(128) { seed ->
            val random = Random(seed)
            val events = Event.entries.filter { it != Event.Cancel || random.nextBoolean() }.shuffled(random)
            val state = "seed $seed $events"
            withTimeout(1000) {
                val write = CompletableDeferred<Unit>()
                val stopped = CompletableDeferred<Unit>()
                val started = CompletableDeferred<Unit>()
                val inbox = WebSocketInbox(1)
                val sent = mutableListOf<WebSocketMessage>()
                val peer = object : WebSocket {
                    override val inbox = inbox
                    override suspend fun send(message: WebSocketMessage) {
                        try {
                            sent.add(message)
                            started.complete(Unit)
                            write.await()
                        } finally {
                            stopped.complete(Unit)
                        }
                    }
                }
                val accepted = mutableListOf<WebSocketMessage>()
                val received = mutableListOf<WebSocketMessage>()
                var observed: SocketEnd? = null
                val call = async {
                    peer.session {
                        coroutineScope {
                            launch(start = CoroutineStart.UNDISPATCHED) { send(WebSocketMessage.Text("out")) }
                            while (true) when (val next = read()) {
                                is SocketResult.Value -> received.add(next.value)
                                is SocketEnd -> {
                                    observed = next
                                    assertSame(next, termination, state)
                                    send(WebSocketMessage.Text("late"))
                                    fail(state)
                                }
                            }
                        }
                    }
                }
                started.await()
                val loss = ConnectionFailed("lost")
                val message = WebSocketMessage.Text("in")
                for (event in events) {
                    when (event) {
                        Event.Data -> if (inbox.messages.trySend(message).isSuccess) accepted.add(message)
                        Event.Close -> inbox.close(1000, "done")
                        Event.Drop -> inbox.fail(loss)
                        Event.Write -> {
                            if (inbox.end != null || call.isCancelled) {
                                assertNotNull(withTimeoutOrNull(500) { stopped.await() }, state)
                            }
                            write.complete(Unit)
                        }
                        Event.Cancel -> call.cancel()
                    }
                    if (random.nextBoolean()) yield()
                }
                call.join()
                assertTrue(stopped.isCompleted, state)
                assertEquals(listOf<WebSocketMessage>(WebSocketMessage.Text("out")), sent.toList(), state)
                val end = assertNotNull(inbox.end, state)
                if (events.indexOf(Event.Close) < events.indexOf(Event.Drop)) {
                    assertEquals(SocketClose(1000, "done"), end.peer, state)
                } else assertSame(loss, end.failure, state)
                assertEquals(accepted.take(received.size), received.toList(), state)
                if (call.isCancelled) {
                    assertTrue(Event.Cancel in events, state)
                } else {
                    assertSame(end, call.await(), state)
                    assertSame(end, observed, state)
                    assertEquals(accepted.toList(), received.toList(), state)
                }
            }
        }
    }
}
