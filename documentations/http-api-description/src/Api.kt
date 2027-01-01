package http.docs

import http.*
import kotlinx.serialization.json.*

class ApiInfo(val title: String, val version: String, val description: String? = null) {
    fun json(): JsonObject = buildJsonObject {
        put("title", title)
        put("version", version)
        description?.let { put("description", it) }
    }
}

// Browsers remove dot segments when resolving a URL. They could send a request outside the mount.
fun pathWords(path: String): List<String> = path.split('/').filter { it.isNotEmpty() }.also { words ->
    require(words.none { it == "." || it == ".." }) { "A public path cannot contain a dot segment: $path" }
}

fun serverPath(path: String): String {
    val segments = pathWords(path)
    return if (segments.isEmpty()) "" else Request(Method.GET, segments).target()
}

/** HTTP facts common to both documents, including a WebSocket's opening handshake. */
class DocumentOperation(operation: Operation) {
    val socket = operation as? WebSocketOperation<*, *, *>
    val http = socket?.handshake ?: operation
    val secured = http as? SecuredOperation<*>
    val endpoint = when (http) {
        is ResponseOperation -> http
        is Given<*, *, *, *> -> http.endpoint
        is GivenValue<*, *, *, *, *> -> http.endpoint
        is Secured<*, *, *, *> -> http.endpoint
        is WebSocketOperation<*, *, *> -> error("A handshake cannot be a socket.")
        else -> error("Unknown HTTP operation: $http")
    }
    val inputs = endpoint.input.docs + when (http) {
        is Given<*, *, *, *> -> http.part.docs
        is GivenValue<*, *, *, *, *> -> http.part.docs
        is SecuredOperation<*> -> http.security.parameters
        else -> emptyList()
    }
    val id = http.documentation.id ?: http.defaultId()
}

// Extension methods are case-sensitive. Keep get and Get distinct from the fixed GET.
private val separators = Regex("[^a-zA-Z0-9]+")
private fun Operation.defaultId(): String {
    val verb = if (method.name == method.name.uppercase()) method.name.lowercase() else "additional_" + method.name
    return verb + path.template.split(separators).joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }
}
