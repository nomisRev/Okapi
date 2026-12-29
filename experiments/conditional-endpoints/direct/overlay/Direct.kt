package http.cache.experiment.direct

import arrow.core.raise.Raise
import http.*
import http.cache.*
import http.cache.experiment.ReadRequest
import http.cache.experiment.conditionalEndpoint
import kotlin.time.Clock

// Reuse B's transformation and adapters for the comparison. No wrapper in the public types.
typealias ConditionalEndpoint<I, E, A> = Endpoint<ReadRequest<I>, E, Conditional<A>>

fun <I, E, A> Endpoint<I, E, A>.conditional(): ConditionalEndpoint<I, E, A> = conditionalEndpoint()

/** Only a cache can turn a validated 304 into a 200 with a stored body. */
internal fun <A> Conditional<A>.requireValue(): A = when (this) {
    is Conditional.Found -> value
    is Conditional.NotModified -> throw UnexpectedStatus(Status.NotModified)
    Conditional.PreconditionFailed -> throw UnexpectedStatus(Status.PreconditionFailed)
}

fun <I, E, A> ConditionalEndpoint<I, E, A>.valueClient(http: HttpClient): suspend Raise<E>.(I) -> A {
    val send = client(http)
    return { input -> send(ReadRequest(input)).requireValue() }
}

fun <I, E, A> ConditionalEndpoint<I, E, A>.conditionalClient(http: HttpClient): suspend Raise<E>.(I, Conditions) -> Conditional<A> {
    val send = client(http)
    return { input, conditions -> send(ReadRequest(input, conditions)) }
}

// Carry the selected encoder with the result, even if a handler considers more than one selection.
class Reply<A> internal constructor(internal val result: Conditional<A>, internal val coding: ContentCoding?)

class Selected internal constructor(
    val metadata: CacheMetadata,
    val decision: Decision,
    private val coding: ContentCoding?,
) {
    val encoding: String get() = coding?.name ?: "identity"

    suspend fun <A> respond(render: suspend () -> A): Reply<A> = when (decision) {
        Decision.Proceed -> Reply(Conditional.Found(render(), metadata), coding)
        Decision.NotModified -> Reply(Conditional.NotModified(metadata), null)
        Decision.PreconditionFailed -> Reply(Conditional.PreconditionFailed, null)
    }
}

class Responder internal constructor(
    val conditions: Conditions,
    private val encodings: List<String>,
    private val gzip: ContentCoding,
    private val refuse: () -> Nothing,
) {
    // RFC 9110, 13.2.1. Called after access and lookup. Pick the representation before evaluation.
    fun select(metadata: CacheMetadata): Selected {
        val transform = !metadata.control.has("no-transform")
        val coding = if (transform) acceptedCoding(encodings, [gzip.name]) { true } ?: refuse() else "identity"
        val encoder = gzip.takeIf { coding != "identity" }
        // RFC 9110, 8.8.3.3 and 15.4.5. Keep all other fields including dates and Content-Location.
        var headers = metadata.headers
        if (encoder != null && metadata.validators.tag?.weak == false) headers = headers.without("ETag")
        if (transform && metadata.vary.none { it == "*" || it.equals("Accept-Encoding", true) })
            headers = headers.without("Vary") + ("Vary" to (metadata.vary + "Accept-Encoding").joinToString(", "))
        val selected = if (headers == metadata.headers) metadata else CacheMetadata(headers, Clock.System.now())
        return Selected(selected, conditions.evaluate(selected.validators), encoder)
    }

    suspend operator fun <A> invoke(metadata: CacheMetadata, render: suspend () -> A): Reply<A> =
        select(metadata).respond(render)
}

/** Optional interpretation for the experiment's bodyless GET with a single JSON or streamed text format. */
fun <I, E, A> ConditionalEndpoint<I, E, A>.responding(
    unacceptable: E,
    handler: suspend Raise<E>.(I, Responder) -> Reply<A>,
): Route {
    require(errors.select(unacceptable).status == Status.NotAcceptable)
    val receive = input.receiver()
    val gzip = gzip()
    return Route(this) { request ->
        val message = match(request) ?: return@Route null
        var encoder: ContentCoding? = null
        val response = answer(request.accept) {
            val [input, conditions] = receive(message)
            val respond = Responder(conditions, message.headers.all("Accept-Encoding"), gzip) { raise(unacceptable) }
            val reply = handler(input, respond)
            encoder = reply.coding
            reply.result
        }
        val coding = encoder
        if (coding != null && response.status == Status.Ok) response.compressed(coding) else response
    }
}
