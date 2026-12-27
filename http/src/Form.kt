package http

import kotlinx.io.bytestring.ByteString

/** A named field of a form. Text fields work in both encodings and files require [multipart]. */
object Field : Parameters<InForm>(In.Field) {
    fun file(name: String): FileField = FileField(name)
}

/** One URL-encoded request body, for example `form(Parts.Pair(Field.string("title"), Field.int("copies").default(1)))`. */
fun <A> form(fields: Part<A, InForm>): FormBody<A> =
    FormBody(
        fields, MediaType.Application.FormUrlEncoded,
        decode = { bytes, said, _ -> readForm(bytes, said) },
        encode = { inner, message, _ ->
            message.headers.add(CONTENT_TYPE, MediaType.Application.FormUrlEncoded.text)
            message.body = Content(encodeForm(inner.query.build()))
        },
    )

/** A request body whose fields together give an [A]. A field and a query parameter can use the same name independently. */
class FormBody<A> internal constructor(
    private val fields: Part<A, InMultipart>,
    private val type: MediaType,
    private val decode: (ByteString, MediaType?, List<Doc>) -> Incoming,
    private val encode: (Outgoing, Outgoing, List<Doc>) -> Unit,
    limit: Long? = null,
) : Part<A, InRequest> {
    private val mediaTypes = [type]
    private val fieldDocs = fields.docs
    override val docs = [Doc(In.Body, "body", type.text, true, mediaTypes, limit, fields = fieldDocs)]

    /** The most bytes the server reads of the complete encoded form. The default is [Body.DEFAULT_LIMIT]. */
    fun limit(bytes: Long): FormBody<A> {
        require(bytes > 0) { "A limit of $bytes bytes leaves no body to read." }
        return FormBody(fields, type, decode, encode, bytes)
    }

    override fun read(message: Incoming): A {
        val text = message.headers[CONTENT_TYPE]
        val said = text?.let(MediaType::parseOrNull)
        if (text != null) accepting(text, said, mediaTypes)
        val bytes = when (val body = message.body) {
            is Content.Bytes -> body.bytes
            // An empty form may have only defaulted or nullable fields. Some engines give no bytes for it.
            Content.Empty -> if (said != null) ByteString() else throw Rejected([Problem(In.Body, "body", true, "missing")])
            is Content.Stream -> error("A form needs all of its bytes: Content.toByteString() reads a stream to its end.")
        }
        return fields.read(decode(bytes, said, fieldDocs))
    }

    override fun write(value: A, message: Outgoing) {
        val inner = Outgoing()
        fields.write(value, inner)
        message.inspectForm?.invoke(inner)
        encode(inner, message, fieldDocs)
    }
}

private fun readForm(bytes: ByteString, said: MediaType?): Incoming {
    val charset = said?.parameter("charset")
    if (charset != null && !utf8(charset)) {
        throw Rejected([Problem(In.Body, "body", false, "expected UTF-8", Status.UnsupportedMediaType)])
    }
    return Incoming(emptyMap(), decodeForm(bytes.toByteArray()), Headers.Empty, Content.Empty)
}

// WHATWG URL, 5.1. Split first. Decode each component in its own slice so an escaped '&' or '=' stays in the value.
private fun decodeForm(bytes: ByteArray): QueryParameters {
    fun component(start: Int, end: Int): String {
        var write = start
        var read = start
        while (read < end) {
            val byte = bytes[read++]
            if (byte == '%'.code.toByte() && read + 1 < end) {
                val hi = bytes[read].toInt().toChar().digitToIntOrNull(16)
                val lo = bytes[read + 1].toInt().toChar().digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    bytes[write++] = (hi * 16 + lo).toByte()
                    read += 2
                    continue
                }
            }
            bytes[write++] = if (byte == '+'.code.toByte()) ' '.code.toByte() else byte
        }
        return bytes.decodeToString(start, write)
    }

    val fields = QueryParameters.Builder()
    var start = 0
    while (start < bytes.size) {
        var end = start
        while (end < bytes.size && bytes[end] != '&'.code.toByte()) end++
        if (end > start) {
            var split = start
            while (split < end && bytes[split] != '='.code.toByte()) split++
            fields.add(component(start, split), if (split == end) "" else component(split + 1, end))
        }
        start = end + 1
    }
    return fields.build()
}

// WHATWG URL, 5.2. Space becomes '+', '+' becomes "%2B", and '*' stays as it is.
private fun encodeForm(fields: QueryParameters): String = buildString {
    fun component(text: String) {
        val hex = "0123456789ABCDEF"
        for (byte in text.encodeToByteArray()) {
            val n = byte.toInt() and 255
            when (val c = n.toChar()) {
                in 'A'..'Z', in 'a'..'z', in '0'..'9', '*', '-', '.', '_' -> append(c)
                ' ' -> append('+')
                else -> append('%').append(hex[n / 16]).append(hex[n % 16])
            }
        }
    }
    fields.forEach { name, value ->
        if (isNotEmpty()) append('&')
        component(name)
        append('=')
        component(value)
    }
}
