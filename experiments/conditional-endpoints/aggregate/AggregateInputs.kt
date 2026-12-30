package aggregate

import http.Parts
import http.cache.EntityTags
import http.cache.experiment.aggregate.WriteConditions
import products.NewProduct

@Parts
data class RequiredEdit(val id: Long, val conditions: WriteConditions<EntityTags>, val body: NewProduct)

@Parts
data class OptionalEdit(val id: Long, val conditions: WriteConditions<EntityTags?>, val body: NewProduct)
