package http.oauth

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.random.CryptographyRandom
import http.Authentication
import http.Endpoint
import http.Header
import http.Method.POST
import http.Route
import http.Security
import http.optional
import http.server
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer

// A PROTOTYPE, with `Cookies.kt` and `Login.kt`: sessions that the server keeps.

/**
 * Where a server keeps its sessions: a text for a key, until a time. A table, Redis, or [InMemorySessions].
 *
 * The key is not what the browser has, but its SHA-256: who reads the store cannot take a session over.
 * The text is JSON, and is the store's to keep and not to read.
 */
interface SessionStore {
    /** The text of [key], or `null` when there is none. One that is over may be answered or not: its reader checks. */
    suspend fun read(key: String): String?

    /** [text] is the text of [key] from now, and [until] is when the store may drop it. */
    suspend fun write(key: String, text: String, until: Instant)

    suspend fun remove(key: String)
}

/** The sessions of one process, in its memory: for a test, a developer, and a server that is alone and may lose them when it restarts. */
class InMemorySessions(private val clock: Clock = Clock.System) : SessionStore {
    private class Entry(val text: String, val until: Instant)

    private val lock = Mutex()
    private val entries = HashMap<String, Entry>()

    /** How many are kept, those that are over and not yet dropped as well. */
    suspend fun size(): Int = lock.withLock { entries.size }

    override suspend fun read(key: String): String? = lock.withLock { entries[key]?.takeIf { clock.now() < it.until }?.text }

    override suspend fun write(key: String, text: String, until: Instant) = lock.withLock {
        // What is over goes when something new comes, so the memory holds what lives and little more.
        if (key !in entries) {
            val now = clock.now()
            entries.values.removeAll { it.until <= now }
        }
        entries[key] = Entry(text, until)
    }

    override suspend fun remove(key: String) {
        lock.withLock { entries.remove(key) }
    }
}

/** A value that is kept for a browser under the name of a cookie: in the cookie itself, sealed, or on the server. */
internal interface Kept<T> {
    /** What the browser of these [cookies] has, or `null`. */
    suspend fun read(cookies: String?): T?

    /** [value] in the place of what the browser of these [cookies] had, which is over. */
    suspend fun set(value: T, cookies: String?): SetCookie

    suspend fun clear(cookies: String?): SetCookie
}

internal class KeptInCookie<T>(private val cookie: SealedCookie<T>) : Kept<T> {
    override suspend fun read(cookies: String?): T? = cookie.read(cookies)
    override suspend fun set(value: T, cookies: String?): SetCookie = cookie.set(value)
    override suspend fun clear(cookies: String?): SetCookie = cookie.clear()
}

/**
 * A value on the server, and in the cookie the id that finds it: 256 bits of the platform's random, new for every value that is set,
 * so no id that was there before a login is one after it.
 */
