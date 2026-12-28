package http.cache

import arrow.core.Tuple7
import http.*
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * A GET for one fixed representation. Each call goes to [client]. Pass only the metadata
 * kept with the last accepted body for the same client, path and request variant.
 * A caller that changes any header named in Vary must start again without metadata.
 */
@OptIn(GeneratedApi::class)
class RevalidatingGet<A : Any>(client: HttpClient, path: String, body: Body<A>, private val clock: Clock = Clock.System) {
    private val document = ok(Parts.Pair(metadata, body))
    // RFC 9110, 15.4.5. A 304 has no content, even when it carries Content-Length.
    private val unchanged = case(Status.NotModified, metadata).transform({ it to null }, { it.first })
    private val output = oneOf<Pair<CacheMetadata, A?>>([document, unchanged]) { if (it.second == null) 1 else 0 }
    private val fetch = Endpoint(Method.GET, path, output) {
        Parts.Triple(Header.string("If-None-Match").optional(), Header.string("If-Modified-Since").optional(),
            Header.string("Cache-Control").optional())
    }.client(client)

    suspend operator fun invoke(previous: CacheMetadata? = null): Validation<A> {
        val prior = previous?.takeUnless { it.singleUse }
        // RFC 9111, 4.3.1 and 5.2.1.4. Make intermediaries validate even a fresh entry.
        val conditions = if (prior == null) Triple(null, null, null) else Triple(prior.tag, prior.modified, "no-cache")
        var sent = clock.now()
        var response = fetch(conditions)
        if (response.second == null && prior?.matches(response.first) != true) {
            // One unconditional read if a 304 cannot be associated with the selected representation.
            check(conditions.first != null || conditions.second != null) { "Unsolicited 304." }
            sent = clock.now()
            response = fetch(Triple(null, null, "no-cache"))
            checkNotNull(response.second) { "Unsolicited 304." }
        }
        val [headers, replacement] = response
        val received = clock.now()
        val fields = headers.updated(if (replacement == null) prior else null, received)
        return fields.validation(replacement, sent, received)
    }
}

/** [replacement] is absent only for a matched 304. [freshness] is the explicit private cache
 * lifetime, before subtracting [age]. No lifetime is inferred when the issuer omits one. */
class Validation<A : Any> internal constructor(
    val replacement: A?, val metadata: CacheMetadata, val received: Instant, val age: Duration, val freshness: Duration?,
)

/** Selected response fields, with validators checked before reuse. No response body is stored here. */
class CacheMetadata internal constructor(
    val tag: String?, val modified: String?, val control: List<String>, val expires: String?,
    val date: String?, val age: List<String>, val vary: List<String>,
) {
    // RFC 9111, 4.3.4. A strong response validator needs a strong match. For a weak tag compare opaque values.
    internal fun matches(response: CacheMetadata): Boolean {
        val candidate = response.tag
        if (candidate != null) return tag != null && if (candidate.startsWith("W/"))
            tag.removePrefix("W/") == candidate.removePrefix("W/") else tag == candidate
        return tag == null && modified != null && modified == response.modified
    }

    // RFC 9111, 3.2 and 4.3.4. Absent fields on 304 retain their old values. Age this exchange independently.
    internal fun updated(old: CacheMetadata?, now: Instant): CacheMetadata = CacheMetadata(
        (tag ?: old?.tag)?.takeIf { entityTag.matches(it) },
        (modified ?: old?.modified)?.takeIf { httpDate(it, now) != null },
        control.ifEmpty { old?.control.orEmpty() }, expires ?: old?.expires, date, age, vary.ifEmpty { old?.vary.orEmpty() },
    )

    // RFC 9111, 4.1 and 5.2.2.5. Neither response can supply a subsequent lookup.
    val singleUse: Boolean get() = "*" in vary || control.any { it.equals("no-store", ignoreCase = true) }
    val mustRevalidate: Boolean get() = control.any { it.equals("must-revalidate", ignoreCase = true) }

    internal fun <A : Any> validation(body: A?, sent: Instant, received: Instant): Validation<A> {
        // RFC 9111, 4.2.3 and 5.1. Include transit and upstream residence.
        val generated = date?.let { httpDate(it, received) } ?: received
        val delay = (received - sent).coerceAtLeast(Duration.ZERO)
        val corrected = maxOf(received - generated, (age.firstOrNull()?.let(::secondsValue) ?: Duration.ZERO) + delay)
        return Validation(body, this, received, corrected, lifetime(generated))
    }

    // RFC 9111, 4.2.1 and 5.3. An explicit max-age takes precedence over Expires.
    private fun lifetime(generated: Instant): Duration? {
        val ages = control.filter { it.substringBefore('=').trim().equals("max-age", ignoreCase = true) }
        if (ages.isNotEmpty()) {
            val value = ages.singleOrNull()?.substringAfter('=', "")?.trim()?.removeSurrounding("\"")
            return value?.let(::secondsValue) ?: Duration.ZERO
        }
        if (expires == null) return null
        return httpDate(expires, generated)?.let { (it - generated).coerceAtLeast(Duration.ZERO) } ?: Duration.ZERO
    }
}

