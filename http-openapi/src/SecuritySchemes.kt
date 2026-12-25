package http.openapi

import http.*
import kotlinx.serialization.json.*

// OpenAPI 3.2, 4.27–4.30. A security with additional inputs or a transform still uses its
// original scheme. The flow advertises the union of scopes, each operation asks for its own.
internal class SecuritySchemes {
    private val names = mutableMapOf<Security<*, *>, String>()
    private val scopes = mutableMapOf<OAuth2, MutableSet<String>>()

    fun requirements(operation: Secured<*, *, *, *>): JsonArray {
        // OpenAPI has no words for a token that is bound to a key: it is the OAuth 2 that it is made of.
        val scheme = operation.security.scheme.let { (it as? DPoP)?.oauth ?: it }
        val name = names.getOrPut(scheme) {
            val base = when (scheme) {
                Bearer -> "bearer"
                is Basic -> "basic"
                is ApiKey<*> -> "apiKey_" + componentName(scheme.key.name)
                is OAuth2 -> "oauth2"
                else -> error("Unknown security scheme $scheme")
            }
            uniqueName(base, names.values)
        }
        if (scheme is OAuth2) scopes.getOrPut(scheme) { mutableSetOf() }.addAll(operation.scopes)
        return buildJsonArray {
            addJsonObject { putJsonArray(name) { for (scope in operation.scopes) add(scope) } }
            if (!operation.security.required) addJsonObject {}
        }
    }

    fun components(): JsonObject = buildJsonObject {
        for ((scheme, name) in names) putJsonObject(name) {
            when (scheme) {
                Bearer, is Basic -> {
                    put("type", "http")
                    put("scheme", if (scheme == Bearer) "bearer" else "basic")
                }
                is ApiKey<*> -> {
                    put("type", "apiKey")
                    put("in", scheme.key.docs.single().location.name.lowercase())
                    put("name", scheme.key.name)
                }
                is OAuth2 -> {
                    put("type", "oauth2")
                    putJsonObject("flows") {
                        val seen = mutableSetOf<String>()
                        for (flow in scheme.flows.distinct()) {
                            require(seen.add(flow.name)) { "OpenAPI can describe only one ${flow.name} flow for $name." }
                            putJsonObject(flow.name) {
                                flow.authorizationUrl?.let { put("authorizationUrl", it) }
                                put("tokenUrl", flow.tokenUrl)
                                putJsonObject("scopes") {
                                    for (scope in scopes.getValue(scheme)) put(scope, "")
                                }
                            }
                        }
                    }
                }
                else -> error("Unknown security scheme $scheme")
            }
        }
    }
}