internal class KeptInStore<T>(
    name: String,
    private val store: SessionStore,
    serializer: KSerializer<T>,
    private val lifetime: Duration,
    private val idle: Duration?,
    private val secure: Boolean,
    private val clock: Clock,
) : Kept<T> {
    private val name: String = if (secure) "__Host-$name" else name

    /** [until] is the end whatever happens, and [seen] the last time it was written. */
    @Serializable
    private class Record<T>(val until: Long, val seen: Long, val value: T)

    private val record = Record.serializer(serializer)

    // The name is hashed in: an id of one cookie finds nothing of another.
    private suspend fun key(cookies: String?): String? {
        val id = cookies(cookies)[name] ?: return null
        if (id.length != 43 || !id.all { it.isLetterOrDigit() && it < '\u0080' || it == '-' || it == '_' }) return null
        return storeBase64.encode(sha256.hasher().hash("$name=$id".encodeToByteArray()))
    }

    private fun end(until: Long, seen: Long): Instant = Instant.fromEpochSeconds(if (idle == null) until else minOf(until, seen + idle.inWholeSeconds))

    override suspend fun read(cookies: String?): T? {
        val key = key(cookies) ?: return null
        val read = try {
            Json.decodeFromString(record, store.read(key) ?: return null)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val now = clock.now().epochSeconds
        if (now >= end(read.until, read.seen).epochSeconds) {
            store.remove(key)
            return null
        }
        // A session that is used lives on. It is written again when a tenth of its idle time has passed, and not at every request.
        if (idle != null && now - read.seen >= idle.inWholeSeconds / 10) {
            store.write(key, Json.encodeToString(record, Record(read.until, now, read.value)), end(read.until, now))
        }
        return read.value
    }

    override suspend fun set(value: T, cookies: String?): SetCookie {
        key(cookies)?.let { store.remove(it) }
        val id = storeBase64.encode(CryptographyRandom.nextBytes(32))
        val now = clock.now().epochSeconds
        val until = now + lifetime.inWholeSeconds
        store.write(key("$name=$id")!!, Json.encodeToString(record, Record(until, now, value)), end(until, now))
        return SetCookie(name, id, lifetime, secure = secure)
    }

    override suspend fun clear(cookies: String?): SetCookie {
        key(cookies)?.let { store.remove(it) }
        return SetCookie(name, "", Duration.ZERO, secure = secure)
    }
}

private val sha256 by lazy { CryptographyProvider.Default.get(SHA256) }
private val storeBase64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

/**
 * The sessions of users. The server keeps them in [SessionStore], and the browser has a cookie with an id that says nothing:
 *
 * ```
 * val sessions = Sessions<User>(InMemorySessions())
 * val me = Endpoint(GET, "me", ok(json<User>()), apiError).secured(sessions.security)
 * me.server(sessions.authentication(ApiError.Unauthorized)) { user -> user }
 * ```
 *
 * A session ends `lifetime` after it began, whatever happens, earlier when it is not used for `idle`, and at once by [logout]:
 * the server forgets it, and a copy of the cookie is of no use. A new session has a new id.
 *
 * `Sessions<User>(keys)` keeps them in the cookie itself instead, sealed (see [SealedCookie]): no store, and for that a session
 * that a server cannot end before its time, and that is as large as a cookie can be.
 *
 * The cookie is `Secure` and named `__Host-`, which a browser takes over TLS only: `secure = false` is for `http://localhost`.
 */
class Sessions<S> private constructor(
    private val kept: Kept<S>,
    private val make: Maker,
) {
    /** How another value is kept the same way as the sessions: the login of [OAuthLogin]. */
    internal interface Maker {
        fun <T> kept(name: String, serializer: KSerializer<T>, lifetime: Duration): Kept<T>
    }

    constructor(
        store: SessionStore,
        serializer: KSerializer<S>,
        name: String = "session",
        lifetime: Duration = 24.hours,
        idle: Duration? = 30.minutes,
        secure: Boolean = true,
        clock: Clock = Clock.System,
    ) : this(
        KeptInStore(name, store, serializer, lifetime, idle, secure, clock),
        object : Maker {
            override fun <T> kept(name: String, serializer: KSerializer<T>, lifetime: Duration): Kept<T> = KeptInStore(name, store, serializer, lifetime, null, secure, clock)
        },
    )

    constructor(
        keys: CookieKeys,
        serializer: KSerializer<S>,
        name: String = "session",
        lifetime: Duration = 24.hours,
        secure: Boolean = true,
        clock: Clock = Clock.System,
    ) : this(
        KeptInCookie(SealedCookie(name, keys, serializer, lifetime, secure, SameSite.Lax, clock)),
        object : Maker {
            override fun <T> kept(name: String, serializer: KSerializer<T>, lifetime: Duration): Kept<T> =
                KeptInCookie(SealedCookie(name, keys, serializer, lifetime, secure, SameSite.Lax, clock))
        },
    )

    internal fun <T> kept(name: String, serializer: KSerializer<T>, lifetime: Duration): Kept<T> = make.kept(name, serializer, lifetime)

    /** What an endpoint is secured with: the cookies of the request. */
    val security: Security<String, Security.Required> = Security.apiKey(Header.string("Cookie"))

    /** The session of a request is its principal. A request without one is answered with [unauthenticated]. */
    fun <E> authentication(unauthenticated: E): Authentication<String, S, E> =
        Authentication(security, { unauthenticated }) { cookies -> kept.read(cookies) ?: raise(unauthenticated) }

    /** The session in a `Cookie` header, or `null`. */
    suspend fun read(cookies: String?): S? = kept.read(cookies)

    /** The cookie that starts a session. The one that the browser of these [cookies] had is over, and its id is not used again. */
    suspend fun start(session: S, cookies: String? = null): SetCookie = kept.set(session, cookies)

    /** The session of these [cookies] is over, and the cookie that takes it from the browser. */
    suspend fun end(cookies: String? = null): SetCookie = kept.clear(cookies)

    /**
     * `POST /logout`: the session is over, and the browser is sent to [to]. A `POST`, so that no link of another site logs a user out,
     * and only of a request that has the session: the form of another site comes without it (`SameSite=Lax`), and ends nothing.
     */
    fun logout(path: String = "logout", to: String = "/"): Route =
        Endpoint(POST, path, redirect) { Header.string("Cookie").optional() }.server { cookies ->
            Redirect(to, if (kept.read(cookies) != null) listOf(end(cookies).render()) else emptyList())
        }
}

inline fun <reified S> Sessions(
    store: SessionStore,
    name: String = "session",
    lifetime: Duration = 24.hours,
    idle: Duration? = 30.minutes,
    secure: Boolean = true,
    clock: Clock = Clock.System,
): Sessions<S> = Sessions(store, serializer<S>(), name, lifetime, idle, secure, clock)

inline fun <reified S> Sessions(keys: CookieKeys, name: String = "session", lifetime: Duration = 24.hours, secure: Boolean = true, clock: Clock = Clock.System): Sessions<S> =
    Sessions(keys, serializer<S>(), name, lifetime, secure, clock)
