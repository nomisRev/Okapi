package http

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.*
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.uuid.Uuid

data class Upload(val filename: String?, val mediaType: MediaType?, val bytes: ByteString)

class FileField internal constructor(private val name: String, private val size: ByteSize? = null) : Part<Upload, InMultipart> {
    private val doc = Doc(In.Field, name, "file", true, field = FieldShape(FieldKind.File, Occurrences.One),
        constraints = listOfNotNull(size))
    override val docs = listOf(doc)

    fun byteSize(min: Long = 0, max: Long? = null): FileField {
        require(size == null)
        return FileField(name, ByteSize(min, max))
    }

    private fun verify(file: Upload) {
        size?.check(file.bytes.size.toLong(), true, ::Rejected, In.Field, name)
    }

    override fun read(message: Incoming): Upload {
        val files = message.files[name].orEmpty()
        return files.singleOrNull()?.also(::verify) ?: throw Rejected(listOf(Problem(In.Field, name, files.isEmpty(), "expected one file")))
    }

    override fun write(value: Upload, message: Outgoing) {
        verify(value)
        message.files = message.files + (name to listOf(value))
    }

    fun nullable(): Part<Upload?, InMultipart> = PartOf(
        listOf(doc.withCount(Occurrences.Optional)),
        { message -> orElse({ null }) { read(message) } },
        { value, out -> if (value != null) write(value, out) },
    )

    fun list(min: Int = 0, max: Int? = null): Part<List<Upload>, InMultipart> = PartOf<List<Upload>, InMultipart>(
        listOf(doc),
        { it.files[name].orEmpty().onEach(::verify) },
        { files, out -> out.files = out.files + (name to files.onEach(::verify)) },
    ).bounded(Occurrences.repeated(min, max))
}

// A file on the wire can come before the first text field.
data class Section(val name: String, val filename: String?, val mediaType: MediaType?, val bytes: Flow<ByteString>) {
    companion object
}

fun multipartStream(): Part<Multipart<Section>, InRequest> = streamSections(emptyList(), { it }, { it })

private inline fun <T> Incoming.readField(read: () -> T): T = try {
    read()
} catch (e: Rejected) {
    throw refused(e.problems)
}

@OptIn(ExperimentalAtomicApi::class)
internal fun <A : Any> streamSections(
    fields: List<Doc>,
    decode: suspend (Section) -> A?,
    encode: (A) -> Section,
): Part<Multipart<A>, InRequest> = PartOf(
    listOf(Doc(In.Body, "body", "multipart/form-data", true, listOf(MediaType.Multipart.FormData), streamed = true, fields = fields)),
    { input ->
        accepting(input.headers, listOf(MediaType.Multipart.FormData))
        val boundary = boundary(input.headers[CONTENT_TYPE]?.let { MediaType(it) })
        val started = AtomicBoolean(false)
        var completed = false
        var failure: Throwable? = null
        val counts = Counts(fields)
        val incoming = sections(input, boundary, fields).mapNotNull { section ->
            input.readField {
                counts.accept(section.name)
                decode(section)
            }
        }.onCompletion { cause ->
            if (cause == null) input.readField { counts.finish() }
        }.onCompletion { cause ->
            failure = cause
            completed = true
        }.onStart {
            check(started.compareAndSet(false, true)) { "Read incoming multipart only once" }
        }
        // A handler may ignore the input. Verify the contract before encoding a success.
        if (fields.isNotEmpty()) input.finishMultipart = {
            if (!started.load()) incoming.collect()
            check(completed) { "Finish reading multipart inside the handler" }
            failure?.let { throw it }
        }
        Multipart(incoming)
    },
    { parts, out ->
        // Preflight known cases without opening a single file. A producer is checked as it sends.
        val prepared = parts.known?.let { values ->
            val counts = Counts(fields)
            values.map { encode(it).also { part -> counts.accept(part.name) } }.also { counts.finish() }
        }
        val boundary = begin(out)
        out.body = Content(flow {
            suspend fun send(part: Section) {
                emit(header(boundary, part.name, part.filename, part.mediaType))
                val size = fields.firstOrNull { it.name == part.name }?.constraints?.filterIsInstance<ByteSize>()?.singleOrNull()
                emitAll(part.bytes.measure(size, In.Field, part.name, ::Rejected))
                emit(crlf)
            }
            if (prepared != null) for (part in prepared) send(part)
            else {
                val counts = Counts(fields)
                parts.forEachPart { value ->
                    val part = encode(value)
                    counts.accept(part.name)
                    send(part)
                }
                counts.finish()
            }
            emit(close(boundary))
        })
    },
)

