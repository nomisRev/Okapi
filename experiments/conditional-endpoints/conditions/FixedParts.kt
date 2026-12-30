package fixed

import http.*
import http.cache.experiment.write.*

// The header names and requiredness are wired once. Callers supply only the values.
fun requiredMatch() = Parts.RequiredMatch(
    ifMatch = ifMatch(),
    ifNoneMatch = ifNoneMatch().optional(),
)

fun writeConditions() = WriteConditionsPart()

// Prototype the modifier without making it available on arbitrary request parts.
class WriteConditionsPart internal constructor() : Part<WriteConditions, InRequest> by Parts.WriteConditions(
    ifMatch = ifMatch().optional(),
    ifNoneMatch = ifNoneMatch().optional(),
    ifUnmodifiedSince = ifUnmodifiedSince(),
) {
    fun requireIfMatch() = requiredMatch()
}
