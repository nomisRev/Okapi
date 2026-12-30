package http

import kotlinx.io.bytestring.decodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** One encoded message in the operation's documentation. A request has no [status]. */
class MessageExample internal constructor(
    val name: String,
    val status: Status?,
    private val fields: Map<Pair<In, String>, List<String>>,
    val mediaType: MediaType?,
    val body: JsonElement?,
    /** The exact URL-encoded form or framed stream. Multipart boundaries vary on each write. */
    val serializedValue: String? = null,
) {
    /** The rendered values before URL escaping. An omitted parameter has no values. */
    fun values(doc: Doc): List<String> = fields[doc.location to doc.name].orEmpty()

    internal fun overlaps(other: MessageExample): Boolean =
        name == other.name && status == other.status &&
            (mediaType != null && mediaType == other.mediaType || fields.keys.any { it in other.fields })
}

/** Document the request fields and body written for [input]. Use [exampleFlow] for framed streams. */
fun <I, E, O> Endpoint<I, E, O>.requestExample(
    input: I, name: String = "default", accept: List<String> = [],
): Endpoint<I, E, O> = adding(this.input.sample(input, name, accept, null))

/** Document the status, headers and body selected by [output]. Use [exampleFlow] for framed streams. */
fun <I, E, O> Endpoint<I, E, O>.responseExample(
    output: O, name: String = "default", accept: List<String> = [],
): Endpoint<I, E, O> = adding(this.output.sample(output, name, accept))

/** Document a declared error using the same cases as a handler that raises [error]. */
fun <I, E, O> Endpoint<I, E, O>.errorExample(
    error: E, name: String = "default", accept: List<String> = [],
): Endpoint<I, E, O> = adding(errors.sample(error, name, accept))

/** Document both sides under one name, without running a handler. */
fun <I, E, O> Endpoint<I, E, O>.example(
    input: I, output: O, name: String = "default",
): Endpoint<I, E, O> = requestExample(input, name).responseExample(output, name)

private fun <I, E, O> Endpoint<I, E, O>.adding(sample: MessageExample): Endpoint<I, E, O> {
    val examples = documentation.examples
    require(examples.none { it.overlaps(sample) }) {
        "$this already has an example named '${sample.name}' for this field or body. Give the next example another name."
    }
    return documented(documentation.copy(examples = examples + sample))
}

internal fun <A> Output<A>.sample(value: A, name: String, accept: List<String>): MessageExample {
    val case = select(value)
    return case.part.sample(value, name, accept, case.status)
}

private val privateHeaders: Set<String> = ["authorization", "proxy-authorization", "cookie", "set-cookie"]

internal fun <A> Part<A, *>.sample(value: A, name: String, accept: List<String>, status: Status?): MessageExample {
    val parts = docs
    val body = parts.firstOrNull { it.location == In.Body }
    require(body?.streamed != true || body.schema is Schema.Described) {
        "Example '$name' cannot consume a raw or multipart stream."
    }
    var form: QueryParameters? = null
    val out = written(value, accept) { inner ->
        require(inner.files.values.all { it.isEmpty() }) {
            "Example '$name' contains a file. Multipart examples support text fields only."
        }
        form = inner.query.build()
    }
    val headers = out.headers.build()
    val query = out.query.build()
    val content = out.body
    val frames = (content as? Content.Stream)?.chunks as? ExampleFrames
    require(content !is Content.Stream || frames != null) {
        "Example '$name' cannot collect a flow. Supply the framed items with exampleFlow(list)."
    }
    val bytes = (content as? Content.Bytes)?.bytes
    val limit = body?.readLimit(request = status == null)
    if (bytes != null && limit != null && bytes.size > limit) throw Rejected([tooLarge(limit)])
    // A transform may reject on read even when the value can be written.
    read(Incoming(out.captures, query, headers, content))

    val fields = buildMap {
        form?.let { inner ->
            for (field in body?.fields.orEmpty()) {
                val values = inner.all(field.name)
                if (values.isNotEmpty()) put(In.Field to field.name, values)
            }
        }
        for (doc in parts) {
            val values = when (doc.location) {
                In.Path -> listOfNotNull(out.captures[doc.name])
                In.Query -> query.all(doc.name)
                In.Header -> {
                    if (doc.name.lowercase() in privateHeaders) continue
                    val lines = headers.all(doc.name)
                    if (doc.occurrences == null) lines else lines.flatMap(::members)
                }
                else -> continue
            }
            if (values.isNotEmpty()) put(doc.location to doc.name, values)
        }
    }
    if (frames != null) {
        val sample = frames.snapshot()
        return MessageExample(name, status, fields, requireNotNull(body).mediaTypes.single(), sample.values, sample.wire)
    }
    if (bytes == null) return MessageExample(name, status, fields, null, null)
    if (form != null) {
        val media = requireNotNull(body).mediaTypes.single()
        val wire = if (media == MediaType.Application.FormUrlEncoded) bytes.decodeToString() else null
        return MessageExample(name, status, fields, media, null, wire)
    }
    val media = requireNotNull(body?.mediaTypes?.firstOrNull { it.text == headers[CONTENT_TYPE] }) {
        "Example '$name' needs a declared Content-Type."
    }
    val data = when (val schema = body.mediaSchemas[media] ?: body.schema) {
        is Schema.Described if schema.format is Json -> Json.parseToJsonElement(bytes.decodeToString())
        is Schema.Primitive if schema.type == Schema.Type.String -> JsonPrimitive(bytes.decodeToString())
        else -> throw IllegalArgumentException("Example '$name' needs a buffered JSON or text body. Got $media.")
    }
    return MessageExample(name, status, fields, media, data)
}
