package http.asyncapi

import http.*
import http.docs.ApiInfo
import http.docs.DocumentOperation
import http.docs.serverPath
import http.jsonschema.*
import kotlinx.serialization.json.*

/**
 * Describe JSON lines, server-sent JSON events and typed WebSockets from the server's perspective.
 * Other HTTP operations are ignored. [serverPrefix] is the decoded public mount path.
 */
fun asyncApi(
    info: ApiInfo,
    operations: List<Operation>,
    servers: List<Origin> = [],
    serverPrefix: String = "",
): JsonObject {
    val document = Document(servers.distinct(), serverPath(serverPrefix))
    for (operation in operations) document.add(DocumentOperation(operation))
    return document.json(info)
}

fun asyncApiJson(
    info: ApiInfo,
    operations: List<Operation>,
    servers: List<Origin> = [],
    json: Json = Json { prettyPrint = true },
    serverPrefix: String = "",
): String = json.encodeToString(JsonObject.serializer(), asyncApi(info, operations, servers, serverPrefix))

internal fun ref(path: String) = buildJsonObject { put("\$ref", "#/$path") }

private class Document(private val origins: List<Origin>, private val prefix: String) {
    // AsyncAPI 3.1, Schema Object, a superset of JSON Schema Draft 7.
    private val schemas = JsonSchemas(Draft.Draft07, referenceTo = { "#/components/schemas/$it" })
    private val security = SecuritySchemes()
    private val servers = linkedMapOf<String, JsonObject>()
    private val channels = linkedMapOf<String, JsonObject>()
    private val operations = linkedMapOf<String, JsonObject>()
    private val ids = mutableSetOf<String>()

    fun add(op: DocumentOperation) {
        val sides = op.sides()
        if (sides.isEmpty()) return
        val id = op.id
        require(id == componentName(id) && ids.add(id)) { "Invalid or duplicate AsyncAPI id '$id'. Set documented(id = …)." }
        val payloads = sides.groupBy { schemas.payload(it) }
        val split = payloads.keys.withIndex().any { [index, a] ->
            payloads.keys.drop(index + 1).any { b -> !schemas.disjoint(a, b) }
        }
        val severalResponses = sides.count { it.action == "send" } > 1
        val messages = linkedMapOf<String, JsonObject>()
        for ([payload, group] in payloads) {
            val base = payload.component ?: "message"
            val name = componentName(base, messages.keys)
            val message = payload.message(group, op.http.documentation)
            val channel = if (split) "${id}_$name" else id
            if (split) channel(op, channel, mapOf(name to message))
            messages[name] = message
            for (side in group) {
                val suffix = if (severalResponses && side.status != null) "_${side.status.code}" else ""
                val key = "${id}_${side.action}$suffix"
                require(key !in operations) { "Duplicate AsyncAPI operation '$key'." }
                operations[key] = op.operation(side, channel, name, schemas, security)
            }
        }
        if (!split) channel(op, id, messages)
    }

    private fun channel(op: DocumentOperation, key: String, messages: Map<String, JsonObject>) {
        require(key !in channels) { "Duplicate AsyncAPI channel '$key'. Set documented(id = …)." }
        val socket = op.socket != null
        val address = (if (origins.isEmpty()) prefix else "") + op.http.path.template
        channels[key] = buildJsonObject {
            put("address", address)
            if (origins.isNotEmpty()) putJsonArray("servers") {
                for ([index, origin] in origins.withIndex()) {
                    val base = if (socket) "socket" else "http"
                    val name = if (index == 0) base else "$base${index + 1}"
                    if (name !in servers) servers[name] = origin.server(socket, prefix)
                    add(ref("servers/$name"))
                }
            }
            op.channelFields(this, schemas)
            put("messages", JsonObject(messages))
        }
    }

    fun json(info: ApiInfo) = buildJsonObject {
        put("asyncapi", "3.1.0")
        put("info", info.json())
        if (servers.isNotEmpty()) put("servers", JsonObject(servers))
        put("channels", JsonObject(channels))
        put("operations", JsonObject(operations))
        val definitions = schemas.definitions()
        val schemes = security.components()
        if (definitions.isNotEmpty() || schemes.isNotEmpty()) putJsonObject("components") {
            if (definitions.isNotEmpty()) put("schemas", definitions)
            if (schemes.isNotEmpty()) put("securitySchemes", schemes)
        }
    }
}

// AsyncAPI 3.1, Server Object. An Origin can serve HTTP streams and accept WebSocket upgrades.
private fun Origin.server(socket: Boolean, prefix: String) = buildJsonObject {
    put("host", authority)
    val protocol = if (socket) "ws" else "http"
    put("protocol", if (secure) protocol + "s" else protocol)
    if (prefix.isNotEmpty()) put("pathname", prefix)
}