// RFC 9110, 8.8.3. An origin cannot turn a validator into a wildcard or a list of tags.
private val entityTag = Regex("""(?:W/)?"[!#-~\u0080-\u00ff]*"""")

// RFC 9111, 1.2.2. Saturate overflowing delta-seconds instead of treating them as zero.
private fun secondsValue(value: String): Duration? {
    if (value.isEmpty() || value.any { it !in '0'..'9' }) return null
    return (value.toLongOrNull() ?: Long.MAX_VALUE).seconds
}

// RFC 9110, 5.6.7. HTTP-date admits IMF-fixdate and both obsolete forms.
private val months = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]
private val standard = Regex("""[A-Z][a-z]{2}, (\d\d) ([A-Z][a-z]{2}) (\d{4}) (\d\d:\d\d:\d\d) GMT""")
private val obsolete = Regex("""[A-Z][a-z]+, (\d\d)-([A-Z][a-z]{2})-(\d\d) (\d\d:\d\d:\d\d) GMT""")
private val asctime = Regex("""[A-Z][a-z]{2} ([A-Z][a-z]{2}) ( [0-9]|\d\d) (\d\d:\d\d:\d\d) (\d{4})""")

internal fun httpDate(value: String, now: Instant): Instant? {
    fun date(year: String, month: String, day: String, time: String): Instant? {
        val number = months.indexOf(month) + 1
        if (number == 0) return null
        return Instant.parseOrNull("$year-${number.toString().padStart(2, '0')}-${day}T${time}Z")
    }
    standard.matchEntire(value)?.groupValues?.let { return date(it[3], it[2], it[1], it[4]) }
    asctime.matchEntire(value)?.groupValues?.let { return date(it[4], it[1], it[2].replace(' ', '0'), it[3]) }
    val parts = obsolete.matchEntire(value)?.groupValues ?: return null
    val current = now.toString().take(4).toIntOrNull() ?: return null
    val year = current / 100 * 100 + parts[3].toInt()
    val full = if (year > current + 50) year - 100 else year
    return date(full.toString(), parts[2], parts[1], parts[4])
}

private val metadata = Parts.Tuple7(
    Header.string("ETag").optional(), Header.string("Last-Modified").optional(),
    Header.string("Cache-Control").list(), Header.string("Expires").optional(),
    Header.string("Date").optional(), Header.string("Age").list(), Header.string("Vary").list(),
).transform(
    { CacheMetadata(it.first, it.second, it.third, it.fourth, it.fifth, it.sixth, it.seventh) },
    { Tuple7(it.tag, it.modified, it.control, it.expires, it.date, it.age, it.vary) },
)
