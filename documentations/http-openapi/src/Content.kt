package http.openapi

import http.ApiKey
import http.ByteSize
import http.Constraint
import http.Doc
import http.ResponseOperation
import http.In
import http.MediaType
import http.MessageExample
import http.Schema
import http.SecuredOperation
import http.Status
import http.StepUp
import http.jsonschema.*
import http.text
import kotlinx.serialization.json.*

// OpenAPI 3.2, 4.13–4.15. A stream of bytes is one representation, a framed stream has an item schema.
internal fun JsonSchemas.content(body: Doc, direction: Direction, messages: List<MessageExample>) = buildJsonObject {
    for (media in body.mediaTypes) putJsonObject(media.text) {
        val described = (body.mediaSchemas[media] ?: body.schema) as? Schema.Described
        val representation = bodySchema(body, direction, media)
        representation.byteBounds(this)
        representation.protobuf?.let { put("x-protobuf-schema", it) }
        val schema = representation.schema ?: buildJsonObject {
            put("format", "binary")
            representation.warning?.let { put("x-schema-warning", it) }
        }
        if (body.streamed && described != null) {
            put("itemSchema", body.eventDataType?.let { event(schema, it, body.eventMetadata) } ?: schema)
            if (body.constraints.any { it is Constraint.Size }) putJsonObject("schema") {
                put("type", "array")
                applyConstraints(body.constraints)
            }
        } else put("schema", schema)
        // OpenAPI 3.2, 4.15.1. Each repeated text field is written once per value in both form encodings.
        val repeated = body.fields.filter { !it.file && it.occurrences != null }
        if (repeated.isNotEmpty()) putJsonObject("encoding") {
            for (field in repeated) putJsonObject(field.name) {
                put("style", "form")
                put("explode", true)
            }
        }
        examples(messages, body = true) { message ->
            if (message.mediaType != media) null
            else if (body.fields.isEmpty()) message.body
            else buildJsonObject {
                for (field in body.fields) message.literal(field)?.let { put(field.name, it) }
            }
        }
    }
}

// OpenAPI 3.2, 4.14.4. The data of a parsed event is a string containing the encoded value.
private fun event(payload: JsonObject, dataType: MediaType, metadata: Boolean) = buildJsonObject {
    put("type", "object")
    putJsonArray("required") { add("data") }
    putJsonObject("properties") {
        putJsonObject("data") {
            put("type", "string")
            put("contentMediaType", dataType.text)
            put("contentSchema", payload)
        }
        if (metadata) {
            putJsonObject("event") { put("type", "string") }
            putJsonObject("id") { put("type", "string") }
            putJsonObject("retry") {
                put("type", "integer")
                put("minimum", 0)
            }
        }
    }
}

// OpenAPI 3.2, 4.17 and 4.21. Content-Type is described by content itself.
private fun JsonSchemas.response(
    description: String,
    docs: List<Doc>,
    challenge: Boolean,
    stepUp: StepUp?,
    automaticText: Boolean,
    sharedStatus: Boolean,
    messages: List<MessageExample>,
) = buildJsonObject {
    put("description", description)
    val headers = docs.filter { it.location == In.Header && !it.name.equals("Content-Type", ignoreCase = true) }
    if (challenge || headers.isNotEmpty()) putJsonObject("headers") {
        if (challenge && headers.none { it.name.equals("WWW-Authenticate", ignoreCase = true) }) {
            putJsonObject("WWW-Authenticate") {
                put("required", !sharedStatus)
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
            put("required", header.required && !sharedStatus)
            header.description?.let { put("description", it) }
            put("schema", describe(header, Direction.Encode))
            examples(messages, header)
        }
    }
    val body = docs.firstOrNull { it.location == In.Body }
    if (body != null || automaticText) putJsonObject("content") {
        fun add(body: Doc) {
            for ((key, value) in content(body, Direction.Encode, messages)) put(key, value)
        }
        body?.let(::add)
        if (automaticText) add(text().docs.single())
    }
}

internal fun JsonSchemas.responses(endpoint: ResponseOperation, secured: SecuredOperation<*>?, inputs: List<Doc>) = buildJsonObject {
    // OpenAPI 3.2, 4.16 and 4.17. A Responses Object must contain at least one response code.
    val cases = endpoint.output.cases + endpoint.errorOutputs.flatMap { it.cases }
    require(cases.isNotEmpty()) { "OpenAPI needs at least one response for $endpoint." }
    val security = secured?.security
    val scoped = !secured?.scopes.isNullOrEmpty()
    val cookie = (security?.scheme as? ApiKey<*>)?.key?.docs?.single()?.location == In.Cookie
    // Mirror Endpoint.answer and Part.receiver. A capture that cannot parse misses the route.
    val automatic: Set<Status> = buildSet {
        if (cookie && !endpoint.method.safe) add(Status.Forbidden)
        if (endpoint.errorOutputs.none { it.handlesMalformed }) {
            if (security != null || inputs.any { it.location != In.Path }) add(Status.BadRequest)
            val body = inputs.firstOrNull { it.location == In.Body }
            if (body != null) {
                if (!body.streamed || body.limit != null || body.fields.isNotEmpty() ||
                    body.constraints.filterIsInstance<ByteSize>().any { it.max != null }
                ) add(Status.ContentTooLarge)
                add(Status.UnsupportedMediaType)
            }
        }
    }
    val declared = cases.associateBy { it.status }
    val statuses: Set<Status> = buildSet {
        addAll(declared.keys)
        if (security?.required == true) add(Status.Unauthorized)
        if (scoped) add(Status.Forbidden)
        addAll(automatic)
    }
    for (status in statuses) {
        val case = declared[status]
        // RFC 6750, 3.1. A scope failure carries a challenge even when the handler
        // can also return its own 403 without one.
        val scopeFailure = scoped && status == Status.Forbidden
        val unauthorized = status == Status.Unauthorized
        put(status.code.toString(), response(
            case?.description ?: status.reason.orEmpty(), case?.docs.orEmpty(),
            challenge = scopeFailure || unauthorized && security?.hasChallenge == true,
            stepUp = if (unauthorized) secured?.stepUp else null,
            automaticText = status in automatic,
            sharedStatus = case != null && (status in automatic || scopeFailure),
            messages = endpoint.documentation.examples.filter { it.status == status },
        ))
    }
}
