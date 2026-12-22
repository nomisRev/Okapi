package http

import http.Method.POST
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FormTest {
    private val type = "application/x-www-form-urlencoded"

    @Test
    fun `a form shares an endpoint with a capture and a query of the same name`() = runTest {
        val draft = form(Parts.Triple(Field.string("title"), Field.string("ta g+").list(), Field.int("copies").default(1)))
        val save = Endpoint(POST, "projects" / Path.int("id") / "drafts", ok(text())) { id ->
            Parts.Triple(id, Query.string("title"), draft)
        }
        val input = Triple(42, "outside", Triple("Café + A&B=~*", listOf("", "x,y", "-._🚀"), 1))
        val request = save.encode(input)
        assertEquals("/projects/42/drafts?title=outside", request.target())
        assertEquals(type, request.headers["Content-Type"])
        // URLSearchParams with the same pairs.
        assertEquals("title=Caf%C3%A9+%2B+A%26B%3D%7E*&ta+g%2B=&ta+g%2B=x%2Cy&ta+g%2B=-._%F0%9F%9A%80", request.body.decodeToString())
        val route = save.server {
            assertEquals(input, it)
            "saved"
        }
        val client = save.client(HttpClient(routes(route)))
        assertEquals("saved", client(input))
    }

    @Test
    fun `a name may be empty or bare and values keep their order and commas`() {
        val body = form(Parts.Triple(Field.string(""), Field.string("q").list(), Field.string("Q").nullable()))
        val parsed = body.read(message("&&=A=B&q=one%2Ctwo&unknown=x&q&Q&q=+%2b&&"))
        assertEquals(Triple("A=B", listOf("one,two", "", " +"), ""), parsed)
        assertEquals(Triple("", emptyList(), null), body.read(message("=")))
    }

    @Test
    fun `escaped bytes and literal bytes are decoded together as UTF-8`() {
        val body = form(Field.string("q").list())
        assertEquals(
            listOf("%", "%2", "%zz", "\uFFFD", "\uFEFF", "é", "a&b=c"),
            body.read(message("q=%&q=%2&q=%zz&q=%FF&q=%EF%BB%BF&q=é&q=a%26b%3Dc", "$type; charset=UTF-8")),
        )
        val mixed = ByteString("q=%C3".encodeToByteArray() + 0xA9.toByte())
        assertEquals(listOf("é"), body.read(Outgoing().arrives().with(Content(mixed))))
    }

    @Test
    fun `an empty form and a missing body are distinct`() = runTest {
        val body = form(Parts.Pair(Field.string("q").nullable(), Field.int("n").default(1)))
        val empty = null to 1
        val sent = body.sent(empty).arrives()
        assertEquals("", sent.body.decodeToString())
        assertEquals(empty, body.read(sent))
        assertEquals(empty, body.read(sent.with(Content.Empty)))
        assertEquals("q" to 1, body.read(message("q=q")))
        val missing = assertFailsWith<Rejected> { body.read(Outgoing().arrives()) }.problems.single()
        assertTrue(missing.missing)
        assertEquals(In.Body, missing.location)
    }

    @Test
    fun `incompatible media types and charsets are unsupported even for empty forms`() = runTest {
        val save = Endpoint(POST, "save", ok(text())) { form(Field.string("q").default("all")) }
        val app = routes(save.server { it })
        val request = save.encode("all")
        for (header in listOf("application/json", "?", "$type; charset=iso-8859-1")) {
            val response = app(request.copy(headers = ["Content-Type" to header], body = Content.Empty))
            assertEquals(Status.UnsupportedMediaType, response.status)
        }
        assertEquals("all", save.client(HttpClient(app))("all"))
    }

    @Test
    fun `the receiver counts encoded bytes across chunks`() = runTest {
        val body = form(Field.string("q"))
        assertFailsWith<IllegalArgumentException> { body.limit(0) }
        val save = Endpoint(POST, "save", ok(text())) { body.limit(8) }
        val app = routes(save.server { it })
        val request = save.encode("é")
        fun chunks(end: String) = Content(flowOf("q=%C".encodeToByteString(), end.encodeToByteString()))
        assertEquals("é", app(request.copy(body = chunks("3%A9"))).body.decodeToString())
        assertEquals(Status.ContentTooLarge, app(request.copy(body = chunks("3%A9x"))).status)
        assertEquals(Status.ContentTooLarge, app(save.encode("éx")).status)
    }

    @Test
    fun `missing duplicate and invalid fields are reported together`() = runTest {
        val body = form(Parts.Triple(Field.string("title"), Field.int("n").range(1..9).default(1), Field.string("note").nullable()))
        val invalid = message("n=10&note=a&note=b")
        val problems = assertFailsWith<Rejected> { body.read(invalid) }.problems
        assertEquals(listOf("title", "n", "note"), problems.map { it.name })
        assertTrue(problems.all { it.location == In.Field })
        assertEquals(listOf(true, false, false), problems.map { it.missing })
        val save = Endpoint(POST, "save", ok(text())) { body }
        val app = routes(save.server { error("Malformed form reached the handler") })
        val response = app(Request(POST, listOf("save"), body = invalid.body))
        assertEquals(Status.BadRequest, response.status)
        val reason = response.body.decodeToString()
        for (problem in problems) assertTrue(problem.message in reason, reason)
    }

    @Test
    fun `a field with a custom scalar keeps its constraints and counts in the body description`() {
        val score = Scalar("points", { it.removeSuffix("pt").toInt() }, { "${it}pt" })
        val scores = Field("n", score).range(1..10).set(1, 2)
        val body = form(scores).limit(64)
        val doc = body.docs.single()
        assertEquals(In.Body, doc.location)
        assertEquals(64L, doc.limit)
        val field = doc.fields.single()
        assertEquals(In.Field, field.location)
        assertFalse(field.file)
        assertTrue(field.required)
        assertEquals(listOf(Constraint.Bounds(1, 10)), field.constraints)
        assertEquals(Repetition(1, 2, distinct = true), field.occurrences)
        assertEquals(setOf(1, 2), body.read(message("n=1pt&n=01pt&n=2pt")))
        assertEquals(Content("n=1pt"), body.sent(setOf(1)).body)
        assertFailsWith<Rejected> { body.read(message("")) }
        assertFailsWith<Rejected> { body.sent(setOf(1, 2, 3)) }
        assertFailsWith<Rejected> { body.sent(setOf(11)) }
        assertFailsWith<IllegalArgumentException> { Field.int("n").min(1).default(0) }
        assertFailsWith<IllegalStateException> { Parts.Pair(scores, Field.string("n")) }
        assertFailsWith<IllegalStateException> { Parts.Pair(body, text()) }
        assertFailsWith<IllegalStateException> { Parts.Pair(body, Header.string("Content-Type")) }
    }
}
