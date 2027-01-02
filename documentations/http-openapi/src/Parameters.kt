package http.openapi

import http.Doc
import http.In
import http.MessageExample
import http.Schema
import http.jsonschema.*
import kotlinx.serialization.json.*

// OpenAPI 3.2, 4.12.2. These header parameters would be ignored by consumers.
private val IGNORED: Set<String> = ["accept", "content-type", "authorization"]

internal fun Doc.isParameter(): Boolean = when (location) {
    In.Header -> name.lowercase() !in IGNORED
    In.Path, In.Query, In.Cookie -> true
    else -> false
}

internal fun Doc.parameter(schemas: JsonSchemas, requests: List<MessageExample>) = buildJsonObject {
    put("name", name)
    put("in", location.name.lowercase())
    put("required", required)
    description?.let { put("description", it) }
    put("schema", schemas.describe(this@parameter, Direction.Decode))
    examples(requests, this@parameter)
}

internal fun JsonObjectBuilder.examples(messages: List<MessageExample>, field: Doc) =
    examples(messages) { it.literal(field) }

internal fun MessageExample.literal(field: Doc): JsonElement? {
    val values = values(field)
    if (values.isEmpty()) return null
    val array = field.schema as? Schema.Array
    val item = array?.items ?: field.schema
    val literals = values.map { requireNotNull(item.literal(it)) { "Invalid example '$name' for ${field.name}." } }
    return if (array != null || field.occurrences != null) JsonArray(literals) else literals.single()
}

// OpenAPI 3.2, 4.19.1. A dataValue is the value before parameter or media type serialization.
internal inline fun JsonObjectBuilder.examples(
    messages: List<MessageExample>, body: Boolean = false, value: (MessageExample) -> JsonElement?,
) {
    if (messages.isEmpty()) return
    val examples = buildJsonObject {
        for (message in messages) {
            val data = value(message) ?: continue
            putJsonObject(message.name) {
                put("dataValue", data)
                if (body) message.serializedValue?.let { put("serializedValue", it) }
            }
        }
    }
    if (examples.isNotEmpty()) put("examples", examples)
}
