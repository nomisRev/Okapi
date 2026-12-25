package http.oauth

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.random.CryptographyRandom
import http.Authentication
import http.Endpoint
import http.Cookie
import http.InRequest
import http.Parameter
import http.SameSite
import http.SetCookie
import http.Method.POST
import http.Origin
import http.secured
import http.Route
import http.Login
import http.Security
import http.StepUp
import http.Verified
import http.verifiedWithLogin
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
import kotlinx.serialization.serializer

// A PROTOTYPE, with `Login.kt`: sessions that the server keeps.

/**
 * What a server keeps for one browser: the session of a user, with its times. A store keeps it as it is, or writes it with
 * `Stored.serializer(User.serializer())`.
 */
@Serializable
class Stored<S> internal constructor(
    /** The session, or `null` for a login that has not come back from the issuer yet. */
    val session: S?,
    internal val login: PendingLogin?,
    /** The second of the epoch at which it is over, whatever happens. */
    val ends: Long,
    /** The second at which it was last written. */
    val seen: Long,
    /** Whose session it is at the issuer that logged the user in, when the login said: a store finds the sessions of a logout there by it. */
    val owner: SessionOwner? = null,
    /** How and when the user of the session logged in, when the login said: an endpoint with a `StepUp` is compared with it. */
    val loggedIn: Login? = null,
)

/** A session as it is kept, in a store or in the cookie: with the login behind it, which no application has to carry. */
@Serializable
internal class Entry<S>(val session: S, val login: Login? = null)

/**
 * Who a session is of at the issuer of its login: the [subject] there, and the [sessionId] of the session there when the issuer
 * says one (the `sid` of an ID token). A logout that the issuer tells of names one of the two (OpenID Connect Back-Channel Logout 1.0, 2.4).
 * A subject is one of its [issuer] only: two issuers may give two users the same.
 */
@Serializable
data class SessionOwner(val issuer: String, val subject: String, val sessionId: String? = null)

/** A login between its start and the callback of the issuer. */
@Serializable
internal class PendingLogin(val authorization: Authorization, val returnTo: String, val acr: List<String> = emptyList(), val maxAge: Long? = null)

/**
 * Where a server keeps its sessions: a table, Redis, or [InMemorySessions].
 *
 * The key is not what the browser has, but its SHA-256: who reads the store cannot take a session over.
 */
interface SessionStore<S> {
    /** What is kept for [key], or `null` when there is nothing. One that is over may be answered or not: its reader checks. */
    suspend fun read(key: String): Stored<S>?

    /** [stored] is what is kept for [key] from now, and [until] is when the store may drop it. */
    suspend fun write(key: String, stored: Stored<S>, until: Instant)

    /**
     * As [write], when something is kept for [key], and nothing otherwise: a session that is used lives on, and one that a logout
     * removed in the meantime does not come back. A store does this in one step: `UPDATE … WHERE key = ?`, `SET … XX` of Redis.
     */
    suspend fun extend(key: String, stored: Stored<S>, until: Instant)

    suspend fun remove(key: String)

    /**
     * Removes the sessions that an issuer says are over: those whose [SessionOwner] has this [issuer] and this [sessionId], or, when the
     * logout names no session, all of this [subject]. A table has the three as columns with an index, written from [Stored.owner].
     */
    suspend fun removeOf(issuer: String, subject: String?, sessionId: String?)
}

/** The sessions of one process, in its memory: for a test, a developer, and a server that is alone and may lose them when it restarts. */
class InMemorySessions<S>(private val clock: Clock = Clock.System) : SessionStore<S> {
    private class Entry<S>(val stored: Stored<S>, val until: Instant)

    private val lock = Mutex()
    private val entries = HashMap<String, Entry<S>>()

    /** How many are kept, those that are over and not yet dropped as well. */
    suspend fun size(): Int = lock.withLock { entries.size }

    override suspend fun read(key: String): Stored<S>? = lock.withLock { entries[key]?.takeIf { clock.now() < it.until }?.stored }

    private var swept: Instant = Instant.DISTANT_PAST

    override suspend fun write(key: String, stored: Stored<S>, until: Instant) = lock.withLock {
        // What is over goes when something new comes, so the memory holds what lives and little more. Once a minute at most:
        // a login that anyone can start writes here, and would otherwise walk all of it each time.
        val now = clock.now()
        if (key !in entries && now - swept >= 1.minutes) {
            swept = now
            entries.values.removeAll { it.until <= now }
        }
        entries[key] = Entry(stored, until)
    }

    override suspend fun extend(key: String, stored: Stored<S>, until: Instant) = lock.withLock {
        if (key in entries) entries[key] = Entry(stored, until)
    }

    override suspend fun remove(key: String) {
        lock.withLock { entries.remove(key) }
    }

    override suspend fun removeOf(issuer: String, subject: String?, sessionId: String?) {
        if (subject == null && sessionId == null) return
        lock.withLock {
            entries.values.removeAll { entry ->
                val owner = entry.stored.owner
                owner != null && owner.issuer == issuer && if (sessionId != null) owner.sessionId == sessionId else owner.subject == subject
            }
        }
    }
}

