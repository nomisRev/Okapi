package probe

import http.*
import kotlinx.io.bytestring.decodeToString
import kotlinx.serialization.json.*

// Scratch values, independent of the generator. No credential, server or handler is needed.
class Sample(val operation: Operation, val name: String, val input: Outgoing? = null, val output: Response? = null)

fun <I> Endpoint<I, *, *>.requestExample(input: I, name: String = "default", accept: List<String> = []): Sample =
    Sample(this, name, Outgoing(accept).also { this.input.write(input, it) })

fun <O> Endpoint<*, *, O>.responseExample(output: O, name: String = "default", accept: List<String> = []): Sample =
    Sample(this, name, output = this.output.response(output, accept))

fun <E> Endpoint<*, E, *>.errorExample(error: E, name: String = "default"): Sample =
    Sample(this, name, output = errors.response(error))

fun <I, O> Endpoint<I, *, O>.example(input: I, output: O, name: String = "default"): Sample =
    Sample(this, name, requestExample(input).input, responseExample(output).output)

// Only the part of OpenAPI needed for this experiment. A real implementation would add examples
// while building the parameter, header and media objects in http-openapi.
private fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))

private fun JsonObject.add(name: String, value: JsonElement): JsonObject {
    val examples = this["examples"]?.jsonObject ?: JsonObject(emptyMap())
    require(name !in examples) { "Duplicate example $name" }
    return with("examples", examples.with(name, buildJsonObject { put("dataValue", value) }))
}

private fun JsonObject.field(name: String, values: List<String>): JsonObject {
    if (values.isEmpty()) return this
    val schema = getValue("schema").jsonObject
    val items = schema["items"]?.jsonObject
    val type = (items ?: schema)["type"]?.jsonPrimitive?.content
    val literals = values.map {
        when (type) {
            "integer", "number", "boolean" -> Json.parseToJsonElement(it)
            else -> JsonPrimitive(it)
        }
    }
    return add(name, if (items == null) literals.single() else JsonArray(literals))
}

private fun JsonObject.body(name: String, headers: Headers, body: Content): JsonObject {
    if (body === Content.Empty) return this
    require(body is Content.Bytes) { "Only buffered examples" }
    val media = headers["Content-Type"]!!
    val content = getValue("content").jsonObject
    val text = body.bytes.decodeToString()
    val value = when (media.substringBefore(';')) {
        "application/json" -> Json.parseToJsonElement(text)
        "text/plain" -> JsonPrimitive(text)
        else -> error("Unsupported sample media type: $media")
    }
    return with("content", content.with(media, content.getValue(media).jsonObject.add(name, value)))
}

fun JsonObject.add(sample: Sample): JsonObject {
    val path = sample.operation.path.template
    val method = sample.operation.method.name.lowercase()
    val paths = getValue("paths").jsonObject
    val item = paths.getValue(path).jsonObject
    var op = item.getValue(method).jsonObject
    sample.input?.let { input ->
        val headers = input.headers.build()
        val query = input.query.build()
        op["parameters"]?.jsonArray?.let { params ->
            op = op.with("parameters", JsonArray(params.map {
                val p = it.jsonObject
                val key = p.getValue("name").jsonPrimitive.content
                val values = when (p.getValue("in").jsonPrimitive.content) {
                    "path" -> listOfNotNull(input.captures[key])
                    "query" -> query.all(key)
                    "header" -> headers.all(key)
                    else -> emptyList()
                }
                p.field(sample.name, values)
            }))
        }
        op["requestBody"]?.let { op = op.with("requestBody", it.jsonObject.body(sample.name, headers, input.body)) }
    }
    sample.output?.let { out ->
        val status = out.status.code.toString()
        val responses = op.getValue("responses").jsonObject
        var response = responses.getValue(status).jsonObject.body(sample.name, out.headers, out.body)
        response["headers"]?.let { fields ->
            response = response.with("headers", JsonObject(fields.jsonObject.mapValues { [key, field] ->
                field.jsonObject.field(sample.name, out.headers.all(key))
            }))
        }
        op = op.with("responses", responses.with(status, response))
    }
    return with("paths", paths.with(path, item.with(method, op)))
}
