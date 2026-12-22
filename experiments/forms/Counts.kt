package demo

import http.*
import http.Method.POST
import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.*
import kotlinx.serialization.json.*

@Parts
data class UploadForm(val title: String, val copies: Int?, val files: List<Upload>)

val uploadForm = Endpoint(POST, "uploads", ok(text())) {
    multipart(Parts.UploadForm(
        title = Field.string("title").length(max = 80),
        copies = Field.int("copies").range(1, 10).nullable(),
        files = Field.file("file").list(min = 1, max = 3),
    ))
}

// OpenAPI 3.2, 4.15.4.5. Project only the schema of the multipart object in these examples.
private fun Doc.schema() = buildJsonObject {
    put("type", "object")
    val names = fields.filter { it.required }.map { JsonPrimitive(it.name) }
    if (names.isNotEmpty()) put("required", JsonArray(names))
    putJsonObject("properties") {
        for (doc in fields) {
            val (kind, count) = requireNotNull(doc.field)
            val item = buildJsonObject {
                when (kind) {
                    FieldKind.File -> Unit
                    FieldKind.Text -> put("type", "string")
                    else -> put("type", kind.name.lowercase())
                }
                for (constraint in doc.constraints) when (constraint) {
                    is Constraint.Bounds -> {
                        (constraint.min as? Number)?.let { put("minimum", it) }
                        (constraint.max as? Number)?.let { put("maximum", it) }
                    }
                    is Constraint.Length -> {
                        if (constraint.min > 0) put("minLength", constraint.min)
                        constraint.max?.let { put("maxLength", it) }
                    }
                    is Constraint.Pattern -> put("pattern", constraint.source)
                    else -> Unit
                }
            }
            if (!count.repeated) put(doc.name, item)
            else putJsonObject(doc.name) {
                put("type", "array")
                put("items", item)
                if (count.min > 0) put("minItems", count.min)
                count.max?.let { put("maxItems", it) }
            }
        }
    }
}

suspend fun checkCounts() {
    val schema = Json.parseToJsonElement("""
        {"type":"object", "required":["title","file"], "properties":{
            "title":{"type":"string","maxLength":80}, "copies":{"type":"integer","minimum":1,"maximum":10},
            "file":{"type":"array","items":{},"minItems":1,"maxItems":3}
        }}
    """)
    check(upload.input.docs.single().schema() == schema)
    check(uploadForm.input.docs.single().schema() == schema)
    check(runCatching { Section.file("x").occurs(min = 2, max = 1) }.exceptionOrNull() is IllegalArgumentException)
    check(runCatching { Field.string("x").list(min = -1) }.exceptionOrNull() is IllegalArgumentException)

    fun value(name: String, data: String) = Section(name, null, null, flowOf(data.encodeToByteString()))
    val empty = value("title", "")
    val copies = value("copies", "3")
    val file = value("file", "abc")
    val blank = value("file", "")
    fun wire(vararg values: Section) = transfer.encode(Multipart(*values)).copy(path = listOf("uploads"))
    val bounded = HttpClient(routes(uploadForm.server { it.toString() }))
    var delivered = 0
    val streamed = HttpClient(routes(upload.server { incoming ->
        val files = mutableListOf<Upload>()
        var count: Int? = null
        var title: String? = null
        incoming.forEachPart { part ->
            when (part) {
                is UploadPart.Title -> title = part.value
                is UploadPart.Copies -> count = part.count
                is UploadPart.Attachment -> {
                    delivered++
                    files.add(Upload(part.file.filename, part.file.mediaType, Content(part.file.bytes).toByteString()))
                }
            }
        }
        UploadForm(checkNotNull(title), count, files).toString()
    }))
    val a = Upload(null, null, "abc".encodeToByteString())
    val b = Upload(null, null, ByteString())
    for (client in listOf(bounded, streamed)) {
        check(client(wire(file, empty)).body.decodeToString() == UploadForm("", null, listOf(a)).toString())
        check(client(wire(file, copies, blank, empty, file)).body.decodeToString() == UploadForm("", 3, listOf(a, b, a)).toString())
        val missing = client(wire())
        check(missing.status == Status.BadRequest)
        val problems = missing.body.decodeToString()
        check("title" in problems && "file" in problems)
        check(client(wire(empty, file, value("copies", ""))).status == Status.BadRequest)
        check(client(wire(empty, file, copies, copies)).status == Status.BadRequest)
        check(client(wire(empty, file, value("copies", "11"))).status == Status.BadRequest)
        check(client(wire(value("title", "x".repeat(81)), file)).status == Status.BadRequest)
        check(client(wire(empty, file, empty)).status == Status.BadRequest)
        delivered = 0
        check(client(wire(empty, file, file, file, file)).status == Status.BadRequest)
        if (client === streamed) check(delivered == 3)
    }
    val ignored = HttpClient(routes(upload.server { "ok" }))
    check(ignored(wire(file)).status == Status.BadRequest)
    check(ignored(wire(empty, file)).status == Status.Ok)
    val swallowed = HttpClient(routes(upload.server { incoming ->
        check(runCatching { incoming.forEachPart {} }.isFailure)
        "ok"
    }))
    check(swallowed(wire(empty)).status == Status.BadRequest)

    val one = Endpoint(POST, "uploads", ok(text())) { multipart(Field.file("file").nullable()) }
    val optional = HttpClient(routes(one.server { it?.bytes?.size?.toString() ?: "absent" }))
    check(optional(wire()).body.decodeToString() == "absent")
    check(optional(wire(blank)).body.decodeToString() == "0")
    check(optional(wire(file, file)).status == Status.BadRequest)
    check(one.client(optional)(null) == "absent")

    val any = Endpoint(POST, "uploads", ok(text())) {
        multipartStream(Cases.UploadPart(
            title = Section.string("title").occurs(),
            copies = Section.int("copies").occurs(0, 1),
            attachment = Section.file("file").occurs(0, 1),
        ))
    }
    val events = HttpClient(routes(any.server { incoming ->
        incoming.fold("") { acc, part -> acc + when (part) {
            is UploadPart.Title -> "[${part.value}]"
            is UploadPart.Attachment -> "file"
            is UploadPart.Copies -> "count"
        } }
    }))
    check(events(wire()).body.decodeToString() == "")
    check(events(wire(empty, file, empty)).body.decodeToString() == "[]file[]")
    check(events(wire(file, file)).status == Status.BadRequest)
    val stop = IllegalStateException("storage failed")
    val failing = HttpClient(routes(upload.server { incoming ->
        incoming.forEachPart { throw stop }
        "unreachable"
    }))
    // Coroutine stack-trace recovery may wrap the original exception in a copy.
    val failure = runCatching { failing(wire(file)) }.exceptionOrNull()
    check(failure is IllegalStateException && generateSequence<Throwable>(failure) { it.cause }.any { it === stop }) {
        failure?.stackTraceToString() ?: "Handler failure was swallowed"
    }

    var opened = false
    val part = UploadPart.Attachment(FilePart(null, null, flow { opened = true; emit(a.bytes) }))
    check(runCatching { upload.encode(Multipart(part)) }.exceptionOrNull() is Rejected)
    check(!opened)
    check(runCatching { uploadForm.encode(UploadForm("A", null, emptyList())) }.exceptionOrNull() is Rejected)
    val lazy = upload.encode(Multipart(flowOf(part)))
    check(!opened)
    check(runCatching { lazy.body.toByteString() }.exceptionOrNull() is Rejected)
    check(opened)
    println("Both multipart APIs agree on absence, empty values, bounds, client checks and the OpenAPI schema.")
}
