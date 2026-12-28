package probe

import http.*
import http.jsonschema.*
import kotlinx.serialization.json.*

// An application describes its own actions, from the server's perspective.
// One stream per direction in the HTTP probe. Duplex sockets have explicit message codecs.
private class Side(val action: String, val doc: Doc, val status: Status? = null) {
    val direction = if (action == "receive") Direction.Decode else Direction.Encode
}

private fun Operation.endpoint() = when (this) {
    is Endpoint<*, *, *> -> this
    is Given<*, *, *, *> -> endpoint
    is Secured<*, *, *, *> -> endpoint
}

private fun Operation.streams(): List<Side> = buildList {
    val ep = endpoint()
    fun framed(doc: Doc) = doc.location == In.Body && doc.streamed && doc.schema is Schema.Described
    ep.input.docs.singleOrNull(::framed)?.let { add(Side("receive", it)) }
    for (case in ep.output.cases) case.docs.singleOrNull(::framed)?.let { add(Side("send", it, case.status)) }
    require(count { it.action == "send" } <= 1) { "Select one streamed success case in this probe." }
}

private fun ref(path: String) = buildJsonObject { put("\$ref", "#/$path") }

// AsyncAPI 3.1 Message Example Object. Drop the HTTP sequence and event envelope.
private fun Side.examples(op: Operation) = buildJsonArray {
    if (!doc.streamed) return@buildJsonArray
    for (sample in op.documentation.examples) {
        if (sample.status != status || sample.mediaType !in doc.mediaTypes) continue
        for ([index, item] in requireNotNull(sample.body).jsonArray.withIndex()) addJsonObject {
            put("name", "${sample.name}-${index + 1}")
            put("payload", if (doc.eventDataType == null) item
                else Json.parseToJsonElement(item.jsonObject.getValue("data").jsonPrimitive.content))
        }
    }
}

private fun Operation.inputs() = endpoint().input.docs + when (this) {
    is Given<*, *, *, *> -> part.docs
    is Secured<*, *, *, *> -> security.parameters
    is Endpoint<*, *, *> -> emptyList()
}

private fun Operation.key() = documentation.id ?: method.name.lowercase() +
    path.template.split(Regex("[^A-Za-z0-9]+")).joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }

private class Document {
    val schemas = JsonSchemas(Draft.Draft07, referenceTo = { "#/components/schemas/$it" })
    val channels = linkedMapOf<String, JsonObject>()
    val operations = linkedMapOf<String, JsonObject>()
    var bearer = false

    fun add(op: Operation, sides: List<Side>, socket: Boolean) {
        val key = op.key()
        require(key.matches(Regex("[A-Za-z0-9._-]+")) && key !in channels) { "Invalid or duplicate channel $key" }
        val fields = op.inputs()
        val path = fields.filter { it.location == In.Path }
        val query = fields.filter { it.location == In.Query }
        val metadata = op.documentation
        val messages = linkedMapOf<String, JsonObject>()
        for (side in sides) {
            require((side.doc.schema as? Schema.Described)?.format is Json)
            val payload = schemas.describe(side.doc, side.direction)
            val message = buildJsonObject {
                put("contentType", "application/json")
                put("payload", payload)
                val examples = side.examples(op)
                if (examples.isNotEmpty()) put("examples", examples)
            }
            // An echo socket can share one message. Distinct schemas still need a disjointness check.
            val base = payload["\$ref"]?.jsonPrimitive?.content?.substringAfterLast('/') ?: "message"
            val name = messages.entries.firstOrNull { it.value == message }?.key ?: componentName(base, messages.keys)
            require(messages.none { [k, m] -> k != name && m["payload"] == payload }) {
                "The same payload has different examples. Decide how to combine them before publishing."
            }
            messages[name] = message
            val id = "${key}_${side.action}"
            require(id !in operations)
            operations[id] = buildJsonObject {
                put("action", side.action)
                put("channel", ref("channels/$key"))
                putJsonArray("messages") { add(ref("channels/$key/messages/$name")) }
                metadata.summary?.let { put("summary", it) }
                metadata.description?.let { put("description", it) }
                if (metadata.tags.isNotEmpty()) putJsonArray("tags") {
                    for (tag in metadata.tags) addJsonObject { put("name", tag) }
                }
                if (op is Secured<*, *, *, *>) {
                    require(op.security.scheme == Bearer && op.security.required)
                    bearer = true
                    putJsonArray("security") { add(ref("components/securitySchemes/bearer")) }
                }
                if (!socket) putJsonObject("bindings") {
                    putJsonObject("http") {
                        put("method", op.method.name)
                        put("bindingVersion", "0.3.0")
                        if (query.isNotEmpty()) put("query", schemas.describeFields(query, Direction.Decode))
                    }
                }
            }
        }
        channels[key] = buildJsonObject {
            put("address", op.path.template)
            putJsonArray("servers") { add(ref(if (socket) "servers/socket" else "servers/http")) }
            if (path.isNotEmpty()) putJsonObject("parameters") {
                for (field in path) putJsonObject(field.name) {
                    field.description?.let { put("description", it) }
                    val values = metadata.examples.filter { it.status == null }.flatMap { it.values(field) }
                    if (values.isNotEmpty()) putJsonArray("examples") { for (value in values) add(value) }
                }
            }
            if (socket) putJsonObject("bindings") {
                putJsonObject("ws") {
                    put("method", "GET")
                    put("bindingVersion", "0.1.0")
                }
            }
            put("messages", JsonObject(messages))
        }
    }
}

fun asyncApi(origin: Origin, operations: List<Operation>, sockets: List<SocketContract<*, *, *, *>> = []): JsonObject {
    val doc = Document()
    for (operation in operations) {
        val sides = operation.streams()
        if (sides.isNotEmpty()) doc.add(operation, sides, false)
    }
    for (socket in sockets) doc.add(socket.handshake, [Side("receive", socket.incoming), Side("send", socket.outgoing)], true)
    return buildJsonObject {
        put("asyncapi", "3.1.0")
        putJsonObject("info") { put("title", "Library"); put("version", "1") }
        putJsonObject("servers") {
            for ([name, protocol] in ["http" to "http", "socket" to "ws"]) putJsonObject(name) {
                put("host", origin.authority)
                put("protocol", if (origin.secure) protocol + "s" else protocol)
                put("pathname", "/team/api")
            }
        }
        put("channels", JsonObject(doc.channels))
        put("operations", JsonObject(doc.operations))
        putJsonObject("components") {
            put("schemas", doc.schemas.definitions())
            if (doc.bearer) putJsonObject("securitySchemes") {
                putJsonObject("bearer") { put("type", "http"); put("scheme", "bearer") }
            }
        }
    }
}
