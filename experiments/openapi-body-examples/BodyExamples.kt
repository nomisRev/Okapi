package http

import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.ByteString
import kotlinx.serialization.json.*

internal class CheckedFrames<A>(part: Part<Flow<A>, Anywhere>) : Part<Flow<A>, Anywhere> by part

// Scratch overloads restricted to an entire input or output that is a framed stream.
suspend fun <I, E, A> Endpoint<I, E, Flow<A>>.responseExample(
    items: List<A>, name: String = "default",
): Endpoint<I, E, Flow<A>> {
    require(output is Case<*>)
    val finite = items.asFlow()
    val case = output.select(finite)
    return adding(case.part.sequenceExample(finite, name, case.status))
}

suspend fun <E, O, A> Endpoint<Flow<A>, E, O>.requestExample(
    items: List<A>, name: String = "default",
): Endpoint<Flow<A>, E, O> = adding(input.sequenceExample(items.asFlow(), name, null))

private suspend fun <A> Part<Flow<A>, *>.sequenceExample(
    finite: Flow<A>, name: String, status: Status?,
): MessageExample {
    // A transform can substitute an unrelated live Flow even if we supplied a finite list.
    require(this is FramedStream<*> || this is CheckedFrames<*>)
    val body = docs.single()
    require(body.streamed && (body.schema as? Schema.Described)?.format is Json)
    val out = written(finite)
    // Only the probe's own finite list with the built-in framers. Bound the total for this experiment.
    val wire = out.body.whole(Body.DEFAULT_LIMIT)
    read(Incoming(emptyMap(), QueryParameters.Empty, out.headers.build(), wire)).collect()
    // OpenAPI 3.2, 4.14.3.1 and 4.14.4. Parse the actual bytes, including multiline event data.
    val array = if (body.eventDataType != null) {
        wire.chunks().readEvents(Body.DEFAULT_LIMIT) { data, event, id, retry ->
            buildJsonObject {
                put("data", data)
                if (event != null) put("event", event)
                if (id != null) put("id", id)
                if (retry != null) put("retry", retry)
            }
        }
    } else wire.chunks().splitLines().map { Json.parseToJsonElement(it) }
    return MessageExample(name, status, emptyMap(), body.mediaTypes.single(), JsonArray(array.toList()), wire.decodeToString())
}

// An explicit reference only. We cannot check the contents of a URI without fetching it.
fun <I, E> Endpoint<I, E, ByteString>.responseExample(
    externalValue: String, name: String = "default",
): Endpoint<I, E, ByteString> {
    val case = output.cases.single()
    val body = case.docs.single()
    require(body.schema == Schema.Binary)
    return adding(MessageExample(name, case.status, emptyMap(), body.mediaTypes.single(), null, external = externalValue))
}
