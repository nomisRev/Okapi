package http

import http.Method.GET
import http.Method.POST
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@OptIn(ExperimentalSerializationApi::class)
class FormatTest {
    @Serializable
    data class Point(val x: Int, val y: Int = 0)

    private val cbor = Format(MediaType.Application.Cbor, Cbor)
    private val either = json or cbor

    @Test
    fun `a body says its media type and is read in the one that the message says`() {
        val body = either<Point>()
        val written = body.sent(Point(1, 2))
        assertEquals(["Content-Type" to "application/json"], written.headers.build())
        assertEquals(Content("""{"x":1,"y":2}"""), written.body)
        assertEquals(Point(1, 2), body.read(written.arrives()))
        assertEquals(Point(1, 2), body.read(cbor<Point>().sent(Point(1, 2)).arrives()))

        // The media type is the same one in any case and with any parameter. A message that says none is taken as the first.
        assertEquals(Point(1, 2), body.read(message("""{"x":1,"y":2}""", "Application/JSON; charset=utf-8")))
        assertEquals(Point(1), body.read(message("""{"x":1}""")))

        // Another media type is a problem of its own, and so is a body that is not what its media type says.
        val other = assertFailsWith<Rejected> { body.read(message("<x/>", "text/xml")) }.problems.single()
        assertEquals("body: is text/xml, and application/json or application/cbor is expected" to Status.UnsupportedMediaType, other.message to other.status)
        assertEquals(Status.BadRequest, assertFailsWith<Rejected> { body.read(message("""{"x":1}""", "application/cbor")) }.problems.single().status)
    }

    @Test
    fun `two bodies of one type are a body in either media type`() {
        val body = text(MediaType("application/jwt")).transform({ it to true }, { it.first }) or text().transform({ it to false }, { it.first })
        assertEquals([MediaType("application/jwt"), MediaType("text/plain; charset=utf-8")], body.mediaTypes)
        assertEquals("a.b.c" to true, body.read(message("a.b.c", "application/jwt")))
        assertEquals("a.b.c" to false, body.read(message("a.b.c", "text/plain")))
        assertEquals(Status.UnsupportedMediaType, assertFailsWith<Rejected> { body.read(message("{}", "application/json")) }.problems.single().status)
    }

    @Test
    fun `a response is written in the format that the request asks for`() = runTest {
        val body = either<Point>()
        fun written(vararg accept: String): String = body.sent(Point(1), accept.toList()).arrives().headers.single()
        assertEquals("application/json", written())
        assertEquals("application/cbor", written("application/cbor"))
        assertEquals("application/cbor", written("application/json;q=0.5, application/cbor"))
        assertEquals("application/json", written("*/*"))
        // The most specific range says the quality of a type.
        assertEquals("application/cbor", written("application/*;q=0.1, application/cbor;q=0.2"))
        assertEquals("application/json", written("application/cbor;q=0, */*"))
        // Two `Accept` headers are one list. A request that asks for neither format gets the first.
        assertEquals("application/cbor", written("text/html", "application/cbor"))
        assertEquals("application/json", written("text/html"))
        // A weight is from 0 to 1 with three decimals at most. A range with another is ignored, and does not win over every other.
        for (q in ["Infinity", "NaN", "1.5", "2", "-1", "0.1234", "1.001", "1e0", ""]) {
            assertEquals("application/json", written("application/cbor;q=$q, application/json;q=0.5"), q)
        }
        assertEquals("application/cbor", written("application/cbor;q=1., application/json;q=0.999"))
        // A comma inside a quoted parameter does not end a range.
        assertEquals("application/json", written("text/html;a=\"x, application/cbor\", application/json"))

        val move = Endpoint(POST, "points", ok(either<Point>())) { either<Point>() }
        val server = routes(move.server { it.copy(y = it.y + 1) })
        // A client writes the first format, and says that it reads both.
        assertEquals(
            Request(POST, ["points"], headers = [asJson, "Accept" to "application/json, application/cbor"], body = Content("""{"x":1}""")),
            move.encode(Point(1)),
        )
        // Another client speaks CBOR to the same server.
        val inCbor = cbor<Point>().sent(Point(1, 2))
        val answer = server(Request(POST, ["points"], headers = inCbor.headers.build() + ("Accept" to "application/cbor"), body = inCbor.body))
        assertEquals(["Content-Type" to "application/cbor"], answer.headers)
        assertEquals(Point(1, 3), move.output.decode(answer))
        // And the client of this library reads the answer of a server that prefers CBOR.
        val call = move.client(HttpClient { request -> server(request.copy(headers = request.headers.without("Accept") + ("Accept" to "application/cbor"))) })
        assertEquals(Point(1, 3), call(Point(1, 2)))
    }

