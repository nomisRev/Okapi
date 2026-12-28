package http.docs

import http.*
import http.jsonschema.componentName
import kotlinx.serialization.json.*

// OpenAPI 3.2, 4.27–4.30 and AsyncAPI 3.1, Security Scheme and OAuth Flow Objects.
enum class SecurityDialect(internal val apiKey: String, internal val availableScopes: String) {
    OpenAPI("apiKey", "scopes"),
    AsyncAPI("httpApiKey", "availableScopes"),
}

fun Security<*, *>.schemeName(): String {
    return when (val scheme = this) {
        Bearer -> "bearer"
        is Basic -> "basic"
        is ApiKey<*> -> "apiKey_" + componentName(scheme.key.name)
        is OAuth2 -> "oauth2"
        is DPoP -> "dpop"
        else -> error("Unknown security scheme $scheme")
    }
}

fun JsonObjectBuilder.securityScheme(
    scheme: Security<*, *>,
    name: String,
    availableScopes: Set<String>,
    dialect: SecurityDialect,
) {
    when (scheme) {
        Bearer, is Basic -> {
            put("type", "http")
            put("scheme", if (scheme == Bearer) "bearer" else "basic")
        }
        is ApiKey<*> -> {
            put("type", dialect.apiKey)
            put("in", scheme.key.docs.single().location.name.lowercase())
            put("name", scheme.key.name)
        }
        is OAuth2, is DPoP -> {
            put("type", "oauth2")
            // RFC 9449, 7. Both dialects need prose to describe a proof-bound token.
            if (scheme is DPoP) put(
                "description",
                "The access token is bound to a key of the client (RFC 9449). It is sent as `Authorization: DPoP <token>`, with a proof of the key for this request in the `DPoP` header." +
                    if (scheme.orBearer) " A token that is bound to no key is sent as `Authorization: Bearer <token>`." else "",
            )
            putJsonObject("flows") {
                val seen = mutableSetOf<String>()
                for (flow in ((scheme as? DPoP)?.oauth ?: scheme as OAuth2).flows.distinct()) {
                    require(seen.add(flow.name)) { "$dialect can describe only one ${flow.name} flow for $name." }
                    putJsonObject(flow.name) {
                        flow.authorizationUrl?.let { put("authorizationUrl", it) }
                        put("tokenUrl", flow.tokenUrl)
                        putJsonObject(dialect.availableScopes) {
                            for (scope in availableScopes) put(scope, "")
                        }
                    }
                }
            }
        }
        else -> error("Unknown security scheme $scheme")
    }
}
