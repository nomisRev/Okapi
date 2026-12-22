package http.openapi

import http.Endpoint
import http.Given
import http.In
import http.Method
import http.Method.*
import http.Operation
import http.Origin
import http.Secured
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

class ApiInfo(val title: String, val version: String, val description: String? = null)

/**
 * The paths, methods and declared response statuses of [operations] as an OpenAPI 3.2 document.
 * Captures have an unconstrained schema. Bodies, other parameters, security and automatic responses
 * are not described yet.
 */
fun openApi(info: ApiInfo, operations: List<Operation>, servers: List<Origin> = []): JsonObject = buildJsonObject {
    // OpenAPI 3.2, 4.1, 4.2 and 4.5.
    put("openapi", "3.2.0")
    putJsonObject("info") {
        put("title", info.title)
        put("version", info.version)
        info.description?.let { put("description", it) }
    }
    if (servers.isNotEmpty()) putJsonArray("servers") {
        for (server in servers) addJsonObject { put("url", server.toString()) }
    }
    putJsonObject("paths") {
        // OpenAPI 3.2, 4.8.2.1. /pets/{name} and /pets/{id} cannot be separate paths.
        val shapes = mutableMapOf<String, String>()
        for ((template, endpoints) in operations.map { it.endpoint }.groupBy { it.path.template }) {
            val shape = capture.replace(template, "{}")
            val previous = shapes.put(shape, template)
            require(previous == null) { "OpenAPI treats $previous and $template as the same path. Give their captures the same names." }
            put(template, pathItem(template, endpoints))
        }
    }
}

fun openApiJson(
    info: ApiInfo,
    operations: List<Operation>,
    servers: List<Origin> = [],
    json: Json = Json { prettyPrint = true },
): String = json.encodeToString(JsonObject.serializer(), openApi(info, operations, servers))

private val capture = Regex("""\{[^{}]+\}""")

private val Operation.endpoint: Endpoint<*, *, *>
    get() = when (this) {
        is Endpoint<*, *, *> -> this
        is Given<*, *, *, *> -> endpoint
        is Secured<*, *, *, *> -> endpoint
    }

// OpenAPI 3.2, 4.9.1. Additional methods keep their exact spelling, even "get" alongside GET.
private val fixed: Set<Method> = [GET, PUT, POST, DELETE, OPTIONS, HEAD, PATCH, TRACE, QUERY]

private fun pathItem(template: String, endpoints: List<Endpoint<*, *, *>>): JsonObject = buildJsonObject {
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

private fun operation(endpoint: Endpoint<*, *, *>): JsonObject = buildJsonObject {
    // Each template expression must have a required path parameter (OpenAPI 3.2, 4.8.2 and 4.12.2).
    val captures = endpoint.input.docs.filter { it.location == In.Path }
    if (captures.isNotEmpty()) putJsonArray("parameters") {
        for (doc in captures) addJsonObject {
            val name = doc.name
            require(name.isNotEmpty() && '{' !in name && '}' !in name) { "Invalid OpenAPI path parameter '$name' in $endpoint." }
            put("name", name)
            put("in", "path")
            put("required", true)
            putJsonObject("schema") {}
        }
    }
    // OpenAPI 3.2, 4.16 and 4.17. A Responses Object must contain at least one response code.
    val cases = endpoint.output.cases + endpoint.errors.cases
    require(cases.isNotEmpty()) { "OpenAPI needs at least one response for $endpoint." }
    putJsonObject("responses") {
        for (case in cases) {
            putJsonObject(case.status.code.toString()) { put("description", case.status.reason.orEmpty()) }
        }
    }
}
