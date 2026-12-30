package http.cache.experiment.write

import http.*
import http.cache.*
import kotlin.time.Clock
import kotlin.time.Instant

// RFC 9110, 13.1.4. A repeated or invalid date is ignored, even when present.
fun ifUnmodifiedSince(clock: Clock = Clock.System): Part<Instant?, InRequest> {
    val name = "If-Unmodified-Since"
    return PartOf(
        Header.string(name).optional().docs,
        { message -> message.headers.all(name).singleOrNull()?.let { httpDate(it, clock.now()) } },
        { date, out -> if (date != null) out.headers.add(name, date.httpDate()) },
    )
}
