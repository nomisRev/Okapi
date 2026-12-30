package versioned

import arrow.core.raise.Raise
import http.*
import http.cache.*
import http.cache.experiment.ReadRequest
import http.cache.experiment.direct.*

/** A plain function adapter when obtaining the value also gives its validator. */
fun <I, E, A> versioned(
    metadata: (I, A) -> CacheMetadata,
    load: suspend Raise<E>.(I) -> A,
): suspend Raise<E>.(ReadRequest<I>) -> Conditional<A> = { [input, conditions] ->
    val value = load(input)
    conditions.respond(metadata(input, value)) { value }
}

/** Evaluate inside the handler so a suspended render stays inside the caller's resource scope. */
class VersionScope<E, A, R> internal constructor(
    errors: Raise<E>,
    private val evaluate: suspend (CacheMetadata, suspend () -> A) -> R,
) : Raise<E> by errors {
    suspend fun versioned(metadata: CacheMetadata, render: suspend () -> A): R =
        evaluate(metadata, render)

    suspend fun versioned(etag: EntityTag, cacheControl: CacheControl, render: suspend () -> A): R =
        versioned(CacheMetadata(Validators(etag), cacheControl), render)
}

/** The endpoint's original server remains available when the application wants the whole request. */
fun <I, E, A> ConditionalEndpoint<I, E, A>.versionedServer(
    handler: suspend VersionScope<E, A, Conditional<A>>.(I) -> Conditional<A>,
): Route = server { [input, conditions] ->
    val scope = VersionScope<E, A, Conditional<A>>(this) { metadata, render ->
        conditions.respond(metadata) { render() }
    }
    scope.handler(input)
}

/** Only the coding-aware interpretation requires a declared 406. */
fun <I, E, A> ConditionalEndpoint<I, E, A>.versionedServer(
    unacceptable: E,
    handler: suspend VersionScope<E, A, Reply<A>>.(I) -> Reply<A>,
): Route = responding(unacceptable) { input, negotiation ->
    val scope = VersionScope<E, A, Reply<A>>(this) { metadata, render ->
        negotiation(metadata, render)
    }
    scope.handler(input)
}
