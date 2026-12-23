package http

import http.Method.GET
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

class EngineTest {
    @Test
    fun `a target is the path and the query with their escapes`() {
        assertEquals("/", Request(GET, emptyList()).target())
        assertEquals("/users/a%20b/%C3%A9/x%2Fy/100%25", Request(GET, listOf("users", "a b", "é", "x/y", "100%")).target())
        assertEquals(
            "/users?name=Ada%20L&name=b%26c%3Dd&empty=&a%2Bb=%2B",
            Request(GET, listOf("users"), ["name" to "Ada L", "name" to "b&c=d", "empty" to "", "a+b" to "+"]).target(),
        )
        // A segment that is empty is a segment: the path ends with `/`.
        assertEquals("/users/", Request(GET, listOf("users", "")).target())
    }

    @Test
    fun `a request reads back from the target that it writes`() {
        val requests = listOf(
            Request(GET, emptyList()),
            Request(GET, listOf("")),
            Request(GET, listOf("users", "a b", "é✓", "x/y", "100%", "", "a+b", "😀")),
            Request(GET, listOf("users"), ["name" to "Ada L", "name" to "b&c=d", "empty" to "", "a+b" to "+ ?#", "é" to "✓😀"]),
        )
        for (request in requests) assertEquals(request, requestOrNull(GET, request.target()))
    }

    @Test
    fun `a target that someone else wrote is read as a URL is`() {
        // An escape in either case, a character that could have been escaped, `+` for a space in a query and not in a path, a name without a value.
        assertEquals(
            Request(GET, listOf("a+b", "é", "x/y"), ["q" to "a b", "flag" to "", "é" to "="]),
            requestOrNull(GET, "/a+b/%c3%A9/x%2fy?q=a+b&flag&&é=%3D"),
        )
    }

    @Test
    fun `a target in the absolute form is read with its own host`() {
        // RFC 9112, 3.2.2: a server accepts it, and the host of the target is taken over `Host`.
        val sent = Origin("http://elsewhere.example:8080")
        assertEquals(Request(GET, listOf("users", "7"), ["q" to "a b"], origin = sent), requestOrNull(GET, "http://elsewhere.example:8080/users/7?q=a+b", origin = Origin("http://x")))
        assertEquals(Request(GET, [], origin = Origin("https://a.example")), requestOrNull(GET, "HTTPS://a.example", origin = Origin("https://x")))
        assertEquals(Request(GET, [], ["q" to "1"], origin = Origin("http://a.example")), requestOrNull(GET, "http://a.example?q=1"))
        // Its scheme too, whatever the connection was (RFC 9112, 3.3).
        assertEquals(Origin("https://a.example"), requestOrNull(GET, "https://a.example/x", origin = Origin("http://x"))?.origin)
        // Its scheme is `http` or `https`, its host is one, and its path is read as any other.
        for (target in listOf("ftp://a.example/x", "http:///x", "http://user@a.example/x")) {
            assertEquals(null, requestOrNull(GET, target, origin = Origin("http://x")), target)
        }
    }

    @Test
    fun `a target that cannot be read is no request`() {
        // No `/` at its beginning, an escape that is not one, and bytes that are not UTF-8.
        for (target in listOf("users", "", "*", "/%zz", "/a%2", "/%C3", "/a?b=%E9", "/a?%ZZ=1")) assertEquals(null, requestOrNull(GET, target), target)
        // RFC 9112, 3.2: no fragment and no `\`, which readers disagree on; escaped, both are text.
        for (target in listOf("/a#b", "/#", "/a?q=1#f", "/a\\b", "/a?q=\\", "http://a.example/a#b")) assertEquals(null, requestOrNull(GET, target), target)
        assertEquals(listOf("a#b\\c"), requestOrNull(GET, "/a%23b%5Cc")?.path)
    }

