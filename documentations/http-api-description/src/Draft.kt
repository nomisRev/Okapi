package http.jsonschema

import http.Doc
import http.MediaType
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.*

/** Which side of a serializer the schema describes. */
enum class Direction { Decode, Encode }

// JSON Schema 2020-12 Core 8.2.4 and 10.3.1. Draft 7 Validation 6.4 and 9.
enum class Draft(
    internal val uri: String,
    internal val definitions: String,
    internal val prefix: String,
    internal val rest: String,
) {
    Draft07("http://json-schema.org/draft-07/schema#", "definitions", "items", "additionalItems"),
    Draft202012("https://json-schema.org/draft/2020-12/schema", "\$defs", "prefixItems", "items"),
}

/** A self-contained JSON Schema including any definitions referenced by [serializer]. */
fun jsonSchema(
    serializer: KSerializer<*>,
    direction: Direction,
    json: Json = Json,
    draft: Draft = Draft.Draft202012,
): JsonObject = standalone(draft) { describe(serializer, direction, json) }

/** A self-contained schema for one HTTP value, or one item of a framed stream. */
fun jsonSchema(
    doc: Doc,
    direction: Direction,
    mediaType: MediaType? = null,
    draft: Draft = Draft.Draft202012,
): JsonObject = standalone(draft) { describe(doc, direction, mediaType) }

private inline fun standalone(draft: Draft, root: JsonSchemas.() -> JsonObject): JsonObject {
    val schemas = JsonSchemas(draft)
    val schema = schemas.root()
    val definitions = schemas.definitions()
    return buildJsonObject {
        put("\$schema", draft.uri)
        schemas.include(this, schema)
        if (definitions.isNotEmpty()) put(draft.definitions, definitions)
    }
}

// Draft 7 Core 8.3. All siblings of a reference are ignored. Put the reference
// under allOf when the enclosing object also carries constraints or metadata.
internal fun JsonSchemas.include(builder: JsonObjectBuilder, schema: JsonObject) {
    if (draft == Draft.Draft07 && "\$ref" in schema) builder.putJsonArray("allOf") { add(schema) }
    else for ((key, value) in schema) builder.put(key, value)
}
