package http.openapi

import http.ByteSize
import http.Constraint
import http.Doc
import http.Endpoint
import http.In
import http.MediaType
import http.Schema
import http.Security
import http.Status
import http.StepUp
import http.text
import kotlinx.serialization.json.*

// OpenAPI 3.2, 4.13–4.15. A stream of bytes is one representation, a framed stream has an item schema.
internal fun JsonSchemas.content(body: Doc, request: Boolean) = buildJsonObject {
    for (media in body.mediaTypes) putJsonObject(media.text) {
        val described = (body.mediaSchemas[media] ?: body.schema) as? Schema.Described
        val schema = when {
            body.fields.isNotEmpty() -> form(body.fields)
            described != null -> describe(described, request)
            else -> body.valueSchema()
        }
        if (body.streamed && described != null) {
            put("itemSchema", body.eventDataType?.let { event(schema, it) } ?: schema)
            if (body.constraints.any { it is Constraint.Size }) putJsonObject("schema") {
                put("type", "array")
                applyConstraints(body.constraints)
            }
        } else putJsonObject("schema") {
            for ((key, value) in schema) put(key, value)
            if (described != null) applyConstraints(body.constraints)
        }
    }
}

// OpenAPI 3.2, 4.14.4. The data of a parsed event is a string containing the encoded value.
private fun event(payload: JsonObject, dataType: MediaType) = buildJsonObject {
    put("type", "object")
    putJsonArray("required") { add("data") }
    putJsonObject("properties") {
        putJsonObject("data") {
            put("type", "string")
            put("contentMediaType", dataType.text)
            put("contentSchema", payload)
        }
    }
}

private fun form(fields: List<Doc>) = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        for (field in fields) putJsonObject(field.name) {
            for ((key, value) in field.valueSchema()) put(key, value)
            field.description?.let { put("description", it) }
        }
    }
    val required = fields.filter { it.required }
    if (required.isNotEmpty()) putJsonArray("required") { for (field in required) add(field.name) }
}

// OpenAPI 3.2, 4.17 and 4.21. Content-Type is described by content itself.
private fun JsonSchemas.response(description: String, docs: List<Doc>, challenge: Boolean = false, stepUp: StepUp? = null) = buildJsonObject {
    put("description", description)
    val headers = docs.filter { it.location == In.Header && !it.name.equals("Content-Type", ignoreCase = true) }
    if (challenge || headers.isNotEmpty()) putJsonObject("headers") {
        if (challenge && headers.none { it.name.equals("WWW-Authenticate", ignoreCase = true) }) {
            putJsonObject("WWW-Authenticate") {
                put("required", true)
                // What the endpoint asks of a login is nowhere else in OpenAPI: it is said where a client reads it (RFC 9470, 3).
                if (stepUp != null) put(
                    "description",
                    "A token whose login falls short is answered with `error=\"insufficient_user_authentication\"`" +
                        (if (stepUp.acr.isNotEmpty()) ", `acr_values=\"${stepUp.acr.joinToString(" ")}\"`" else "") +
                        (stepUp.maxAge?.let { ", `max_age=\"${it.inWholeSeconds}\"`" } ?: "") + " (RFC 9470).",
                )
                putJsonObject("schema") { put("type", "string") }
            }
        }
        for (header in headers) putJsonObject(header.name) {
            put("required", header.required)
            header.description?.let { put("description", it) }
            put("schema", header.valueSchema())
        }
    }
    docs.firstOrNull { it.location == In.Body }?.let { put("content", content(it, request = false)) }
}

internal fun JsonSchemas.responses(endpoint: Endpoint<*, *, *>, security: Security<*, *>?, inputs: List<Doc>, stepUp: StepUp? = null) = buildJsonObject {
    // OpenAPI 3.2, 4.16 and 4.17. A Responses Object must contain at least one response code.
    val cases = endpoint.output.cases + endpoint.errors.cases
    require(cases.isNotEmpty()) { "OpenAPI needs at least one response for $endpoint." }
    val body = inputs.firstOrNull { it.location == In.Body }
    for (case in cases) {
        val challenge = case.status == Status.Unauthorized && security?.hasChallenge == true
        put(case.status.code.toString(), response(case.description ?: case.status.reason.orEmpty(), case.docs, challenge, stepUp))
    }
    if (security?.required == true && cases.none { it.status == Status.Unauthorized }) {
        put("401", response("Unauthorized", [], security.hasChallenge, stepUp))
    }
    // Mirror Endpoint.answer and Part.receiver. A capture that cannot parse misses the route.
    fun automatic(status: Status) {
        if (cases.none { it.status == status }) put(status.code.toString(), response(status.reason.orEmpty(), text().docs))
    }
    if (!endpoint.errors.handlesMalformed) {
        if (security != null || inputs.any { it.location != In.Path }) automatic(Status.BadRequest)
        if (body != null) {
            if (!body.streamed || body.limit != null || body.fields.isNotEmpty() ||
                body.constraints.filterIsInstance<ByteSize>().any { it.max != null }
            ) automatic(Status.ContentTooLarge)
            automatic(Status.UnsupportedMediaType)
        }
    }
}
