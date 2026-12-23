package http

import http.Method.POST
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString
import kotlin.test.*

class MultipartBodyTest {
    private val anonymous = Upload(null, null, ByteString(byteArrayOf(0, -1, 13, 10)))
    private val empty = Upload("", MediaType.Text.Plain, ByteString())
    private val field = Field.file("file")

    @Test
    fun `a missing file is distinct from an empty file or one without a filename`() {
        val maybe = multipart(field.nullable())
        assertNull(maybe.read(maybe.sent(null).arrives()))
        assertEquals(empty, maybe.read(maybe.sent(empty).arrives()))
        val many = multipart(field.list(1, 3))
        val files = listOf(anonymous, empty, anonymous)
        assertEquals(files, many.read(many.sent(files).arrives()))
        val twice = many.sent(files).arrives()
        assertFalse(assertFailsWith<Rejected> { maybe.read(twice) }.problems.single().missing)
        val missing = assertFailsWith<Rejected> { multipart(field).read(maybe.sent(null).arrives()) }
        assertTrue(missing.problems.single().missing)
    }

    @Test
    fun `the file size and the file count apply on read and write`() {
        val body = multipart(field.byteSize(min = 1).byteSize(max = 3).list(1, 2))
        val loose = multipart(field.list())
        val small = Upload("a", null, "ok".encodeToByteString())
        for ([files, status] in listOf(
            emptyList<Upload>() to Status.BadRequest,
            listOf(empty) to Status.BadRequest,
            listOf(small, small, small) to Status.BadRequest,
            listOf(small, anonymous) to Status.ContentTooLarge,
        )) {
            val written = assertFailsWith<Rejected> { body.sent(files) }
            val read = assertFailsWith<Rejected> { body.read(loose.sent(files).arrives()) }
            for (e in listOf(written, read)) {
                val problem = e.problems.single()
                assertEquals(status, problem.status)
                assertEquals(In.Field, problem.location)
                assertEquals("file", problem.name)
                assertEquals(files.isEmpty(), problem.missing)
            }
        }
        val doc = body.docs.single().fields.single()
        assertTrue(doc.file && doc.required)
        assertEquals(Repetition(1, 2, false), doc.occurrences)
        assertEquals(listOf<Constraint>(ByteSize(1, 3)), doc.constraints)
        assertFailsWith<IllegalArgumentException> { field.byteSize(min = 4).byteSize(max = 3) }
        assertFailsWith<IllegalStateException> { multipart(Parts.Pair(Field.string("file"), field)) }
    }

    @Test
    fun `bounded forms ignore unknown files and reject a filename on a text field`() {
        val text = multipart(Field.int("count").range(1..10))
        val both = multipart(Parts.Pair(field, Field.int("count")))
        assertEquals(2, text.read(both.sent(anonymous to 2).arrives()))
        assertFailsWith<Rejected> { text.read(both.sent(empty to 11).arrives()) }
        val wrong = multipart(Field.file("count")).sent(empty.copy(bytes = "1".encodeToByteString()))
        assertEquals("count", assertFailsWith<Rejected> { text.read(wrong.arrives()) }.problems.single().name)
    }

    @Test
    fun `a form has one read limit including the framing`() = runTest {
        val body = multipart(field)
        val request = Endpoint(POST, "upload", ok(text())) { body }.encode(anonymous)
        val bytes = request.body.toByteString()
        suspend fun receive(limit: Long): Status {
            val endpoint = Endpoint(POST, "upload", ok(text())) { body.limit(limit) }
            return routes(endpoint.server { "ok" })(request.copy(body = Content(flowOf(bytes)))).status
        }
        assertEquals(Status.Ok, receive(bytes.size.toLong()))
        assertEquals(Status.ContentTooLarge, receive(bytes.size - 1L))
    }
}