// RFC 7578, 4.1–4.4. This probe uses only the browser's quoted name and filename syntax.
private fun begin(out: Outgoing): String {
    val boundary = "form-" + Uuid.random()
    out.headers.add(CONTENT_TYPE, "multipart/form-data; boundary=$boundary")
    return boundary
}

private fun boundary(type: MediaType?): String = type?.parameter("boundary")?.takeIf { it.length in 1..70 }
    ?: throw Rejected(listOf(Problem(In.Body, "body", false, "expected a boundary")))

private val crlf = "\r\n".encodeToByteString()
private fun close(boundary: String) = "--$boundary--\r\n".encodeToByteString()

private fun header(boundary: String, name: String, filename: String?, type: MediaType?): ByteString = buildString {
    // WHATWG HTML, 4.10.22.8
    fun escape(s: String) = s.replace("\r", "%0D").replace("\n", "%0A").replace("\"", "%22")
    append("--$boundary\r\nContent-Disposition: form-data; name=\"${escape(name)}\"")
    if (filename != null) append("; filename=\"${escape(filename)}\"")
    if (type != null) append("\r\nContent-Type: $type")
    append("\r\n\r\n")
}.encodeToByteString()

internal fun writeSections(fields: Outgoing, out: Outgoing) {
    val boundary = begin(out)
    val builder = ByteStringBuilder()
    fun put(name: String, file: Upload) {
        builder.append(header(boundary, name, file.filename, file.mediaType))
        builder.append(file.bytes)
        builder.append(crlf)
    }
    fields.query.build().forEach { name, value -> put(name, Upload(null, null, value.encodeToByteString())) }
    for ((name, files) in fields.files) for (file in files) put(name, file)
    builder.append(close(boundary))
    out.body = Content(builder.toByteString())
}

internal fun readSections(bytes: ByteString, type: MediaType?, docs: List<Doc>): Incoming {
    val decoder = Decoder(boundary(type))
    val text = QueryParameters.Builder()
    val files = mutableMapOf<String, MutableList<Upload>>()
    val names = docs.associateBy { it.name }
    var data = ByteStringBuilder()
    lateinit var head: Start
    try {
        for (frame in decoder.feed(bytes)) when (frame) {
            is Start -> head = frame
            is Data -> data.append(frame.bytes)
            End -> {
                val value = data.toByteString()
                if (names[head.name]?.field?.kind == FieldKind.File) {
                    files.getOrPut(head.name) { mutableListOf() }.add(Upload(head.filename, head.type, value))
                } else if (head.name in names) {
                    if (head.filename != null) throw Rejected(listOf(Problem(In.Field, head.name, false, "expected text")))
                    text.add(head.name, value.decodeText(head.type?.parameter("charset")))
                }
                data = ByteStringBuilder()
            }
        }
        decoder.finish()
    } catch (e: IllegalArgumentException) {
        throw Rejected(listOf(Problem(In.Body, "body", false, e.message ?: "bad multipart")))
    }
    return Incoming(emptyMap(), text.build(), Headers.Empty, Content.Empty).also { it.files = files }
}

private fun sections(input: Incoming, boundary: String, fields: List<Doc>): Flow<Section> = flow {
    coroutineScope {
        val parser = Decoder(boundary)
        val frames = flow {
            input.body.chunks().collect { chunk -> for (frame in parser.feed(chunk)) emit(frame) }
            parser.finish()
        }.catch { e ->
            if (e !is IllegalArgumentException) throw e
            throw input.refused(listOf(Problem(In.Body, "body", false, e.message ?: "bad multipart")))
        }.buffer(0).produceIn(this)
        try {
            for (head in frames) {
                check(head is Start)
                var live = true
                var started = false
                var ended = false
                val size = fields.firstOrNull { it.name == head.name }?.constraints?.filterIsInstance<ByteSize>()?.singleOrNull()
                var total = 0L
                suspend fun next(): Frame {
                    val frame = frames.receive()
                    if (frame is Data) total += frame.bytes.size
                    if (frame === End) ended = true
                    size?.check(total, ended, input.refused, In.Field, head.name)
                    return frame
                }
                val bytes = flow {
                    check(live && !started) { "Read the section once inside fold or forEachPart" }
                    started = true
                    while (true) {
                        val frame = next()
                        if (frame === End) break
                        emit((frame as Data).bytes)
                    }
                }
                try {
                    emit(Section(head.name, head.filename, head.type, bytes))
                } finally {
                    live = false
                }
                while (!ended) next()
                size?.check(total, true, input.refused, In.Field, head.name)
            }
        } finally {
            frames.cancel()
        }
    }
}
