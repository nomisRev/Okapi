package http

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The cookies that a request has, by name (RFC 6265, 5.4). Of a name that comes twice, the first.
 * Only a space and a tab are taken off a name and a value (RFC 6265, 5.2): anything else is part of it, so no other character makes
 * a cookie pass for one named `__Host-`.
 */
fun cookies(header: String?): Map<String, String> {
    if (header == null) return emptyMap()
    val cookies = LinkedHashMap<String, String>()
    for (pair in header.split(';')) {
        val equals = pair.indexOf('=')
        if (equals < 0) continue
        val name = pair.substring(0, equals).trim(' ', '\t')
        if (name.isNotEmpty() && name !in cookies) cookies[name] = pair.substring(equals + 1).trim(' ', '\t')
    }
    return cookies
}

/** The cookies of this request. HTTP/2 may send them as a header each, and they are one list (RFC 9113, 8.2.3). */
fun Request.cookies(): Map<String, String> = cookies(headers.all("Cookie").joinToString("; ").ifEmpty { null })

/** Every pair of the `Cookie` headers, in their order, a name that comes twice as well. */
internal fun cookiePairs(headers: Headers): List<Pair<String, String>> {
    val pairs = ArrayList<Pair<String, String>>()
    for (line in headers.all("Cookie")) {
        for (pair in line.split(';')) {
            val equals = pair.indexOf('=')
            if (equals < 0) continue
            val name = pair.substring(0, equals).trim(' ', '\t')
            if (name.isNotEmpty()) pairs += name to pair.substring(equals + 1).trim(' ', '\t')
        }
    }
    return pairs
}

/** A name is a token and a value has no character that ends it (RFC 6265, 4.1.1). */
internal fun cookieName(name: String): Boolean = name.isNotEmpty() && name.all { it in '!'..'~' && it !in "()<>@,;:\\\"/[]?={}" }

// A value may stand in quotes, which are part of it (RFC 6265, 4.1.1): `a="b"`.
internal fun cookieValue(value: String): Boolean {
    val inner = if (value.length >= 2 && value.startsWith('"') && value.endsWith('"')) value.substring(1, value.length - 1) else value
    return inner.all { it in '!'..'~' && it !in "\",;\\" }
}

/**
 * A cookie of a request, by its name: `Cookie.string("theme")`, a part as `Query` and `Header` have them.
 * Of a name that comes twice the first is read: a browser sends the one of the longest path first (RFC 6265, 5.4).
 * A client writes all of them in one `Cookie` header.
 *
 * A server sets one with [SetCookie].
 */
object Cookie : Parameters<InRequest>(In.Cookie)

enum class SameSite { Strict, Lax, None }

/**
 * A cookie as a server sets it (RFC 6265, 4.1). The defaults are the careful ones: no script reads it, it goes over TLS only,
 * and a request of another site carries it only when the user navigates here (`SameSite=Lax`).
 * A [maxAge] of zero takes the cookie away, and without one it lasts as long as the browser is open.
 *
 * An endpoint sets cookies with the part [setCookies]. A [path] and a [sameSite] that are `null` are not said, and the browser
 * decides: that is what a cookie that was read from a response may have.
 */
