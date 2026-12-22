package http

import http.Method.GET
import kotlin.test.Test
import kotlin.test.assertEquals

// The URL tests of web-platform-tests (WptData.kt, from scripts/wpt-url.py), against what this library reads (issue 41).
// The library does not implement the URL standard: it reads a request target, `Host`, and origins. Where it reads otherwise
// than a browser, the difference has to be one of [differences], with its reason; one that is none of them fails the test.

internal class WptUrl(
    val input: String,
    val base: String?,
    val failure: Boolean = false,
    val origin: String? = null,
    val host: String? = null,
    val pathname: String? = null,
    val search: String? = null,
    val decodedPath: List<String>? = null,
    val decodedQuery: List<Pair<String, String>>? = null,
)

internal class WptHost(val input: String, val output: String?)

internal class WptQuery(val input: String, val output: List<Pair<String, String>>)

/** A way in which this library reads an authority otherwise than WHATWG URL: [authority] as it was written, [ours] and [theirs] as origins or hosts. */
private class Difference(val name: String, val why: String, val matches: (authority: String, ours: String?, theirs: String?) -> Boolean)

private val DNS = ('a'..'z') + ('0'..'9') + listOf('.', '-', '_')

private fun lastLabel(host: String): String = host.trimEnd('.').substringAfterLast('.')

private val differences = listOf(
    Difference("userinfo", "`user@` is not in `Host` (RFC 9110, 7.2), and a sender must not write it in an http URI (RFC 9110, 4.2.4)") { authority, ours, _ ->
        '@' in authority && ours == null
    },
    Difference("not ASCII", "a name of another alphabet is read in the form of DNS only, `xn--…` (Message.kt); WHATWG applies IDNA") { authority, ours, _ ->
        authority.any { it.code > 0x7F } && ours == null
    },
    Difference("escaped host", "RFC 3986, 3.2.2, allows an escape in a name, which no client sends in `Host`; WHATWG decodes it, then applies IDNA") { authority, ours, _ ->
        '%' in authority && ours == null
    },
    Difference("not DNS", "a name is in the letters of DNS (Message.kt), where RFC 3986, 3.2.2, and WHATWG allow `!$&'()*+,;=` and more; a `,` is two `Host` joined") { authority, ours, _ ->
        ours == null && authority.lowercase().substringBeforeLast(':').any { it !in DNS && it != '[' && it != ']' && it != ':' }
    },
    Difference("numeric name", "a host that is not an IPv4address is a name (RFC 3986, 3.2.2, first match); WHATWG reads a last label that is a number as IPv4") { _, ours, _ ->
        val host = ours?.let { originOrNull(it)?.host ?: it }
        host != null && ':' !in host && lastLabel(host).let { it.firstOrNull()?.isDigit() == true || it.startsWith("0x") }
    },
    Difference("IPv6 as written", "an IPv6 address is kept as it was written; WHATWG writes it in the form of RFC 5952, 4") { _, ours, theirs ->
        ours != null && theirs != null && '[' in ours && '[' in theirs
    },
    Difference("port 0", "a port is 1 to 65535 (Port.valid): no request is sent to port 0") { _, ours, theirs ->
        ours == null && theirs != null && theirs.endsWith(":0")
    },
    // Defects, to fix in issue 41, step 3.
    Difference("defect: long port", "a port of more than five digits is refused, where RFC 3986, 3.2.3, allows leading zeros") { authority, ours, _ ->
        ours == null && authority.substringAfterLast(':').let { it.length > 5 && it.all(Char::isDigit) }
    },
    Difference("defect: IPv6 grammar", "what is in brackets is not checked against IPv6address of RFC 3986, 3.2.2") { _, ours, theirs ->
        ours != null && '[' in ours && theirs == null
    },
)

private val ABSOLUTE = Regex("^([Hh][Tt][Tt][Pp][Ss]?)://([^/?#]*)")

private fun Request.pairs(): List<Pair<String, String>> = buildList { query.forEach { name, value -> add(name to value) } }

class WptTest {
    private val seen = mutableSetOf<String>()

    /** The cases where [ours] is not [theirs] and that no difference explains. */
    private fun unexplained(authority: String, ours: String?, theirs: String?): String? {
        if (ours == theirs) return null
        val difference = differences.firstOrNull { it.matches(authority, ours, theirs) } ?: return "$authority: ours $ours, WHATWG $theirs"
        seen += difference.name
        return null
    }

    @Test
    fun `an origin that WHATWG serialises reads back as itself`() {
        val wrong = wptUrls.filter { !it.failure && it.origin != "null" }.mapNotNull { case ->
            val origin = case.origin!!
            unexplained(origin.substringAfter("://"), originOrNull(origin)?.toString(), origin)
        }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun `the host of a URL reads as WHATWG reads it but for the differences`() {
        val wrong = wptUrls.mapNotNull { case ->
            // What WHATWG takes out or turns around before it reads the host is no part of an authority.
            if (case.input.any { it <= ' ' || it == '\u007F' || it == '\\' }) return@mapNotNull null
            val match = ABSOLUTE.find(case.input) ?: return@mapNotNull null
            // `http:////x`: WHATWG skips the slashes of a special scheme, so the authority is not what follows `//`.
            if (case.input.substring(match.range.last + 1).startsWith('/') && match.groupValues[2].isEmpty()) return@mapNotNull null
            val authority = match.groupValues[2]
            val ours = originOrNull(Scheme.of(match.groupValues[1])!!, authority)?.toString()
            unexplained(authority, ours, if (case.failure) null else case.origin)
        }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun `a host of IDNA reads as WHATWG writes it but for the differences`() {
        val wrong = wptHosts.mapNotNull { case -> unexplained(case.input, originOrNull(Scheme.Http, case.input)?.host, case.output) }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun `every difference is seen`() {
        `an origin that WHATWG serialises reads back as itself`()
        `the host of a URL reads as WHATWG reads it but for the differences`()
        `a host of IDNA reads as WHATWG writes it but for the differences`()
        assertEquals(differences.map { it.name }.toSet(), seen, "A difference that no case shows any more is out of date.")
    }

    @Test
    fun `a target that WHATWG writes reads as its path and its query decoded`() {
        val wrong = wptUrls.filter { !it.failure }.mapNotNull { case ->
            val target = case.pathname + case.search
            val ours = requestOrNull(GET, target)?.let { it.path to it.pairs() }
            val expected = case.decodedPath?.let { it to case.decodedQuery!! }
            if (ours == expected) null else "$target: ours $ours, expected $expected"
        }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun `a query reads as the urlencoded parser of WHATWG reads it but an escape that is not one`() {
        // WHATWG keeps `%` that is not an escape as it is, and writes U+FFFD for bytes that are not UTF-8. A request target is
        // read in one spelling only (issue 12), so such a query makes the target unreadable.
        val notAnEscape = Regex("%(?![0-9A-Fa-f]{2})")
        val wrong = wptQueries.mapNotNull { case ->
            val ours = requestOrNull(GET, "/?" + case.input)?.pairs()
            val unreadable = notAnEscape.containsMatchIn(case.input) || case.output.any { (name, value) -> '\uFFFD' in name + value }
            when {
                unreadable && ours == null -> null
                ours == case.output -> null
                else -> "${case.input}: ours $ours, WHATWG ${case.output}"
            }
        }
        assertEquals(emptyList(), wrong)
    }
}
