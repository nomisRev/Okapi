package http.cache.experiment.aggregate

import http.*
import http.cache.*
import http.cache.experiment.write.ifNoneMatch
import http.cache.experiment.write.ifUnmodifiedSince
import kotlin.time.Clock
import kotlin.time.Instant

/** M is EntityTags for a required If-Match, EntityTags? for an optional one. */
class WriteConditions<out M : EntityTags?>(
    val ifMatch: M,
    val ifNoneMatch: EntityTags? = null,
    val ifUnmodifiedSince: Instant? = null,
) {
    private val fields = Conditions(ifMatch, ifUnmodifiedSince, ifNoneMatch)

    fun allowsWrite(current: Validators?): Boolean = fields.allowsWrite(current)
}

/** The supplied part decides requiredness for both the client and the server. */
fun <M : EntityTags?> conditions(
    ifMatch: Part<M, InRequest>,
    clock: Clock = Clock.System,
): Part<WriteConditions<M>, InRequest> {
    // A Part describes its field name at run time. The type alone also accepts ifNoneMatch().
    val field = ifMatch.docs.single()
    require(field.location == In.Header && field.name.equals("If-Match", ignoreCase = true))
    return Parts.Triple(ifMatch, ifNoneMatch().optional(), ifUnmodifiedSince(clock)).transform(
        { [expected, excluded, date] -> WriteConditions(expected, excluded, date) },
        { Triple(it.ifMatch, it.ifNoneMatch, it.ifUnmodifiedSince) },
    )
}
