package http

import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.decodeToString
import kotlinx.io.bytestring.encodeToByteString
import kotlinx.serialization.BinaryFormat
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialFormat
import kotlinx.serialization.StringFormat
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.serializer

// A body is bytes of a media type. A format makes a body for any type: `json<User>()`.

internal const val CONTENT_TYPE = "Content-Type"

internal fun Values.header(name: String): String? = firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

/** A media type without its parameters, for comparison: `Application/JSON; charset=utf-8` is `application/json`. */
internal fun String.essence(): String = substringBefore(';').trim().lowercase()

/** One way to write an [A]: a media type, and the bytes of a value in it. */
internal class Wire<A>(val mediaType: String, val encode: (A) -> ByteString, val decode: (ByteString) -> A)

/**
 * Which of [offered] an `Accept` asks for: the one with the highest `q`, and of equals the first.
 * The first one when it asks for none of them, as HTTP allows: a client that reads the answer is served better than by a 406.
 */
internal fun preferred(accept: List<String>, offered: List<String>): Int {
    if (offered.size < 2 || accept.isEmpty()) return 0
    val ranges = accept.flatMap { it.split(',') }.mapNotNull { range ->
        val pieces = range.split(';').map { it.trim() }
        val type = pieces[0].lowercase().takeIf { '/' in it } ?: return@mapNotNull null
        val q = pieces.drop(1).firstNotNullOfOrNull { piece -> piece.takeIf { it.startsWith("q=", ignoreCase = true) }?.substring(2)?.trim()?.toDoubleOrNull() }
        type to (q ?: 1.0)
    }

    // The most specific range that names a type says its quality: `application/json`, then `application/*`, then `*/*`.
    fun quality(mediaType: String): Double {
        val essence = mediaType.essence()
        val range = ranges.firstOrNull { it.first == essence }
            ?: ranges.firstOrNull { it.first == essence.substringBefore('/') + "/*" }
            ?: ranges.firstOrNull { it.first == "*/*" }
        return range?.second ?: 0.0
    }
    var best = 0
    var highest = 0.0
    for ((index, mediaType) in offered.withIndex()) {
        val quality = quality(mediaType)
        if (quality > highest) {
            best = index
            highest = quality
        }
    }
    return best
}

/** The media type that [headers] say, when it is not one of [expected]. A message that says none is taken as the first. */
internal fun unexpectedMediaType(headers: Values, expected: List<String>): Problem? {
    val said = headers.header(CONTENT_TYPE) ?: return null
    if (expected.any { it.essence() == said.essence() }) return null
    return Problem(In.Body, "body", false, "is ${said.essence()}, and ${expected.joinToString(" or ") { it.essence() }} is expected", status = Status.UnsupportedMediaType)
}

/**
 * A body that is read whole. A message has one body at most.
 *
 * It can be in more than one media type, when a [Format] made it: `(json or cbor)<User>()`.
 * A message says which one it is in with `Content-Type`, and a response is written in the one that the request asks for with `Accept`.
 */
class Body<A> internal constructor(private val wires: List<Wire<A>>, private val limit: Long?) : Part<A, Anywhere> {
    /** A body of your own: one media type, and the bytes of a value. [decode] may throw [IllegalArgumentException]. */
    constructor(mediaType: String, encode: (A) -> ByteString, decode: (ByteString) -> A) : this(listOf(Wire(mediaType, encode, decode)), null)

    val mediaTypes: List<String> get() = wires.map { it.mediaType }

    override val docs: List<Doc> get() = listOf(Doc(In.Body, "body", mediaTypes.joinToString(" | "), true, mediaTypes, limit))

    override fun read(message: Incoming): A {
        val bytes = when (val body = message.body) {
            Content.Empty -> throw Rejected(listOf(Problem(In.Body, "body", true, "missing")))
            is Content.Bytes -> body.bytes
            // A server and a client read such a body to its end before they ask a part for it.
            is Content.Stream -> error("A body that is read whole needs all of its bytes: Content.toByteString() reads a stream to its end.")
        }
        unexpectedMediaType(message.headers, mediaTypes)?.let { throw Rejected(listOf(it)) }
        val said = message.headers.header(CONTENT_TYPE)?.essence()
        val wire = wires.firstOrNull { it.mediaType.essence() == said } ?: wires.first()
        return try {
            wire.decode(bytes)
        } catch (e: IllegalArgumentException) {
            throw Rejected(listOf(Problem(In.Body, "body", false, e.message ?: "invalid")))
        }
    }

