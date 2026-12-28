package probe

import arrow.core.raise.Raise
import arrow.core.raise.recover
import http.*
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.Json

// A sketch of three readings of one pull. The engine today cannot recover the close
// code here. The data class stands for the outcome a future engine could deliver.
private sealed interface Read<out A> {
    data class Message<A>(val value: A) : Read<A>
    data class End(val failure: ConnectionFailed?) : Read<Nothing>
}

private class Reader<A>(val socket: WebSocket, val decode: (String) -> A) {
    suspend fun read(): Read<A> {
        val frame = try {
            socket.receive()
        } catch (e: ConnectionFailed) {
            currentCoroutineContext().ensureActive()
            return Read.End(e)
        } ?: return Read.End(null)
        return Read.Message(decode((frame as WebSocketMessage.Text).text))
    }

    context(end: Raise<Read.End>)
    suspend fun receive(): A = when (val next = read()) {
        is Read.Message -> next.value
        is Read.End -> end.raise(next)
    }

    val incoming: Flow<A> = flow {
        while (true) when (val next = read()) {
            is Read.Message -> emit(next.value)
            is Read.End -> {
                next.failure?.let { throw it }
                return@flow
            }
        }
    }
}

private fun reader(stop: suspend () -> WebSocketMessage? = { null }): Reader<Int?> {
    val items = ArrayDeque(["null", "42"])
    val peer = object : WebSocket {
        override suspend fun receive() = items.removeFirstOrNull()?.let { WebSocketMessage.Text(it) } ?: stop()
        override suspend fun send(message: WebSocketMessage) = fail("unexpected write")
    }
    return Reader(peer) { Json.decodeFromString<Int?>(it) }
}

class ReadTest {
    @Test fun `one pull supports nullable messages explicit ends and a sequential flow`() = runBlocking {
        val input = reader()
        assertEquals(Read.Message(null), input.read())
        assertEquals(Read.Message(42), input.read())
        assertEquals(Read.End(null), input.read())
        assertEquals([null, 42], reader().incoming.toList())
        val pair = reader()
        val end = recover({
            assertNull(pair.receive())
            assertEquals(42, pair.receive())
            pair.receive()
            fail("expected close")
        }) { reason: Read.End -> reason }
        assertNull(end.failure)
    }

    @Test fun `a transport failure differs from owner cancellation and decoder failures`() = runBlocking {
        val failure = ConnectionFailed("lost")
        val lost = reader { throw failure }
        assertSame(failure, assertFailsWith<ConnectionFailed> { lost.incoming.toList() })
        assertEquals(Read.End(failure), lost.read())
        val cancelled = reader { throw CancellationException("owner cancelled") }
        assertFailsWith<CancellationException> { cancelled.incoming.toList() }
        val invalid = reader { WebSocketMessage.Text("what") }
        assertFailsWith<IllegalArgumentException> { invalid.incoming.toList() }
        Unit
    }
}
