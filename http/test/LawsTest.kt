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

/** Any text, often with what matters in a URL or a header, and now and then a lone surrogate. */
private val anything: Gen<String> = Gen.string(Gen.oneOf(piece, piece, unit, Gen.element(listOf("://", "http", "https", "[", "]:", ":80", "\"", ";", "q="))), max = 24)

/** A member of a list header: a token, then perhaps a quoted string that holds commas, quotes and backslashes. */
private val member: Gen<String> = Gen({ random ->
    val token = Gen.string(Gen.element((('a'..'z') + ('A'..'Z') + ('0'..'9') + "!#$%&'*+-.^_`|~/=;".toList()).map(Char::toString)), max = 8)
    buildString {
        append(Gen.element(UNRESERVED).next(random)).append(token.next(random))
        if (random.nextBoolean()) {
            append('"')
            repeat(random.nextInt(6)) { append(Gen.element(listOf(",", " ", "a", "\\\"", "\\\\", ";", "é")).next(random)) }
            append('"')
        }
    }
})

private val captured: Gen<List<String>> = Gen.list(Gen.string(piece).map { it.ifEmpty { "x" } }, max = 4)

/** [text] in a spelling that RFC 3986, 6.2.2, calls the same: an unreserved character may be escaped, and an escape in either case. */
private fun respelled(text: String, random: kotlin.random.Random): String = buildString {
    var index = 0
    while (index < text.length) {
        val char = text[index]
        when {
            char == '%' -> {
                append('%').append(text.substring(index + 1, index + 3).let { if (random.nextBoolean()) it.lowercase() else it })
                index += 3
                continue
            }
            (char.isLetterOrDigit() && char.code < 0x80 || char in "-._~") && random.nextInt(3) == 0 -> append('%').append(char.code.toString(16).padStart(2, '0').let { if (random.nextBoolean()) it.uppercase() else it })
            else -> append(char)
        }
        index++
    }
}

// Laws 1, 3 and 4 are functions, for the tests below and for Jazzer (`FuzzTarget`).

/** Law 1: a request reads back from the target that it writes. */
internal fun readsBack(path: List<String>, query: List<Pair<String, String>>) {
    val request = Request(GET, path, QueryParameters.of(*query.toTypedArray()))
    assertEquals(request, requestOrNull(GET, request.target()), request.target())
}

/** Law 3: an escape is written only for what is not unreserved, and reads back. */
internal fun escapesBack(text: String) {
    val written = StringBuilder().escaped(text).toString()
    assertTrue(onlyUnreservedAndEscapes(written), written)
    assertEquals(if (text.isEmpty()) emptyList() else listOf(text), requestOrNull(GET, "/$written")?.path, written)
}

/** `*( unreserved / "%" HEXDIG HEXDIG )` with capitals. Not a regex: Java's recurses for each character, and overflows the stack on a long text. */
private fun onlyUnreservedAndEscapes(text: String): Boolean {
    var index = 0
    while (index < text.length) {
        val char = text[index]
        index += when {
            char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~" -> 1
            char == '%' && index + 2 < text.length && text.substring(index + 1, index + 3).all { it in '0'..'9' || it in 'A'..'F' } -> 3
            else -> return false
        }
    }
    return true
}

private val offered = listOf(MediaType.parseOrNull("application/json")!!, MediaType.parseOrNull("text/plain")!!)

/** Law 4: no reader throws for any text. A credential that cannot be read is a 400, raised as [Rejected], and nothing else. */
internal fun neverThrows(text: String, more: List<String>) {
    for (method in listOf(GET, Method.OPTIONS)) requestOrNull(method, text)
    requestOrNull(GET, "/$text")
    originOrNull(text)
    for (scheme in Scheme.entries) originOrNull(scheme, text)?.authority
    MediaType.parseOrNull(text)
    members(text)
    preferred(listOf(text) + more, offered)
    val message = Incoming(emptyMap(), [], ["Authorization" to text], Content.Empty)
    for (security in listOf(Security.bearer(), Security.basic())) try {
        security.read(message)
    } catch (_: Rejected) {
    }
}

