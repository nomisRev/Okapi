package http.jwt

import io.github.nomisrev.jwt.Jwks
import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Only metadata belonging to this issuer's last accepted representation is carried to the next request. */
internal class Metadata(
    val tag: String?, val modified: String?, val control: List<String>, val expires: String?,
    val date: String?, val age: List<String>, val vary: List<String>,
) {
    // RFC 9111, 4.3.4. A strong response validator needs a strong match. For a weak tag compare opaque values.
    fun matches(response: Metadata): Boolean {
        val candidate = response.tag
        if (candidate != null) return tag != null && if (candidate.startsWith("W/"))
            tag.removePrefix("W/") == candidate.removePrefix("W/") else tag == candidate
        return tag == null && modified != null && modified == response.modified
    }

    // RFC 9111, 3.2 and 4.3.4. Absent fields on 304 retain their old values. Age this exchange independently.
    fun updated(old: Metadata?, now: Instant): Metadata = Metadata(
        (tag ?: old?.tag)?.takeIf { entityTag.matches(it) },
        (modified ?: old?.modified)?.takeIf { httpDate(it, now) != null },
        control.ifEmpty { old?.control.orEmpty() }, expires ?: old?.expires, date, age, vary.ifEmpty { old?.vary.orEmpty() },
    )

    fun update(body: JsonObject?, sent: Instant, received: Instant, refresh: Duration, next: Jwks.Source): Jwks.Update {
        // RFC 9111, 4.2.3 and 5.1. Do not start a new trust interval on an intermediary's cache hit.
        val generated = date?.let { httpDate(it, received) } ?: received
        val delay = (received - sent).coerceAtLeast(Duration.ZERO)
        val corrected = maxOf(received - generated, (age.firstOrNull()?.let(::secondsValue) ?: Duration.ZERO) + delay)
        val lifetime = lifetime(generated) ?: refresh
        // RFC 9111, 5.2.2.2 and 6. The application keeps parsed keys on no-cache. A mandatory
        // validation at expiry also closes the fallback path during a failed or concurrent refresh.
        val strict = control.any { it.equals("must-revalidate", ignoreCase = true) }
        val single = "*" in vary || control.any { it.equals("no-store", ignoreCase = true) } ||
            (strict && lifetime == Duration.ZERO)
        return Jwks.Update(
            body, next = next, validatedAt = received - corrected,
            refreshAfter = if (lifetime > Duration.ZERO) lifetime else refresh,
            validFor = if (strict && lifetime > Duration.ZERO) lifetime else Duration.INFINITE,
            retain = !single,
        )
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
