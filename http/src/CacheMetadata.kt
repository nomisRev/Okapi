package http.cache

import http.*
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A representation's opaque tag. Supply the revision without quotes. RFC 9110, 8.8.3. */
class EntityTag private constructor(val revision: String, val weak: Boolean) {
    fun weaklyMatches(other: EntityTag): Boolean = revision == other.revision
    fun stronglyMatches(other: EntityTag): Boolean = !weak && !other.weak && weaklyMatches(other)
    override fun equals(other: Any?): Boolean = other is EntityTag && weak == other.weak && weaklyMatches(other)
    override fun hashCode(): Int = 31 * revision.hashCode() + weak.hashCode()
    override fun toString(): String = (if (weak) "W/" else "") + "\"$revision\""

    companion {
        private fun valid(revision: String) = revision.all { it == '!' || it in '#'..'~' || it.code in 128..255 }
        fun strong(revision: String): EntityTag = EntityTag(revision.also { require(valid(it)) }, false)
        fun weak(revision: String): EntityTag = EntityTag(revision.also { require(valid(it)) }, true)
        fun parse(value: String): EntityTag? {
            val text = value.removePrefix("W/")
            if (text.length < 2 || text.first() != '"' || text.last() != '"') return null
            val revision = text.substring(1, text.lastIndex)
            if (!valid(revision)) return null
            return EntityTag(revision, text != value)
        }
    }
}

data class Validators(val tag: EntityTag? = null, val lastModified: Instant? = null)

/** Cache-Control for a private cache. Extension directives survive a round trip. */
class CacheControl private constructor(val directives: List<String>) {
    constructor(value: String) : this(members(value))

    internal fun has(name: String): Boolean = directives.any { it.substringBefore('=').trim().equals(name, true) }
    val noStore: Boolean get() = has("no-store")
    val noCache: Boolean get() = has("no-cache")
    val mustRevalidate: Boolean get() = has("must-revalidate")

    // RFC 9111, 4.2.1. Treat conflicting or malformed freshness information as stale.
    val maxAge: Duration? get() {
        val ages = directives.filter { it.substringBefore('=').trim().equals("max-age", true) }
        if (ages.isEmpty()) return null
        val value = ages.singleOrNull()?.substringAfter('=', "")?.trim()?.removeSurrounding("\"")
        return value?.let(::secondsValue) ?: Duration.ZERO
    }

    override fun toString(): String = directives.joinToString(", ")

    companion {
        val NoCache = CacheControl("no-cache")
        val NoStore = CacheControl("no-store")
        fun maxAge(duration: Duration): CacheControl {
            require(duration.isFinite() && duration >= Duration.ZERO)
            return CacheControl("max-age=${duration.inWholeSeconds}")
        }
        internal fun read(headers: Headers) = CacheControl(headers.all("Cache-Control").flatMap(::members))
    }
}

internal val metadataNames = ["ETag", "Last-Modified", "Cache-Control", "Expires", "Date", "Age", "Vary", "Content-Location"]

/** Fields shared by the 200 and 304 for one selected representation. */
class CacheMetadata internal constructor(internal val headers: Headers, private val now: Instant) {
    constructor(
        validators: Validators = Validators(), control: CacheControl? = null, vary: List<String> = [],
        expires: Instant? = null, date: Instant? = null, contentLocation: String? = null,
    ) : this(Headers.Builder().apply {
        validators.tag?.let { add("ETag", it.toString()) }
        validators.lastModified?.let { add("Last-Modified", it.httpDate()) }
        control?.let { add("Cache-Control", it.toString()) }
        if (vary.isNotEmpty()) add("Vary", vary.joinToString(", "))
        expires?.let { add("Expires", it.httpDate()) }
        date?.let { add("Date", it.httpDate()) }
        contentLocation?.let { add("Content-Location", it) }
    }.build(), Clock.System.now())

    val validators = Validators(
        headers.all("ETag").singleOrNull()?.let(EntityTag::parse),
        headers.all("Last-Modified").singleOrNull()?.let { httpDate(it, now) },
    )
    val control = CacheControl.read(headers)
    val vary = headers.all("Vary").flatMap(::members)
    val contentLocation: String? get() = headers["Content-Location"]
    val expires: Instant? get() = headers.all("Expires").singleOrNull()?.let { httpDate(it, now) }
    val date: Instant? get() = headers["Date"]?.let { httpDate(it, now) }
    val singleUse: Boolean get() = "*" in vary || control.noStore

    // RFC 9111, 4.3.4. A new strong validator needs a strong match.
    internal fun matches(update: CacheMetadata): Boolean {
        val candidate = update.validators.tag
        val tag = validators.tag
        if (candidate != null) return tag != null &&
            (if (candidate.weak) tag.weaklyMatches(candidate) else tag.stronglyMatches(candidate))
        return "ETag" !in update.headers && tag == null && validators.lastModified != null &&
            validators.lastModified == update.validators.lastModified
    }

    /** Merge a matching 304. A null result requires a new unconditional read. */
    fun refreshedBy(update: CacheMetadata): CacheMetadata? =
        if (matches(update)) CacheMetadata(headers.updatedBy(update.headers), update.now) else null

    // RFC 9111, 4.2.3 and 5.1. Include transit and upstream residence.
    fun age(sent: Instant, received: Instant): Duration {
        val delay = (received - sent).coerceAtLeast(Duration.ZERO)
        val age = headers["Age"]?.let(::secondsValue) ?: Duration.ZERO
        return maxOf(received - (date ?: received), age + delay)
    }

    // RFC 9111, 4.2.1 and 5.3. No heuristic freshness.
    fun freshness(received: Instant): Duration? {
        control.maxAge?.let { return it }
        if ("Expires" !in headers) return null
        val end = expires ?: return Duration.ZERO
        return (end - (date ?: received)).coerceAtLeast(Duration.ZERO)
    }
}

// RFC 9111, 3.2 and 4.3.4. Age this exchange independently. A 304 cannot change the stored length.
internal fun Headers.updatedBy(update: Headers): Headers = Headers.Builder().apply {
    this@updatedBy.forEach { name, value ->
        if (name.equals("Content-Length", true) || name !in update && !name.equals("Age", true) && !name.equals("Date", true))
            add(name, value)
    }
    update.forEach { name, value -> if (!name.equals("Content-Length", true)) add(name, value) }
}.build()

// RFC 9111, 1.2.2. Saturate overflowing delta-seconds.
private fun secondsValue(value: String): Duration? {
    if (value.isEmpty() || value.any { it !in '0'..'9' }) return null
    return (value.toLongOrNull() ?: Long.MAX_VALUE).seconds
}
