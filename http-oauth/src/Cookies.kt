package http.oauth

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.AES
import dev.whyoleg.cryptography.random.CryptographyRandom
import http.Request
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// A PROTOTYPE of cookies and of a value that is kept in one, for the login of `OAuthLogin` and for `Sessions`.
// It is here to try the shape. Cookies are of `http` (a part `Cookie.string("name")`, `In.Cookie`), and what seals them of a module of its own.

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

fun Request.cookies(): Map<String, String> = cookies(headers.all("Cookie").joinToString("; ").ifEmpty { null })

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
        require(name.isNotEmpty() && name.all { it in '!'..'~' && it !in "()<>@,;:\\\"/[]?={}" }) { "The name of a cookie is a token (RFC 6265, 4.1.1), and this is `$name`." }
        require(value.all { it in '!'..'~' && it !in "\",;\\" }) { "The value of the cookie $name has a character that a cookie cannot carry (RFC 6265, 4.1.1)." }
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

/**
 * The keys that seal cookies: 32 random bytes each. The first seals, and each of them opens, so a key is changed by putting the
 * new one first and leaving the old one for as long as its cookies live.
 */
class CookieKeys(current: ByteArray, vararg previous: ByteArray) {
    internal val all: List<ByteArray> = listOf(current, *previous).map { it.copyOf() }

    init {
        require(all.all { it.size == 32 }) { "A key for cookies is 32 bytes: CookieKeys.generate() makes one." }
    }

    override fun toString(): String = "CookieKeys(${all.size})"

    companion {
        /** A new key, from the random of the platform: for a test, or to print once and put in the configuration. */
        fun generate(): ByteArray = CryptographyRandom.nextBytes(32)
    }
}

/**
 * A [T] that the browser keeps for the server, in a cookie that only the server can read or make: it is JSON, sealed with AES-256-GCM
 * under [keys], and bound to the name of its cookie, so it cannot be put in the place of another one.
 * Its end is sealed in with it, [lifetime] after it was set: a copy of the cookie is of no use after that, whatever the browser says.
 *
 * With [secure] its name begins with `__Host-`, and a browser then takes it only from this host, over TLS (RFC 6265bis, 4.1.3).
 */
class SealedCookie<T>(
    name: String,
    private val keys: CookieKeys,
    serializer: KSerializer<T>,
    private val lifetime: Duration,
    private val secure: Boolean = true,
    private val sameSite: SameSite = SameSite.Lax,
    private val clock: Clock = Clock.System,
) {
    val name: String = if (secure) "__Host-$name" else name

    @Serializable
    private class Sealed<T>(val until: Long, val value: T)

    private val sealed = Sealed.serializer(serializer)

    private suspend fun cipher(key: ByteArray) = aes.keyDecoder().decodeFromByteArray(AES.Key.Format.RAW, key).cipher()

    /** The cookie that holds [value]. */
    suspend fun set(value: T): SetCookie {
        val text = Json.encodeToString(sealed, Sealed((clock.now() + lifetime).epochSeconds, value))
        val cookie = SetCookie(name, cookieBase64.encode(cipher(keys.all[0]).encrypt(text.encodeToByteArray(), name.encodeToByteArray())), lifetime, secure = secure, sameSite = sameSite)
        // A browser drops a cookie that is larger, without a word (RFC 6265, 6.1).
        check(cookie.render().length <= 4096) { "The cookie $name is ${cookie.value.length} bytes, and a browser keeps 4096: keep less in it, or keep it on the server." }
        return cookie
    }

    /** What the cookie of this name holds in a `Cookie` header, or `null`: there is none, it is over, or it was not sealed with one of [keys]. */
    suspend fun read(header: String?): T? {
        val bytes = try {
            cookieBase64.decode(cookies(header)[name] ?: return null)
        } catch (_: IllegalArgumentException) {
            return null
        }
        for (key in keys.all) {
            val text = try {
                cipher(key).decrypt(bytes, name.encodeToByteArray()).decodeToString()
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Not sealed with this key. `Throwable`, because WebCrypto in Kotlin/Wasm says it with a bare one (`OperationError`).
                continue
            }
            val read = try {
                Json.decodeFromString(sealed, text)
            } catch (_: IllegalArgumentException) {
                return null
            }
            return if (clock.now().epochSeconds < read.until) read.value else null
        }
        return null
    }

    /** The cookie that takes this one away. */
    fun clear(): SetCookie = SetCookie(name, "", Duration.ZERO, secure = secure, sameSite = sameSite)
}

private val aes by lazy { CryptographyProvider.Default.get(AES.GCM) }
private val cookieBase64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
