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

/**
 * One way to write an [A]: a media type, and the bytes of a value in it.
 * It reads what [reads] accepts, and [decode] is told the media type that the message says, when it says one.
 */
internal class Wire<A>(
    val mediaType: MediaType,
    val encode: (A) -> ByteString,
    val decode: (said: MediaType?, ByteString) -> A,
    val reads: MediaType = mediaType,
    val schema: Schema = Schema.Any,
    val constraints: List<Constraint> = [],
    val transformed: Boolean = false,
)

/**
 * Which of [offered] an `Accept` asks for: the one with the highest `q`, and of equals the first.
 * The first one when it asks for none of them, as HTTP allows: a client that reads the answer is served better than by a 406.
 */
internal fun preferred(accept: List<String>, offered: List<MediaType>): Int {
    if (offered.size < 2 || accept.isEmpty()) return 0
    // A comma or a `;` inside a quoted parameter (RFC 9110, 5.6.6) neither ends a range nor starts a parameter. A range whose `q` is not a weight is ignored: `q=Infinity` would win over every other.
    val ranges = accept.flatMap(::members).mapNotNull { range ->
        val pieces = members(range, ';')
        val type = pieces.firstOrNull()?.lowercase()?.takeIf { '/' in it } ?: return@mapNotNull null
        val q = pieces.drop(1).firstOrNull { it.startsWith("q=", ignoreCase = true) }?.let { weight(it.substring(2)) ?: return@mapNotNull null }
        type to (q ?: 1.0)
    }

    // The most specific range that names a type says its quality: `application/json`, then `application/*`, then `*/*`.
    // A range is compared with the type and the subtype alone: its parameters are not.
    fun quality(mediaType: MediaType): Double {
        val type = mediaType.type
        val range = ranges.firstOrNull { it.first == type + "/" + mediaType.subtype }
            ?: ranges.firstOrNull { it.first == "$type/*" }
            ?: ranges.firstOrNull { it.first == "*/*" }
        return range?.second ?: 0.0
    }
    var best = 0
    var highest = 0.0
    for ([index, mediaType] in offered.withIndex()) {
        val quality = quality(mediaType)
        if (quality > highest) {
            best = index
            highest = quality
        }
    }
    return best
}

/** A `qvalue` (RFC 9110, 12.4.2): from `0` to `1`, with three decimals at most. `null` for anything else, `NaN` and `1.5` included. */
internal fun weight(text: String): Double? {
    if (text.isEmpty() || text[0] !in "01") return null
    if (text.length > 1 && (text[1] != '.' || text.length > 5)) return null
    for (index in 2 until text.length) if (text[index] !in (if (text[0] == '1') '0'..'0' else '0'..'9')) return null
    // `1.` and `0.` are weights too.
    return if (text.length <= 2) (text[0] - '0').toDouble() else text.toDouble()
}

/**
 * Which of [expected] reads a message with these [headers]: the first that accepts its `Content-Type`.
 * A message that says none is taken as the first. One that says another is refused with [Status.UnsupportedMediaType].
 */
internal fun accepting(headers: Headers, expected: List<MediaType>): Int {
    val text = headers[CONTENT_TYPE] ?: return 0
    return accepting(text, MediaType.parseOrNull(text), expected)
}

/** [accepting], for a `Content-Type` of [text] that is [said] when it is a media type. */
internal fun accepting(text: String, said: MediaType?, expected: List<MediaType>): Int {
    if (said != null) for ([index, mediaType] in expected.withIndex()) if (mediaType.accepts(said)) return index
    throw Rejected([Problem(In.Body, "body", false, "is ${said ?: text}, and ${expected.joinToString(" or ")} is expected", status = Status.UnsupportedMediaType)])
}

/**
 * A body that is read whole. A message has one body at most.
 *
 * It can be in more than one media type, when a [Format] made it: `(json or cbor)<User>()`.
 * A message says which one it is in with `Content-Type`, and a response is written in the one that the request asks for with `Accept`.
 */
