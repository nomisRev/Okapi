package individual

import http.Parts
import http.cache.EntityTags
import kotlin.time.Instant
import products.NewProduct

@Parts
data class Edit(
    val id: Long,
    val body: NewProduct,
    val expected: EntityTags? = null,
    val excluded: EntityTags? = null,
    val unmodifiedSince: Instant? = null,
)
