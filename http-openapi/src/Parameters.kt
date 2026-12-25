package http.openapi

import http.Constraint
import http.Doc
import http.In
import http.Schema
import kotlinx.serialization.json.*

// OpenAPI 3.2, 4.12.2. These header parameters would be ignored by consumers.
private val IGNORED: Set<String> = ["accept", "content-type", "authorization"]

internal fun Doc.isParameter(): Boolean = when (location) {
    In.Header -> name.lowercase() !in IGNORED
    In.Path, In.Query, In.Cookie -> true
    else -> false
}

internal fun Doc.parameter() = buildJsonObject {
    put("name", name)
    put("in", location.name.lowercase())
    put("required", required)
    description?.let { put("description", it) }
    put("schema", valueSchema())
}

// JSON Schema Validation 2020-12, 6.2–6.4 and 9.2. Counts apply to the array, rules to each item.
internal fun Doc.valueSchema(): JsonObject {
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
            else -> Unit
        }
        default?.let { text ->
            val literal = when ((item as? Schema.Primitive)?.type) {
                Schema.Type.Integer, Schema.Type.Number -> number(text)
                Schema.Type.Boolean -> text.toBooleanStrictOrNull()?.let { JsonPrimitive(it) }
                else -> JsonPrimitive(text)
            }
            if (literal != null) put("default", literal)
        }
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

// Parse the literal without rounding through Double (in particular ULong.MAX_VALUE).
private val numeric = Regex("""-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?""")
private fun number(text: String): JsonPrimitive? =
    if (numeric.matches(text)) Json.parseToJsonElement(text).jsonPrimitive else null

internal fun JsonObjectBuilder.applyConstraints(constraints: List<Constraint>) {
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