class Body<A> internal constructor(
    private val wires: List<Wire<A>>,
    private val limit: Long?,
    private val prior: List<Constraint> = [],
    private val rules: List<Rule<A>> = [],
    private val payloadSize: ByteSize? = null,
    private val description: String? = null,
) : Part<A, Anywhere>, Validatable<A, Body<A>> {
    private val valueConstraints: List<Constraint> = prior + rules.constraints()
    private val constraints: List<Constraint> = if (payloadSize == null) valueConstraints else valueConstraints + payloadSize

    override fun validate(rule: Rule<A>): Body<A> = Body(wires, limit, prior, rules + rule, payloadSize, description)

    internal fun withByteSize(size: ByteSize): Body<A> =
        Body(wires, limit, prior, rules, payloadSize?.intersect(size) ?: size, description)

    fun description(text: String): Body<A> = Body(wires, limit, prior, rules, payloadSize, text)

    /** A body of your own: one media type, and the bytes of a value. [decode] may throw [IllegalArgumentException]. */
    constructor(mediaType: MediaType, encode: (A) -> ByteString, decode: (ByteString) -> A) :
        this([Wire(mediaType, encode, { _, bytes -> decode(bytes) })], null)

    /** The media types that it is written in, the preferred one first. */
    val mediaTypes: List<MediaType> = wires.map { it.mediaType.declared() }

    private val reads: List<MediaType> = wires.map { it.reads }
    // Both accepting and preferred select the first matching wire.
    private val alternatives = if (wires.size == 1) emptyList() else wires.distinctBy { it.mediaType }
    private val mediaSchemas = alternatives.associate { it.mediaType to it.schema }
    private val mediaConstraints = alternatives.associate { it.mediaType to wireConstraints(it) }

    private fun wireConstraints(wire: Wire<A>): List<Constraint> =
        if (wire.transformed) wire.constraints else rules.constraints(wire.constraints)

    override val docs: List<Doc> get() = [
        Doc(In.Body, "body", mediaTypes.joinToString(" | "), true, mediaTypes, limit,
            constraints = constraints, schema = wires.first().schema, description = description, mediaSchemas = mediaSchemas,
            wireConstraints = wires.first().takeIf { it.transformed }?.constraints, mediaConstraints = mediaConstraints),
    ]

    override fun read(message: Incoming): A {
        val bytes = when (val body = message.body) {
            Content.Empty -> throw Rejected([Problem(In.Body, "body", true, "missing")])
            is Content.Bytes -> body.bytes
            // A server and a client read such a body to its end before they ask a part for it.
            is Content.Stream -> error("A body that is read whole needs all of its bytes: Content.toByteString() reads a stream to its end.")
        }
        val text = message.headers[CONTENT_TYPE]
        val said = text?.let(MediaType::parseOrNull)
        val wire = if (text == null) wires.first() else wires[accepting(text, said, reads)]
        payloadSize?.check(bytes.size.toLong(), true, ::Rejected)
        return try {
            rules.check(wire.decode(said, bytes))
        } catch (e: IllegalArgumentException) {
            throw Rejected([Problem(In.Body, "body", false, e.message ?: "invalid")])
        }
    }

    override fun write(value: A, message: Outgoing) {
        val wire = wires[preferred(message.accept, mediaTypes)]
        val bytes = checked(In.Body, "body") { wire.encode(rules.check(value)) }
        payloadSize?.check(bytes.size.toLong(), true, ::Rejected)
        message.headers.add(CONTENT_TYPE, wire.mediaType.text)
        message.body = Content.Bytes(bytes)
    }

    /**
     * The most bytes that are read of this body. A server answers a larger one with 413, and a client refuses it.
     * Without it a server reads [DEFAULT_LIMIT] bytes at most, and a client reads what the server that it chose sends.
     * A body that has no size to speak of is a stream: see [stream].
     */
    fun limit(bytes: Long): Body<A> {
        require(bytes > 0) { "A limit of $bytes bytes leaves no body to read." }
        return Body(wires, bytes, prior, rules, payloadSize, description)
    }

    /** The same body, seen as another type. It is still a body, so it can be [optional]. */
    fun <B> transform(to: (A) -> B, from: (B) -> A): Body<B> =
        Body(mapped(to, from, true), limit, valueConstraints, payloadSize = payloadSize, description = description)

    // Combining bodies also moves their checks into each codec, but preserves the units.
    private fun <B> mapped(to: (A) -> B, from: (B) -> A, transform: Boolean): List<Wire<B>> = wires.map { wire ->
        Wire(wire.mediaType, { wire.encode(rules.check(from(it))) },
            { said, bytes -> to(rules.check(wire.decode(said, bytes))) }, wire.reads, wire.schema,
            wireConstraints(wire), transform || wire.transformed)
    }

    /**
     * This body, or [other] in a media type of its own: `text(MediaType("application/jwt")).transform(…) or json<Claims>().transform(…)`.
     * A message says which one it is in with `Content-Type`, and this one is written unless the other side asks for the other.
     * The rules of each stay with it, and the [limit] and the description are the ones of this body.
     */
    infix fun or(other: Body<A>): Body<A> {
        val combined = mapped({ it }, { it }, false) + other.mapped({ it }, { it }, false)
        return Body(combined, limit, valueConstraints, payloadSize = payloadSize, description = description)
    }

    companion object {
        /** What a server reads of a body that does not say its [limit]: one mebibyte. */
        const val DEFAULT_LIMIT: Long = 1L shl 20
    }
}

