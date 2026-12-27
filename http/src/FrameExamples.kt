package http

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.decodeToString
import kotlinx.serialization.json.*

/** A finite snapshot for [requestExample], [responseExample], [errorExample] or [example].
 * The example writer can inspect the items without collecting a flow. */
fun <A> exampleFlow(items: List<A>): Flow<A> = ExampleFlow(items.toList())

internal class ExampleFlow<A>(val items: List<A>) : Flow<A> by items.asFlow()

// Keep the proof of finiteness on the actual encoded body. An arbitrary Flow supplied
// by a transform cannot acquire it, and real network collections stay lazy.
internal class ExampleFrames(chunks: Flow<ByteString>, val snapshot: () -> FrameExample) : Flow<ByteString> by chunks

internal class FrameExample(val values: JsonArray, val wire: String)

// OpenAPI 3.2, 4.14.3–4.14.4 and 4.19.1. dataValue describes the parsed sequence.
// The serialized text preserves the exact framing, including omitted SSE fields.
internal fun <A> FrameCodec<A>.example(items: List<A>, rules: ItemRules<A>?): FrameExample {
    require(schema.format is Json) { "Stream examples need a JSON payload codec." }
    val sent = rules?.Counter(::Rejected)
    val received = rules?.Counter(::Rejected)
    val events = eventDataType?.let { EventParser(Body.DEFAULT_LIMIT) }
    val lines = LineParser(Body.DEFAULT_LIMIT, loneReturn = events != null)
    val wire = StringBuilder()
    val values = buildJsonArray {
        fun record(data: String, event: String?, id: String?, retry: Long?) {
            val value = read(data, event, id, retry)
            received?.next(value)
            if (events == null) add(Json.parseToJsonElement(data)) else addJsonObject {
                put("data", data)
                event?.let { put("event", it) }
                id?.let { put("id", it) }
                retry?.let { put("retry", it) }
            }
        }

        for (item in items) {
            sent?.next(item)
            val frame = encode(item)
            try {
                lines.chunk(frame) { line ->
                    if (events != null) events.line(line, ::record)
                    else if (line.isNotBlank()) record(line, null, null, null)
                }
            } catch (e: IllegalArgumentException) {
                throw Rejected([Problem(In.Body, "body", false, e.message ?: "invalid")])
            }
            wire.append(frame.decodeToString())
        }
    }
    check(lines.finish() == null && values.size == items.size) { "Each item must write one complete record." }
    sent?.finish()
    received?.finish()
    return FrameExample(values, wire.toString())
}