    override fun write(value: A, message: Outgoing) {
        val wire = wires[preferred(message.accept, mediaTypes)]
        message.headers += CONTENT_TYPE to wire.mediaType
        message.body = Content.Bytes(wire.encode(value))
    }

    /**
     * The most bytes that are read of this body. A server answers a larger one with 413, and a client refuses it.
     * Without it a server reads [DEFAULT_LIMIT] bytes at most, and a client reads what the server that it chose sends.
     * A body that has no size to speak of is a stream: see [stream].
     */
    fun limit(bytes: Long): Body<A> {
        require(bytes > 0) { "A limit of $bytes bytes leaves no body to read." }
        return Body(wires, bytes)
    }

    /** The same body, seen as another type. It is still a body, so it can be [optional]. */
    fun <B> transform(to: (A) -> B, from: (B) -> A): Body<B> =
        Body(wires.map { wire -> Wire(wire.mediaType, { wire.encode(from(it)) }, { to(wire.decode(it)) }) }, limit)

    companion object {
        /** What a server reads of a body that does not say its [limit]: one mebibyte. */
        const val DEFAULT_LIMIT: Long = 1L shl 20
    }
}

/** No body is `null`, and `null` sends no body. */
fun <A : Any> Body<A>.optional(): Part<A?, Anywhere> =
    PartOf(docs.notRequired(), { orElse({ null }) { read(it) } }, { value, out -> if (value != null) write(value, out) })

@PublishedApi
internal class Codec(val mediaType: String, val format: SerialFormat) {
    fun <A> wire(serializer: KSerializer<A>): Wire<A> = when (format) {
        is StringFormat -> Wire(mediaType, { format.encodeToString(serializer, it).encodeToByteString() }, { format.decodeFromString(serializer, it.decodeToString()) })
        is BinaryFormat -> Wire(mediaType, { ByteString(format.encodeToByteArray(serializer, it)) }, { format.decodeFromByteArray(serializer, it.toByteArray()) })
        else -> error("A format writes text or bytes.")
    }
}

/**
 * A way to write any serializable value as a body. Called with a type it is that body: `json<User>()`,
 * and inside a record or a case the type comes from the property: `user = json()`.
 *
 * It is a value, so an API has its own where it needs one: `val json = Format("application/json", Json { ignoreUnknownKeys = true })`.
 * Two formats together are a body in either: `val wire = json or cbor`.
 */
open class Format internal constructor(@PublishedApi internal val codecs: List<Codec>) {
    /** A body in this format or in [other]. This one is written unless the other side asks for the other. */
    infix fun or(other: Format): Format = Format(codecs + other.codecs)

    inline operator fun <reified A> invoke(): Body<A> = body { it.serializer<A>() }

    operator fun <A> invoke(serializer: KSerializer<A>): Body<A> = body { serializer }

    /** Each format looks the serializer up in its own module. */
    @PublishedApi
    internal fun <A> body(serializer: (SerializersModule) -> KSerializer<A>): Body<A> =
        Body(codecs.map { it.wire(serializer(it.format.serializersModule)) }, null)

    override fun toString(): String = codecs.joinToString(" or ") { it.mediaType }
}

/** A format that writes text. Its values can also be the elements of a stream: [lines] and [events]. */
class TextFormat internal constructor(mediaType: String, @PublishedApi internal val text: StringFormat) : Format(listOf(Codec(mediaType, text)))

/** A format for the text formats of kotlinx.serialization: `Format("application/json", Json { … })`. */
fun Format(mediaType: String, format: StringFormat): TextFormat = TextFormat(mediaType, format)

/** A format for the binary formats of kotlinx.serialization: `Format("application/cbor", Cbor)`. */
fun Format(mediaType: String, format: BinaryFormat): Format = Format(listOf(Codec(mediaType, format)))

/** JSON as `Json` writes it by default. */
val json: TextFormat = Format("application/json", Json)

/** Text as it is: `ok(text())`, or `text("text/csv")`. It is UTF-8. */
fun text(mediaType: String = "text/plain; charset=utf-8"): Body<String> = Body(mediaType, { it.encodeToByteString() }, { it.decodeToString() })

/** Bytes as they are: `ok(bytes("image/png"))`. They are read whole: a file of any size is a [stream]. */
fun bytes(mediaType: String = "application/octet-stream"): Body<ByteString> = Body(mediaType, { it }, { it })
