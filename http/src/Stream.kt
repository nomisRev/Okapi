package http

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.ByteStringBuilder
import kotlinx.io.bytestring.append
import kotlinx.io.bytestring.decodeToString
import kotlinx.io.bytestring.encodeToByteString
import kotlinx.io.bytestring.indexOf
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer

// A body that is not read whole is a flow: of bytes, or of the elements that a framing makes of them.
//
// A flow is read after the function that returned it. So for a stream that a handler answers with:
// an error is raised before the flow is returned, and a failure inside it ends the connection.
// And for a stream that a handler reads: it is the request, and it is gone when the response is sent.

/** A body as a flow of [A]: a media type, and the framing in both directions. */
internal class Streamed<A>(
    private val mediaType: MediaType,
    private val encode: (Flow<A>) -> Flow<ByteString>,
    private val decode: (Flow<ByteString>) -> Flow<A>,
    private val schema: Schema = Schema.Binary,
    private val eventDataType: MediaType? = null,
) : Part<Flow<A>, Anywhere> {
    init {
        mediaType.declared()
    }

    override val docs: List<Doc> get() = listOf(
        Doc(In.Body, "body", mediaType.text, true, listOf(mediaType), streamed = true, schema = schema, eventDataType = eventDataType),
    )

    /** No body is the stream without an element. */
    override fun read(message: Incoming): Flow<A> {
        accepting(message.headers, listOf(mediaType))
        val refused = message.refused
        // Only what the framing refuses is a problem of the message: what the collector throws is not caught here.
        return decode(message.body.chunks()).catch { e ->
            throw if (e is IllegalArgumentException) refused(listOf(Problem(In.Body, "body", false, e.message ?: "invalid"))) else e
        }
    }

    override fun write(value: Flow<A>, message: Outgoing) {
        message.headers.add(CONTENT_TYPE, mediaType.text)
        message.body = Content.Stream(null, encode(value))
    }
}

/**
 * A body as the bytes that arrive, cut where the network cut them: a file, a download, an upload.
 * `Endpoint(PUT, "files" / Path.string("name"), noContent()) { name -> Parts.Pair(name, stream(MediaType.Image.Png)) }`.
 */
fun stream(mediaType: MediaType = MediaType.Application.OctetStream): RawStream = RawStream(mediaType)

/** A network chunk has no stable size. Only the total byte count is meaningful. */
class RawStream internal constructor(mediaType: MediaType) : Part<Flow<ByteString>, Anywhere> by Streamed(mediaType, { it }, { it }) {
    fun byteSize(min: Long = 0, max: Long? = null): Part<Flow<ByteString>, Anywhere> {
        val size = ByteSize(min, max)
        return validating(listOf(size)) { chunks, refused ->
            flow {
                var total = 0L
                chunks.collect { chunk ->
                    total += chunk.size
                    size.check(total, false, refused)
                    emit(chunk)
                }
                size.check(total, true, refused)
            }
        }
    }
}

/** Counts logical values, whether an element spans several chunks or a chunk holds several elements. */
class FramedStream<A> internal constructor(
    mediaType: MediaType,
    encode: (Flow<A>) -> Flow<ByteString>,
    decode: (Flow<ByteString>) -> Flow<A>,
    schema: Schema,
    eventDataType: MediaType? = null,
) : Part<Flow<A>, Anywhere> by Streamed(mediaType, encode, decode, schema, eventDataType) {
    /** Check the maximum and the predicate before forwarding each value. Only a normal end checks the minimum. */
    fun items(
        min: Int = 0,
        max: Int? = null,
        reason: String = "invalid item",
        accepts: ((A) -> Boolean)? = null,
    ): Part<Flow<A>, Anywhere> = validating(
        listOfNotNull(Constraint.Size(min, max), accepts?.let { Constraint.Custom(reason) }),
    ) { items, refused ->
        flow {
            fun fail(message: String): Nothing = throw refused(listOf(Problem(In.Body, "body", false, message)))
            var count = 0L
            items.collect { item ->
                count++
                if (max != null && count > max) fail("more than $max items")
                if (accepts != null && !accepts(item)) fail("item $count: $reason")
                emit(item)
            }
            if (count < min) fail("fewer than $min items")
        }
    }
}

private fun <A> Part<Flow<A>, Anywhere>.validating(
    constraints: List<Constraint>,
    check: (Flow<A>, (List<Problem>) -> Exception) -> Flow<A>,
): Part<Flow<A>, Anywhere> {
    val doc = docs.single()
    return PartOf(
        listOf(doc.copy(constraints = constraints)),
        { message -> check(read(message), message.refused) },
        { value, out -> write(check(value, ::Rejected), out) },
    )
}

private const val NEWLINE = '\n'.code.toByte()
private const val RETURN = '\r'.code.toByte()

