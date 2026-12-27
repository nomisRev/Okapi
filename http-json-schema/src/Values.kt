package http.jsonschema

import http.Constraint
import http.Doc
import http.MediaType
import http.Repetition
import http.Schema
import kotlinx.serialization.json.*

/**
 * Describe one value using the selected media type, with the preferred format as fallback.
 * For a framed stream this describes one payload. Counts on the stream belong to the envelope.
 */
fun JsonSchemas.describe(doc: Doc, direction: Direction, mediaType: MediaType? = null): JsonObject {
    if (doc.fields.isNotEmpty()) return describeFields(doc.fields, direction)
    val media = mediaType ?: doc.mediaTypes.firstOrNull()
    val schema = doc.mediaSchemas[media] ?: doc.schema
    val constraints = doc.mediaConstraints[media] ?: doc.wireConstraints ?: doc.constraints
    if (schema is Schema.Described && (doc.streamed ||
            constraints.isEmpty() && doc.default == null && doc.occurrences == null)) {
        return describe(schema, direction)
    }
    return value(schema, direction, constraints, doc.default, doc.occurrences)
}

/** Describe a record of named fields such as form parts or message headers. */
fun JsonSchemas.describeFields(fields: List<Doc>, direction: Direction): JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        for (field in fields) putJsonObject(field.name) {
            include(this, describe(field, direction))
            field.description?.let { put("description", it) }
        }
    }
    val required = fields.filter { it.required }
    if (required.isNotEmpty()) putJsonArray("required") { for (field in required) add(field.name) }
}

// JSON Schema Validation 2020-12, 6.2–6.4 and 9.2. Counts apply to the array, rules to each item.
private fun JsonSchemas.value(
    schema: Schema,
    direction: Direction,
    constraints: List<Constraint> = [],
    default: String? = null,
    occurrences: Repetition? = null,
): JsonObject {
    val array = schema as? Schema.Array
    val item = array?.items ?: schema
    val value = buildJsonObject {
        when (item) {
            is Schema.Primitive -> {
                put("type", item.type.name.lowercase())
                item.format?.let { put("format", it) }
                if (item.unsigned) put("minimum", 0)
            }
            is Schema.Enumeration -> {
                put("type", "string")
                put("enum", JsonArray(item.values.map { JsonPrimitive(it) }))
            }
            Schema.Binary -> put("format", "binary")
            is Schema.Described -> include(this, describe(item, direction))
            is Schema.Array -> include(this, value(item, direction))
            Schema.Any -> Unit
        }
        default?.let { item.literal(it) }?.let { put("default", it) }
        applyConstraints(constraints)
    }
    val count = occurrences
    if (count == null && array == null) return value
    return buildJsonObject {
        put("type", "array")
        put("items", value)
        if (array?.unique == true || count?.distinct == true) put("uniqueItems", true)
        count?.min?.takeIf { it > 0 }?.let { put("minItems", it) }
        count?.max?.let { put("maxItems", it) }
    }
}

/** Convert one rendered scalar to its JSON value, preserving the declared type and numeric precision. */
fun Schema.literal(text: String): JsonPrimitive? = when ((this as? Schema.Primitive)?.type) {
    Schema.Type.Integer, Schema.Type.Number -> number(text)
    Schema.Type.Boolean -> text.toBooleanStrictOrNull()?.let { JsonPrimitive(it) }
    else -> JsonPrimitive(text)
}

// Parse the literal without rounding through Double (in particular ULong.MAX_VALUE).
private val numeric = Regex("""-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?""")
private fun number(text: String): JsonPrimitive? =
    if (numeric.matches(text)) Json.parseToJsonElement(text).jsonPrimitive else null

/** Apply the constraints that can be expressed on a JSON value. */
fun JsonObjectBuilder.applyConstraints(constraints: List<Constraint>) {
    val patterns = constraints.filterIsInstance<Constraint.Pattern>()
    if (patterns.size == 1) put("pattern", patterns.single().source)
    if (patterns.size > 1) putJsonArray("allOf") {
        for (pattern in patterns) addJsonObject { put("pattern", pattern.source) }
    }
    for (constraint in constraints) when (constraint) {
        is Constraint.Bounds<*> -> {
            constraint.min?.let { number(it.toString()) }?.let { put("minimum", it) }
            constraint.max?.let { number(it.toString()) }?.let { put("maximum", it) }
        }
        is Constraint.Length -> {
            put("minLength", constraint.min)
            constraint.max?.let { put("maxLength", it) }
        }
        is Constraint.Size -> {
            put("minItems", constraint.min)
            constraint.max?.let { put("maxItems", it) }
        }
        else -> Unit
    }
}