    @Test
    fun `a dot segment is a segment like any other`() {
        // Nothing is resolved, so the handler sees what was sent. `..%2Fsecret` is one segment too.
        assertEquals(listOf("files", "..", "secret"), requestOrNull(GET, "/files/../secret")?.path)
        assertEquals(listOf("files", "..", "."), requestOrNull(GET, "/files/%2e%2E/%2e")?.path)
        assertEquals(listOf("files", "../secret"), requestOrNull(GET, "/files/..%2Fsecret")?.path)
        assertEquals("/files/../secret", Request(GET, listOf("files", "..", "secret")).target())
        val file = Endpoint(GET, "files" / Path.string("name"), ok(json<String>()))
        assertEquals(listOf("files", ".."), file.encode("..").path)
    }

    @Test
    fun `the headers of the framing are the same ones in any case`() {
        for (name in listOf("Content-Length", "transfer-encoding", "CONNECTION", "Keep-Alive", "host")) assertTrue(framing(name), name)
        for (name in listOf("Content-Type", "Accept", "Hosts", "")) assertFalse(framing(name), name)
    }

    @Test
    fun `a handler that no engine runs has no connection`() = runTest {
        assertEquals(null, connection())
        val known = Connection("127.0.0.1", Port(4000))
        assertEquals(known, withContext(known) { connection() })
    }

    @Test
    fun `an origin is a scheme and a host and a port`() {
        assertEquals(Origin(Scheme.Https, "api.example.com", Port(443)), Origin("https://api.example.com"))
        assertEquals(Origin(Scheme.Http, "localhost", Port(8080)), Origin("http://localhost:8080"))
        // The port of the scheme is not written, and the host is the same host in any case.
        assertEquals("https://api.example.com", Origin("HTTPS://API.Example.com:443/").toString())
        assertEquals("http://api.example.com:443", Origin("http://api.example.com:443").toString())
        assertEquals("localhost:8080", Origin("http://localhost:8080").authority)
        // An address of IPv6 is in brackets where it is written, and not in the host.
        assertEquals(Origin(Scheme.Http, "::1", Port(8080)), Origin("http://[::1]:8080"))
        assertEquals("[::1]:8080", Origin(Scheme.Http, "::1", Port(8080)).authority)
        assertEquals("http://[2001:db8::1]", Origin("http://[2001:DB8::1]").toString())
        assertTrue(Origin("https://api.example.com").secure)
        assertFalse(Origin("http://api.example.com").secure)
    }

    @Test
    fun `a text that is not an origin is told what an origin is`() {
        val texts = listOf(
            "api.example.com", "ftp://example.com", "https://", "https://example.com/v1", "https://example.com?q=1", "https://user@example.com",
            "https://exa mple.com", "https://example.com:0", "https://example.com:65536", "https://example.com:http",
            "https://[::1", "https://[::1]8080", "https://::1", "https://[example.com]", "https://bücher.example", "https://a.example, b.example", "https://a%2", "https://a%zz.example", "https://a%g0.example", "https://a%0g.example", "https://a{b.example", "https://[::g]", "https://a\"b.example",
        )
        for (text in texts) {
            assertEquals(null, originOrNull(text), text)
            assertTrue("https://api.example.com" in assertFailsWith<IllegalArgumentException> { Origin(text) }.message!!, text)
        }
        assertFailsWith<IllegalArgumentException> { Origin(Scheme.Https, "Example.com") }
        assertFailsWith<IllegalArgumentException> { Port(0) }
        assertFailsWith<IllegalArgumentException> { Port(65536) }
        // A scheme that is not http or https is not a [Scheme], so `Origin(ws, …)` is not written. Its text is not one either.
        assertEquals(null, Scheme.of("ws"))
    }

