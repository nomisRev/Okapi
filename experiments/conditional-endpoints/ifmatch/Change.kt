package writes

import http.Parts
import http.cache.EntityTags
import http.cache.experiment.write.IfMatch
import products.NewProduct

@Parts
data class Change(
    val id: Long,
    val expected: IfMatch,
    val body: NewProduct,
    val excluded: EntityTags? = null,
)
