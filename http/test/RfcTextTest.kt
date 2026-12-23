package http

import http.Method.GET
import kotlin.test.Test
import kotlin.test.assertEquals

// What RFC 3986 and RFC 9112 say of a request target and an authority, one row for each rule, with its section (issue 41).
// The cases where this library reads otherwise than a browser are in WptTest.

class RfcTextTest {
    private fun read(target: String): Pair<List<String>, List<Pair<String, String>>>? =
        requestOrNull(GET, target)?.let { request -> request.path to buildList { request.query.forEach { name, value -> add(name to value) } } }

    @Test
    fun `the four forms of a request target`() {
        // RFC 9112, 3.2.1: origin-form.
        assertEquals(listOf("a", "b") to listOf("q" to ""), read("/a/b?q"))
        assertEquals(emptyList<String>() to emptyList(), read("/"))
        // RFC 9112, 3.2.2: absolute-form, whose authority is the origin of the request (3.3).
        assertEquals(Origin("http://h.example"), requestOrNull(GET, "http://h.example/x")?.origin)
        assertEquals(Origin("https://h.example:8443"), requestOrNull(GET, "https://h.example:8443/x?y")?.origin)
        assertEquals(emptyList(), requestOrNull(GET, "http://h.example")?.path)
        assertEquals(Origin("http://h.example"), requestOrNull(GET, "HTTP://H.EXAMPLE/x")?.origin) // RFC 3986, 3.1 and 6.2.2.1
        // RFC 9112, 3.2.3 and 3.2.4: authority-form is for CONNECT and asterisk-form for OPTIONS of the server; neither is a resource.
        assertEquals(null, requestOrNull(GET, "h.example:443"))
        assertEquals(null, requestOrNull(GET, "*"))
    }

    @Test
    fun `an escape is read as one byte`() {
        // RFC 3986, 2.1: the digits of an escape are of either case.
        assertEquals(listOf("~"), read("/%7e")?.first)
        assertEquals(listOf("~"), read("/%7E")?.first)
        assertEquals(listOf("é"), read("/%c3%a9")?.first)
        // RFC 3986, 2.2: an escaped delimiter is data, not a delimiter.
        assertEquals(listOf("a/b"), read("/a%2Fb")?.first)
        assertEquals(listOf("a&b" to "c=d"), read("/?a%26b=c%3Dd")?.second)
        assertEquals(listOf("a?b"), read("/a%3Fb")?.first)
        // RFC 3986, 2.2: `+` is a sub-delim, data in a path; only the query of a form reads it as a space (WHATWG URL, 5.1).
        assertEquals(listOf("a+b") to listOf("c d" to "e f"), read("/a+b?c+d=e+f"))
        // RFC 3986, 2.4: a text is decoded once.
        assertEquals(listOf("%41"), read("/%2541")?.first)
        // RFC 3986, 6.2.2.2: an escaped unreserved character is the character.
        assertEquals(read("/A-._~"), read("/%41%2D%2E%5F%7E"))
        // RFC 3986, 2.1: `%` that is not followed by two digits of sixteen is no escape, and is not read (issue 12).
        assertEquals(null, read("/%"))
        assertEquals(null, read("/%4"))
        assertEquals(null, read("/%4g"))
        // Found by PIT: the characters after `9`, `f` and `F`. `%c2%:0` would be U+00A0, and `%G0` a NUL.
        assertEquals(null, read("/%c2%:0"))
        assertEquals(null, read("/a%G0"))
        assertEquals(null, read("/a%g0"))
        // A target is ASCII (RFC 9112, 3.2). What is not, an engine that let it through, stands for its own UTF-8.
        assertEquals(listOf("é\u0080", "😀"), read("/é\u0080/😀")?.first)
        assertEquals(listOf("Aé\u0080", "A😀b"), read("/%41é\u0080/%41😀b")?.first)
        // A lone surrogate is U+FFFD, as it is written (LawsTest), on every platform.
        assertEquals(listOf("a\uFFFD", "\uFFFDb"), read("/a\uD800/\uDC00b")?.first)
        assertEquals(listOf("A\uFFFD", "A\uFFFDb", "A\uFFFD"), read("/%41\uD800/%41\uDC00b/%41\uDBFF")?.first)
    }

    @Test
    fun `a target is written with the escapes of RFC 3986`() {
        // RFC 3986, 2.3: unreserved characters are not escaped. 2.1: escapes in capitals.
        assertEquals("/-._~AZaz09", Request(GET, listOf("-._~AZaz09")).target())
        assertEquals("/%C3%A9", Request(GET, listOf("é")).target())
        // RFC 3986, 2.2: a delimiter in data is escaped.
        assertEquals("/%2F%3F%23%5B%5D%40", Request(GET, listOf("/?#[]@")).target())
        assertEquals("/?a%26b=c%3Dd%2B", Request(GET, emptyList(), ["a&b" to "c=d+"]).target())
    }

    @Test
    fun `segments are what is between slashes`() {
        // RFC 3986, 3.3: a segment may be empty.
        assertEquals(listOf("a", "", "b"), read("/a//b")?.first)
        assertEquals(listOf("a", ""), read("/a/")?.first)
        // RFC 3986, 5.2.4 removes dot segments when a reference is resolved; a target is no reference, and an engine that
        // reads it as a URL never gives one (docs/engines.md, 8.1).
        assertEquals(listOf("a", "..", "b"), read("/a/../b")?.first)
        // RFC 3986, 3.4: the query begins at the first `?` and may hold `?` and `/`.
        assertEquals(listOf("a") to listOf("b" to "c?d/e"), read("/a?b=c?d/e"))
    }

    @Test
    fun `an authority is a host and a port`() {
        val http = Scheme.Http
        // RFC 3986, 3.2.2: an IPv4address, an IP-literal in brackets, a name.
        assertEquals(Origin(http, "127.0.0.1", Port(80)), originOrNull(http, "127.0.0.1"))
        assertEquals(Origin(http, "::1", Port(8080)), originOrNull(http, "[::1]:8080"))
        assertEquals("[::1]:8080", originOrNull(http, "[::1]:8080")?.authority)
        assertEquals(null, originOrNull(http, "::1"))
        // RFC 3986, 3.2.2 and 6.2.2.1: a name is of any case, and its normal form is in small letters.
        assertEquals(originOrNull(http, "example.com"), originOrNull(http, "EXAMPLE.com"))
        // RFC 3986, 3.2.3 and 6.2.3: an empty port, and the port of the scheme, are the port of the scheme.
        assertEquals(Origin("http://h.example"), originOrNull(http, "h.example:"))
        assertEquals(Origin("http://h.example"), originOrNull(http, "h.example:80"))
        assertEquals(Origin("http://h.example"), originOrNull(http, "h.example:080"))
        assertEquals("h.example", originOrNull(http, "h.example:80")?.authority)
        assertEquals(null, originOrNull(http, "h.example:8o"))
        assertEquals(null, originOrNull(http, "h.example:65536"))
        // RFC 9110, 7.2: `Host` has no userinfo.
        assertEquals(null, originOrNull(http, "user@h.example"))
        // RFC 3986, 3.2: an authority is the whole of it, nothing around it.
        assertEquals(null, originOrNull(http, ""))
        assertEquals(null, originOrNull(http, " h.example"))
    }
}
