package http

import http.Method.GET
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class OutputTest {
    private sealed interface Shape

    private data class Circle(val radius: Int) : Shape

    private data object Dot : Shape

    @OptIn(GeneratedApi::class)
    private val shape: Output<Shape> = oneOf(listOf(case(Status.Ok, json<Int>()).transform(::Circle, Circle::radius), only(case(Status.NoContent), Dot))) {
        when (it) {
            is Circle -> 0
            Dot -> 1
        }
    }

    @Test
    fun `a response reads back the case that it writes`() = runTest {
        for (value in listOf(Circle(2), Dot)) assertEquals(value, shape.decode(shape.encode(value)))
    }

    @Test
    fun `the errors say which of them answers a request that cannot be read`() = runTest {
        val problems = case(Status.UnprocessableContent, json<List<String>>())
        val request = Request(GET, listOf("users"), query = ["page" to "x"])
        suspend fun answer(errors: Output<List<String>>): Response =
            routes(Endpoint(GET, "users", ok(json<String>()), errors) { Query.int("page") }.server { "page $it" })(request)

        assertEquals(jsonResponse(Status.UnprocessableContent, """["query 'page': \"x\" is not an integer"]"""), answer(problems.malformed { it.map(Problem::message) }))
        // Without it the answer is a 400 with the problems as text.
        assertEquals(Response(Status.BadRequest, ["Content-Type" to "text/plain; charset=utf-8"], Content("""query 'page': "x" is not an integer""")), answer(problems))
        // The errors are the same ones otherwise.
        val same = problems.malformed { emptyList() }
        assertEquals(problems.encode(listOf("a")), same.encode(listOf("a")))
        assertEquals(listOf("a"), same.decoder(Status.UnprocessableContent)?.invoke(Response(Status.UnprocessableContent, body = Content("""["a"]"""))))
        assertEquals(problems.cases.map { it.status }, same.cases.map { it.status })
    }

    @Test
    fun `the body of a response that is not read is left`() = runTest {
        var left = 0
        fun waiting() = Content(flow<ByteString> {
            try {
                awaitCancellation()
            } finally {
                left++
            }
        })
        // A status that no case declares: its stream is a connection, and nobody would give it back.
        assertEquals(Status.InternalServerError, assertFailsWith<UnexpectedStatus> { shape.decode(Response(Status.InternalServerError, body = waiting())) }.status)
        assertEquals(1, left)
        // A case without a body.
        assertEquals(Dot, shape.decode(Response(Status.NoContent, body = waiting())))
        assertEquals(2, left)
        // A stream that is refused by its headers: the caller gets a failure, and no flow to collect.
        val lines = case(Status.Ok, json.lines<Int>())
        assertFailsWith<Rejected> { lines.decode(Response(Status.Ok, ["Content-Type" to "text/html"], waiting())) }
        assertEquals(3, left)
        // A stream that is accepted is the caller's: nobody has touched it.
        lines.decode(Response(Status.Ok, ["Content-Type" to "application/x-ndjson"], waiting()))
        assertEquals(3, left)
    }

    @Test
    fun `the status says which case a response is`() {
        assertEquals(jsonResponse(Status.Ok, "2"), shape.encode(Circle(2)))
        assertEquals(Response(Status.NoContent), shape.encode(Dot))
        assertEquals(null, shape.decoder(Status.NotFound))
        // The errors of an endpoint that cannot fail have no case, and read no response.
        assertEquals(null, Never.decoder(Status.Ok))
    }

    @Test
    fun `a status without a body cannot be declared with one`() {
        for (status in listOf(Status.NoContent, Status.NotModified, Status.ResetContent, Status.Continue)) {
            assertFailsWith<IllegalArgumentException>(status.toString()) { case(status, json<String>()) }
            assertFailsWith<IllegalArgumentException>(status.toString()) { case(status, text()) }
        }
        // Headers are no body.
        assertEquals(Response(Status.NotModified, headers = ["ETag" to "v1"]), case(Status.NotModified, Header.string("ETag")).encode("v1"))
    }
}
