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
    private val codec: FrameCodec<A>? = null,
    private val rules: ItemRules<A>? = null,
) : Part<Flow<A>, Anywhere> {
    init {
        mediaType.declared()
    }

    override val docs: List<Doc> get() = [
        Doc(
            In.Body, "body", mediaType.text, true, [mediaType], streamed = true, schema = codec?.schema ?: Schema.Binary,
            eventDataType = codec?.eventDataType, eventMetadata = codec?.metadata == true,
            constraints = rules?.constraints.orEmpty(),
        ),
    ]

    /** No body is the stream without an element. */
    override fun read(message: Incoming): Flow<A> {
        accepting(message.headers, [mediaType])
        val refused = message.refused
        // Only what the framing refuses is a problem of the message: what the collector throws is not caught here.
        val values = decode(message.body.chunks()).catch { e ->
            throw if (e is IllegalArgumentException) refused([Problem(In.Body, "body", false, e.message ?: "invalid")]) else e
        }
        return rules?.check(values, refused) ?: values
    }

    override fun write(value: Flow<A>, message: Outgoing) {
        message.headers.add(CONTENT_TYPE, mediaType.text)
        val chunks = encode(rules?.check(value, ::Rejected) ?: value)
        message.body = if (codec != null && value is ExampleFlow<A>) {
            Content.Stream(null, ExampleFrames(chunks) { codec.example(value.items, rules) })
        } else Content.Stream(null, chunks)
    }
}

/**
 * A body as the bytes that arrive, cut where the network cut them: a file, a download, an upload.
 * `Endpoint(PUT, "files" / Path.string("name"), case(Status.NoContent)) { name -> Parts.Pair(name, stream(MediaType.Image.Png)) }`.
 */
fun stream(mediaType: MediaType = MediaType.Application.OctetStream): RawStream = RawStream(mediaType)

