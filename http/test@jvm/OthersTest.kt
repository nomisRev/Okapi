package http

import http.Method.GET
import io.netty.handler.codec.http.QueryStringDecoder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Layer 3 of issue 41: other readers of URLs on the JVM read the same generated text, and where they read it otherwise than
// `requestOrNull` or `originOrNull`, the difference is one of [readerDifferences], with its reason. One that is none of them fails the test,
// and so does a difference that no case shows any more. WHATWG URL itself is the oracle of WptTest.

/** A way in which another reader reads a target otherwise: [reader] is OkHttp or Netty, [target] the text, [ours] and [theirs] what each read. */
private class ReaderDifference(val name: String, val reader: String, val why: String, val matches: (target: String, ours: ReadTarget?, theirs: ReadTarget?) -> Boolean)

/** A target as a reader reads it: the segments of the path, and the pairs of the query. */
private data class ReadTarget(val path: List<String>, val query: List<Pair<String, String>>)

private val HEX_DIGITS = ('0'..'9') + ('a'..'f') + ('A'..'F')

private fun query(target: String): String = target.substringAfter('?', "")

/** Whether an escape is not `%` and two hex digits (RFC 3986, 2.1). */
private fun badEscape(target: String): Boolean =
    target.withIndex().any { [at, char] -> char == '%' && (at + 2 >= target.length || target[at + 1] !in HEX_DIGITS || target[at + 2] !in HEX_DIGITS) }

/** Whether the bytes of the escapes of one part of [target] are not UTF-8. */
private fun escapesNotUtf8(target: String): Boolean = target.split('/', '?', '&', '=').any { part ->
    val bytes = java.io.ByteArrayOutputStream()
    var at = 0
    while (at < part.length) {
        if (part[at] == '%' && at + 2 < part.length && part[at + 1] in HEX_DIGITS && part[at + 2] in HEX_DIGITS) {
            bytes.write(part.substring(at + 1, at + 3).toInt(16))
            at += 3
        } else {
            bytes.write(part[at].toString().encodeToByteArray())
            at++
        }
    }
    runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes.toByteArray())) }.isFailure
}

private val readerDifferences = listOf(
    ReaderDifference("fragment or backslash", "both", "refused (RFC 9112, 3.2): OkHttp and Netty cut at `#`, OkHttp makes `\\` a `/` (requestOrNull)") { target, ours, _ ->
        ours == null && ('#' in target || '\\' in target)
    },
    ReaderDifference("bad escape", "OkHttp", "refused: an escape is `%` and two hex digits (RFC 3986, 2.1); OkHttp keeps it as text, as WHATWG does") { target, ours, _ ->
        ours == null && badEscape(target)
    },
    ReaderDifference("escapes not UTF-8", "OkHttp", "refused (RFC 3986, 2.5, and RFC 3987, 3.2); OkHttp reads U+FFFD, as WHATWG does") { target, ours, _ ->
        ours == null && escapesNotUtf8(target)
    },
    ReaderDifference("dot segments", "OkHttp", "a segment `.` or `..` is one like any other (requestOrNull, docs/engines.md 8.1); OkHttp removes them, as WHATWG does") { _, ours, _ ->
        ours != null && ours.path.any { it == "." || it == ".." }
    },
    ReaderDifference("empty pair", "OkHttp", "a query `?` or `&&` has no pair, as in URLSearchParams; OkHttp keeps one with no value") { _, ours, theirs ->
        ours != null && theirs != null && ours.path == theirs.path && ours.query == theirs.query.filter { it != "" to "\u0000" }
    },
    ReaderDifference("escaped slash", "Netty", "a segment is unescaped after the path is cut (requestOrNull); Netty's path() unescapes the whole path, so `%2F` is a `/`") { _, ours, _ ->
        ours != null && ours.path.any { '/' in it }
    },
    ReaderDifference("semicolon", "Netty", "`;` is text in a query, as in URLSearchParams; Netty also cuts at it, as HTML 4 had it") { target, ours, _ ->
        ours != null && ';' in query(target)
    },
    ReaderDifference("no name", "Netty", "`=v` is the name \"\" and the value v, as in URLSearchParams; Netty takes v as the name") { target, ours, _ ->
        ours != null && query(target).split('&').any { it.startsWith('=') }
    },
)

