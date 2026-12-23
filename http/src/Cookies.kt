package http

import kotlin.time.Duration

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

internal fun cookieValue(value: String): Boolean = value.all { it in '!'..'~' && it !in "\",;\\" }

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
 */
data class SetCookie(
    val name: String,
    val value: String,
    val maxAge: Duration? = null,
    val path: String = "/",
    val domain: String? = null,
    val secure: Boolean = true,
    val httpOnly: Boolean = true,
    val sameSite: SameSite = SameSite.Lax,
) {
    init {
        require(cookieName(name)) { "The name of a cookie is a token (RFC 6265, 4.1.1), and this is `$name`." }
        require(cookieValue(value)) { "The value of the cookie $name has a character that a cookie cannot carry (RFC 6265, 4.1.1)." }
        // An attribute ends at a `;`, and a header at a line (RFC 6265, 4.1.1).
        require(path.startsWith('/') && path.all { it in ' '..'~' && it != ';' }) { "The path of the cookie $name has a character that it cannot carry (RFC 6265, 4.1.1)." }
        require(domain == null || (domain.isNotEmpty() && domain.all { it.isLetterOrDigit() && it < '\u0080' || it == '.' || it == '-' })) { "The domain of the cookie $name is a host name." }
        require(maxAge == null || !maxAge.isNegative()) { "The cookie $name has a negative maxAge." }
        // A browser refuses these (RFC 6265bis, 4.1.3), without a word. It reads the prefix without case.
        require(!name.startsWith("__Host-", ignoreCase = true) || (secure && path == "/" && domain == null)) { "A cookie named __Host- is secure, of the path / and of no domain." }
        require(!name.startsWith("__Secure-", ignoreCase = true) || secure) { "A cookie named __Secure- is secure." }
        require(sameSite != SameSite.None || secure) { "A cookie with SameSite=None is secure." }
    }

    /** The value of the `Set-Cookie` header. */
    fun render(): String = buildString {
        append(name).append('=').append(value)
        // Whole seconds, and part of one is one: `Max-Age=0` takes the cookie away.
        if (maxAge != null) append("; Max-Age=").append(if (maxAge.isPositive()) maxOf(1, maxAge.inWholeSeconds) else 0)
        if (domain != null) append("; Domain=").append(domain)
        append("; Path=").append(path)
        if (secure) append("; Secure")
        if (httpOnly) append("; HttpOnly")
        append("; SameSite=").append(sameSite.name)
    }

    override fun toString(): String = "SetCookie($name, maxAge=$maxAge)"
}
