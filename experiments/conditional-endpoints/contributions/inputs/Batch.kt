package contributions

import http.Parts
import http.cache.EntityTags
import products.NewProduct

@Parts
data class Batch(val expected: EntityTags, val excluded: EntityTags, val count: Int, val product: NewProduct)
