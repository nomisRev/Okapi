package http.cache

import http.*
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * In-process storage for [cache]. Preserve key equality and entry identity. An entry can be evicted
 * at any time. Implementations must be thread safe. HTTP freshness is independent of eviction.
 */
interface Cache {
    sealed interface Key
    sealed interface Entry

    suspend fun get(key: Key): Entry?
    suspend fun put(key: Key, entry: Entry)
    suspend fun remove(key: Key)
}

/** A bounded least recently used store. [cache] also limits the size of one body. */
fun memoryCache(maxEntries: Int = 128): Cache {
    require(maxEntries > 0)
    return object : Cache {
        private val entries = LinkedHashMap<Cache.Key, Cache.Entry>()
        private val mutex = Mutex()

        override suspend fun get(key: Cache.Key): Cache.Entry? = mutex.withLock {
            entries.remove(key)?.also { entries[key] = it }
        }

        override suspend fun put(key: Cache.Key, entry: Cache.Entry) {
            mutex.withLock {
                entries.remove(key)
                entries[key] = entry
                if (entries.size > maxEntries) entries.remove(entries.keys.first())
            }
        }

        override suspend fun remove(key: Cache.Key) {
            mutex.withLock { entries.remove(key) }
        }
    }
}

private data class Target(
    val installation: Any, val origin: Origin?, val path: List<String>, val query: QueryParameters,
) : Cache.Key

private class Stored(
    val response: Response, val metadata: CacheMetadata, val received: Instant, val initialAge: Duration,
    val variant: Map<String, List<String>>,
) : Cache.Entry {
    fun matches(headers: Headers): Boolean = variant.all { [name, values] -> headers.all(name) == values }
    fun age(now: Instant): Duration = initialAge + (now - received).coerceAtLeast(Duration.ZERO)

    // RFC 9111, 4 and 5.1. Replace the upstream Age on reuse.
    fun answer(now: Instant): Response = response.copy(
        headers = response.headers.without("Age") + ("Age" to age(now).inWholeSeconds.toString()),
    )
}

private object Bypass : AbstractCoroutineContextElement(Key) {
    object Key : CoroutineContext.Key<Bypass>
}

/** Bypass this library's private client cache for a read with application-managed freshness. */
suspend fun <A> withoutCache(read: suspend () -> A): A = withContext(Bypass) { read() }

/**
 * Private client middleware for complete GET responses. Install inside credential and negotiation
 * middleware so all request fields are visible. Use a separate client for each user. Avoid engines
 * that add cookies or other identity behind the cache. Each installation owns its own keys.
 */
fun cache(storage: Cache = memoryCache(), maxBodyBytes: Int = 1024 * 1024, clock: Clock = Clock.System): Middleware {
    require(maxBodyBytes >= 0)
    return { next -> PrivateCache(storage, maxBodyBytes, clock, next)::send }
}

