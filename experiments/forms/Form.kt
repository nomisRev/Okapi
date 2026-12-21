package http

import kotlinx.io.bytestring.*

// Review prototype. The nested message's query is private to the fields.
object Field : Parameters<InForm>(In.Field) {
    fun file(name: String): FileField = FileField(name)
}

fun <A> form(fields: Part<A, InForm>): FormBody<A> = FormBody(fields, false)
fun <A> multipart(fields: Part<A, InMultipart>): FormBody<A> = FormBody(fields, true)

class FormBody<A> internal constructor(
    private val fields: Part<A, InMultipart>,
    private val multipart: Boolean,
    private val limit: Long? = null,
) : Part<A, InRequest> {
    private val type = if (multipart) MediaType.Multipart.FormData else MediaType.Application.FormUrlEncoded
    override val docs = listOf(Doc(In.Body, "body", type.text, true, listOf(type), limit, fields = fields.docs))

    fun limit(bytes: Long): FormBody<A> {
        require(bytes > 0)
        return FormBody(fields, multipart, bytes)
    }

    override fun read(message: Incoming): A {
        accepting(message.headers, listOf(type))
        val said = message.headers[CONTENT_TYPE]?.let { MediaType(it) }
        val bytes = when (val body = message.body) {
            is Content.Bytes -> body.bytes
            Content.Empty -> if (said != null && !multipart) ByteString() else
                throw Rejected(listOf(Problem(In.Body, "body", true, "missing")))
            is Content.Stream -> error("Expected a bounded body")
        }
        if (multipart) return fields.read(readSections(bytes, said, fields.docs))
        val charset = said?.parameter("charset")
        if (charset != null && !utf8(charset)) {
            throw Rejected(listOf(Problem(In.Body, "body", false, "expected UTF-8", Status.UnsupportedMediaType)))
        }
        return fields.read(Incoming(emptyMap(), decodeForm(bytes), Headers.Empty, Content.Empty))
    }

    override fun write(value: A, message: Outgoing) {
        val inner = Outgoing()
        fields.write(value, inner)
        if (multipart) writeSections(inner, message)
        else {
            message.headers.add(CONTENT_TYPE, type.text)
            message.body = Content(encodeForm(inner.query.build()))
        }
    }
}

// WHATWG URL, 5.2. A space becomes + and a literal + becomes %2B.
private fun encodeForm(fields: QueryParameters): String = buildString {
    fun put(s: String) {
        val hex = "0123456789ABCDEF"
        for (byte in s.encodeToByteArray()) {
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
        put(name)
        append('=')
        put(value)
    }
}

// WHATWG URL, 5.1. Split first. Percent-decode the bytes before decoding UTF-8.
private fun decodeForm(bytes: ByteString): QueryParameters {
    fun component(start: Int, end: Int): String {
        val result = ByteArray(end - start)
        var size = 0
        var i = start
        while (i < end) {
            val b = bytes[i++]
            if (b == 37.toByte() && i + 1 < end) {
                val hi = bytes[i].toInt().toChar().digitToIntOrNull(16)
                val lo = bytes[i + 1].toInt().toChar().digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    result[size++] = (hi * 16 + lo).toByte()
                    i += 2
                    continue
                }
            }
            result[size++] = if (b == 43.toByte()) 32 else b
        }
        return result.decodeToString(0, size)
    }
    val out = QueryParameters.Builder()
    var start = 0
    while (start < bytes.size) {
        var end = start
        while (end < bytes.size && bytes[end] != 38.toByte()) end++
        if (end > start) {
            var split = start
            while (split < end && bytes[split] != 61.toByte()) split++
            out.add(component(start, split), component(minOf(split + 1, end), end))
        }
        start = end + 1
    }
    return out.build()
}
