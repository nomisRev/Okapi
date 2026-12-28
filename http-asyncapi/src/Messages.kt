package http.asyncapi

import http.*
import http.docs.DocumentOperation
import http.jsonschema.*
import kotlinx.serialization.json.*

// AsyncAPI 3.1, Operation Object. Actions describe the application serving the endpoint.
internal class Side(val action: String, val doc: Doc, val status: Status? = null) {
    val direction = if (action == "receive") Direction.Decode else Direction.Encode
}

internal fun DocumentOperation.sides(): List<Side> = buildList {
    socket?.let {
        add(Side("receive", it.incoming))
        add(Side("send", it.outgoing))
        return@buildList
    }
    fun framed(doc: Doc) = doc.location == In.Body && doc.streamed && (doc.schema as? Schema.Described)?.format is Json
    inputs.singleOrNull(::framed)?.let { add(Side("receive", it)) }
    for (case in endpoint.output.cases) {
        case.docs.singleOrNull(::framed)?.let { add(Side("send", it, case.status)) }
    }
}

internal data class Payload(val contentType: String, val schema: JsonObject?, val extensions: JsonObject) {
    // Draft 7 puts a constrained reference inside allOf so that siblings still apply.
    val component: String? get() {
        val direct = schema?.get("\$ref")
        val wrapped = schema?.get("allOf")?.jsonArray?.singleOrNull()?.jsonObject?.get("\$ref")
        return (direct ?: wrapped)?.jsonPrimitive?.content?.substringAfterLast('/')
    }
}

internal fun JsonSchemas.payload(side: Side): Payload {
    val doc = side.doc
    val media = if (doc.streamed) doc.eventDataType ?: MediaType.Application.Json else doc.mediaTypes.single()
    val representation = bodySchema(doc, side.direction)
    val source = representation.protobuf
    val schema = when {
        // AsyncAPI 3.1, Multi Format Schema Object. Inline the native source as text.
        source != null -> buildJsonObject {
            put("schemaFormat", "application/vnd.google.protobuf;version=2")
            put("schema", source)
        }
        doc.schema == Schema.Binary || doc.schema == Schema.Any || representation.warning != null -> null
        else -> representation.schema
    }
    return Payload(media.text, schema, buildJsonObject {
        representation.byteBounds(this)
        representation.warning?.let { put("x-schema-warning", it) }
    })
}

// AsyncAPI 3.1, Message and Message Example Objects. Each event supplies its data, without the SSE envelope.
internal fun Payload.message(sides: List<Side>, metadata: Documentation) = buildJsonObject {
    put("contentType", contentType)
    for ([key, value] in extensions) put(key, value)
    schema?.let { put("payload", it) }
    sides.mapNotNull { it.doc.description }.distinct().singleOrNull()?.let { put("description", it) }
    val examples = linkedMapOf<String, JsonElement>()
    for (side in sides) {
        if (!side.doc.streamed) continue
        for (sample in metadata.examples) {
            if (sample.status != side.status || sample.mediaType !in side.doc.mediaTypes) continue
            for ([index, item] in requireNotNull(sample.body).jsonArray.withIndex()) {
                val value = if (side.doc.eventDataType == null) item
                    else Json.parseToJsonElement(item.jsonObject.getValue("data").jsonPrimitive.content)
                val base = componentName("${sample.name}-${index + 1}")
                if (examples[base] != value) examples[componentName(base, examples.keys)] = value
            }
        }
    }
    if (examples.isNotEmpty()) putJsonArray("examples") {
        for ([name, value] in examples) addJsonObject {
            put("name", name)
            put("payload", value)
        }
    }
}

// AsyncAPI 3.1, Channel Object. Every message must match exactly one entry. Only combine
// distinct contracts on one channel when the generated schemas prove they cannot overlap.
internal fun JsonSchemas.disjoint(left: Payload, right: Payload): Boolean {
    fun resolve(payload: Payload) = payload.component?.let { definitions().getValue(it).jsonObject } ?: payload.schema
    val a = resolve(left) ?: return false
    val b = resolve(right) ?: return false
    val first = (a["type"] as? JsonPrimitive)?.content ?: return false
    val second = (b["type"] as? JsonPrimitive)?.content ?: return false
    val numeric: Set<String> = ["number", "integer"]
    if (first != second) return first !in numeric || second !in numeric
    if (first != "object") return false
    fun excludes(closed: JsonObject, other: JsonObject): Boolean =
        closed["additionalProperties"] == JsonPrimitive(false) &&
            other["required"]?.jsonArray?.any { it.jsonPrimitive.content !in closed["properties"]?.jsonObject.orEmpty() } == true
    return excludes(a, b) || excludes(b, a)
}
