package http.cache.experiment

import arrow.core.raise.Raise
import http.*
import http.cache.*
import http.cache.experiment.direct.conditionalClient
import http.cache.experiment.direct.valueClient

data class ReadRequest<I>(val input: I, val conditions: Conditions = Conditions())

/** B and C both interpret this single endpoint. Conditions stay out of I. */
class Read<I, E, A> internal constructor(
    val wire: Endpoint<ReadRequest<I>, E, Conditional<A>>,
) {
    fun server(handler: suspend Raise<E>.(I, Conditions) -> Conditional<A>): Route =
        wire.server { [input, conditions] -> handler(input, conditions) }

    fun conditionalClient(http: HttpClient) = wire.conditionalClient(http)
    fun client(http: HttpClient) = wire.valueClient(http)
}

fun <I, E, A> Endpoint<I, E, A>.conditional(): Read<I, E, A> = Read(conditionalEndpoint())

/** Deliberately narrow. Reject unsupported cases at construction instead of losing their details. */
internal fun <I, E, A> Endpoint<I, E, A>.conditionalEndpoint(): Endpoint<ReadRequest<I>, E, Conditional<A>> {
    require(method == Method.GET && input.docs.none { it.location == In.Body })
    val success = output
    require(success is Case<A> && success.status == Status.Ok && success.description == null)
    val body = requireNotNull(success.part.docs.singleOrNull()) { "Expected one response body" }
    val media = body.mediaTypes.singleOrNull()
    require(body.location == In.Body && when {
        body.streamed -> media == MediaType.Text.Plain
        else -> media?.type == "application" && media.subtype == "json"
    })
    require(documentation.examples.isEmpty())
    val request = withConditions(input)
    return Described(method, path, conditional(success.part), errors, request, documentation)
}