class LawsTest {
    @Test
    fun `a request reads back from the target that it writes`() = forAll(requests) { (path, query) -> readsBack(path, query) }

    @Test
    fun `an escape is written only for what is not unreserved and reads back`() = forAll(Gen.string(piece), law = ::escapesBack)

    @Test
    fun `an origin reads back from its text and from its authority`() = forAll(origins) { origin ->
        assertEquals(origin, originOrNull(origin.toString()), origin.toString())
        assertEquals(origin, originOrNull(origin.scheme, origin.authority), origin.authority)
        // RFC 3986, 6.2.2.1: the scheme and the host are of any case.
        assertEquals(origin, originOrNull(origin.toString().uppercase()), origin.toString().uppercase())
    }

    @Test
    fun `no reader throws for any text`() = forAll(Gen.pair(anything, Gen.list(anything, max = 3))) { (text, more) -> neverThrows(text, more) }

    @Test
    fun `two spellings that RFC 3986 calls the same read as the same path and query`() = forAll(Gen.pair(segments, pairs)) { (path, query) ->
        val target = Request(GET, path, QueryParameters.of(*query.toTypedArray())).target()
        val random = kotlin.random.Random(target.hashCode())
        // RFC 3986, 6.2.2.1 and 6.2.2.2: `%7e` is `%7E`, and `~`.
        val other = respelled(target, random)
        assertEquals(requestOrNull(GET, target), requestOrNull(GET, other), "$target and $other")
    }

    @Test
    fun `two spellings that RFC 3986 calls the same are the same origin`() = forAll(origins) { origin ->
        val default = origin.port == origin.scheme.defaultPort
        val spellings = buildList {
            // RFC 3986, 6.2.2.1: the case of the scheme and the host.
            add(origin.scheme.text.uppercase() + "://" + origin.authority.uppercase())
            // RFC 3986, 6.2.3: the port of the scheme said or not, and an empty port.
            if (default) add("${origin.scheme.text}://${origin.authority}:${origin.port.number}".takeIf { ':' !in origin.host } ?: "${origin.scheme.text}://[${origin.host}]:${origin.port.number}")
            if (default) add("${origin.scheme.text}://${origin.authority}:")
        }
        for (spelling in spellings) assertEquals(origin, originOrNull(spelling), spelling)
    }

    @Test
    fun `a path matches what it renders after the wire`() = forAll(Gen.pair(Gen.list(Gen.string(piece).map { it.replace("/", "") }.map { it.ifEmpty { "w" } }, max = 3), captured)) { (words, values) ->
        val segments: List<Any> = words + values.indices.map { Capture("c$it", Scalar.string) }
        val path = Path0(segments)
        val captures = values.indices.associate { "c$it" to values[it] }
        val sent = Request(GET, path.render(captures)).target()
        val arrived = requestOrNull(GET, sent)!!.path
        assertEquals(captures, path.match(arrived)?.let { match -> captures.keys.associateWith { match[it] } }, sent)
        assertTrue(path.matches(arrived), sent)
        if (values.isEmpty()) assertEquals(sent, path.template)
    }

    @Test
    fun `a list header splits into the members that it joins`() = forAll(Gen.list(member, max = 5)) { list ->
        assertEquals(list, members(list.joinToString(", ")), list.joinToString(", "))
        assertEquals(list, members(list.joinToString(",")), list.joinToString(","))
    }

    @Test
    fun `a lone surrogate is written as U+FFFD on every platform`() = forAll(Gen.pair(Gen.string(piece), Gen.string(piece))) { (before, after) ->
        // WHATWG URL reads a scalar value string, in which a lone surrogate is U+FFFD.
        for (lone in listOf("\uD800", "\uDBFF", "\uDC00", "\uDFFF")) {
            assertEquals(Request(GET, listOf("$before\uFFFD$after")).target(), Request(GET, listOf("$before$lone$after")).target())
        }
    }
}
