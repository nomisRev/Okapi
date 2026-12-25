package http

import http.Method.GET
import http.Method.POST
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.decodeToString
import kotlinx.io.bytestring.encodeToByteString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ValidationTest {
    @Test
    fun `bounds retain their type and apply to both directions`() {
        val n = Scalar.ulong.min(10uL).max(ULong.MAX_VALUE).range(1uL..ULong.MAX_VALUE)
        assertEquals(ULong.MAX_VALUE, n.parse(n.render(ULong.MAX_VALUE)))
        assertEquals([Constraint.Bounds(10uL, ULong.MAX_VALUE)], Query("n", n).docs.single().constraints)
        assertFailsWith<IllegalArgumentException> { n.parse("9") }
        assertFailsWith<IllegalArgumentException> { n.render(9uL) }
        assertEquals(5.toByte(), Scalar.byte.min(5).max(5).parse("5"))
        assertTrue(Scalar.double.range(0.0..1.0).parse("-0.0") == 0.0)
        assertTrue(Scalar.float.min(0f).max(0f).parse("-0.0") == 0f)
        assertFailsWith<IllegalArgumentException> { Scalar.double.min(0.0).parse("NaN") }
        assertFailsWith<IllegalArgumentException> { Scalar.float.max(1f).render(Float.NEGATIVE_INFINITY) }
        assertTrue(Scalar.double.parse("NaN").isNaN())
    }

    @Test
    fun `empty intersections and invalid defaults fail at declaration`() {
        assertFailsWith<IllegalArgumentException> { Scalar.int.range(3..1) }
        assertFailsWith<IllegalArgumentException> { Scalar.double.range(0.0..Double.POSITIVE_INFINITY) }
        assertFailsWith<IllegalArgumentException> { Query.int("n").min(2).min(1).max(1) }
        assertFailsWith<IllegalArgumentException> { Query.int("n").min(2).default(1) }
        assertFailsWith<IllegalArgumentException> { Header.string("X").length(3).length(max = 2) }
        assertFailsWith<IllegalArgumentException> { Query.int("n").list(-1) }
        assertFailsWith<IllegalArgumentException> { json<List<String>>().size(3).size(max = 2) }
        assertFailsWith<IllegalArgumentException> { stream().byteSize(2, 1) }
        assertFailsWith<IllegalArgumentException> { bytes().byteSize(2).byteSize(max = 1) }
        assertFailsWith<IllegalArgumentException> { json.events<Int>().items(2, 1) }
        assertFailsWith<IllegalArgumentException> { text().pattern("[") }
    }

    @Test
    fun `string length counts code points and patterns search for a match`() {
        val one = Scalar.string.length(1, 1)
        assertEquals("😀", one.parse("😀"))
        assertFailsWith<IllegalArgumentException> { one.parse("e\u0301") }
        assertEquals("abcd", Scalar.string.pattern("bc").parse("abcd"))
        val label = Header.string("X").length(1, 8).pattern("^[A-Z]+$").nullable()
        assertEquals(null, label.read(Outgoing().arrives()))
        assertFailsWith<Rejected> { label.read(Header.string("X").sent("").arrives()) }
        assertFailsWith<Rejected> { label.read(Header.string("X").list().sent(["A", "A"]).arrives()) }
        assertFailsWith<Rejected> { label.sent("Ab") }
        assertFalse(label.docs.single().required)
        assertEquals(2, label.docs.single().constraints.size)
    }

    @Test
    fun `a capture checks its cached parse once and refuses an invalid client input`() = runTest {
        var checked = 0
        val id = Path.int("id").min(1).validate("odd") { checked++; it % 2 == 1 }
        val get = Endpoint(GET, "items" / id, ok(text())) { it }
        val app = routes(get.server { it.toString() })
        assertEquals(Status.Ok, app(Request(GET, ["items", "1"])).status)
        assertEquals(1, checked)
        assertEquals(In.Path, assertFailsWith<Rejected> { get.encode(0) }.problems.single().location)
        assertEquals(1, checked)
        assertEquals(Status.NotFound, app(Request(GET, ["items", "2"])).status)
    }

    @Test
    fun `repetition counts decoded members separately from constraints on each value`() {
        val scores = Header.int("X").range(1..10).set(2, 3)
        val doc = scores.docs.single()
        assertTrue(doc.required)
        assertEquals(Repetition(2, 3, distinct = true), doc.occurrences)
        assertEquals([Constraint.Bounds(1, 10)], doc.constraints)
        fun incoming(line: String) = Header.string("X").sent(line).arrives()
        assertEquals([1, 2], scores.read(incoming("1,1,1,2")))
        assertFailsWith<Rejected> { scores.read(incoming("1,1")) }
        assertFailsWith<Rejected> { scores.sent([1, 2, 3, 4]) }
        val query = Query.int("n").min(1).list(1, 2)
        assertFailsWith<Rejected> { query.sent([]) }
        assertFailsWith<Rejected> { query.read(Outgoing().arrives()) }
        assertEquals([1, 1], query.read(query.sent([1, 1]).arrives()))
        val both = Parts.Pair(scores, query)
        val invalid = Incoming(emptyMap(), ["n" to "0", "n" to "bad"], ["X" to "11,0"], Content.Empty)
        assertEquals(4, assertFailsWith<Rejected> { both.read(invalid) }.problems.size)
    }

    @Test
    fun `repeated headers check the members the reader sees`() {
        val one = Header.string("X-Tag").list(1, 1)
        for (line in ["red,blue", "", "  "]) {
            val problem = assertFailsWith<Rejected> { one.sent([line]) }.problems.first()
            assertEquals(In.Header, problem.location)
            assertEquals("X-Tag", problem.name)
        }
        val quoted = ["\"red,blue\""]
        assertEquals(quoted, one.read(one.sent(quoted).arrives()))
        val names = Header.string("X-Tag").length(3).list(1, 3)
        assertFailsWith<Rejected> { names.sent(["a,b"]) }
        assertFailsWith<Rejected> { names.sent([" a "]) }
        assertEquals(["red", "blue"], names.read(names.sent(["red, blue"]).arrives()))
        val distinct = Header.string("X-Tag").set(min = 2)
        assertFailsWith<Rejected> { distinct.sent(["red", "red,red"]) }
        val query = Query.string("tag").list(1, 1)
        assertEquals(["red,blue"], query.read(query.sent(["red,blue"]).arrives()))
    }

    @Test
    fun `a transform keeps previous rules and a default cannot mask a bad value`() {
        val seconds = Query.long("s").min(1L).max(5L).transform(Long::toString, String::toLong).length(1).default("1")
        assertEquals("1", seconds.read(seconds.sent("1").arrives()))
        assertFailsWith<Rejected> { seconds.sent("0") }
        assertFailsWith<Rejected> { seconds.read(Query.long("s").sent(6L).arrives()) }
        assertEquals([Constraint.Bounds(1L, 5L), Constraint.Length(1, null)], seconds.docs.single().constraints)
    }

    @Test
    fun `body size counts explicit nulls and invalid output is a local rejection`() = runTest {
        val body = json<List<Int?>>().size(1, 2).validate("positive") { it.all { x -> x == null || x > 0 } }
        val echo = Endpoint(POST, "echo", ok(body)) { body }
        val app = HttpClient(routes(echo.server { it }))
        assertEquals([1, null], echo.client(app)([1, null]))
        assertEquals(Status.BadRequest, app(Request(POST, ["echo"], body = Content("[0]"))).status)
        assertFailsWith<Rejected> { echo.encode([]) }
        val badOutput = HttpClient(routes(echo.server { [] }))
        assertFailsWith<Rejected> { echo.client(badOutput)([1]) }
        assertFailsWith<Rejected> { echo.client(HttpClient { jsonResponse(Status.Ok, "[]") })([1]) }
        val note = text().length(max = 1).limit(10).nullable()
        assertEquals(10L, note.docs.single().limit)
        assertEquals(null, note.read(note.sent(null).arrives()))
        assertFailsWith<Rejected> { note.read(message("ab")) }
    }

    @Test
    fun `binary bounds measure the encoded payload on both sides of a codec`() {
        val tagged = Body<ByteString>(
            MediaType.Application.OctetStream,
            { ("tag:" + it.decodeToString()).encodeToByteString() },
            { it.decodeToString().removePrefix("tag:").encodeToByteString() },
        )
        val value = "a".encodeToByteString()
        val limited = tagged.byteSize(max = 1)
        assertEquals(Status.ContentTooLarge, assertFailsWith<Rejected> { limited.sent(value) }.problems.single().status)
        assertEquals(Status.ContentTooLarge, assertFailsWith<Rejected> { limited.read(tagged.sent(value).arrives()) }.problems.single().status)
        val exact = tagged.byteSize(5, 5).limit(10).transform({ it.decodeToString() }, { it.encodeToByteString() })
        assertEquals("a", exact.read(exact.sent("a").arrives()))
        assertEquals([ByteSize(5, 5)], exact.docs.single().constraints)
        assertFailsWith<Rejected> { exact.sent("ab") }
        assertFailsWith<Rejected> { exact.read(tagged.sent(ByteString()).arrives()) }
    }

    @Test
    fun `byte bounds count all chunks and refuse the first excessive one before forwarding it`() = runTest {
        val pair = "ab".encodeToByteString()
        val raw = stream().byteSize(2, 3)
        val read = raw.read(stream().sent(flowOf(pair, pair)).arrives())
        val seen = mutableListOf<ByteString>()
        assertEquals(Status.ContentTooLarge, assertFailsWith<Rejected> { read.toList(seen) }.problems.single().status)
        assertEquals([pair], seen)
        assertFailsWith<Rejected> { raw.sent(flowOf(pair, pair)).body.toByteString() }
        assertFailsWith<Rejected> { raw.sent(emptyFlow()).body.toByteString() }
        val whole = bytes().byteSize(2, 3)
        assertFailsWith<Rejected> { whole.sent("a".encodeToByteString()) }
        val upload = Endpoint(POST, "file", ok(text())) { raw }
        val save = Endpoint(POST, "file", ok(text())) { whole }
        for (app in [routes(upload.server { it.toList().toString() }), routes(save.server { "ok" })]) {
            assertEquals(Status.ContentTooLarge, app(Request(POST, ["file"], body = Content("abcd"))).status)
            assertEquals(Status.BadRequest, app(Request(POST, ["file"], body = Content("a"))).status)
        }
    }

    @Test
    fun `framed streams document the item predicate only when supplied`() {
        for (framed in [json.lines<Int>(), json.events<Int>()]) {
            val size = Constraint.Size(1, 2)
            assertEquals([size], framed.items(1, 2).docs.single().constraints)
            val positive = framed.items(1, 2, "positive") { it > 0 }
            assertEquals([size, Constraint.Custom("positive")], positive.docs.single().constraints)
        }
    }

    @Test
    fun `framed streams check each logical item on input and output`() = runTest {
        for (framed in [json.lines<Int>(), json.events<Int>()]) {
            val positive = framed.items(1, 2, "positive") { it > 0 }
            val sum = Endpoint(POST, "sum", ok(json<Int>())) { positive }
            val app = routes(sum.server { it.toList().sum() })
            assertEquals(3, sum.client(HttpClient(app))(flowOf(1, 2)))
            for (values in [emptyFlow(), flowOf(1, 2, 3), flowOf(-1)]) {
                val body = Content(framed.sent(values).body.toByteString())
                assertEquals(Status.BadRequest, app(Request(POST, ["sum"], body = body)).status)
                assertFailsWith<Rejected> { sum.encode(values).body.toByteString() }
            }
            val seen = mutableListOf<Int>()
            assertFailsWith<Rejected> { positive.read(framed.sent(flowOf(1, 0)).arrives()).toList(seen) }
            assertEquals([1], seen)
        }
    }

    @Test
    fun `a partial read checks no minimum and leaves cancellation and storage failures alone`() = runTest {
        val part = json.lines<Int>().items(min = 2)
        val values = part.read(message("1\n"))
        assertEquals([1], values.take(1).toList())
        assertFailsWith<IOException> { part.read(message("1\n")).collect { throw IOException("disk") } }
        assertFailsWith<CancellationException> { part.sent(flow { throw CancellationException() }).body.toByteString() }
    }
}