data class SetCookie(
    val name: String,
    val value: String,
    val maxAge: Duration? = null,
    val path: String? = "/",
    val domain: String? = null,
    val secure: Boolean = true,
    val httpOnly: Boolean = true,
    val sameSite: SameSite? = SameSite.Lax,
) {
    init {
        require(cookieName(name)) { "The name of a cookie is a token (RFC 6265, 4.1.1), and this is `$name`." }
        // What ends a value, or a header, is in none. The rest of what a server may not write (4.1.1) is asked by [render]: a cookie
        // that was read from the response of another server has what that server wrote, a space or a comma, and a browser keeps
        // it (5.2).
        require(value.none { it == ';' || it < ' ' || it == '\u007f' }) { "The value of the cookie $name has a character that ends it (RFC 6265, 4.1.1)." }
        // An attribute ends at a `;`, and a header at a line (RFC 6265, 4.1.1).
        require(path == null || path.startsWith('/') && path.all { it in ' '..'~' && it != ';' }) { "The path of the cookie $name has a character that it cannot carry (RFC 6265, 4.1.1)." }
        require(domain == null || (domain.isNotEmpty() && domain.all { it.isLetterOrDigit() && it < '\u0080' || it == '.' || it == '-' })) { "The domain of the cookie $name is a host name." }
        require(maxAge == null || !maxAge.isNegative()) { "The cookie $name has a negative maxAge." }
        // A browser refuses these (RFC 6265bis, 4.1.3), without a word. It reads the prefix without case.
        require(!name.startsWith("__Host-", ignoreCase = true) || (secure && path == "/" && domain == null)) { "A cookie named __Host- is secure, of the path / and of no domain." }
        require(!name.startsWith("__Secure-", ignoreCase = true) || secure) { "A cookie named __Secure- is secure." }
        require(sameSite != SameSite.None || secure) { "A cookie with SameSite=None is secure." }
    }

    /** The value of the `Set-Cookie` header. It throws for a value that a server does not write: a space, a comma, a quote inside it or a backslash (RFC 6265, 4.1.1). */
    fun render(): String = buildString {
        require(cookieValue(value)) { "The value of the cookie $name has a character that a cookie cannot carry (RFC 6265, 4.1.1)." }
        append(name).append('=').append(value)
        // Whole seconds, and part of one is one: `Max-Age=0` takes the cookie away.
        if (maxAge != null) append("; Max-Age=").append(if (maxAge.isPositive()) maxOf(1, maxAge.inWholeSeconds) else 0)
        if (domain != null) append("; Domain=").append(domain)
        if (path != null) append("; Path=").append(path)
        if (secure) append("; Secure")
        if (httpOnly) append("; HttpOnly")
        if (sameSite != null) append("; SameSite=").append(sameSite.name)
    }

    override fun toString(): String = "SetCookie($name, maxAge=$maxAge)"
}

/** A `Set-Cookie` header as a cookie (RFC 6265, 5.2). `Expires` is not kept: a date of the server's clock, where `Max-Age` is a time. */
internal fun setCookie(line: String): SetCookie {
    val pieces = line.split(';')
    val pair = pieces[0]
    val equals = pair.indexOf('=')
    require(equals > 0) { "`$pair` is no name and value" }
    var maxAge: Duration? = null
    var path: String? = null
    var domain: String? = null
    var secure = false
    var httpOnly = false
    var sameSite: SameSite? = null
    for (piece in pieces.drop(1)) {
        val name = piece.substringBefore('=').trim(' ', '\t').lowercase()
        val value = piece.substringAfter('=', "").trim(' ', '\t')
        when (name) {
            // One that is no number is ignored, and the cookie is read without it (RFC 6265, 5.2.2).
            "max-age" -> value.toLongOrNull()?.let { maxAge = it.coerceAtLeast(0).seconds }
            "path" -> path = value.takeIf { it.startsWith('/') }
            "domain" -> domain = value.removePrefix(".").ifEmpty { null }
            "secure" -> secure = true
            "httponly" -> httpOnly = true
            "samesite" -> sameSite = SameSite.entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
        }
    }
    return SetCookie(pair.substring(0, equals).trim(' ', '\t'), pair.substring(equals + 1).trim(' ', '\t'), maxAge, path, domain, secure, httpOnly, sameSite)
}

/**
 * The cookies that a response sets: `case(Status.SeeOther, Parts.Pair(Header.string("Location"), setCookies))`.
 * Each is a `Set-Cookie` header of its own, and they are never joined with a comma, which a date in one may have (RFC 6265, 3).
 * A client reads them back as they were set; one that is no cookie of the standard is a response that cannot be read.
 */
val setCookies: Part<List<SetCookie>, Anywhere> = PartOf(
    listOf(Doc(In.Header, "Set-Cookie", "list of cookies", false, occurrences = Repetition(0, null, distinct = false), schema = Schema.Array(Schema.Primitive(Schema.Type.String), false))),
    { message ->
        message.headers.all("Set-Cookie").map { line ->
            try {
                setCookie(line)
            } catch (e: IllegalArgumentException) {
                throw Rejected(listOf(Problem(In.Header, "Set-Cookie", false, e.message ?: "is no cookie")))
            }
        }
    },
    { cookies, message -> for (cookie in cookies) message.headers.add("Set-Cookie", cookie.render()) },
)
