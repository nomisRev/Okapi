package http

import http.Method.GET
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.encodeToByteString

class TypedClientTest {
    @Test
    fun `a literal endpoint still builds a fresh request with the declared accept header`() {
        val get = Endpoint(GET, "v1/books", ok(text())).documented(summary = "Books")
        val first = get.encode(Unit)
        assertEquals(Request(GET, ["v1", "books"], headers = ["Accept" to "text/plain"]), first)
        assertNotSame(first, get.encode(Unit))
        assertEquals(Headers.Empty, Endpoint(GET, "", noContent()).encode(Unit).headers)
    }

    @Test
    fun `a unit writer without docs runs on every request and its accept header wins`() {
        var calls = 0
        val input = object : Part<Unit, InRequest> {
            override val docs: List<Doc> = []
            override fun read(message: Incoming) = Unit
            override fun write(value: Unit, message: Outgoing) {
                calls++
                message.headers.add("X-Call", calls.toString())
                if (calls == 1) message.headers.add("aCcEpT", "text/*")
            }
        }
        val get = Endpoint(GET, "books", ok(text())) { input }
        assertEquals(["X-Call" to "1", "aCcEpT" to "text/*"], get.encode(Unit).headers)
        assertEquals(["X-Call" to "2", "Accept" to "text/plain"], get.encode(Unit).headers)
    }

    @Test
    fun `overlapping reads of one client keep their own suspended bodies and captures`() = runTest {
        val reading = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val client = HttpClient { request ->
            val id = request.path.last()
            Response(Status.Ok, body = Content(flow {
                if (id == "1") {
                    reading.complete(Unit)
                    release.await()
                }
                emit(id.encodeToByteString())
            }))
        }
        val fetch = Endpoint(GET, "books" / Path.int("id"), ok(text())).client(client)
        val first = async { fetch(1) }
        reading.await()
        try {
            assertEquals("2", fetch(2))
        } finally {
            release.complete(Unit)
        }
        assertEquals("1", first.await())
    }
}
