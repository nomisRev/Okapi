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
    fun `a field is kept as it is given`() {
        // What cannot be sent is refused by the runtime of an engine, and not here.
        val field = "X-\nName" to "a\r\nb\u0000 "
        val expected = listOf(field)
        for (headers in listOf(Headers.of(field), Headers.Builder().add(field.first, field.second).build(), Headers.Empty + field)) {
            val seen = ArrayList<Pair<String, String>>()
            headers.forEach { name, value -> seen += name to value }
            assertEquals(expected, seen)
        }
    }
}
