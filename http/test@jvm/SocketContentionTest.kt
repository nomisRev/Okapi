package http

import kotlin.test.*
import kotlinx.coroutines.*

class SocketContentionTest {
    @Test fun `concurrent callbacks publish exactly one end before waking the reader`() = runBlocking {
        withTimeout(15000) {
            repeat(256) {
                val inbox = WebSocketInbox(1)
                val start = CompletableDeferred<Unit>()
                val loss = ConnectionFailed("lost")
                val reader = async(start = CoroutineStart.UNDISPATCHED) {
                    assertNull(inbox.next())
                    assertNotNull(inbox.end)
                }
                val close = launch(Dispatchers.Default) { start.await(); inbox.close(1000, "done") }
                val failed = async(Dispatchers.Default) { start.await(); inbox.fail(loss) }
                start.complete(Unit)
                close.join()
                val winner = failed.await()
                assertSame(winner, reader.await())
                assertSame(winner, inbox.ended.await())
                assertSame(winner, inbox.end)
                if (winner.failure == null) assertEquals(SocketClose(1000, "done"), winner.peer)
                else assertSame(loss, winner.failure)
            }
        }
    }
}
