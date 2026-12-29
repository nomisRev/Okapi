package flowers

import arrow.core.raise.Raise
import http.Route
import http.cache.experiment.direct.*

// A local overload to test the spelling alongside the existing one-argument server.
fun <I, E, A> ConditionalEndpoint<I, E, A>.server(
    unacceptable: E,
    handler: suspend Raise<E>.(I, Responder) -> Reply<A>,
): Route = responding(unacceptable, handler)
