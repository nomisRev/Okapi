package http

import http.Method.GET
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Laws of the text of URLs that hold for every input (issue 42), on generated input (Gen.kt).

private val segments: Gen<List<String>> = Gen.list(Gen.string(piece))
private val pairs: Gen<List<Pair<String, String>>> = Gen.list(Gen.pair(Gen.string(piece), Gen.string(piece)))
private val requests: Gen<Pair<List<String>, List<Pair<String, String>>>> = Gen.pair(segments, pairs)

private val HEX = "0123456789abcdef"
private val hexDigit: Gen<String> = Gen.element(HEX.map(Char::toString))
private val nameChar: Gen<String> = Gen.oneOf(
    Gen.element((('a'..'z') + ('0'..'9') + "-._~!$&'()*+,;=".toList()).map(Char::toString)),
    Gen({ random -> "%" + hexDigit.next(random) + hexDigit.next(random) }),
)
private val name: Gen<String> = Gen({ random -> buildString { repeat(random.nextInt(1, 12)) { append(nameChar.next(random)) } } })
private val ipv4: Gen<String> = Gen({ random -> List(4) { random.nextInt(256) }.joinToString(".") })
private val ipv6: Gen<String> = Gen({ random ->
    val groups = List(8) { random.nextInt(0x10000).toString(16) }
    if (random.nextBoolean()) groups.joinToString(":")
    else {
        // RFC 4291, 2.2: `::` stands for one run of groups, which are taken out.
        val from = random.nextInt(8)
        val to = random.nextInt(from, 9)
        groups.subList(0, from).joinToString(":") + "::" + groups.subList(to, 8).joinToString(":")
    }
})
private val origins: Gen<Origin> = Gen({ random ->
    val scheme = if (random.nextBoolean()) Scheme.Http else Scheme.Https
    val host = Gen.oneOf(name, ipv4, ipv6).next(random)
    Origin(scheme, host, Port(if (random.nextInt(4) == 0) scheme.defaultPort.number else random.nextInt(1, 65536)))
})

class LawsTest {
    @Test
    fun `a request reads back from the target that it writes`() = forAll(requests) { (path, query) ->
        val request = Request(GET, path, QueryParameters.of(*query.toTypedArray()))
        assertEquals(request, requestOrNull(GET, request.target()), request.target())
    }

    @Test
    fun `an escape is written only for what is not unreserved and reads back`() = forAll(Gen.string(piece)) { text ->
        val written = StringBuilder().escaped(text).toString()
        assertTrue(Regex("([A-Za-z0-9._~-]|%[0-9A-F]{2})*").matches(written), written)
        assertEquals(if (text.isEmpty()) emptyList() else listOf(text), requestOrNull(GET, "/$written")?.path, written)
    }

    @Test
    fun `an origin reads back from its text and from its authority`() = forAll(origins) { origin ->
        assertEquals(origin, originOrNull(origin.toString()), origin.toString())
        assertEquals(origin, originOrNull(origin.scheme, origin.authority), origin.authority)
        // RFC 3986, 6.2.2.1: the scheme and the host are of any case.
        assertEquals(origin, originOrNull(origin.toString().uppercase()), origin.toString().uppercase())
    }

    @Test
    fun `a lone surrogate is written as U+FFFD on every platform`() = forAll(Gen.pair(Gen.string(piece), Gen.string(piece))) { (before, after) ->
        // WHATWG URL reads a scalar value string, in which a lone surrogate is U+FFFD.
        for (lone in listOf("\uD800", "\uDBFF", "\uDC00", "\uDFFF")) {
            assertEquals(Request(GET, listOf("$before\uFFFD$after")).target(), Request(GET, listOf("$before$lone$after")).target())
        }
    }
}
