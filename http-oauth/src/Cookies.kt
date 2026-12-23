package http.oauth

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.AES
import dev.whyoleg.cryptography.random.CryptographyRandom
import http.SameSite
import http.SetCookie
import http.cookies
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// A PROTOTYPE of a value that is kept in a cookie, sealed, for `Sessions<User>(keys)`. Cookies themselves are of `http`.
// It is here to try the shape: what seals is of a module of its own.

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
    suspend fun read(header: String?): T? = open(cookies(header)[name])

    /** What [value], the value of the cookie, holds: see [read]. */
    suspend fun open(value: String?): T? {
        val bytes = try {
            cookieBase64.decode(value ?: return null)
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
