package http

import kotlin.jvm.JvmInline
import kotlin.jvm.JvmName

/**
 * The media type of a body: `MediaType.Application.Json`, or `MediaType("text/vnd.a")` for one that has no name here.
 *
 * It is a `String` at run time, normalised once when it is made, as RFC 9110 compares its parts:
 * the type, the subtype and the names of the parameters are lowercase, and so is the value of `charset`.
 * Every other value keeps its case (`boundary` is case-sensitive), and quotes are kept only where a value needs them.
 * So `Application/JSON; Charset="UTF-8"` is `application/json; charset=utf-8`, and two media types are equal when their texts are.
 */
@JvmInline
value class MediaType private constructor(val text: String) {
    /** `application` of `application/json`. */
    val type: String get() = text.substring(0, text.indexOf('/'))

    /** `json` of `application/json`. */
    val subtype: String get() = text.substring(text.indexOf('/') + 1, essenceEnd())

    /** The value of the parameter [name], without quotes: `utf-8` of `text/plain; charset=utf-8`. `null` when it has none. */
    fun parameter(name: String): String? {
        var found: String? = null
        forEachParameter { nameStart, nameEnd, valueStart, valueEnd ->
            if (found == null && nameEnd - nameStart == name.length && text.regionMatches(nameStart, name, 0, name.length, ignoreCase = true)) {
                found = unquote(text, valueStart, valueEnd)
            }
        }
        return found
    }

    /**
     * Whether a body that says it is [received] is read as this one: the type and the subtype are the same,
     * and no parameter that both name has another value in [received]. A parameter that [received] leaves out is no conflict.
     * So `text/plain; charset=utf-8` reads `text/plain` and `text/plain; charset=UTF-8; format=flowed`, and refuses `charset=iso-8859-1`.
     */
    fun accepts(received: MediaType): Boolean {
        val end = essenceEnd()
        if (received.essenceEnd() != end || !text.regionMatches(0, received.text, 0, end)) return false
        var conflict = false
        forEachParameter { nameStart, nameEnd, valueStart, valueEnd ->
            if (!conflict && received.differs(text, nameStart, nameEnd, valueStart, valueEnd)) conflict = true
        }
        return !conflict
    }

    /** This media type without the parameter [name]: `text/plain` of `text/plain; charset=utf-8`. */
    internal fun without(name: String): MediaType {
        var result = this
        forEachParameter { nameStart, nameEnd, _, valueEnd ->
            if (nameEnd - nameStart == name.length && text.regionMatches(nameStart, name, 0, name.length, ignoreCase = true)) {
                result = MediaType(text.removeRange(nameStart - 2, valueEnd))
            }
        }
        return result
    }

    /** The text, as it is written in a `Content-Type`. */
    override fun toString(): String = text

    /** Whether this has the parameter that [other] names between these indices, with another value than [other] gives it. */
    private fun differs(other: String, nameStart: Int, nameEnd: Int, valueStart: Int, valueEnd: Int): Boolean {
        var differs = false
        forEachParameter { ns, ne, vs, ve ->
            if (ne - ns == nameEnd - nameStart && text.regionMatches(ns, other, nameStart, ne - ns)) {
                differs = ve - vs != valueEnd - valueStart || !text.regionMatches(vs, other, valueStart, ve - vs)
            }
        }
        return differs
    }

    /** Where `type/subtype` ends: at the first `;`, or at the end. */
    private fun essenceEnd(): Int = text.indexOf(';').let { if (it < 0) text.length else it }

    /** Each parameter of the normalised text, as the indices of its name and of its value, quotes included. */
    private inline fun forEachParameter(block: (nameStart: Int, nameEnd: Int, valueStart: Int, valueEnd: Int) -> Unit) {
        var i = essenceEnd()
        // The normal form: `; name=value` or `; name="quoted"`, and nothing else.
        while (i < text.length) {
            val nameStart = i + 2
            val nameEnd = text.indexOf('=', nameStart)
            val valueStart = nameEnd + 1
            var valueEnd = valueStart
            if (text[valueStart] == '"') {
                valueEnd++
                while (text[valueEnd] != '"') valueEnd += if (text[valueEnd] == '\\') 2 else 1
                valueEnd++
            } else {
                while (valueEnd < text.length && text[valueEnd] != ';') valueEnd++
            }
            block(nameStart, nameEnd, valueStart, valueEnd)
            i = valueEnd
        }
    }

    companion object {
        /**
         * [text] as a media type, normalised: `MediaType("text/vnd.a")`. It throws [IllegalArgumentException] when [text] is not [valid].
         * The constructor is private, so that every media type is normalised: inside this class `MediaType(…)` is that constructor.
         */
        @JvmName("parse")
        operator fun invoke(text: String): MediaType = MediaType(
            requireNotNull(normalise(text)) { "`$text` is not a media type: it is `type/subtype`, and parameters of the form `; name=value` (RFC 9110, 8.3.1)." },
        )
    }

    companion {
        /**
         * Whether [text] is a media type (RFC 9110, 8.3.1): `type/subtype`, and parameters that are tokens or quoted strings.
         * An engine, or a part that reads a `Content-Type`, asks this of what came over the wire before it makes a [MediaType] of it.
         */
        fun valid(text: String): Boolean = normalise(text) != null

        /** [text] as a media type, or `null` when it is not one: for what came over the wire. */
        internal fun parseOrNull(text: String): MediaType? = normalise(text)?.let(::MediaType)

        private fun known(text: String): MediaType = MediaType(checkNotNull(normalise(text)))
    }

    // The media types that Ktor or http4k name, by their type: `MediaType.Image.Png`, or `Image.Png` with `import http.MediaType.Image`.
    // They have no parameters: a body that needs one says it, as `text()` says `charset=utf-8`.

    /** `application/…` */
    object Application {
        val Json: MediaType = known("application/json")
        val NdJson: MediaType = known("application/x-ndjson")
        val ProblemJson: MediaType = known("application/problem+json")
        val HalJson: MediaType = known("application/hal+json")
        val LdJson: MediaType = known("application/ld+json")
        val JrdJson: MediaType = known("application/jrd+json")
        val Cbor: MediaType = known("application/cbor")
        val ProtoBuf: MediaType = known("application/protobuf")
        val Xml: MediaType = known("application/xml")
        val ProblemXml: MediaType = known("application/problem+xml")
        val XmlDtd: MediaType = known("application/xml-dtd")
        val Atom: MediaType = known("application/atom+xml")
        val Rss: MediaType = known("application/rss+xml")
        val Soap: MediaType = known("application/soap+xml")
        val Yaml: MediaType = known("application/yaml")
        val FormUrlEncoded: MediaType = known("application/x-www-form-urlencoded")
        val OctetStream: MediaType = known("application/octet-stream")
        val Pdf: MediaType = known("application/pdf")
        val Zip: MediaType = known("application/zip")
        val GZip: MediaType = known("application/gzip")
        val Wasm: MediaType = known("application/wasm")
        val Docx: MediaType = known("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        val Xlsx: MediaType = known("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
        val Pptx: MediaType = known("application/vnd.openxmlformats-officedocument.presentationml.presentation")
    }

    /** `text/…` */
    object Text {
        val Plain: MediaType = known("text/plain")
        val Html: MediaType = known("text/html")
        val Css: MediaType = known("text/css")
        val Csv: MediaType = known("text/csv")
        /** The only name for JavaScript since RFC 9239: `application/javascript` is obsolete. */
        val JavaScript: MediaType = known("text/javascript")
        val Markdown: MediaType = known("text/markdown")
        val VCard: MediaType = known("text/vcard")
        val Xml: MediaType = known("text/xml")
        val EventStream: MediaType = known("text/event-stream")
    }

    /** `image/…` */
    object Image {
        val Png: MediaType = known("image/png")
        val Jpeg: MediaType = known("image/jpeg")
        val Gif: MediaType = known("image/gif")
        val Webp: MediaType = known("image/webp")
        val Avif: MediaType = known("image/avif")
        val Apng: MediaType = known("image/apng")
        val Svg: MediaType = known("image/svg+xml")
        val Bmp: MediaType = known("image/bmp")
        val Tiff: MediaType = known("image/tiff")
        val Heic: MediaType = known("image/heic")
        val Heif: MediaType = known("image/heif")
        val Jxl: MediaType = known("image/jxl")
        val Icon: MediaType = known("image/x-icon")
    }

    /** `audio/…` */
    object Audio {
        val Mp4: MediaType = known("audio/mp4")
        val Mpeg: MediaType = known("audio/mpeg")
        val Ogg: MediaType = known("audio/ogg")
    }

    /** `video/…` */
    object Video {
        val Mp4: MediaType = known("video/mp4")
        val Mpeg: MediaType = known("video/mpeg")
        val Ogg: MediaType = known("video/ogg")
        val QuickTime: MediaType = known("video/quicktime")
    }

    /** `font/…` */
    object Font {
        val Otf: MediaType = known("font/otf")
        val Ttf: MediaType = known("font/ttf")
        val Sfnt: MediaType = known("font/sfnt")
        val Woff: MediaType = known("font/woff")
        val Woff2: MediaType = known("font/woff2")
        val Collection: MediaType = known("font/collection")
    }

    /** `multipart/…` */
    object Multipart {
        val FormData: MediaType = known("multipart/form-data")
        val Mixed: MediaType = known("multipart/mixed")
        val Alternative: MediaType = known("multipart/alternative")
        val Related: MediaType = known("multipart/related")
        val Signed: MediaType = known("multipart/signed")
        val Encrypted: MediaType = known("multipart/encrypted")
        val ByteRanges: MediaType = known("multipart/byteranges")
    }

    /** `message/…` */
    object Message {
        val Http: MediaType = known("message/http")
    }
}

/**
 * This media type, when a body can be in it. A type or a subtype that is `*` makes a range of an `Accept`:
 * no body says that it is in one, so a body declared in it would refuse every upload with a 415.
 */
internal fun MediaType.declared(): MediaType {
    require(type != "*" && subtype != "*") { "A body is in one media type, and $this is a range of them: name it, as `image/png`." }
    return this
}

/** The normal form of [text], or `null` when it is not a media type. It is [text] itself when that is already normal. */
private fun normalise(text: String): String? {
    // Most media types are `type/subtype` in lowercase, and that is their normal form.
    if (isSimple(text)) return text
    var i = skipSpaces(text, 0)
    val typeEnd = token(text, i)
    if (typeEnd == i || typeEnd >= text.length || text[typeEnd] != '/') return null
    val subtypeEnd = token(text, typeEnd + 1)
    if (subtypeEnd == typeEnd + 1) return null
    val out = StringBuilder(text.length)
    out.append(text, i, subtypeEnd)
    lowercase(out, 0)
    i = skipSpaces(text, subtypeEnd)
    // Where each name starts and ends in [out]. A parameter given twice is no media type: which of the two would be read?
    var names: IntArray? = null
    var count = 0
    while (i < text.length) {
        if (text[i] != ';') return null
        i = skipSpaces(text, i + 1)
        // `type/subtype;` and `a=1;;b=2` are allowed: an empty parameter is no parameter.
        if (i == text.length || text[i] == ';') continue
        val nameEnd = token(text, i)
        if (nameEnd == i || nameEnd >= text.length || text[nameEnd] != '=') return null
        out.append("; ")
        val nameStart = out.length
        lowercase(out.append(text, i, nameEnd), nameStart)
        for (k in 0 until count) {
            val start = names!![2 * k]
            val end = names[2 * k + 1]
            if (end - start == out.length - nameStart && out.regionMatches(start, out, nameStart, end - start)) return null
        }
        if (names == null || names.size == 2 * count) names = (names ?: IntArray(0)).copyOf(2 * count + 4)
        names[2 * count] = nameStart
        names[2 * count + 1] = out.length
        count++
        out.append('=')
        val charset = nameEnd - i == 7 && text.regionMatches(i, "charset", 0, 7, ignoreCase = true)
        i = nameEnd + 1
        val valueStart = out.length
        if (i < text.length && text[i] == '"') {
            val value = StringBuilder()
            i++
            while (true) {
                if (i >= text.length) return null
                val c = text[i]
                if (c == '"') break
                if (c == '\\') {
                    i++
                    if (i >= text.length) return null
                }
                // No control character, escaped or not (RFC 9110, 5.6.4): a tab is the only one that is text.
                if (!text[i].isQuotedText()) return null
                value.append(text[i])
                i++
            }
            i++
            if (value.isNotEmpty() && value.all { it.isTokenChar() }) out.append(value)
            else {
                out.append('"')
                for (c in value) {
                    if (c == '"' || c == '\\') out.append('\\')
                    out.append(c)
                }
                out.append('"')
            }
        } else {
            val valueEnd = token(text, i)
            if (valueEnd == i) return null
            out.append(text, i, valueEnd)
            i = valueEnd
        }
        if (charset) lowercase(out, valueStart)
        i = skipSpaces(text, i)
    }
    return out.toString()
}

private fun isSimple(text: String): Boolean {
    var slash = -1
    for ([i, c] in text.withIndex()) {
        if (c == '/') {
            if (slash >= 0) return false
            slash = i
        } else if (c in 'A'..'Z' || !c.isTokenChar()) return false
    }
    return slash > 0 && slash < text.length - 1
}

private fun Char.isQuotedText(): Boolean = this == '\t' || this in ' '..'~' || this in '\u0080'..'\u00FF'

private fun token(text: String, from: Int): Int {
    var i = from
    while (i < text.length && text[i].isTokenChar()) i++
    return i
}

private fun skipSpaces(text: String, from: Int): Int {
    var i = from
    while (i < text.length && (text[i] == ' ' || text[i] == '\t')) i++
    return i
}

private fun lowercase(out: StringBuilder, from: Int) {
    for (i in from until out.length) if (out[i] in 'A'..'Z') out[i] = out[i] + ('a' - 'A')
}

/** The value between these indices of [text], without its quotes and escapes. */
private fun unquote(text: String, start: Int, end: Int): String {
    if (text[start] != '"') return text.substring(start, end)
    val out = StringBuilder(end - start)
    var i = start + 1
    while (i < end - 1) {
        if (text[i] == '\\') i++
        out.append(text[i])
        i++
    }
    return out.toString()
}
