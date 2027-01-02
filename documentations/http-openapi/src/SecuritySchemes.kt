package http.openapi

import http.*
import http.docs.SecurityDialect
import http.docs.schemeName
import http.docs.securityScheme
import http.jsonschema.componentName
import kotlinx.serialization.json.*

// OpenAPI 3.2, 4.27–4.30. A security with additional inputs or a transform still uses its
// original scheme. The flow advertises the union of scopes, each operation asks for its own.
internal class SecuritySchemes {
    private val names = mutableMapOf<Security<*, *>, String>()
    private val scopes = mutableMapOf<Security<*, *>, MutableSet<String>>()

    fun requirements(operation: SecuredOperation<*>): JsonArray {
        val scheme = operation.security.scheme
        val name = names.getOrPut(scheme) {
            componentName(scheme.schemeName(), names.values)
        }
        if (scheme is OAuth2 || scheme is DPoP) scopes.getOrPut(scheme) { mutableSetOf() }.addAll(operation.scopes)
        return buildJsonArray {
            addJsonObject { putJsonArray(name) { for (scope in operation.scopes) add(scope) } }
            if (!operation.security.required) addJsonObject {}
        }
    }

    fun components(): JsonObject = buildJsonObject {
        for ([scheme, name] in names) putJsonObject(name) {
            securityScheme(scheme, name, scopes[scheme].orEmpty(), SecurityDialect.OpenAPI)
        }
    }
}