/** A value that is kept for a browser under the name of a cookie: in the cookie itself, sealed, or on the server. */
internal interface Kept<T> {
    /** The name of the cookie. */
    val name: String

    /** What the browser with this [cookie] has, or `null`. */
    suspend fun read(cookie: String?): T?

    /** [value] in the place of what the browser with this [cookie] had, which is over. */
    suspend fun set(value: T, cookie: String?, owner: SessionOwner? = null): SetCookie

    suspend fun clear(cookie: String?): SetCookie

    /** Ends what an issuer says is over, or `false` when the server cannot: the value is in the cookie. */
    suspend fun clearOf(issuer: String, subject: String?, sessionId: String?): Boolean
}

internal class KeptInCookie<T>(private val sealed: SealedCookie<T>) : Kept<T> {
    override val name: String get() = sealed.name
    override suspend fun read(cookie: String?): T? = sealed.open(cookie)
    override suspend fun set(value: T, cookie: String?, owner: SessionOwner?): SetCookie = sealed.set(value)
    override suspend fun clear(cookie: String?): SetCookie = sealed.clear()
    override suspend fun clearOf(issuer: String, subject: String?, sessionId: String?): Boolean = false
}

/**
 * A value on the server, and in the cookie the id that finds it: 256 bits of the platform's random, new for every value that is set,
 * so no id that was there before a login is one after it. [T] is the session of [store] or a login: [wrap] and [unwrap] say which.
 */
