package fixed

import http.Parts
import http.cache.*
import kotlin.time.Instant
import products.NewProduct

// RFC 9110, 13.2.2. A required If-Match always supersedes If-Unmodified-Since.
@Parts
data class RequiredMatch(val ifMatch: EntityTags, val ifNoneMatch: EntityTags? = null) {
    constructor(tag: EntityTag) : this(EntityTags(tag))

    fun allowsWrite(current: Validators?) =
        Conditions(ifMatch = ifMatch, ifNoneMatch = ifNoneMatch).allowsWrite(current)
}

@Parts
data class WriteConditions(
    val ifMatch: EntityTags? = null,
    val ifNoneMatch: EntityTags? = null,
    val ifUnmodifiedSince: Instant? = null,
) {
    // Alternate client spelling. The inferred result belongs to the required endpoint.
    companion {
        fun matching(tag: EntityTag): RequiredMatch = RequiredMatch(tag)
    }

    fun allowsWrite(current: Validators?) =
        Conditions(ifMatch = ifMatch, ifNoneMatch = ifNoneMatch, ifUnmodifiedSince = ifUnmodifiedSince)
            .allowsWrite(current)
}

@Parts
data class Rename(val id: Long, val conditions: RequiredMatch, val body: NewProduct)

@Parts
data class Edit(val id: Long, val conditions: WriteConditions, val body: NewProduct)