    @Test
    fun `a format is a value so an API has its own`() {
        val lenient = Format(MediaType.Application.Json, Json { ignoreUnknownKeys = true })
        val more = message("""{"x":1,"z":9}""")
        assertEquals(Point(1), lenient<Point>().read(more))
        assertFailsWith<Rejected> { json<Point>().read(more) }
        // The type comes from where the body is used, and a serializer can be given.
        val inferred: Body<Point> = lenient()
        assertEquals(Point(1), inferred.read(more))
        assertEquals(Point(1), lenient(Point.serializer()).read(more))
        // A body is still a body in another type, in every format.
        val xs = either<Point>().transform({ it.x }, { Point(it) })
        assertEquals(7, xs.read(cbor<Point>().sent(Point(7)).arrives()))
        assertEquals([MediaType.Application.Json, MediaType.Application.Cbor], xs.mediaTypes)
    }

    @Test
    fun `text and bytes are bodies as they are`() {
        val written = text().sent("héllo ✓")
        assertEquals(["Content-Type" to "text/plain; charset=utf-8"], written.headers.build())
        assertEquals("héllo ✓", text().read(written.arrives()))
        assertEquals("a,b", text(MediaType.Text.Csv).read(message("a,b", "text/csv")))
        assertEquals(Status.UnsupportedMediaType, assertFailsWith<Rejected> { text(MediaType.Text.Csv).read(message("a,b", "text/plain")) }.problems.single().status)
        // Every label of UTF-8 is UTF-8, as it is when a message says it.
        assertEquals(["Content-Type" to "text/plain; charset=utf8"], text(MediaType("text/plain; charset=utf8")).sent("a").headers.build())
        assertFailsWith<IllegalArgumentException> { text(MediaType("text/plain; charset=iso-8859-1")) }

        // A format of text reads the charset that the message says, as text does: one that it does not know is a 415, not a 400.
        assertEquals(Point(1), json<Point>().read(message("""{"x":1}""", "application/json; charset=us-ascii")))
        assertEquals(Status.UnsupportedMediaType, assertFailsWith<Rejected> { json<Point>().read(message("""{"x":1}""", "application/json; charset=utf-16")) }.problems.single().status)

        // A body is in one media type, and not in a range of them (RFC 9110, 8.3): a range is for `Accept` alone (12.5.1).
        // OpenAPI allows a range for a request body, and 33 APIs of the corpus have one: such a body cannot be declared. See docs/standards.md.
        val image = bytes(MediaType.Image.Png)
        for (range in ["image/*", "*/*"]) {
            val said = assertFailsWith<Rejected>(range) { image.read(message("x", range)) }.problems.single()
            assertEquals(Status.UnsupportedMediaType, said.status, range)
        }
        for (range in ["image/*", "*/*"]) {
            assertFailsWith<IllegalArgumentException>(range) { bytes(MediaType(range)) }
            assertFailsWith<IllegalArgumentException>(range) { stream(MediaType(range)) }
            assertFailsWith<IllegalArgumentException>(range) { Format(MediaType(range), Json)<Point>() }
        }

        val png = ByteString(0x89.toByte(), 0x50, 0x4E, 0x47)
        assertEquals(png, bytes(MediaType.Image.Png).read(bytes(MediaType.Image.Png).sent(png).arrives()))
        // Content prints as its text when it is text.
        assertEquals(["héllo ✓", "<4 bytes>", "Empty"], [written.body, Content(png), Content.Empty].map { it.toString() })
    }

