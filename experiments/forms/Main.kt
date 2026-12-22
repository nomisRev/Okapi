package demo

import http.*
import http.Method.POST
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.*

@Parts
data class Draft(val title: String, val tags: List<String>, val copies: Int, val note: String?)

val title = Field.string("title")
val draft = form(Parts.Draft(title, Field.string("tag").list(), Field.int("copies").default(1), Field.string("note").nullable()))
val save = Endpoint(POST, "drafts", ok(text())) { Parts.Pair(Query.string("title"), draft) }

@Parts
data class Submission(val title: String, val files: List<Upload>)

val submission = multipart(Parts.Submission(title, Field.file("file").list())).limit(1024)
val attach = Endpoint(POST, "attachments", ok(text())) { submission }
val transfer = Endpoint(POST, "transfer", ok(text())) { multipartStream() }

private val label = "Café + A&B=~*"
private val sample = Draft(label, listOf("", "x,y"), 1, null)
private val binary = ByteString(byteArrayOf(0, -1, 13, 10, -128))
private val example = Submission(label, listOf(
    Upload("a.bin", MediaType.Application.OctetStream, binary),
    Upload("empty.txt", MediaType.Text.Plain, ByteString()),
))

private suspend fun checkForm(dir: File) {
    var received: Draft? = null
    val http = HttpClient(routes(save.server { (query, value) ->
        check(query == "outside")
        received = value
        value.title
    }))
    val input = "outside" to sample
    val request = save.encode(input)
    check(request.target() == "/drafts?title=outside")
    check(request.body.decodeToString() == dir.resolve("url.txt").readText())
    check(save.client(http)(input) == label && received == sample)
    check(save.input.docs.single { it.location == In.Body }.fields.map { it.name } == listOf("title", "tag", "copies", "note"))
    suspend fun post(body: String) = http(request.copy(body = Content(body)))
    check(post("&&title=A=B&note&tag=%2b&tag=%zz&copies=2").status == Status.Ok)
    check(received == Draft("A=B", listOf("+", "%zz"), 2, ""))
    val rejected = post("title=a&title=b&copies=no")
    check(rejected.status == Status.BadRequest)
    val message = rejected.body.decodeToString()
    check("field 'title'" in message && "field 'copies'" in message) { message }
    check(post("copies=4").status == Status.BadRequest)
    check(http(request.copy(headers = ["Content-Type" to "application/json"])).status == Status.UnsupportedMediaType)
    val defaults = Endpoint(POST, "empty", ok(text())) { form(Field.string("q").default("all")) }
    check(defaults.client(HttpClient(routes(defaults.server { it })))("all") == "all")
    println("Form matches URLSearchParams. Query isolation, lists, defaults, errors and KSP passed.")
}

suspend fun Request.saveWire(dir: File, id: String) {
    dir.resolve("$id.type").writeText(headers["Content-Type"]!!)
    dir.resolve("$id.body").writeBytes(body.toByteString().toByteArray())
}

private suspend fun checkMultipart(dir: File) {
    val http = HttpClient(routes(attach.server { value ->
        check(value == example) { value }
        value.title
    }))
    check(attach.client(http)(example) == label)
    val request = attach.encode(example)
    request.saveWire(dir, "bounded")
    check(request.headers != attach.encode(example).headers)
    val type = dir.resolve("node.type").readText()
    val data = ByteString(dir.resolve("node.body").readBytes())
    val node = request.copy(headers = ["Content-Type" to type], body = Content(data))
    check(http(node).body.decodeToString() == label)
    val quoted = type.substringBefore('=') + "=\"" + type.substringAfter('=') + "\""
    check(http(node.copy(headers = ["Content-Type" to quoted])).status == Status.Ok)
    check(http(node.copy(headers = ["Content-Type" to "multipart/form-data"])).status == Status.BadRequest)
    check(http(node.copy(body = Content(ByteString(ByteArray(1025))))).status == Status.ContentTooLarge)
    check(http(node.copy(body = Content(data.substring(0, data.size - 10)))).status == Status.BadRequest)
    println("Multipart record matches FormData. File before title, repeated names, 413 and malformed input passed.")

    val stream = HttpClient(routes(transfer.server { parts ->
        val seen = mutableListOf<String>()
        parts.forEachPart { part ->
            val bytes = Content(part.bytes).toByteString()
            seen += part.filename ?: part.name
            when (part.filename) {
                "a.bin" -> check(bytes == binary)
                "empty.txt" -> check(bytes.size == 0)
                null -> check(bytes.decodeToString() == label)
                else -> error("unexpected file")
            }
        }
        seen.joinToString()
    }))
    val outgoing = Multipart(flow {
        for (file in example.files) emit(Section("file", file.filename, file.mediaType, flowOf(file.bytes)))
        emit(Section("title", null, null, flowOf(label.encodeToByteString())))
    })
    transfer.encode(outgoing).saveWire(dir, "streamed")
    check(transfer.client(stream)(outgoing) == "a.bin, empty.txt, title")
    val upload = node.copy(path = listOf("transfer"))
    val chunks = flow { for (i in 0 until data.size) emit(data.substring(i, i + 1)) }
    check(stream(upload.copy(body = Content(chunks))).body.decodeToString() == "a.bin, title, empty.txt")
    check(stream(upload.copy(body = Content(data.substring(0, data.size - 10)))).status == Status.BadRequest)
    var escaped: Flow<ByteString>? = null
    val skip = HttpClient(routes(transfer.server { parts ->
        var text = ""
        parts.forEachPart { section ->
            if (section.name == "title") text = Content(section.bytes).decodeToString()
            else escaped = section.bytes
        }
        text
    }))
    check(skip(upload).body.decodeToString() == label)
    check(runCatching { escaped!!.collect() }.exceptionOrNull() is IllegalStateException)
    println("Sequential sections passed one-byte chunks, skipping, expired file and incomplete closing delimiter.")

    // A buffered decoder would deadlock. The producer waits for the handler before finishing the file.
    val started = CompletableDeferred<Unit>()
    val payload = flow {
        emit(ByteString(ByteArray(4096)))
        started.await()
        emit(binary)
    }
    val count = transfer.client(HttpClient(routes(transfer.server { parts ->
        var size = 0
        parts.forEachPart { part ->
            part.bytes.collect {
                size += it.size
                started.complete(Unit)
            }
        }
        size.toString()
    })))
    check(count(Multipart(Section("file", "slow.bin", null, payload))) == "4101")
    println("The handler saw bytes before the producer finished.")
    checkTyped(dir, node, example)
}

fun main(args: Array<String>) = runBlocking {
    val dir = File(args.single())
    checkForm(dir)
    checkValues()
    withTimeout(10_000) { checkMultipart(dir) }
}