private val printable: Gen<String> = Gen.element(
    (0x21..0x7E).map { it.toChar().toString() } +
        listOf("%2F", "%2f", "%41", "%C3%A9", "%zz", "%2", "%FF", "%C3", "%2e", "%2E%2E", "./", "../", "+", "%2B", "%20", "&", "=", ";", "?", "#", "\\", "/"),
)

/** A target that a client could send: printable ASCII, escapes good and bad, dot segments, and what cuts a path or a query. */
private val targets: Gen<String> = Gen.string(printable, max = 16).map { "/$it" }

private fun ours(target: String): ReadTarget? =
    requestOrNull(GET, target)?.let { request -> ReadTarget(request.path, (0 until request.query.size).map { request.query.name(it) to request.query.value(it) }) }

private fun okHttp(target: String): ReadTarget? = "http://x.example$target".toHttpUrlOrNull()?.let { url ->
    ReadTarget(url.pathSegments.let { if (it == listOf("")) [] else it }, (0 until url.querySize).map { url.queryParameterName(it).let { name -> name to (url.queryParameterValue(it) ?: if (name.isEmpty()) "\u0000" else "") } })
}

private fun netty(target: String): ReadTarget? = runCatching {
    val decoder = QueryStringDecoder(target)
    ReadTarget(decoder.path().split('/').drop(1).let { if (it == listOf("")) [] else it }, decoder.parameters().flatMap { [name, values] -> values.map { name to it } })
}.getOrNull()

class OthersTest {
    @Test
    fun `OkHttp and Netty read a target as requestOrNull reads it but for the differences`() {
        val seed = Random.nextLong()
        val random = Random(seed)
        val seen = mutableSetOf<String>()
        val wrong = mutableListOf<String>()
        repeat(20_000) {
            val target = targets.next(random)
            val ours = ours(target)
            for ([reader, theirs] in listOf("OkHttp" to okHttp(target), "Netty" to netty(target))) {
                // Netty's decoder reads what it is given: a target that this library refuses is not compared with it.
                if (reader == "Netty" && ours == null) continue
                // `?a` is the pair a and "", as in URLSearchParams: OkHttp's value null is "" but for an empty pair.
                // A reader that reads the pairs of a query in another order than they came is compared by its pairs.
                val same = if (reader == "Netty") ours?.path == theirs?.path && ours?.query?.sortedBy { it.first } == theirs?.query?.sortedBy { it.first } else ours == theirs
                if (same) continue
                val difference = readerDifferences.firstOrNull { (it.reader == reader || it.reader == "both") && it.matches(target, ours, theirs) }
                if (difference == null) wrong += "$reader ${show(target)}: ours ${show(ours)}, theirs ${show(theirs)}" else seen += difference.name
            }
        }
        assertEquals("", wrong.take(20).joinToString("\n"), "seed $seed")
        assertEquals(readerDifferences.map { it.name }.toSet(), seen, "seed $seed: a difference that no case shows any more is taken out")
    }

    @Test
    fun `OkHttp reads an origin as originOrNull reads it but for names that DNS refuses`() {
        val seed = Random.nextLong()
        val random = Random(seed)
        var dns = 0
        val wrong = mutableListOf<String>()
        repeat(20_000) {
            val [origin, spelling] = spellings.next(random)
            val url = "$spelling/".toHttpUrlOrNull()
            val theirs = url?.let { Origin(Scheme.of(it.scheme)!!, it.host, Port(it.port)) }
            when {
                theirs == origin -> {}
                // A host is a reg-name of RFC 3986, 3.2.2 (Simon: "Yes", issue 41); OkHttp also applies the rules of DNS (RFC 1034, 3.5).
                theirs == null && (origin.host.startsWith('.') || ".." in origin.host) -> dns++
                else -> wrong += "${show(spelling)}: ours $origin, OkHttp $theirs"
            }
        }
        assertEquals("", wrong.take(20).joinToString("\n"), "seed $seed")
        assertEquals(true, dns > 0, "seed $seed: no name that DNS refuses was made")
    }
}
