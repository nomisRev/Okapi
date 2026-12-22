@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

package http

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.supervisorScope
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString

/**
 * One pass through an incoming request. A file must be read inside its callback. Returning skips
 * the rest of that file. On the client, supply known parts or a producer of parts in wire order.
 */
class Multipart<out A> private constructor(private val parts: Flow<A>, internal val known: List<A>?) {
    constructor(parts: Flow<A>) : this(parts, null)
    constructor(vararg parts: A) : this(parts.asFlow(), parts.asList())

    suspend fun forEachPart(action: suspend (A) -> Unit) = parts.collect(action)
    suspend fun <B> fold(initial: B, step: suspend (B, A) -> B): B = parts.fold(initial, step)
}

/** Every section, with the name, metadata and bytes supplied by the sender. */
fun multipartStream(limits: MultipartLimits = MultipartLimits()): MultipartStream<Section> =
    MultipartStream(emptyMap(), { it }, { it }, limits)

/** RFC 7578, 5.2. Deliver every declared occurrence in arrival order, skipping unknown names. */
fun <A : Any> multipartStream(cases: SectionCases<A>, limits: MultipartLimits = MultipartLimits()): MultipartStream<A> =
    MultipartStream(cases.byName, { cases.byName[it.name]?.decode?.invoke(it) }, cases.encode, limits)

class MultipartStream<A : Any> internal constructor(
    private val fields: Map<String, SectionReader<*>>,
    private val decode: suspend (Section) -> A?,
    private val encode: (A) -> Section,
    private val limits: MultipartLimits,
    private val limit: Long? = null,
) : Part<Multipart<A>, InRequest> {
    private val type = MediaType.Multipart.FormData
    override val docs = listOf(Doc(
        In.Body, "body", type.text, true, listOf(type), limit, streamed = true, fields = fields.values.map { it.doc },
    ))

    /** Bound the entire incoming message, including unknown sections, without buffering it. */
    fun limit(bytes: Long): MultipartStream<A> {
        require(bytes > 0) { "A limit of $bytes bytes leaves no body to read." }
        return MultipartStream(fields, decode, encode, limits, bytes)
    }

    override fun read(message: Incoming): Multipart<A> = message.readMultipart(fields, decode, limits, limit)

    override fun write(value: Multipart<A>, message: Outgoing) = message.writeMultipart(value, fields, encode, limits)
}

/** Per message. Check maxima before dispatch and minima only after a normal end. */
private class Counts(private val fields: Map<String, SectionReader<*>>) {
    private val seen = mutableMapOf<String, Int>()

    fun accept(name: String) {
        val count = fields[name]?.count ?: return
        val n = (seen[name] ?: 0) + 1
        if (count.max != null && n > count.max) count.check(In.Field, name, n)
        seen[name] = n
    }

    fun finish() {
        val problems = fields.mapNotNull { (name, reader) -> reader.count.problem(In.Field, name, seen[name] ?: 0) }
        if (problems.isNotEmpty()) throw Rejected(problems)
    }
}

private fun <A> Outgoing.writeMultipart(
    parts: Multipart<A>, fields: Map<String, SectionReader<*>>, encode: (A) -> Section, limits: MultipartLimits,
) {
    val boundary = newBoundary()
    // Validate known cases and their headers before opening a file or starting the request.
    val prepared = parts.known?.let { values ->
        limits.checkCount(values.size.toLong())
        val counts = Counts(fields)
        values.map { value ->
            val part = encode(value)
            counts.accept(part.name)
            limits.header(boundary, part.name, part.filename, part.mediaType) to part
        }.also { counts.finish() }
    }
    headers.add(CONTENT_TYPE, "multipart/form-data; boundary=$boundary")
    body = Content(flow {
        val crlf = "\r\n".encodeToByteString()
        suspend fun send(header: ByteString, part: Section) {
            emit(header)
            val size = fields[part.name]?.size
            var total = 0L
            part.bytes.collect { bytes ->
                total += bytes.size
                size?.check(total, false, ::Rejected, In.Field, part.name)
                emit(bytes)
            }
            size?.check(total, true, ::Rejected, In.Field, part.name)
            emit(crlf)
        }
        if (prepared != null) {
            for ((header, part) in prepared) send(header, part)
        } else {
            val counts = Counts(fields)
            var n = 0L
            parts.forEachPart { value ->
                limits.checkCount(++n)
                val part = encode(value)
                counts.accept(part.name)
                send(limits.header(boundary, part.name, part.filename, part.mediaType), part)
            }
            counts.finish()
        }
        emit(multipartClose(boundary))
    })
}

