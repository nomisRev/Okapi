package http.engine

import http.*
import http.Method.GET
import http.Method.POST
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.ByteString

// Each eight-byte word uniquely identifies its position. Multiplying by an odd
// number spreads the changing bits across all eight bytes, even on short bodies.
private fun streamByte(offset: Long): Byte {
    val word = ((offset ushr 3) + 1) * -7046029254386353131L
    return (word ushr ((offset.toInt() and 7) * 8)).toByte()
}

internal fun piece(offset: Long, size: Int) = ByteString(ByteArray(size) { streamByte(offset + it) })

internal fun ByteString.verify(offset: Long, context: String) {
    for (i in 0 until size) {
        check(this[i] == streamByte(offset + i)) { "$context: wrong byte at ${offset + i}" }
    }
}

/** Both peers check the wire at absolute offsets. Neither needs the whole body in memory. */
class StreamTransfer(private val size: Long, private val checkLengths: Boolean = false) {
    private fun body(sized: Boolean) = Content(flow {
        var sent = 0L
        while (sent < size) {
            val n = minOf(size - sent, 65_537L).toInt()
            emit(piece(sent, n))
            sent += n
        }
    }, if (sized) size else null)

    suspend fun verify(body: Content, context: String, sized: Boolean = false) {
        // Fetch owns Content-Length. Engines that expose the framing can check it here.
        if (checkLengths) {
            assertTrue(body is Content.Stream, context)
            assertEquals(if (sized) size else null, body.length, context)
        }
        var offset = 0L
        body.chunks().collect {
            it.verify(offset, context)
            offset += it.size
        }
        check(offset == size) { "$context: expected $size bytes but received $offset" }
    }

    val handler: HttpHandler = { request ->
        when (request.path.single()) {
            "take", "take-length" -> {
                verify(request.body, "upload", request.path.single() == "take-length")
                Response(Status.NoContent)
            }
            "give" -> Response(Status.Ok, body = body(false))
            "give-length" -> Response(Status.Ok, body = body(true))
            else -> error("Unexpected path ${request.path}")
        }
    }

    suspend fun exchange(client: HttpClient) {
        for (sized in [true, false]) {
            val request = Request(POST, [if (sized) "take-length" else "take"], body = body(sized))
            assertEquals(Status.NoContent, client(request).status, "upload sized=$sized")
            client.exchange(Request(GET, [if (sized) "give-length" else "give"])) { response ->
                assertEquals(Status.Ok, response.status)
                verify(response.body, "download sized=$sized", sized)
            }
        }
    }
}

/** Hold both ends of a partially consumed response. Vary completion, consumption and
 * cancellation independently. A multiplexed client can start a sibling while both wait. */
class StreamRace(private val seed: Int) {
    private val random = Random(seed)
    private val split = random.nextInt(1, 65_538)
    private val finish = CompletableDeferred<Unit>()
    private val stopped = CompletableDeferred<Unit>()
    private enum class Event { Finish, Read, Cancel }

    val handler: HttpHandler = {
        Response(Status.Ok, body = Content(flow {
            try {
                emit(piece(0, split))
                finish.await()
                emit(piece(split.toLong(), 65_537))
            } finally {
                stopped.complete(Unit)
            }
        }))
    }

    suspend fun exercise(client: HttpClient, whileReading: suspend CoroutineScope.() -> Unit = {}) = coroutineScope {
        val events = when (seed % 4) {
            0 -> [Event.Cancel, Event.Read, Event.Finish]
            1 -> [Event.Finish, Event.Read].shuffled(random)
            else -> Event.entries.shuffled(random)
        }
        val state = "seed $seed $events"
        val resume = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Content>()
        val call = launch {
            client.exchange(Request(GET, ["race", "$seed"])) { response ->
                assertEquals(Status.Ok, response.status, state)
                var offset = 0L
                response.body.chunks().collect { chunk ->
                    chunk.verify(offset, state)
                    offset += chunk.size
                    if (offset > 0 && entered.complete(response.body)) resume.await()
                }
                assertEquals(split + 65_537L, offset, state)
            }
        }
        val escaped = entered.await()
        whileReading()
        for (event in events) {
            when (event) {
                Event.Finish -> {
                    // When cancellation won, the test must not release the producer itself.
                    if (call.isCancelled) assertNotNull(withTimeoutOrNull(10_000) { stopped.await() }, state)
                    finish.complete(Unit)
                }
                Event.Read -> resume.complete(Unit)
                Event.Cancel -> call.cancel()
            }
            if (random.nextBoolean()) yield()
        }
        call.join()
        stopped.await()
        if (events.first() == Event.Cancel) assertTrue(call.isCancelled, state)
        if (Event.Cancel !in events) assertTrue(!call.isCancelled, state)
        assertFailsWith<StreamOver>(state) { escaped.chunks().collect() }
    }
}