    @Test
    fun `the origin of a request that arrived is the scheme of its connection and the host that it named`() {
        assertEquals(Origin("http://example.com"), originOrNull(Scheme.Http, "example.com"))
        assertEquals(Origin("https://example.com:8443"), originOrNull(Scheme.Https, "Example.COM:8443"))
        assertEquals(Origin(Scheme.Http, "::1", Port(80)), originOrNull(Scheme.Http, "[::1]"))
        // An empty port is the port of the scheme (RFC 3986, 3.2.3).
        assertEquals(Origin("https://example.com"), originOrNull(Scheme.Https, "example.com:"))
        assertEquals(Origin(Scheme.Http, "::1", Port(80)), originOrNull(Scheme.Http, "[::1]:"))
        for (authority in listOf("", ":80", ":", "a b", "user@example.com", "example.com/x", "a, b")) assertEquals(null, originOrNull(Scheme.Http, authority), authority)
        // A reg-name of RFC 3986, 3.2.2, with sub-delims, in small letters.
        assertEquals("a,b!\$&'()*+;=~.example", originOrNull(Scheme.Http, "a,b!\$&'()*+;=~.example")?.host)
        // Kept as WHATWG URL writes it (URL Standard, 3.5 and 3.6), so that two spellings are one origin: escapes decoded, IPv6 as
        // RFC 5952, 4, has it, leading zeros out of a port.
        val spellings = listOf(
            "%61.EXAMPLE" to "a.example", "a%2Db" to "a-b",
            "[0:0:0:0:0:0:0:1]" to "::1", "[0000:0:0:0:0:0:0:0001]" to "::1", "[::]" to "::", "[1::]" to "1::",
            "[2001:DB8:0:0:1:0:0:1]" to "2001:db8::1:0:0:1", "[1:0:2:3:4:5:6:7]" to "1:0:2:3:4:5:6:7",
            "[::FFFF:192.0.2.1]" to "::ffff:c000:201", "[1:2:3:4:5:6:1.2.3.4]" to "1:2:3:4:5:6:102:304",
            "%30.example" to "0.example", "[::255.255.255.255]" to "::ffff:ffff", "[::1.2.3.0]" to "::102:300", "[1:2:3:4:5:6:7::]" to "1:2:3:4:5:6:7:0",
        )
        for ((authority, host) in spellings) assertEquals(host, originOrNull(Scheme.Http, authority)?.host, authority)
        assertEquals(Origin("http://[::1]:80"), Origin("http://[0:0:0:0:0:0:0:1]:0080"))
        assertEquals(Origin("http://a.example:8080"), Origin("http://a.example:0000000008080"))
        // An escape of a byte that is not ASCII would need IDNA; `%25` is a `%`, and the grammar of IPv6 (RFC 4291, 2.2) holds.
        for (authority in listOf("caf%C3%A9.example", "a%25b", "a%2Fb", "[1:2:3:4:5:6:7:8:9]", "[1:2:3:4:5:6:7]", "[1::2::3]", "[:1::]", "[1:::2]",
            "[12345::]", "[::1.2.3]", "[::1.2.3.256]", "[::01.2.3.4]", "[1:2:3:4:5:6:7:1.2.3.4]", "[::1]:65536", "a:00000",
            "[::G]", "[::1.2.3.4.5]", "[::1.2.3.]", "[::1.2.3.1:]", "[::1.2.3.4:]", "[1:2::3:4:5:6:7:8]")) {
            assertEquals(null, originOrNull(Scheme.Http, authority), authority)
        }
        // The constructor takes the one spelling, so that equal origins are equal values.
        assertEquals("`0:0:0:0:0:0:0:1` is not the host of an origin as WHATWG URL writes it, which is `::1`.", assertFailsWith<IllegalArgumentException> { Origin(Scheme.Http, "0:0:0:0:0:0:0:1") }.message)
        for (host in listOf("café.example", "caf%C3%A9.example"))
            assertEquals("`$host` is not the host of an origin as WHATWG URL writes it: write a name that is not ASCII as its A-label (`xn--…`, RFC 5890, 2.3.2.1), as a browser sends it.",
                assertFailsWith<IllegalArgumentException> { Origin(Scheme.Http, host) }.message)
        assertEquals("`a b` is not the host of an origin as WHATWG URL writes it.", assertFailsWith<IllegalArgumentException> { Origin(Scheme.Http, "a b") }.message)
        assertFailsWith<IllegalArgumentException> { Origin(Scheme.Http, "A.example") }
        assertEquals(Origin("https://example.com"), requestOrNull(GET, "/users", origin = Origin("https://example.com"))?.origin)
        assertEquals(null, requestOrNull(GET, "/users")?.origin)
    }
}