/** A network chunk has no stable size. Only the total byte count is meaningful. */
class RawStream internal constructor(mediaType: MediaType) : Part<Flow<ByteString>, Anywhere> by Streamed(mediaType, { it }, { it }) {
    fun byteSize(min: Long = 0, max: Long? = null): Part<Flow<ByteString>, Anywhere> {
        val size = ByteSize(min, max)
        return validating([size]) { chunks, refused ->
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

/** One record at a time. Chunk boundaries belong to the network adapter. */
internal class FrameCodec<A>(
    val media: MediaType,
    val schema: Schema.Described,
    val eventDataType: MediaType? = null,
    val metadata: Boolean = false,
    private val write: (A) -> String,
    val read: (String, String?, String?, Long?) -> A,
) {
    fun encode(value: A): ByteString = write(value).encodeToByteString()

    fun part(rules: ItemRules<A>? = null): Part<Flow<A>, Anywhere> = Streamed(
        media,
        { values -> values.map { encode(it) } },
        { chunks ->
            if (eventDataType == null) chunks.splitLines().mapNotBlank { read(it, null, null, null) }
            else chunks.readEvents(Body.DEFAULT_LIMIT, read)
        },
        this, rules,
    )
}

/** Counts logical values, whether an element spans several chunks or a chunk holds several elements. */
class FramedStream<A> internal constructor(private val codec: FrameCodec<A>) : Part<Flow<A>, Anywhere> by codec.part() {
    /** Check the maximum and the predicate before forwarding each value. Only a normal end checks the minimum. */
    fun items(
        min: Int = 0,
        max: Int? = null,
        reason: String = "invalid item",
        accepts: ((A) -> Boolean)? = null,
    ): Part<Flow<A>, Anywhere> = codec.part(ItemRules(min, max, reason, accepts))
}

internal class ItemRules<A>(val min: Int, val max: Int?, val reason: String, val accepts: ((A) -> Boolean)?) {
    val constraints = listOfNotNull(Constraint.Size(min, max), accepts?.let { Constraint.Custom(reason) })

    inner class Counter(private val refused: (List<Problem>) -> Exception) {
        private var count = 0L
        private fun fail(message: String): Nothing = throw refused([Problem(In.Body, "body", false, message)])

        fun next(item: A) {
            count++
            if (max != null && count > max) fail("more than $max items")
            if (accepts != null && !accepts(item)) fail("item $count: $reason")
        }

        fun finish() {
            if (count < min) fail("fewer than $min items")
        }
    }

    fun check(items: Flow<A>, refused: (List<Problem>) -> Exception): Flow<A> = flow {
        val counter = Counter(refused)
        items.collect {
            counter.next(it)
            emit(it)
        }
        counter.finish()
    }
}

private fun <A> Part<Flow<A>, Anywhere>.validating(
    constraints: List<Constraint>,
    check: (Flow<A>, (List<Problem>) -> Exception) -> Flow<A>,
): Part<Flow<A>, Anywhere> {
    val doc = docs.single()
    return PartOf(
        [doc.copy(constraints = constraints)],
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
    val lines = LineParser(limit, loneReturn)
    collect { chunk -> lines.chunk(chunk) { emit(it) } }
    lines.finish()?.let { emit(it) }
}

internal class LineParser(private val limit: Long, private val loneReturn: Boolean) {
    private var rest = ByteStringBuilder()
    // The last line ended in `\r` at the end of a chunk: a `\n` that starts the next one is the same line end.
    private var afterReturn = false
    private fun line(): String = rest.toByteString().decodeToString().removeSuffix("\r").also { rest = ByteStringBuilder() }
    private fun end(chunk: ByteString, from: Int): Int {
        for (index in from until chunk.size) if (chunk[index] == NEWLINE || (loneReturn && chunk[index] == RETURN)) return index
        return -1
    }
    inline fun chunk(chunk: ByteString, emit: (String) -> Unit) {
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
    fun finish(): String? = if (rest.size > 0) line() else null
}

/**
 * The events of `text/event-stream`: the `data` lines up to an empty line, joined by `\n`. A line that starts with `:` is a comment.
 * A line ends in `\r\n`, `\n` or `\r`. An event with a `data` line that is empty is the event `""`, as in a browser (WHATWG, 9.2.6).
 */
internal fun Flow<ByteString>.splitEvents(limit: Long = Body.DEFAULT_LIMIT): Flow<String> =
    readEvents(limit) { data, _, _, _ -> data }

/**
 * The values of this format as the lines of a stream: `ok(json.lines<Token>())` is a `Flow<Token>` on both sides.
 * It is `application/x-ndjson` unless [mediaType] says another name for it.
 */
inline fun <reified A> TextFormat.lines(mediaType: MediaType = MediaType.Application.NdJson): FramedStream<A> =
    lines(text.serializersModule.serializer<A>(), mediaType)

fun <A> TextFormat.lines(serializer: KSerializer<A>, mediaType: MediaType = MediaType.Application.NdJson): FramedStream<A> =
    FramedStream(FrameCodec(mediaType, text.schema(serializer),
        write = { value ->
            val line = text.encodeToString(serializer, value)
            check('\n' !in line) { "A value on a line cannot have a line break in it: this format prints one. Is it printing prettily?" }
            line + "\n"
        },
        read = { line, _, _, _ -> text.decodeFromString(serializer, line) },
    ))

/**
 * The values of this format as server-sent events: `ok(json.events<Price>())` is a `Flow<Price>` on both sides,
 * and a browser reads it with `EventSource`. Each value is the `data` of one event.
 */
inline fun <reified A> TextFormat.events(): FramedStream<A> = events(text.serializersModule.serializer<A>())

fun <A> TextFormat.events(serializer: KSerializer<A>): FramedStream<A> =
    FramedStream(FrameCodec(MediaType.Text.EventStream, text.schema(serializer), codecs.single().mediaType,
        write = { value -> eventText(text.encodeToString(serializer, value)) },
        read = { data, _, _, _ -> text.decodeFromString(serializer, data) },
    ))

private fun <A> Flow<String>.mapNotBlank(transform: (String) -> A): Flow<A> = flow { collect { if (it.isNotBlank()) emit(transform(it)) } }