/** No body is `null`, and `null` sends no body. */
fun <A : Any> Body<A>.optional(): Part<A?, Anywhere> =
    PartOf(docs.notRequired(), { orElse({ null }) { read(it) } }, { value, out -> if (value != null) write(value, out) })

/** An absent body gives null. A present body must still decode successfully. */
fun <A : Any> Body<A>.nullable(): Part<A?, Anywhere> = optional()

internal fun SerialFormat.schema(serializer: KSerializer<*>): Schema.Described =
    Schema.Described(serializer.descriptor, (this as? Json)?.configuration?.classDiscriminator ?: "type", this)

@PublishedApi
internal class Codec(val mediaType: MediaType, val format: SerialFormat) {
    fun <A> wire(serializer: KSerializer<A>): Wire<A> = when (format) {
        // Text is read in the charset that the message says, as [text] reads it: `charset=utf-16` is a 415, and not UTF-8 that fails as a 400.
        is StringFormat -> Wire(
            mediaType,
            { format.encodeToString(serializer, it).encodeToByteString() },
            { said, bytes -> format.decodeFromString(serializer, bytes.decodeText(said?.parameter("charset"))) },
            schema = format.schema(serializer),
        )
        is BinaryFormat -> Wire(
            mediaType,
            { ByteString(format.encodeToByteArray(serializer, it)) },
            { _, bytes -> format.decodeFromByteArray(serializer, bytes.toByteArray()) },
            schema = format.schema(serializer),
        )
        else -> error("A format writes text or bytes.")
    }
}

/**
 * A way to write any serializable value as a body. Called with a type it is that body: `json<User>()`,
 * and inside a record or a case the type comes from the property: `user = json()`.
 *
 * It is a value, so an API has its own where it needs one: `val json = Format(MediaType.Application.Json, Json { ignoreUnknownKeys = true })`.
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

    override fun toString(): String = codecs.joinToString(" or ") { it.mediaType.text }
}

/** A format that writes text. Its values can also be the elements of a stream: [lines] and [events]. */
class TextFormat internal constructor(mediaType: MediaType, @PublishedApi internal val text: StringFormat) : Format([Codec(mediaType, text)])

/** A format for the text formats of kotlinx.serialization: `Format(MediaType.Application.Json, Json { … })`. */
fun Format(mediaType: MediaType, format: StringFormat): TextFormat = TextFormat(mediaType, format)

/** A format for the binary formats of kotlinx.serialization: `Format(MediaType.Application.Cbor, Cbor)`. */
fun Format(mediaType: MediaType, format: BinaryFormat): Format = Format([Codec(mediaType, format)])

/** JSON as `Json` writes it by default. */
val json: TextFormat = Format(MediaType.Application.Json, Json)

/**
 * Text as it is: `ok(text())`, or `text(MediaType.Text.Csv)`. It is written in UTF-8, and a `text/…` type says `charset=utf-8` when it says no charset.
 * It is read in UTF-8, or in ISO-8859-1, US-ASCII or windows-1252 when the message says so. Another charset is refused with [Status.UnsupportedMediaType].
 * It throws [IllegalArgumentException] for a [mediaType] that says another charset than UTF-8.
 */
fun text(mediaType: MediaType = MediaType.Text.Plain): Body<String> {
    val charset = mediaType.parameter("charset")
    require(charset == null || utf8(charset)) { "text() writes UTF-8, and $mediaType says $charset." }
    val written = if (charset == null && mediaType.type == "text") MediaType("$mediaType; charset=utf-8") else mediaType
    val wire = Wire(written, { it.encodeToByteString() }, { said, bytes -> bytes.decodeText(said?.parameter("charset")) }, mediaType.without("charset"), Schema.Primitive(Schema.Type.String))
    return Body([wire], null)
}

/** `text/plain; charset=utf-8`: what [text] reads and writes by default, and what a request that cannot be read is answered in. */
internal val Utf8Text: MediaType = text().mediaTypes.single()

/** Bytes as they are: `ok(bytes(MediaType.Image.Png))`. They are read whole: a file of any size is a [stream]. */
fun bytes(mediaType: MediaType = MediaType.Application.OctetStream): Body<ByteString> =
    Body([Wire(mediaType, { it }, { _, bytes -> bytes }, schema = Schema.Binary)], null)
