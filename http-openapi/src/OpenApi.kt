package http.openapi

import http.Endpoint
import http.Given
import http.In
import http.Method
import http.Method.*
import http.Operation
import http.Origin
import http.Request
import http.Secured
import http.target
import http.jsonschema.Direction
import http.jsonschema.JsonSchemas
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

class ApiInfo(val title: String, val version: String, val description: String? = null)

/**
 * Describe the parameters, bodies, responses and security of [operations] in OpenAPI 3.2.
 * [serverPrefix] is the decoded public path stripped by a proxy, e.g. `/team/api`.
 * It applies to every origin in [servers], or to the document's own origin when the list is empty.
 * Duplicate method/path pairs, equivalent templates with different capture names and duplicate
 * operation IDs are rejected when the document is built.
 */
fun openApi(
    info: ApiInfo,
    operations: List<Operation>,
    servers: List<Origin> = [],
    serverPrefix: String = "",
): JsonObject = buildJsonObject {
    // OpenAPI 3.2, 4.1, 4.2 and 4.5.
    put("openapi", "3.2.0")
    putJsonObject("info") {
        put("title", info.title)
        put("version", info.version)
        info.description?.let { put("description", it) }
    }
    // OpenAPI 3.2, 4.5.1 and 4.8.2. Append the path template to the server URL.
    val segments = pathWords(serverPrefix)
    val prefix = if (segments.isEmpty()) "" else Request(GET, segments).target()
    if (servers.isNotEmpty() || prefix.isNotEmpty()) putJsonArray("servers") {
        if (servers.isEmpty()) addJsonObject { put("url", prefix) }
        for (server in servers) addJsonObject { put("url", server.toString() + prefix) }
    }
    val document = Document()
    putJsonObject("paths") {
        // OpenAPI 3.2, 4.8.2.1. /pets/{name} and /pets/{id} cannot be separate paths.
        val shapes = mutableMapOf<String, String>()
        for ([template, endpoints] in operations.groupBy { it.path.template }) {
            val shape = capture.replace(template, "{}")
            val previous = shapes.put(shape, template)
            require(previous == null) { "OpenAPI treats $previous and $template as the same path. Give their captures the same names." }
            put(template, document.pathItem(template, endpoints))
        }
    }
    val schemas = document.schemas.definitions()
    val schemes = document.security.components()
    if (schemas.isNotEmpty() || schemes.isNotEmpty()) putJsonObject("components") {
        if (schemas.isNotEmpty()) put("schemas", schemas)
        if (schemes.isNotEmpty()) put("securitySchemes", schemes)
    }
}

fun openApiJson(
    info: ApiInfo,
    operations: List<Operation>,
    servers: List<Origin> = [],
    json: Json = Json { prettyPrint = true },
    serverPrefix: String = "",
): String = json.encodeToString(JsonObject.serializer(), openApi(info, operations, servers, serverPrefix))

// Browsers remove dot segments when resolving a URL. They could send a request outside the mount.
internal fun pathWords(path: String): List<String> = path.split('/').filter { it.isNotEmpty() }.also { words ->
    require(words.none { it == "." || it == ".." }) { "A public path cannot contain a dot segment: $path" }
}

private val capture = Regex("""\{[^{}]+\}""")

private val Operation.endpoint: Endpoint<*, *, *>
    get() = when (this) {
        is Endpoint<*, *, *> -> this
        is Given<*, *, *, *> -> endpoint
        is Secured<*, *, *, *> -> endpoint
    }

// OpenAPI 3.2, 4.9.1. Additional methods keep their exact spelling, even "get" alongside GET.
internal val fixed: Set<Method> = [GET, PUT, POST, DELETE, OPTIONS, HEAD, PATCH, TRACE, QUERY]

private class Document {
    // OpenAPI 3.2, 4.7 and 4.25. Map each serialized tag to its named component.
    val schemas = JsonSchemas(referenceTo = { "#/components/schemas/$it" }) { field, mapping ->
        putJsonObject("discriminator") {
            put("propertyName", field)
            putJsonObject("mapping") { for ([tag, ref] in mapping) put(tag, ref) }
        }
    }
    val security = SecuritySchemes()
    val ids = mutableMapOf<String, Operation>()
}

private fun Document.pathItem(template: String, endpoints: List<Operation>): JsonObject = buildJsonObject {
    val methods = mutableSetOf<Method>()
    val additional = mutableMapOf<String, JsonObject>()
    for (endpoint in endpoints) {
        val method = endpoint.method
        require(methods.add(method)) { "OpenAPI can describe only one $method $template." }
        if (method in fixed) put(method.name.lowercase(), operation(endpoint))
        else additional[method.name] = operation(endpoint)
    }
    if (additional.isNotEmpty()) put("additionalOperations", JsonObject(additional))
}

// Extension methods are case-sensitive. Keep get and Get distinct from the fixed GET.
private val separators = Regex("[^a-zA-Z0-9]+")
private fun Operation.defaultId(): String {
    val verb = if (method.name == method.name.uppercase()) method.name.lowercase() else "additional_" + method.name
    return verb + path.template.split(separators).joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }
}

private fun Document.operation(operation: Operation): JsonObject = buildJsonObject {
    val endpoint = operation.endpoint
    // OpenAPI 3.2, 4.10.1. Operation identifiers must be unique throughout the document.
    val metadata = operation.documentation
    val id = metadata.id ?: operation.defaultId()
    val previous = ids.put(id, operation)
    require(previous == null) { "Duplicate OpenAPI operationId '$id' for $previous and $operation. Set documented(id = …)." }
    put("operationId", id)
    metadata.summary?.let { put("summary", it) }
    metadata.description?.let { put("description", it) }
    if (metadata.tags.isNotEmpty()) put("tags", JsonArray(metadata.tags.map { JsonPrimitive(it) }))
    if (metadata.deprecated) put("deprecated", true)
    // Each template expression must have a required path parameter (OpenAPI 3.2, 4.8.2 and 4.12.2).
    val secured = operation as? Secured<*, *, *, *>
    val extra = when (operation) {
        is Given<*, *, *, *> -> operation.part.docs
        is Secured<*, *, *, *> -> operation.security.parameters
        is Endpoint<*, *, *> -> []
    }
    if (secured != null) put("security", security.requirements(secured))
    val inputs = endpoint.input.docs + extra
    val requests = metadata.examples.filter { it.status == null }
    val parameters = inputs.filter { it.isParameter() }
    if (parameters.isNotEmpty()) putJsonArray("parameters") {
        for (doc in parameters) {
            val name = doc.name
            if (doc.location == In.Path) require(name.isNotEmpty() && '{' !in name && '}' !in name) {
                "Invalid OpenAPI path parameter '$name' in $endpoint."
            }
            add(doc.parameter(schemas, requests))
        }
    }
    val body = inputs.firstOrNull { it.location == In.Body }
    if (body != null) {
        putJsonObject("requestBody") {
            put("required", body.required)
            body.description?.let { put("description", it) }
            put("content", schemas.content(body, Direction.Decode, requests))
        }
    }
    put("responses", schemas.responses(endpoint, secured, inputs))
}
