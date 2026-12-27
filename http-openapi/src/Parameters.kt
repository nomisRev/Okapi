package http.openapi

import http.Doc
import http.In
import http.jsonschema.*
import kotlinx.serialization.json.*

// OpenAPI 3.2, 4.12.2. These header parameters would be ignored by consumers.
private val IGNORED: Set<String> = ["accept", "content-type", "authorization"]

internal fun Doc.isParameter(): Boolean = when (location) {
    In.Header -> name.lowercase() !in IGNORED
    In.Path, In.Query, In.Cookie -> true
    else -> false
}

internal fun Doc.parameter(schemas: JsonSchemas) = buildJsonObject {
    put("name", name)
    put("in", location.name.lowercase())
    put("required", required)
    description?.let { put("description", it) }
    put("schema", schemas.describe(this@parameter, Direction.Decode))
}
