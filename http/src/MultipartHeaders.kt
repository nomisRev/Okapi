package http

import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString

// Per section, including the empty line. Also bounds the size of a header waiting for its first CRLF.
internal const val MAX_MULTIPART_HEADERS = 16 * 1024

internal fun multipartHeadersTooLarge(): Nothing =
    badMultipart("multipart section headers exceed $MAX_MULTIPART_HEADERS bytes", Status.ContentTooLarge)

private fun Char.isControl(): Boolean = this < ' ' && this != '\t' || this == '\u007f'

// HTML, 4.10.22.8. A MIME quoted pair also protects a literal backslash.
private fun StringBuilder.quoted(value: String) {
    append('"')
    for (char in value) {
        when (char) {
            '\\' -> append("\\\\")
            '\r' -> append("%0D")
            '\n' -> append("%0A")
            '"' -> append("%22")
            else -> if (char.isControl()) badMultipart("invalid character in multipart parameter") else append(char)
        }
    }
    append('"')
}

// Only these three escapes have a meaning here, even when submitted literally.
private fun unescape(value: String): String =
    value.replace("%0D", "\r").replace("%0A", "\n").replace("%22", "\"")

// RFC 7578, 4.2–4.4. Filenames are optional even for files. Never emit filename*.
internal fun multipartHeader(boundary: String, name: String, filename: String?, type: MediaType?): ByteString {
    if (name.length > MAX_MULTIPART_HEADERS || (filename?.length ?: 0) > MAX_MULTIPART_HEADERS ||
        (type?.text?.length ?: 0) > MAX_MULTIPART_HEADERS) multipartHeadersTooLarge()
    val result = buildString {
        append("--").append(boundary).append("\r\nContent-Disposition: form-data; name=")
        quoted(name)
        if (filename != null) {
            append("; filename=")
            quoted(filename)
        }
        if (type != null) append("\r\nContent-Type: ").append(type.text)
        append("\r\n\r\n")
    }.encodeToByteString()
    if (result.size - boundary.length - 4 > MAX_MULTIPART_HEADERS) multipartHeadersTooLarge()
    return result
}

// RFC 7578, 4.2 and 4.8. Only the disposition and media type are used.
internal fun multipartStart(bytes: ByteArray, end: Int): Start {
    val headers = try {
        bytes.decodeToString(0, end, throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        badMultipart("multipart section headers are not UTF-8")
    }
    var disposition: String? = null
    var type: MediaType? = null
    // Unfold continued MIME fields before interpreting their values (RFC 5322, 2.2.3).
    for (line in headers.replace("\r\n ", " ").replace("\r\n\t", "\t").splitToSequence("\r\n")) {
        val colon = line.indexOf(':')
        if (colon <= 0 || line.any { it.isControl() }) badMultipart("invalid multipart section header")
        val field = line.substring(0, colon)
        if (!field.all { it.isTokenChar() }) badMultipart("invalid multipart section header name")
        val value = line.substring(colon + 1).trim(' ', '\t')
        when (field.lowercase()) {
            "content-disposition" -> {
                if (disposition != null) badMultipart("duplicate Content-Disposition in multipart section")
                disposition = value
            }
            "content-type" -> {
                if (type != null) badMultipart("duplicate Content-Type in multipart section")
                type = MediaType.parseOrNull(value) ?: badMultipart("invalid Content-Type in multipart section")
            }
        }
    }
    return parseDisposition(disposition ?: badMultipart("missing Content-Disposition in multipart section"), type)
}

// RFC 2183, 2 and RFC 2045, 5.1. A semicolon within a quoted value is part of the value.
private fun parseDisposition(text: String, type: MediaType?): Start {
    var i = 0
    fun invalid(): Nothing = badMultipart("invalid Content-Disposition in multipart section")
    fun spaces() {
        while (i < text.length && (text[i] == ' ' || text[i] == '\t')) i++
    }
    fun token(): String {
        val start = i
        while (i < text.length && text[i].isTokenChar()) i++
        if (i == start) invalid()
        return text.substring(start, i)
    }
    fun value(): String {
        if (text.getOrNull(i) != '"') return token()
        i++
        val out = StringBuilder()
        while (i < text.length) {
            val char = text[i++]
            if (char == '"') return out.toString()
            if (char == '\\') {
                if (i == text.length) invalid()
                out.append(text[i++])
            } else out.append(char)
        }
        invalid()
    }
    if (!token().equals("form-data", ignoreCase = true)) invalid()
    var name: String? = null
    var filename: String? = null
    spaces()
    while (i < text.length) {
        if (text[i++] != ';') invalid()
        spaces()
        val key = token()
        spaces()
        if (i == text.length || text[i++] != '=') invalid()
        spaces()
        val parameter = value()
        when (key.lowercase()) {
            "name" -> {
                if (name != null) invalid()
                name = unescape(parameter)
            }
            "filename" -> {
                if (filename != null) invalid()
                filename = unescape(parameter)
            }
        }
        spaces()
    }
    return Start(name ?: badMultipart("missing name in multipart section"), filename, type)
}