private inline fun <A> Incoming.decoding(block: () -> A): A = try {
    block()
} catch (e: Rejected) {
    throw refused(e.problems)
}

private fun <A : Any> Incoming.readMultipart(
    fields: Map<String, SectionReader<*>>, decode: suspend (Section) -> A?, limits: MultipartLimits, limit: Long?,
): Multipart<A> {
    val boundary = multipartBoundary(headers[CONTENT_TYPE]?.let(MediaType::parseOrNull))
    val started = AtomicBoolean(false)
    val finished = AtomicBoolean(false)
    var failure: Throwable? = null
    val parts = flow {
        val counts = Counts(fields)
        supervisorScope {
            // A rendezvous hands the same forward-only stream from the outer loop to a file
            // collector and back. Only map decoder errors. Preserve transport and handler failures.
            val frames = flow<Frame> {
                val parser = MultipartDecoder(boundary, limits)
                var remaining = limit ?: Long.MAX_VALUE
                // Emit each frame immediately. A later malformed header in the same chunk must
                // not suppress callbacks for the earlier, complete sections.
                body.chunks().collect { chunk ->
                    remaining -= chunk.size
                    if (remaining < 0) {
                        // RFC 9110, 15.5.14. Count the encoded body before discarding unknown parts.
                        throw refused(listOf(Problem(In.Body, "body", false, "more than $limit bytes", Status.ContentTooLarge)))
                    }
                    decoding { parser.feed(chunk) { emit(it) } }
                }
                for (frame in decoding { parser.finish() }) emit(frame)
            }.buffer(0).produceIn(this)
            try {
                for (head in frames) {
                    check(head is Start)
                    decoding { counts.accept(head.name) }
                    val slice = Slice(frames, head.name, fields[head.name]?.size, refused)
                    val section = Section(head.name, head.filename, head.type, slice.bytes)
                    val reading: Boolean
                    try {
                        val part = decoding { decode(section) }
                        if (part != null) emit(part)
                    } finally {
                        reading = slice.expire()
                    }
                    check(!reading) { "Finish reading the file inside its callback" }
                    slice.skip()
                }
                decoding { counts.finish() }
            } finally {
                frames.cancel()
            }
        }
    }.onCompletion { cause ->
        failure = cause
        finished.store(true)
    }.onStart {
        check(started.compareAndSet(false, true)) { "Read incoming multipart only once" }
    }
    // A successful handler cannot bypass validation by ignoring its input or catching a failed read.
    if (fields.isNotEmpty() || limit != null) finishMultipart = {
        if (!started.load()) parts.collect()
        check(finished.load()) { "Finish reading multipart inside the handler" }
        failure?.let { throw it }
    }
    return Multipart(parts)
}

/** One consumer owns the cursor. Skipping and reading count exactly the same bytes. */
private class Slice(
    private val frames: ReceiveChannel<Frame>,
    private val name: String,
    private val size: ByteSize?,
    private val refused: (List<Problem>) -> Exception,
) {
    private enum class State { Fresh, Reading, Closed }
    private val state = AtomicReference(State.Fresh)
    private var total = 0L
    private var ended = false
    private var failure: Throwable? = null

    val bytes: Flow<ByteString> = flow {
        check(state.compareAndSet(State.Fresh, State.Reading)) { "Read each section once inside fold or forEachPart" }
        try {
            while (!ended) {
                check(state.load() == State.Reading) { "The section callback has ended" }
                next()?.let { emit(it) }
            }
        } finally {
            state.store(State.Closed)
        }
    }

    fun expire(): Boolean = state.exchange(State.Closed) == State.Reading

    suspend fun skip() {
        failure?.let { throw it }
        while (!ended) next()
    }

    private suspend fun next(): ByteString? = try {
        val frame = frames.receive()
        ended = frame === End
        val chunk = if (ended) null else (frame as Data).bytes
        if (chunk != null) total += chunk.size
        size?.check(total, ended, refused, In.Field, name)
        chunk
    } catch (e: Throwable) {
        // A handler may catch a failure from the inner flow. Never resume after a failed frame.
        failure = e
        throw e
    }
}
