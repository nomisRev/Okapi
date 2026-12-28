package http.asyncapi

import http.*
import http.docs.*
import http.jsonschema.componentName
import kotlinx.serialization.json.*

// AsyncAPI 3.1, Security Scheme Object. Required scopes live on the scheme itself.
// Operations with different requirements can still advertise the same available scopes.
internal class SecuritySchemes {
    private data class Requirement(val scheme: Security<*, *>, val scopes: Set<String>)
    private val names = linkedMapOf<Requirement, String>()
    private val available = mutableMapOf<Security<*, *>, MutableSet<String>>()

    fun reference(operation: Secured<*, *, *, *>): JsonObject {
        val scheme = operation.security.scheme
        val required = Requirement(scheme, operation.scopes.toSet())
        available.getOrPut(scheme) { mutableSetOf() }.addAll(required.scopes)
        val name = names.getOrPut(required) { componentName(scheme.schemeName(), names.values) }
        return ref("components/securitySchemes/$name")
    }

    fun components(): JsonObject = buildJsonObject {
        for ([requirement, name] in names) putJsonObject(name) {
            val scheme = requirement.scheme
            securityScheme(scheme, name, available.getValue(scheme), SecurityDialect.AsyncAPI)
            if (requirement.scopes.isNotEmpty()) putJsonArray("scopes") {
                for (scope in requirement.scopes) add(scope)
            }
        }
    }
}
