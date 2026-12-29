package http.cache.experiment

import arrow.core.raise.Raise
import http.*
import http.cache.*

data class ReadRequest<I>(val input: I, val conditions: Conditions = Conditions())

/** B and C both interpret this single endpoint. Conditions stay out of I. */
class Read<I, E, A> internal constructor(
    val wire: Endpoint<ReadRequest<I>, E, Conditional<A>>,
) {
    fun server(handler: suspend Raise<E>.(I, Conditions) -> Conditional<A>): Route =
        wire.server { [input, conditions] -> handler(input, conditions) }

    fun conditionalClient(http: HttpClient): suspend Raise<E>.(I, Conditions) -> Conditional<A> {
        val send = wire.client(http)
        return { input, conditions -> send(ReadRequest(input, conditions)) }
    }

    /** Only the cache may turn a 304 into a 200. No stored body lives in this adapter. */
    fun client(http: HttpClient): suspend Raise<E>.(I) -> A {
        val send = wire.client(http)
        return { input ->
            when (val reply = send(ReadRequest(input))) {
                is Conditional.Found -> reply.value
                is Conditional.NotModified -> throw UnexpectedStatus(Status.NotModified)
                Conditional.PreconditionFailed -> throw UnexpectedStatus(Status.PreconditionFailed)
            }
        }
    }
}

/** Deliberately narrow. Reject unsupported cases at construction instead of losing their details. */
fun <I, E, A> Endpoint<I, E, A>.conditional(): Read<I, E, A> {
    require(method == Method.GET && input.docs.none { it.location == In.Body })
    val success = output
    require(success is Case<A> && success.status == Status.Ok && success.description == null)
    val body = requireNotNull(success.part.docs.singleOrNull()) { "Expected one response body" }
    val media = body.mediaTypes.singleOrNull()
    require(body.location == In.Body && !body.streamed && media?.type == "application" && media.subtype == "json")
    require(documentation.examples.isEmpty())
    val request = Parts.Pair(input, conditions()).transform(
        { ReadRequest(it.first, it.second) }, { it.input to it.conditions },
    )
    return Read(Described(method, path, conditional(success.part), errors, request, documentation))
}
