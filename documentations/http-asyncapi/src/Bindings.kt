package http.asyncapi

import http.*
import http.Method.*
import http.docs.DocumentOperation
import http.jsonschema.*
import kotlinx.serialization.json.*

internal fun DocumentOperation.channelFields(channel: JsonObjectBuilder, schemas: JsonSchemas) = with(channel) {
    // AsyncAPI 3.1, Parameter Object. Address parameters and examples are strings.
    val path = inputs.filter { it.location == In.Path }
    if (path.isNotEmpty()) putJsonObject("parameters") {
        for (field in path) putJsonObject(field.name) {
            field.description?.let { put("description", it) }
            field.default?.let { put("default", it) }
            (field.schema as? Schema.Enumeration)?.let { putJsonArray("enum") { for (value in it.values) add(value) } }
            val values = http.documentation.examples.filter { it.status == null }.flatMap { it.values(field) }.distinct()
            if (values.isNotEmpty()) putJsonArray("examples") { for (value in values) add(value) }
        }
    }
    // WebSockets binding 0.1.0, Channel Binding Object. Describe the opening GET.
    if (socket != null) putJsonObject("bindings") {
        putJsonObject("ws") {
            put("method", "GET")
            put("bindingVersion", "0.1.0")
            fields("query", In.Query, schemas, inputs)
            fields("headers", In.Header, schemas, inputs)
        }
    }
}

private fun JsonObjectBuilder.fields(key: String, location: In, schemas: JsonSchemas, inputs: List<Doc>) {
    val fields = inputs.filter { it.location == location }
    if (fields.isNotEmpty()) put(key, schemas.describeFields(fields, Direction.Decode))
}

private val httpMethods: Set<Method> = [GET, POST, PUT, PATCH, DELETE, HEAD, OPTIONS, CONNECT, TRACE]

internal fun DocumentOperation.operation(
    side: Side, channel: String, name: String, schemas: JsonSchemas, security: SecuritySchemes,
) = buildJsonObject {
    // AsyncAPI 3.1, Operation Object. Messages reference entries on this channel.
    put("action", side.action)
    put("channel", ref("channels/$channel"))
    putJsonArray("messages") { add(ref("channels/$channel/messages/$name")) }
    val metadata = http.documentation
    metadata.summary?.let { put("summary", it) }
    metadata.description?.let { put("description", it) }
    if (metadata.tags.isNotEmpty()) putJsonArray("tags") {
        for (tag in metadata.tags) addJsonObject { put("name", tag) }
    }
    if (metadata.deprecated) put("x-deprecated", true)
    secured?.let { op ->
        // An optional credential must not become a mandatory security requirement.
        putJsonArray(if (op.security.required) "security" else "x-optional-security") { add(security.reference(op)) }
    }
    // HTTP binding 0.3.0, Operation Binding Object. A streamed response is not a correlated reply.
    if (socket == null) putJsonObject("bindings") {
        putJsonObject("http") {
            if (http.method in httpMethods) put("method", http.method.name)
            put("bindingVersion", "0.3.0")
            fields("query", In.Query, schemas, inputs)
        }
    }
}