private class PrivateCache(
    val storage: Cache, val limit: Int, val clock: Clock, val next: HttpHandler,
) {
    // Protect storage operations only. Never hold the lock over a request or body collection.
    private val lock = Mutex()
    private val installation = Any()
    private var generation = Any()

    suspend fun send(request: Request): Response {
        val key = Target(installation, request.origin, request.path.toList(), request.query)
        if (!request.method.safe) {
            val response = next(request)
            // RFC 9111, 4.4. No earlier in-flight GET may repopulate the invalidated target.
            if (response.status.code in 200..399) withContext(NonCancellable) {
                lock.withLock {
                    generation = Any()
                    storage.remove(key)
                }
            }
            return response
        }
        if (request.method != Method.GET || currentCoroutineContext()[Bypass.Key] != null) return next(request)
        val fields = request.headers
        val control = CacheControl.read(fields)
        val offline = control.has("only-if-cached")
        fun miss() = Response(Status.GatewayTimeout)
        if (request.body !== Content.Empty || bypass.any { it in fields } || control.noStore ||
            control.has("min-fresh") || "Pragma" in fields) return if (offline) miss() else next(request)

        val [version, previous] = lock.withLock { generation to (storage.get(key) as Stored?) }
        val selected = previous?.takeIf { it.matches(fields) }
        val now = clock.now()
        if (selected != null && !control.noCache && !selected.metadata.control.noCache && now >= selected.received) {
            val age = selected.age(now)
            val lifetime = selected.metadata.freshness(selected.received) ?: Duration.ZERO
            if (age < lifetime && age < (control.maxAge ?: Duration.INFINITE)) return selected.answer(now)
        }
        if (offline) return miss()

        suspend fun replace(entry: Stored?) {
            lock.withLock {
                if (generation === version && storage.get(key) === previous) {
                    if (entry == null) storage.remove(key) else storage.put(key, entry)
                }
            }
        }

        // RFC 9111, 4.3. Never associate an unsolicited or mismatched 304 with a stored body.
        var sent = now
        val validators = selected?.metadata?.validators
        val validate = validators != null && validators != Validators()
        val outgoing = if (validate) request.validating(validators) else request
        var response = next(outgoing)
        var received = clock.now()
        var validatedAge: Duration? = null
        if (validate && response.status == Status.NotModified) {
            response.body.discard()
            val update = CacheMetadata(response.headers, received)
            if (selected.metadata.matches(update)) {
                val headers = selected.response.headers.updatedBy(response.headers)
                // RFC 9111, 4. A validated response also reuses the saved body.
                validatedAge = update.age(sent, received)
                response = selected.response.copy(headers = headers.without("Age") + ("Age" to validatedAge.inWholeSeconds.toString()))
            } else {
                sent = clock.now()
                response = next(request.validating(Validators()))
                received = clock.now()
                check(response.status != Status.NotModified) { "Unsolicited 304." }
            }
        }
        if (response.status != Status.Ok) {
            if (selected != null && response.status.code in 300..499) replace(null)
            return response
        }
        val headers = response.headers.forStorage()
        val metadata = CacheMetadata(headers, received)
        if (!metadata.storable(received) || response.webSocket != null ||
            "Set-Cookie" in response.headers || "Content-Range" in response.headers ||
            response.headers.all("Connection").flatMap(::members).any { name -> metadataNames.any { it.equals(name, true) } }) {
            if (selected != null) replace(null)
            return response
        }
        val variant = metadata.vary.associateWith { fields.all(it) }
        val age = validatedAge ?: metadata.age(sent, received)
        return response.record(limit, { body ->
            replace(Stored(response.copy(headers = headers, body = body), metadata, received, age, variant))
        }, { if (selected != null) replace(null) })
    }
}

private val bypass = buildList {
    addAll(conditionNames)
    addAll(["Range", "If-Range", "Authorization", "Proxy-Authorization", "Cookie", "Upgrade", "Host"])
}

private fun Request.validating(validators: Validators): Request {
    val builder = Headers.Builder().addAll(headers)
    Conditions.revalidate(validators).write(builder, includeControl = !CacheControl.read(headers).noCache)
    return copy(headers = builder.build())
}

// RFC 9111, 3 and 4.1. One private variant. Cache only explicit freshness or a usable validator.
private fun CacheMetadata.storable(received: Instant): Boolean =
    !singleUse &&
        vary.all { name -> Method.valid(name) && conditionNames.none { it.equals(name, true) } && !name.equals("Cache-Control", true) } &&
        (validators != Validators() || freshness(received) != null)

// RFC 9111, 3.1 and RFC 9110, 7.6.1. Remove hop-by-hop fields before storing a complete message.
private val hop = ["Connection", "Keep-Alive", "Proxy-Connection", "Transfer-Encoding", "TE", "Trailer", "Upgrade",
    "Proxy-Authenticate", "Proxy-Authorization", "Authentication-Info", "Proxy-Authentication-Info"]

private fun Headers.forStorage(): Headers {
    val excluded = hop + all("Connection").flatMap(::members)
    return Headers.Builder().apply {
        this@forStorage.forEach { name, value ->
            if (excluded.none { it.equals(name, true) }) add(name, value)
        }
    }.build()
}