internal class KeptInStore<S, T>(
    name: String,
    private val store: SessionStore<S>,
    private val wrap: (T, ends: Long, seen: Long, owner: SessionOwner?) -> Stored<S>,
    private val unwrap: (Stored<S>) -> T?,
    private val lifetime: Duration,
    private val idle: Duration?,
    private val secure: Boolean,
    private val clock: Clock,
) : Kept<T> {
    override val name: String = if (secure) "__Host-$name" else name

    init {
        // A time without an end is no number of seconds to add to now.
        require(lifetime.isFinite() && lifetime.isPositive()) { "A session lives for a time that ends, and this is $lifetime." }
        require(idle == null || (idle.isFinite() && idle.isPositive())) { "A session is idle for a time that ends, or `null` for no such end, and this is $idle." }
    }

    // The name is hashed in: an id of one cookie finds nothing of another.
    private suspend fun key(id: String?): String? {
        if (id == null || id.length != 43 || !id.all { it.isLetterOrDigit() && it < '\u0080' || it == '-' || it == '_' }) return null
        return storeBase64.encode(sha256.hasher().hash("$name=$id".encodeToByteArray()))
    }

    private fun end(ends: Long, seen: Long): Instant = Instant.fromEpochSeconds(if (idle == null) ends else minOf(ends, seen + idle.inWholeSeconds))

    override suspend fun read(cookie: String?): T? {
        val key = key(cookie) ?: return null
        val read = store.read(key) ?: return null
        val value = unwrap(read) ?: return null
        val now = clock.now().epochSeconds
        if (now >= end(read.ends, read.seen).epochSeconds) {
            store.remove(key)
            return null
        }
        // A session that is used lives on. It is written again when a tenth of its idle time has passed, and not at every request.
        // Only when it is still there: a logout that came in between has ended it.
        if (idle != null && now - read.seen >= idle.inWholeSeconds / 10) store.extend(key, wrap(value, read.ends, now, read.owner), end(read.ends, now))
        return value
    }

    override suspend fun clearOf(issuer: String, subject: String?, sessionId: String?): Boolean {
        store.removeOf(issuer, subject, sessionId)
        return true
    }

    override suspend fun set(value: T, cookie: String?, owner: SessionOwner?): SetCookie {
        key(cookie)?.let { store.remove(it) }
        val id = storeBase64.encode(CryptographyRandom.nextBytes(32))
        val now = clock.now().epochSeconds
        val ends = now + lifetime.inWholeSeconds
        store.write(key(id)!!, wrap(value, ends, now, owner), end(ends, now))
        return SetCookie(name, id, lifetime, secure = secure)
    }

    override suspend fun clear(cookie: String?): SetCookie {
        key(cookie)?.let { store.remove(it) }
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
    private val kept: Kept<Entry<S>>,
    private val make: Maker,
    trusted: Set<Origin>,
) {
    /** How another value is kept the same way as the sessions: the login of [OAuthLogin]. */
    internal interface Maker {
        fun login(name: String, lifetime: Duration): Kept<PendingLogin>
    }

    constructor(
        store: SessionStore<S>,
        name: String = "session",
        lifetime: Duration = 24.hours,
        idle: Duration? = 30.minutes,
        secure: Boolean = true,
        clock: Clock = Clock.System,
        /** The origins whose pages may make a browser send a request with the session that is not safe: a front end on another origin. */
        trusted: Set<Origin> = [],
    ) : this(
        KeptInStore(
            name, store, { entry: Entry<S>, ends, seen, owner -> Stored(entry.session, null, ends, seen, owner, entry.login) },
            { stored -> stored.session?.let { Entry(it, stored.loggedIn) } }, lifetime, idle, secure, clock,
        ),
        object : Maker {
            override fun login(name: String, lifetime: Duration): Kept<PendingLogin> =
                KeptInStore(name, store, { login, ends, seen, _ -> Stored(null, login, ends, seen) }, { it.login }, lifetime, null, secure, clock)
        },
        trusted,
    )

    constructor(
        keys: CookieKeys,
        serializer: KSerializer<S>,
        name: String = "session",
        lifetime: Duration = 24.hours,
        secure: Boolean = true,
        clock: Clock = Clock.System,
        trusted: Set<Origin> = [],
    ) : this(
        KeptInCookie(SealedCookie(name, keys, Entry.serializer(serializer), lifetime, secure, SameSite.Lax, clock)),
        object : Maker {
            override fun login(name: String, lifetime: Duration): Kept<PendingLogin> =
                KeptInCookie(SealedCookie(name, keys, PendingLogin.serializer(), lifetime, secure, SameSite.Lax, clock))
        },
        trusted,
    )

    internal fun login(name: String, lifetime: Duration): Kept<PendingLogin> = make.login(name, lifetime)

    /** The cookie of a session, as a part: `sessions.cookie.optional()` in an endpoint that a visitor may ask as well, with [read]. */
    val cookie: Parameter<String, InRequest> = Cookie.string(kept.name)

    /**
     * What an endpoint is secured with: the cookie of the session. A request with it that is not safe, and that a page of another
     * origin made the browser send, is refused with 403 before the session is read ([Security.apiKey]): no endpoint with a session
     * is open to cross-site request forgery, and nothing is added for that.
     */
    val security: Security<String, Security.Required> = Security.apiKey(cookie, trusted)

    /** The cookie as it is, for the routes of this library that a visitor may ask as well: they are held to the same rule. */
    internal val visitor: Authentication<String?, String?, Nothing> = Authentication(security.optional()) { cookie -> cookie }

    /**
     * The session of a request is its principal. A request without one is answered with [unauthenticated].
     *
     * An endpoint that asks for a [StepUp] is compared with how and when the user of the session logged in, which is kept with the
     * session: [OAuthLogin] says it at [start]. A session that falls short, or that was started without a login, is answered with the
     * plain 401, and [OAuthLogin.orLogin] sends a browser to log in again.
     */
    fun <E> authentication(unauthenticated: E): Authentication<String, S, E> =
        verifiedWithLogin(security, { unauthenticated }) { cookie ->
            val entry = kept.read(cookie) ?: raise(unauthenticated)
            Verified(entry.session, entry.login ?: Login())
        }

    /** The session that [cookie], the value of the cookie, is of, or `null`. */
    suspend fun read(cookie: String?): S? = kept.read(cookie)?.session

    /**
     * The cookie that starts a session. The session of [cookie], which the browser had, is over, and its id is not used again.
     * [owner] is who the user is at the issuer of the login, for [endOf], and [login] how and when the user logged in there, for
     * the endpoints with a [StepUp]; [OAuthLogin] says both.
     */
    suspend fun start(session: S, cookie: String? = null, owner: SessionOwner? = null, login: Login? = null): SetCookie =
        kept.set(Entry(session, login), cookie, owner)

    /**
     * The sessions that an issuer says are over: the one that was started with [sessionId] there, or all of [subject] when it names
     * no session. `false` for sessions that are in the cookie: no server can end those before their time.
     */
    suspend fun endOf(issuer: String, subject: String?, sessionId: String?): Boolean = kept.clearOf(issuer, subject, sessionId)

    /** Whether the server keeps the sessions, and so can end one: not when they are in the cookie. */
    val keptOnServer: Boolean get() = kept !is KeptInCookie<*>

    /** The session of [cookie] is over, and the cookie that takes it from the browser. */
    suspend fun end(cookie: String? = null): SetCookie = kept.clear(cookie)

    /**
     * `POST /logout`: the session is over, and the browser is sent to [to]. A `POST`, so that no link of another site logs a user out,
     * and only of a request that has the session: the form of another site comes without it (`SameSite=Lax`), and ends nothing.
     * The form of another origin of the same site is refused, as for every endpoint with the session.
     */
    fun logout(path: String = "logout", to: String = "/"): Route =
        Endpoint(POST, path, redirect).secured(security.optional()).server(visitor) { cookie ->
            Redirect(to, if (kept.read(cookie) != null) listOf(end(cookie)) else emptyList())
        }
}

inline fun <reified S> Sessions(
    keys: CookieKeys,
    name: String = "session",
    lifetime: Duration = 24.hours,
    secure: Boolean = true,
    clock: Clock = Clock.System,
    trusted: Set<Origin> = [],
): Sessions<S> = Sessions(keys, serializer<S>(), name, lifetime, secure, clock, trusted)
