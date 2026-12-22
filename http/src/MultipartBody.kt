package http

import kotlinx.io.bytestring.*

/** A complete upload. The filename and media type are supplied by the sender. */
data class Upload(val filename: String?, val mediaType: MediaType?, val bytes: ByteString)

/** A bounded multipart/form-data request. For one file at a time use [multipartStream]. */
fun <A> multipart(fields: Part<A, InMultipart>, limits: MultipartLimits = MultipartLimits()): FormBody<A> =
    FormBody(fields, MediaType.Multipart.FormData, limits::readSections, limits::writeSections)

class FileField internal constructor(
    private val name: String,
    private val size: ByteSize? = null,
    private val rules: List<Rule<Upload>> = emptyList(),
) : Part<Upload, InMultipart>, Validatable<Upload, FileField> {
    private fun doc(count: Repetition? = null) = Doc(
        In.Field, name, "file", required = count == null || count.min > 0,
        constraints = rules.constraints() + listOfNotNull(size), occurrences = count, file = true,
    )

    override val docs = listOf(doc())

    override fun validate(rule: Rule<Upload>): FileField = FileField(name, size, rules + rule)

    /** Bounds on the payload of each file, excluding the headers and delimiters. */
    fun byteSize(min: Long = 0, max: Long? = null): FileField {
        val next = ByteSize(min, max)
        return FileField(name, size?.intersect(next) ?: next, rules)
    }

    private fun verify(file: Upload) {
        size?.check(file.bytes.size.toLong(), true, ::Rejected, In.Field, name)
        checked(In.Field, name) { rules.check(file) }
    }

    override fun read(message: Incoming): Upload {
        val files = message.files[name].orEmpty()
        return files.singleOrNull()?.also(::verify)
            ?: throw Rejected(listOf(Problem(In.Field, name, files.isEmpty(), "expected one file, received ${files.size}")))
    }

    override fun write(value: Upload, message: Outgoing) {
        verify(value)
        message.files = message.files + (name to listOf(value))
    }

    fun nullable(): Part<Upload?, InMultipart> = PartOf(
        docs.notRequired(),
        { message -> orElse({ null }) { read(message) } },
        { value, out -> if (value != null) write(value, out) },
    )

    /** RFC 7578, 4.3 and 5.2. One section per file, in order, even for identical copies. */
    fun list(min: Int = 0, max: Int? = null): Part<List<Upload>, InMultipart> {
        val count = Repetition(min, max, distinct = false)
        fun check(files: List<Upload>): List<Upload> {
            count.check(In.Field, name, files.size)
            return files.onEach(::verify)
        }
        return PartOf(
            listOf(doc(count)),
            { check(it.files[name].orEmpty()) },
            { files, out -> out.files = out.files + (name to check(files)) },
        )
    }
}

private fun MultipartLimits.writeSections(fields: Outgoing, out: Outgoing, docs: List<Doc>) {
    val boundary = newBoundary()
    val builder = ByteStringBuilder()
    val crlf = "\r\n".encodeToByteString()
    var count = 0L
    fun put(name: String, data: ByteString, filename: String? = null, type: MediaType? = null) {
        checkCount(++count)
        builder.append(header(boundary, name, filename, type))
        builder.append(data)
        builder.append(crlf)
    }
    val text = fields.query.build()
    // RFC 7578, 5.2. Use declaration order across names and list order within each name.
    for (field in docs) {
        val name = field.name
        if (field.file) {
            for (file in fields.files[name].orEmpty()) put(name, file.bytes, file.filename, file.mediaType)
        } else {
            for (value in text.all(name)) put(name, value.encodeToByteString())
        }
    }
    builder.append(multipartClose(boundary))
    out.headers.add(CONTENT_TYPE, "multipart/form-data; boundary=$boundary")
    out.body = Content(builder.toByteString())
}

private fun MultipartLimits.readSections(bytes: ByteString, type: MediaType?, docs: List<Doc>): Incoming {
    val decoder = MultipartDecoder(multipartBoundary(type), this)
    val text = QueryParameters.Builder()
    val files = mutableMapOf<String, MutableList<Upload>>()
    val names = docs.associateBy { it.name }
    var data = ByteStringBuilder()
    lateinit var head: Start
    fun consume(frame: Frame) {
        when (frame) {
            is Start -> head = frame
            is Data -> if (head.name in names) data.append(frame.bytes)
            End -> {
                val field = names[head.name] ?: return
                val value = data.toByteString()
                data = ByteStringBuilder()
                // RFC 7578, 4.2. A file need not have a filename.
                if (field.file) {
                    files.getOrPut(head.name) { mutableListOf() }.add(Upload(head.filename, head.type, value))
                } else {
                    // RFC 7578, 4.4–4.5. Honor a text part's charset.
                    if (head.filename != null) throw Rejected(listOf(Problem(In.Field, head.name, false, "expected text")))
                    text.add(head.name, value.decodeText(head.type?.parameter("charset")))
                }
            }
        }
    }
    decoder.feed(bytes, ::consume)
    decoder.finish().forEach(::consume)
    return Incoming(emptyMap(), text.build(), Headers.Empty, Content.Empty).also { it.files = files }
}
