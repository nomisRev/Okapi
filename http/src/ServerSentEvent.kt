package http

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer

/**
 * One dispatch of an event stream. On read [id] and [retryMillis] are the latest values
 * sent on this connection. An empty ID clears the previous one. A null [event] is a message.
 * On write a null field is omitted. A retry hint does not itself repeat an HTTP call.
 */
data class ServerSentEvent<out A>(
    val data: A,
    val event: String? = null,
    val id: String? = null,
    val retryMillis: Long? = null,
) {
    init {
        // HTML 9.2.5–6. Only data can span lines, and an ID with NUL would be ignored.
        require(event == null || ('\r' !in event && '\n' !in event)) { "An event name must fit on one line" }
        require(id == null || ('\r' !in id && '\n' !in id && '\u0000' !in id)) { "An event ID cannot contain CR, LF or NUL" }
        require(retryMillis == null || retryMillis >= 0) { "A retry delay cannot be negative" }
    }
}

/** Like [events], with the event name, last ID and retry hint alongside each decoded value. */
inline fun <reified A> TextFormat.serverSentEvents(): FramedStream<ServerSentEvent<A>> =
    serverSentEvents(text.serializersModule.serializer<A>())

fun <A> TextFormat.serverSentEvents(serializer: KSerializer<A>): FramedStream<ServerSentEvent<A>> = FramedStream(
    MediaType.Text.EventStream,
    { values ->
        values.map { value ->
            buildString {
                value.event?.let { append("event: $it\n") }
                value.id?.let { append("id: $it\n") }
                value.retryMillis?.let { append("retry: $it\n") }
                for (line in text.encodeToString(serializer, value.data).lineSequence()) append("data: $line\n")
                append('\n')
            }.encodeToByteString()
        }
    },
    { chunks ->
        chunks.readEvents(Body.DEFAULT_LIMIT) { data, event, id, retry ->
            ServerSentEvent(text.decodeFromString(serializer, data), event, id, retry)
        }
    },
    text.schema(serializer),
    eventDataType = codecs.single().mediaType,
    eventMetadata = true,
)

// HTML 9.2.5–6. A blank line commits a block. EOF discards an unfinished one.
internal fun <A> Flow<ByteString>.readEvents(
    limit: Long,
    decode: (String, String?, String?, Long?) -> A,
): Flow<A> = flow {
    var first = true
    var event: String? = null
    var id: String? = null
    var retry: Long? = null
    val data = ArrayList<String>()
    var size: Long = 0
    splitLines(limit, loneReturn = true).collect { raw ->
        val line = if (first) raw.removePrefix("\uFEFF") else raw
        first = false
        if (line.isEmpty()) {
            if (data.isNotEmpty()) emit(decode(data.joinToString("\n"), event, id, retry))
            data.clear()
            event = null
            size = 0
        } else {
            val value = line.substringAfter(':', "").removePrefix(" ")
            when (line.substringBefore(':')) {
                "data" -> {
                    size += line.length
                    require(size <= limit) { "an event is longer than $limit bytes" }
                    data += value
                }
                "event" -> event = value.ifEmpty { null }
                "id" -> if ('\u0000' !in value) id = value
                "retry" -> if (value.all { it in '0'..'9' }) retry = value.toLongOrNull() ?: retry
            }
        }
    }
}