    @Test
    fun `a body is read whole and not past its limit`() = runTest {
        val echo = Endpoint(POST, "echo", ok(text())) { text().limit(8) }
        val server = routes(echo.server { it })
        suspend fun answer(body: Content): Pair<Status, String> = server(Request(POST, ["echo"], body = body)).let { it.status to it.body.decodeToString() }

        assertEquals(Status.Ok to "12345678", answer(Content("12345678")))
        assertEquals(
            Status.ContentTooLarge to "body: is larger than 8 bytes, the most that is read of it. A body says another limit with limit(bytes), and a stream has none.",
            answer(Content("123456789")),
        )
        // A body that arrives in pieces is put together, and reading stops at the limit.
        assertEquals(Status.Ok to "12345678", answer(Content(flowOf("1234".encodeToByteString(), "5678".encodeToByteString()))))
        var read = 0
        val endless = flow {
            while (true) {
                read++
                emit("1234".encodeToByteString())
            }
        }
        assertEquals(Status.ContentTooLarge, answer(Content(endless)).first)
        assertEquals(3, read)
        // A length that is said is believed: nothing is read of a body that says it is too large.
        var started = false
        assertEquals(Status.ContentTooLarge, answer(Content(flow { started = true }, length = 9)).first)
        assertEquals(false, started)

        // A body that says no limit has the one of the server.
        val length = routes(Endpoint(POST, "length", ok(json<Int>())) { text() }.server { it.length })
        suspend fun status(size: Int): Status = length(Request(POST, ["length"], body = Content("x".repeat(size)))).status
        assertEquals([Status.Ok, Status.ContentTooLarge], [status(1 shl 20), status((1 shl 20) + 1)])

        // With `malformed` the answer is an error of the API, as for every request that cannot be read.
        val problems = case(Status.UnprocessableContent, json<List<Int>>()).malformed { problems -> problems.map { it.status.code } }
        val strict = routes(Endpoint(POST, "echo", ok(text()), problems) { text().limit(8) }.server { it })
        assertEquals(jsonResponse(Status.UnprocessableContent, "[413]"), strict(Request(POST, ["echo"], body = Content("123456789"))))
        assertEquals(jsonResponse(Status.UnprocessableContent, "[415]"), strict(Request(POST, ["echo"], headers = [asJson], body = Content("1"))))
    }

    @Test
    fun `a client reads what the server sends unless the body says its limit`() = runTest {
        val large = "x".repeat((1 shl 20) + 1)
        val any = Endpoint(GET, "large", ok(text()))
        assertEquals(large.length, any.client(HttpClient(routes(any.server { large })))().length)

        val bounded = Endpoint(GET, "large", ok(text().limit(8)))
        val call = bounded.client(HttpClient(routes(bounded.server { large })))
        assertEquals(Status.ContentTooLarge, assertFailsWith<Rejected> { call() }.problems.single().status)
        // The answer of an engine that streams is read to its end.
        val streaming = any.client(HttpClient { Response(Status.Ok, body = Content(flowOf("ab".encodeToByteString(), "cd".encodeToByteString()))) })
        assertEquals("abcd", streaming())
    }

    @Test
    fun `a body says its media type so a header for it is refused`() {
        val refused = assertFailsWith<IllegalStateException> { Parts.Pair(Header.string("content-type"), json<Point>()) }
        assertEquals("A record reads the header 'Content-Type', and that is the media type of its body: the body reads and writes it.", refused.message)
    }

    // RFC 9110, 15.5.16.
    @Test
    fun `a body in a media type that is refused is not read`() = runTest {
        var read = false
        val body = Content(flow { read = true; emit("é".encodeToByteString()) })
        val latin = Content(flow { emit(ByteString(0xE9.toByte())) })
        suspend fun answer(part: Part<*, InRequest>, type: String, content: Content): Pair<Status, String> =
            routes(Endpoint(POST, "x", ok(text())) { part }.server { "$it" })(Request(POST, ["x"], headers = ["Content-Type" to type], body = content)).let { it.status to it.body.decodeToString() }
        for (part in [json<Point>(), json<Point>().optional(), form(Field.string("a")), multipart(Field.string("a"))]) for (type in ["text/csv", "nonsense"]) {
            assertEquals(Status.UnsupportedMediaType, answer(part, type, body).first)
        }
        assertEquals(false, read)
        // `text()` declares UTF-8 and reads other charsets too.
        assertEquals(Status.Ok to "é", answer(text(), "text/plain; charset=iso-8859-1", latin))
        assertEquals(Status.UnsupportedMediaType, answer(text(), "text/plain; charset=koi8-r", latin).first)
    }
}