/**
 * The lines of a stream, without their end: `\n`, or `\r\n`, and a lone `\r` too when [loneReturn] (an event stream allows it).
 * The cut is made on bytes, and the bytes of `\n` and `\r` are never a part of another character in UTF-8:
 * a character that the network cut in two is whole again before it is decoded.
 * A line of more than [limit] bytes is refused, so that a stream without a line end is not read into memory.
 */
internal fun Flow<ByteString>.splitLines(limit: Long = Body.DEFAULT_LIMIT, loneReturn: Boolean = false): Flow<String> = flow {
    var rest = ByteStringBuilder()
    // The last line ended in `\r` at the end of a chunk: a `\n` that starts the next one is the same line end.
    var afterReturn = false
    fun line(): String = rest.toByteString().decodeToString().removeSuffix("\r").also { rest = ByteStringBuilder() }
    fun end(chunk: ByteString, from: Int): Int {
        for (index in from until chunk.size) if (chunk[index] == NEWLINE || (loneReturn && chunk[index] == RETURN)) return index
        return -1
    }
    collect { chunk ->
        var start = 0
        if (afterReturn && chunk.size > 0) {
            if (chunk[0] == NEWLINE) start = 1
            afterReturn = false
        }
        while (true) {
            val end = end(chunk, start)
            val upTo = if (end < 0) chunk.size else end
            require(rest.size + (upTo - start).toLong() <= limit) { "a line is longer than $limit bytes" }
            if (upTo > start) rest.append(chunk.substring(start, upTo))
            if (end < 0) break
            emit(line())
            start = end + 1
            if (chunk[end] == RETURN) {
                if (start == chunk.size) afterReturn = true else if (chunk[start] == NEWLINE) start++
            }
        }
    }
    if (rest.size > 0) emit(line())
}

/**
 * The events of `text/event-stream`: the `data` lines up to an empty line, joined by `\n`. A line that starts with `:` is a comment.
 * A line ends in `\r\n`, `\n` or `\r`. An event with a `data` line that is empty is the event `""`, as in a browser (WHATWG, 9.2.6).
 */
internal fun Flow<ByteString>.splitEvents(limit: Long = Body.DEFAULT_LIMIT): Flow<String> = flow {
    val data = ArrayList<String>()
    var size = 0L
    splitLines(limit, loneReturn = true).collect { line ->
        when {
            line.isEmpty() -> if (data.isNotEmpty()) {
                emit(data.joinToString("\n"))
                data.clear()
                size = 0
            }
            line.startsWith("data") && (line.length == 4 || line[4] == ':') -> {
                size += line.length
                require(size <= limit) { "an event is longer than $limit bytes" }
                data += line.drop(5).removePrefix(" ")
            }
        }
    }
}

/**
 * The values of this format as the lines of a stream: `ok(json.lines<Token>())` is a `Flow<Token>` on both sides.
 * It is `application/x-ndjson` unless [mediaType] says another name for it.
 */
inline fun <reified A> TextFormat.lines(mediaType: MediaType = MediaType.Application.NdJson): FramedStream<A> =
    lines(text.serializersModule.serializer<A>(), mediaType)

fun <A> TextFormat.lines(serializer: KSerializer<A>, mediaType: MediaType = MediaType.Application.NdJson): FramedStream<A> = FramedStream(
    mediaType,
    { values ->
        values.map { value ->
            val line = text.encodeToString(serializer, value)
            check('\n' !in line) { "A value on a line cannot have a line break in it: this format prints one. Is it printing prettily?" }
            (line + "\n").encodeToByteString()
        }
    },
    { chunks -> chunks.splitLines().mapNotBlank { text.decodeFromString(serializer, it) } },
    text.schema(serializer),
)

/**
 * The values of this format as server-sent events: `ok(json.events<Price>())` is a `Flow<Price>` on both sides,
 * and a browser reads it with `EventSource`. Each value is the `data` of one event.
 */
inline fun <reified A> TextFormat.events(): FramedStream<A> = events(text.serializersModule.serializer<A>())

fun <A> TextFormat.events(serializer: KSerializer<A>): FramedStream<A> = FramedStream(
    MediaType.Text.EventStream,
    { values ->
        values.map { value ->
            (text.encodeToString(serializer, value).lineSequence().joinToString("") { "data: $it\n" } + "\n").encodeToByteString()
        }
    },
    { chunks -> chunks.splitEvents().map { text.decodeFromString(serializer, it) } },
    text.schema(serializer),
    eventDataType = codecs.single().mediaType,
)

private fun <A> Flow<String>.mapNotBlank(transform: (String) -> A): Flow<A> = flow { collect { if (it.isNotBlank()) emit(transform(it)) } }
