package demo

import http.*
import http.Method.POST
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.*

@Cases
sealed interface UploadPart {
    data class Title(val value: String) : UploadPart
    data class Copies(val count: Int) : UploadPart
    data class Attachment(val file: FilePart) : UploadPart
}

val uploads = multipartStream(Cases.UploadPart(
    title = Section.string("title").length(max = 80),
    copies = Section.int("copies").range(1, 10).occurs(0, 1),
    attachment = Section.file("file").occurs(min = 1, max = 3),
))

val upload = Endpoint(POST, "uploads", ok(text())) { uploads }

@Parts
data class ProjectUpload(val id: Int, val preview: Boolean, val parts: Multipart<UploadPart>)

val uploadFiles = Endpoint(POST, "projects" / Path.int("id") / "files", ok(text())) { id ->
    Parts.ProjectUpload(id, Query.boolean("preview").default(false), uploads)
}

suspend fun checkTyped(dir: File, node: Request, example: Submission) {
    val body = uploadFiles.input.docs.single { it.location == In.Body }
    check(body.streamed && body.fields.map { it.name to it.type } ==
        listOf("title" to "string", "copies" to "integer", "file" to "file"))
    check(body.fields.map { it.required } == listOf(true, false, true) && body.fields.last().streamed)
    check(runCatching {
        Cases.UploadPart(Section.string("x"), Section("copies", Scalar.int), Section.file("x"))
    }.exceptionOrNull() is IllegalArgumentException)

    fun attachment(file: Upload) = UploadPart.Attachment(FilePart(file.filename, file.mediaType, flowOf(file.bytes)))
    val parts = Multipart(
        attachment(example.files.first()), UploadPart.Title(example.title),
        UploadPart.Copies(2), attachment(example.files.last()),
    )
    val request = ProjectUpload(42, true, parts)
    uploadFiles.encode(request).saveWire(dir, "typed")
    var earlier: FilePart? = null
    suspend fun receive(parts: Multipart<UploadPart>) = parts.fold("") { acc, part ->
        when (part) {
            is UploadPart.Title -> acc + "[" + part.value + "]"
            is UploadPart.Copies -> acc + "x" + part.count
            is UploadPart.Attachment -> {
                var size = 0
                part.file.bytes.collect { size += it.size }
                check(runCatching { part.file.bytes.collect() }.exceptionOrNull() is IllegalStateException)
                earlier = part.file
                acc + "(${part.file.filename}:$size)"
            }
        }
    }
    val app = HttpClient(routes(
        upload.server { incoming ->
            val result = receive(incoming)
            check(runCatching { incoming.forEachPart {} }.exceptionOrNull() is IllegalStateException)
            result
        },
        uploadFiles.server { (id, preview, incoming) -> "$id/$preview/" + receive(incoming) },
    ))
    val prefix = "(a.bin:5)[${example.title}]"
    check(uploadFiles.client(app)(request) == "42/true/${prefix}x2(empty.txt:0)")
    check(app(node.copy(path = listOf("uploads"))).body.decodeToString() == "${prefix}(empty.txt:0)")
    check(runCatching { earlier!!.bytes.collect() }.exceptionOrNull() is IllegalStateException)

    fun raw(name: String, text: String) = Section(name, null, null, flowOf(text.encodeToByteString()))
    suspend fun send(vararg sections: Section) = app(transfer.encode(Multipart(*sections)).copy(path = listOf("uploads")))
    check(send(raw("extra", "ignored"), raw("file", "abc"), raw("copies", "3"), raw("title", "")).body.decodeToString() == "(null:3)x3[]")
    check(send(raw("copies", "many")).status == Status.BadRequest)
    check(send(raw("title", "x".repeat(1_048_577))).status == Status.ContentTooLarge)

    val gate = CompletableDeferred<Unit>()
    val slow = flow {
        emit(ByteString(ByteArray(4096)))
        gate.await()
        emit("end".encodeToByteString())
    }
    val count = upload.client(HttpClient(routes(upload.server { incoming ->
        incoming.fold(0) { total, part ->
            if (part !is UploadPart.Attachment) return@fold total
            part.file.bytes.fold(total) { n, chunk ->
                gate.complete(Unit)
                n + chunk.size
            }
        }.toString()
    })))
    check(count(Multipart(UploadPart.Attachment(FilePart(null, null, slow)), UploadPart.Title("end"))) == "4099")
    println("Typed multipart passed KSP, path and query, metadata, ordering, scalar errors, file lifetime and incremental reads.")
    checkCounts()
}
