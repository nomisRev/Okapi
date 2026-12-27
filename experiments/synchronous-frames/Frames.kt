package http

import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.encodeToByteString
import kotlinx.serialization.json.*

// An individual item has a synchronous writer and reader. Network chunking stays in Flow.
internal class FrameCodec<A>(
    val media: MediaType,
    val schema: Schema.Described,
    val eventDataType: MediaType?,
    val metadata: Boolean,
    val write: (A) -> String,
    val read: (String, String?, String?, Long?) -> A,
) {
    fun stream(): Part<Flow<A>, Anywhere> = Streamed(
        media,
        { values -> values.map { write(it).encodeToByteString() } },
        { chunks ->
            if (eventDataType == null) chunks.splitLines().mapNotBlank { read(it, null, null, null) }
            else chunks.readEvents(Body.DEFAULT_LIMIT, read)
        },
        schema, eventDataType, metadata,
    )
}

// A fresh counter belongs to one collection or one direction of one finite example.
private class Rules<A>(val min: Int, val max: Int?, val reason: String, val accepts: ((A) -> Boolean)?) {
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

    fun apply(items: Flow<A>, refused: (List<Problem>) -> Exception) = flow {
        val counter = Counter(refused)
        items.collect {
            counter.next(it)
            emit(it)
        }
        counter.finish()
    }
}

class SequenceExample(val name: String, val wire: String, val values: JsonArray, val payloads: JsonArray)

class FramedStream<A> private constructor(
    private val codec: FrameCodec<A>,
    private val rules: Rules<A>?,
    private val part: Part<Flow<A>, Anywhere>,
) : Part<Flow<A>, Anywhere> by part {
    internal constructor(codec: FrameCodec<A>) : this(codec, null, codec.stream())

    fun items(min: Int = 0, max: Int? = null, reason: String = "invalid item", accepts: ((A) -> Boolean)? = null): FramedStream<A> {
        require(rules == null)
        val checks = Rules(min, max, reason, accepts)
        return FramedStream(codec, checks, part.validating(checks.constraints, checks::apply))
    }

    // Only the writer's complete records enter this path. No access to a Flow or handler.
    fun example(items: List<A>, name: String = "default"): Part<Flow<A>, Anywhere> {
        require(codec.schema.format is Json)
        val sent = rules?.Counter(::Rejected)
        val received = rules?.Counter(::Rejected)
        val events = codec.eventDataType?.let { EventParser(Body.DEFAULT_LIMIT) }
        val payloads = ArrayList<JsonElement>()
        val wire = StringBuilder()
        val values = buildJsonArray {
            for (item in items) {
                sent?.next(item)
                val frame = codec.write(item)
                wire.append(frame)
                var event: ServerSentEvent<String>? = null
                for (line in frame.removeSuffix("\n").splitToSequence('\n')) {
                    require(line.encodeToByteArray().size <= Body.DEFAULT_LIMIT)
                    events?.line(line)?.let { event = it }
                }
                val record = if (events != null) requireNotNull(event) else null
                val data = record?.data ?: frame.removeSuffix("\n")
                val decoded = codec.read(data, record?.event, record?.id, record?.retryMillis)
                received?.next(decoded)
                val payload = Json.parseToJsonElement(data)
                payloads.add(payload)
                // OpenAPI 3.2, 4.14.3.1 and 4.14.4. The example is the parsed sequence.
                if (record == null) add(payload) else addJsonObject {
                    put("data", data)
                    record.event?.let { put("event", it) }
                    record.id?.let { put("id", it) }
                    record.retryMillis?.let { put("retry", it) }
                }
            }
        }
        sent?.finish()
        received?.finish()
        val sample = SequenceExample(name, wire.toString(), values, JsonArray(payloads))
        return PartOf([docs.single().copy(sequence = sample)], part::read, part::write)
    }
}
