package http.cache.experiment

import arrow.core.raise.Raise
import http.*
import http.cache.*
import http.cache.experiment.direct.requireValue

/** Preserve the actual Operation and reuse the original composition and all its checks. */
fun <C, I, E, A> Secured<C, I, E, A>.conditional(): Secured<C, ReadRequest<I>, E, Conditional<A>> =
    Secured(security, scopes, endpoint.conditionalEndpoint(), stepUp)

fun <C, P, I, E, A> Secured<C, ReadRequest<I>, E, Conditional<A>>.responding(
    authentication: Authentication<C, P, E>,
    unacceptable: E,
    handler: suspend Raise<E>.(P, I, Responder<A>) -> Conditional<A>,
): Route {
    require(endpoint.errors.select(unacceptable).status == Status.NotAcceptable)
    val receive = endpoint.input.receiver()
    return route(authentication) { principal, message ->
        val [input, conditions] = receive(message)
        handler(principal, input, Responder(conditions, message.headers.all("Accept-Encoding")) { raise(unacceptable) })
    }.around { compression(gzip()) }
}

fun <C, I, E, A> Secured<C, ReadRequest<I>, E, Conditional<A>>.conditionalClient(
    http: HttpClient,
    credential: suspend () -> C,
): suspend Raise<E>.(I, Conditions) -> Conditional<A> {
    val send = client(http, credential)
    return { input, conditions -> send(ReadRequest(input, conditions)) }
}

fun <C, I, E, A> Secured<C, ReadRequest<I>, E, Conditional<A>>.valueClient(
    http: HttpClient,
    credential: suspend () -> C,
): suspend Raise<E>.(I) -> A {
    val send = client(http, credential)
    return { input -> send(ReadRequest(input)).requireValue() }
}
