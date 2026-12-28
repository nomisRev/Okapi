package http.cache

import kotlin.time.Instant

// RFC 9110, 5.6.7. HTTP-date admits IMF-fixdate and both obsolete forms.
private val months = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"]
private val standard = Regex("""(?:Sun|Mon|Tue|Wed|Thu|Fri|Sat), (\d\d) ([A-Z][a-z]{2}) (\d{4}) (\d\d:\d\d:\d\d) GMT""")
private val obsolete = Regex("""(?:Sunday|Monday|Tuesday|Wednesday|Thursday|Friday|Saturday), (\d\d)-([A-Z][a-z]{2})-(\d\d) (\d\d:\d\d:\d\d) GMT""")
private val asctime = Regex("""(?:Sun|Mon|Tue|Wed|Thu|Fri|Sat) ([A-Z][a-z]{2}) ( [0-9]|\d\d) (\d\d:\d\d:\d\d) (\d{4})""")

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

private val weekdays = ["Thu", "Fri", "Sat", "Sun", "Mon", "Tue", "Wed"]

// RFC 9110, 5.6.7. The Unix epoch began on Thursday. Round down even before 1970.
internal fun Instant.httpDate(): String {
    val iso = toString()
    require(iso[4] == '-') { "HTTP dates require a four-digit year" }
    val day = weekdays[epochSeconds.floorDiv(86400L).mod(7)]
    val month = months[iso.substring(5, 7).toInt() - 1]
    return "$day, ${iso.substring(8, 10)} $month ${iso.take(4)} ${iso.substring(11, 19)} GMT"
}
