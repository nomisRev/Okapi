package http

import kotlinx.io.bytestring.ByteString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaTypeTest {
    @Test
    fun `a media type is normalised as RFC 9110 compares it`() {
        val utf8 = MediaType("Application/JSON; Charset=\"UTF-8\"")
        assertEquals("application/json; charset=utf-8", utf8.text)
        assertEquals(MediaType("application/json;charset=utf-8"), utf8)
        assertEquals("application" to "json", utf8.type to utf8.subtype)
        assertEquals("utf-8", utf8.parameter("CHARSET"))
        assertNull(utf8.parameter("profile"))

        // A boundary is case-sensitive, and a value that is not a token keeps its quotes.
        val form = MediaType("multipart/form-data ; Boundary=AbC ;; name=\"a \\\"b\\\"; c\"")
        assertEquals("multipart/form-data; boundary=AbC; name=\"a \\\"b\\\"; c\"", form.text)
        assertEquals("AbC", form.parameter("boundary"))
        assertEquals("a \"b\"; c", form.parameter("name"))
        assertEquals(form, MediaType(form.text))
    }

    @Test
    fun `what is not a media type is refused`() {
        for (text in listOf("", "json", "application/", "/json", "a b/c", "a/b c", "a/b; x", "a/b; x=", "a/b; =1", "a/b; x=\"open", "a/b x=1")) {
            assertFalse(MediaType.valid(text), text)
            assertFailsWith<IllegalArgumentException>(text) { MediaType(text) }
        }
        assertTrue(MediaType.valid("a/b;"))

        // A parameter given twice, in any case: `parameter`, `accepts` and `without` would each read another of the two.
        for (text in listOf("text/plain; charset=utf-8; charset=iso-8859-1", "a/b; x=1; X=1", "a/b; x=1; y=2; x=\"1\"")) assertFalse(MediaType.valid(text), text)
        assertTrue(MediaType.valid("a/b; x=1; xy=2; y=3"))
        // A quoted value holds text, a tab included, and no other control character, escaped or not.
        for (text in listOf("text/plain; a=\"x\r\ny\"", "a/b; a=\"\u0000\"", "a/b; a=\"\\\u0007\"", "a/b; a=\"\u007f\"", "a/b; a=\"\u0100\"")) {
            assertFalse(MediaType.valid(text), text)
        }
        assertTrue(MediaType.valid("a/b; a=\"x\ty é\""))
    }

    // The rows below were found by PIT (issue 42): each one fails for a change to the code that no other test saw.
    @Test
    fun `the edges of a media type`() {
        // Two slashes, and a capital at the edge of A to Z, in the type, in a name, and in a value of charset.
        assertFalse(MediaType.valid("a/b/c"))
        assertFalse(MediaType.valid("/a/b"))
        assertEquals("a/b", MediaType("A/b").text)
        assertEquals("a/z; a=1; charset=a", MediaType("A/Z; A=1; charset=A").text)
        // The edges of quoted text (RFC 9110, 5.6.4): a space, `~`, U+0080 and U+00FF are text; a backslash with nothing after it is not.
        assertEquals("a/b; a=\" ~\u0080\u00FF\"", MediaType("a/b; a=\" ~\u0080\u00FF\"").text)
        assertFalse(MediaType.valid("a/b; a=\"x\\"))
        // More parameters than the first room for their names.
        assertEquals("a/b; p=1; q=2; r=3; s=4; t=5", MediaType("a/b; p=1; q=2; r=3; s=4; t=5").text)
        assertFalse(MediaType.valid("a/b; p=1; q=2; r=3; s=4; t=5; P=6"))
    }

    @Test
    fun `a media type without one of its parameters`() {
        val type = MediaType("text/plain; a=1; charset=\"x;y\"; b=2")
        assertEquals("text/plain; a=1; b=2", type.without("Charset").text)
        assertEquals("text/plain; charset=\"x;y\"; b=2", type.without("a").text)
        assertEquals("text/plain; a=1; charset=\"x;y\"", type.without("b").text)
        assertEquals(type, type.without("c"))
    }

    @Test
    fun `a body is read by the first media type that accepts its Content-Type`() {
        val expected = listOf(MediaType.Application.Json, MediaType.Application.Cbor)
        assertEquals(0, accepting(Headers.Empty, expected))
        assertEquals(1, accepting(["Content-Type" to "application/cbor"], expected))
        for (said in listOf("text/plain", "not a media type")) {
            val refused = assertFailsWith<Rejected>(said) { accepting(["Content-Type" to said], expected) }
            assertEquals(Status.UnsupportedMediaType to "body: is $said, and application/json or application/cbor is expected", refused.problems.single().let { it.status to it.message })
        }
    }

    @Test
    fun `an Accept is read by its weights`() {
        val offered = listOf(MediaType.Text.Plain, MediaType.Application.Json)
        assertEquals(1, preferred(listOf("text/plain;q=0.2, application/json;q=0.9"), offered))
        assertEquals(0, preferred(listOf("text/plain;q=1, application/json;q=0"), offered))
        assertEquals(1, preferred(listOf("text/plain;q=0.122, application/json;q=0.123"), offered))
        // A weight that is not one (RFC 9110, 12.4.2) leaves its range out, and `*/*` then says the weight of text/plain.
        for (weight in listOf("", "2", "0x5", "0.1234", "1.5", "1.001", "0.5:", "x")) {
            assertEquals(0, preferred(listOf("text/plain;q=$weight, */*;q=0.9, application/json;q=0.5"), offered), weight)
        }
        assertEquals(0, preferred(listOf("text/plain;q=0.05, application/json;q=0.01"), offered))
        assertEquals(0, preferred(listOf("text/plain;q=1.000, application/json;q=0.9"), offered))
        // `1.` is a weight: one.
        assertEquals(0, preferred(listOf("text/plain;q=1., application/json;q=0.5"), offered))
        // A `;` inside a quoted parameter does not start a parameter (RFC 9110, 5.6.6): neither `q` here is a weight.
        assertEquals(0, preferred(listOf("text/plain;a=\"x;q=0\", application/json;q=0.5"), offered))
        assertEquals(0, preferred(listOf("text/plain;a=\"x;q=1\";q=0.1, application/json;q=0.05"), offered))
    }

    @Test
    fun `a media type accepts one with the parameters that it names`() {
        assertTrue(MediaType.Application.Json.accepts(MediaType("application/json; charset=utf-8")))
        assertFalse(MediaType.Application.Json.accepts(MediaType.Application.ProblemJson))
        val utf8 = MediaType("text/plain; charset=utf-8")
        assertTrue(utf8.accepts(MediaType("text/plain; format=flowed; charset=UTF-8")))
        assertFalse(utf8.accepts(MediaType("text/plain; charset=iso-8859-1")))
        // A parameter that the message leaves out is no conflict: a client that sends `text/plain` means UTF-8 often enough.
        assertTrue(utf8.accepts(MediaType.Text.Plain))
        assertTrue(MediaType.Text.Plain.accepts(MediaType("text/plain; charset=iso-8859-1")))
        assertFalse(MediaType("multipart/form-data; boundary=abc").accepts(MediaType("multipart/form-data; boundary=ABC")))
    }

    @Test
    fun `a body reads what its media type accepts`() {
        val json = json<Int>()
        assertEquals(1, json.read(message("1", "Application/JSON; Charset=\"UTF-8\"")))

        val text = text()
        assertEquals("x", text.read(message("x", "text/plain")))
        // ISO-8859-1 is read as IANA registers it, and windows-1252 has `€` and curly quotes where ISO-8859-1 has control characters.
        fun bytes(contentType: String, vararg bytes: Int) =
            Incoming(emptyMap(), [], ["Content-Type" to contentType], Content(ByteString(*ByteArray(bytes.size) { bytes[it].toByte() })))
        assertEquals("café", text.read(bytes("text/plain; charset=ISO-8859-1", 0x63, 0x61, 0x66, 0xE9)))
        assertEquals("€ “x”", text.read(bytes("text/plain; charset=windows-1252", 0x80, 0x20, 0x93, 0x78, 0x94)))
        assertEquals("\u0080 \u0093x\u0094", text.read(bytes("text/plain; charset=iso-8859-1", 0x80, 0x20, 0x93, 0x78, 0x94)))
        assertEquals("ascii", text.read(bytes("text/plain; charset=us-ascii", 0x61, 0x73, 0x63, 0x69, 0x69)))
        assertEquals("café", text(MediaType.Text.Csv).read(bytes("text/csv; charset=latin1", 0x63, 0x61, 0x66, 0xE9)))
        // Another charset is refused, and not read as UTF-8; another media type still is too.
        val koi8 = assertFailsWith<Rejected> { text.read(bytes("text/plain; charset=koi8-r", 0xC1)) }.problems.single()
        assertEquals("body: is in the charset koi8-r, and utf-8, iso-8859-1 or windows-1252 is expected" to Status.UnsupportedMediaType, koi8.message to koi8.status)
        assertEquals(Status.UnsupportedMediaType, assertFailsWith<Rejected> { text.read(message("x", "text/csv")) }.problems.single().status)
        // A `text/…` type says the charset that text() writes, and another type keeps what it says.
        assertEquals(listOf(MediaType("text/csv; charset=utf-8")), text(MediaType.Text.Csv).mediaTypes)
        assertEquals(listOf(MediaType.Application.Yaml), text(MediaType.Application.Yaml).mediaTypes)
        assertEquals("a,b", text(MediaType.Text.Csv).read(message("a,b", "text/csv")))
        assertFailsWith<IllegalArgumentException> { text(MediaType("text/csv; charset=iso-8859-1")) }

        val broken = assertFailsWith<Rejected> { text.read(message("é", "text/plain; charset")) }.problems.single()
        assertEquals(Status.UnsupportedMediaType, broken.status)
    }
}
