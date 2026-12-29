package http.cache.experiment

import arrow.core.raise.Raise
import http.*
import http.cache.*

/** C. This closure runs after the application handler returns. */
class Representation<A>(
    val etag: EntityTag,
    val cacheControl: CacheControl,
    val vary: List<String>,
    val render: suspend () -> A,
)

/** B with negotiation. The handler decides where rendering takes place. */
class Responder<A> internal constructor(
    private val conditions: Conditions,
    private val encodings: List<String>,
    private val refuse: () -> Nothing,
) {
    suspend operator fun invoke(
        etag: EntityTag,
        cacheControl: CacheControl,
        vary: List<String>,
        render: suspend () -> A,
    ): Conditional<A> {
        // RFC 9110, 13.2.1. Called after lookup and before any validator comparison.
        // Match the exact single-format compression policy installed below.
        val transform = !cacheControl.has("no-transform")
        val coding = if (transform) acceptedCoding(encodings, ["gzip"]) { true } ?: refuse() else "identity"
        // RFC 9110, 8.8.3.3 and 15.4.5. Compression removes strong identity tags.
        val selected = etag.takeIf { coding == "identity" || it.weak }
        val fields = if (transform && vary.none { it == "*" || it.equals("Accept-Encoding", true) })
            vary + "Accept-Encoding" else vary
        return conditions.respond(CacheMetadata(Validators(selected), cacheControl, fields)) { render() }
    }
}

fun <I, E, A> Read<I, E, A>.responding(
    unacceptable: E,
    handler: suspend Raise<E>.(I, Responder<A>) -> Conditional<A>,
): Route {
    require(wire.errors.select(unacceptable).status == Status.NotAcceptable)
    val receive = wire.input.receiver()
    val route = wire.route { message ->
        val [input, conditions] = receive(message)
        handler(input, Responder(conditions, message.headers.all("Accept-Encoding")) { raise(unacceptable) })
    }
    return route.around { compression(gzip()) }
}

fun <I, E, A> Read<I, E, A>.versioned(
    unacceptable: E,
    handler: suspend Raise<E>.(I) -> Representation<A>,
): Route = responding(unacceptable) { input, respond ->
    val view = handler(input)
    respond(view.etag, view.cacheControl, view.vary, view.render)
}
