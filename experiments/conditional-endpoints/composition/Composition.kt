package http.cache.experiment

import arrow.core.raise.Raise
import http.*
import http.cache.*

fun <I> withConditions(input: Part<I, InRequest>): Part<ReadRequest<I>, InRequest> =
    Parts.Pair(input, conditions()).transform(
        { ReadRequest(it.first, it.second) }, { it.input to it.conditions },
    )

/** Same scoped negotiation as the reference responder. Let the handler map the result. */
fun <I, E, A, O> Endpoint<ReadRequest<I>, E, O>.responding(
    unacceptable: E,
    handler: suspend Raise<E>.(I, Responder<A>) -> O,
): Route {
    require(method == Method.GET && input.docs.none { it.location == In.Body })
    require(errors.select(unacceptable).status == Status.NotAcceptable)
    val receive = input.receiver()
    val route = route { message ->
        val [selection, conditions] = receive(message)
        handler(selection, Responder(conditions, message.headers.all("Accept-Encoding")) { raise(unacceptable) })
    }
    return route.around { compression(gzip()) }
}
