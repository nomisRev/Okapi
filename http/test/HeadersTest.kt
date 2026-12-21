package http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HeadersTest {
    private val headers: Headers = ["Content-Type" to "text/plain", "X-Tag" to "a", "x-tag" to "b"]

    @Test
    fun `a header name compares without case`() {
        assertEquals("text/plain", headers["content-type"])
        assertEquals(listOf("a", "b"), headers.all("X-TAG"))
        assertTrue("CONTENT-TYPE" in headers)
        assertTrue(Headers.sameName("ETag", "etag"))
    }

    @Test
    fun `a header keeps the name as it was written`() {
        assertEquals(listOf("Content-Type", "X-Tag", "x-tag"), List(headers.size) { headers.name(it) })
        assertEquals("[Content-Type: text/plain, X-Tag: a, x-tag: b]", headers.toString())
    }

    @Test
    fun `get is the first value and all is every value in order`() {
        assertEquals("a", headers["X-Tag"])
        assertNull(headers["Accept"])
        assertEquals(emptyList(), headers.all("Accept"))
    }

    @Test
    fun `a query name compares with case`() {
        val query: QueryParameters = ["page" to "2", "Page" to "3"]
        assertEquals("2", query["page"])
        assertEquals(listOf("3"), query.all("Page"))
        assertFalse("PAGE" in query)
        assertEquals("[page=2, Page=3]", query.toString())
    }

    @Test
    fun `equality is the same fields in the same order with names in the same case`() {
        assertEquals<Headers>(["A" to "1", "B" to "2"], ["A" to "1", "B" to "2"])
        assertNotEquals<Headers>(["A" to "1", "B" to "2"], ["B" to "2", "A" to "1"])
        assertNotEquals<Headers>(["A" to "1"], ["a" to "1"])
        assertEquals(Headers.Empty, [])
    }

    @Test
    fun `plus adds at the end and without takes every field of a name`() {
        assertEquals<Headers>(["A" to "1", "B" to "2"], Headers.of("A" to "1") + ("B" to "2"))
        assertEquals<Headers>(["A" to "1", "B" to "2", "C" to "3"], Headers.of("A" to "1") + ["B" to "2", "C" to "3"])
        assertEquals<Headers>(["Content-Type" to "text/plain"], headers.without("x-TAG"))
        assertEquals(headers, headers.without("Accept"))
    }

    @Test
    fun `forEach goes over every field in order`() {
        val seen = ArrayList<String>()
        headers.forEach { name, value -> seen += "$name=$value" }
        assertEquals(listOf("Content-Type=text/plain", "X-Tag=a", "x-tag=b"), seen)
    }

    @Test
    fun `a builder builds once and is done`() {
        val builder = Headers.Builder().add("A", "1").addAll(["B" to "2"])
        val built = builder.build()
        assertEquals<Headers>(["A" to "1", "B" to "2"], built)
        assertFailsWith<IllegalStateException> { builder.add("C", "3") }
        assertEquals(2, built.size)
        assertEquals(QueryParameters.Empty, QueryParameters.Builder().build())
    }

    @Test
    fun `a CR an LF and a NUL are taken out of a value`() {
        assertEquals("ab", stripped("a\r\nb"))
        assertEquals("abc", stripped("\ra\nb\u0000c\r\n"))
        assertEquals("", stripped("\r\n\r\n"))
        assertEquals("", stripped(""))
    }

    @Test
    fun `a value without them is the same string`() {
        val clean = "application/json; charset=utf-8"
        assertSame(clean, stripped(clean))
    }

    @Test
    fun `every other character stays`() {
        // A tab is whitespace in a field, and the rest are line ends only to some regex engines: none of them ends a field.
        val kept = "a\tb é 😀 \u000B \u000C \u0085 \u2028 \u2029"
        assertSame(kept, stripped(kept))
        assertEquals(kept, stripped("\r" + kept + "\n"))
    }

    @Test
    fun `a field that would end its line stays one field`() {
        val next = "x\r\nSet-Cookie: session=attacker"
        val headers: Headers = ["Location" to "/login?next=$next"]
        assertEquals(1, headers.size)
        assertEquals("/login?next=xSet-Cookie: session=attacker", headers["Location"])
        assertFalse("Set-Cookie" in headers)
    }

    @Test
    fun `every way in strips names and values`() {
        val expected: Headers = ["X-Name" to "value"]
        assertEquals(expected, ["X-\r\nName" to "val\nue"])
        assertEquals(expected, Headers.Builder().add("X-Na\u0000me", "value\r\n").build())
        assertEquals(expected, Headers.Empty + ("X-Name\r" to "\nvalue"))
        assertEquals(expected, Headers.Builder().addAll(["X-\nName" to "value"]).build())
    }

    @Test
    fun `the query is not stripped`() {
        // The target escapes it, so a CR in a value is sent as `%0D`.
        val query: QueryParameters = ["q" to "a\r\nb"]
        assertEquals("a\r\nb", query["q"])
    }

    @Test
    fun `a long value is stripped as a short one is`() {
        // From 32 characters the scan is another one: `indexOf`, the intrinsic of the JVM, and not a loop.
        val long = "Bearer " + "x".repeat(40)
        assertSame(long, stripped(long))
        assertEquals(long, stripped("\r\n$long"))
        assertEquals(long, stripped("Bearer " + "x".repeat(20) + "\u0000" + "x".repeat(20) + "\n"))
        val kept = "é 😀 \u000B \u0085 \u2028 " + "x".repeat(32)
        assertSame(kept, stripped(kept))
        for (cut in listOf(0, 31, 32, 33, kept.length)) assertEquals(kept, stripped(kept.substring(0, cut) + "\r" + kept.substring(cut)), "at $cut")
    }

    @Test
    fun `a value is trimmed of spaces and tabs at its ends`() {
        // RFC 9110, 5.5: they are not part of the value. Inside it they stay.
        assertEquals("a", fieldValue("  a\t"))
        assertEquals("a \t b", fieldValue("\t a \t b \t"))
        assertEquals("", fieldValue(" \t "))
        assertEquals("a", fieldValue(" \r\na\u0000 "))
        val long = "Bearer " + "x".repeat(40)
        assertEquals(long, fieldValue(" $long\t"))
        assertSame(long, fieldValue(long))
    }

    @Test
    fun `every way in trims a value and not a name`() {
        val expected: Headers = ["X-Name" to "value"]
        assertEquals(expected, ["X-Name" to " value "])
        assertEquals(expected, Headers.Builder().add("X-Name", "\tvalue").build())
        assertEquals(expected, Headers.Empty + ("X-Name" to "value "))
        assertEquals(" X ", Headers.Builder().add(" X ", "v").build().name(0))
    }

    @Test
    fun `a value holds the characters of Latin-1`() {
        val latin1 = "é ÿ \u0080 \u00A0 a\tb"
        assertSame(latin1, fieldValue(latin1))
        assertEquals("é", Headers.of("X" to "é")["X"])
    }

    @Test
    fun `a value with a character above U+00FF is refused`() {
        // It has no byte of its own on the wire: Netty sent `?` for it, and `fetch` refuses it with a `TypeError`.
        for (value in listOf("日本", "😀", "\u0100", "a\u2028b", "x".repeat(40) + "€", "\r€")) {
            assertFailsWith<IllegalArgumentException>(value) { fieldValue(value) }
        }
        assertFailsWith<IllegalArgumentException> { Headers.of("X" to "日本") }
        assertFailsWith<IllegalArgumentException> { Headers.Builder().add("X", "😀") }
        assertFailsWith<IllegalArgumentException> { Headers.Empty + ("X" to "€") }
        // The value is not in the message: it may be a credential.
        assertEquals("A header value is sent as Latin-1, which has no U+65E5.", assertFailsWith<IllegalArgumentException> { fieldValue("secret日") }.message)
    }

    @Test
    fun `an unsafe field is added as it is`() {
        // Only for what a decoder read: it cannot hold a CR, an LF or a NUL, so nothing is scanned.
        assertEquals("a\r\nb", Headers.Builder().addUnsafe("X", "a\r\nb").build()["X"])
    }
}
