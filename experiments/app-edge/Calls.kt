package example

import arrow.core.raise.Raise
import http.Endpoint
import http.HttpClient
import http.client
import http.invoke
import kotlinx.coroutines.flow.Flow

// The flattened call: the client and the error channel come from the context.
// A sketch: it forwards to `client(http)`. In `http` it would be `http.exchange(encode(input)) { decode(it) }`.

context(http: HttpClient, raise: Raise<E>)
suspend operator fun <I, E, O> Endpoint<I, E, O>.invoke(input: I): O = client(http).invoke(raise, input)

@JvmName("callTotal")
context(http: HttpClient)
suspend operator fun <I, O> Endpoint<I, Nothing, O>.invoke(input: I): O = client(http).invoke(input)

@JvmName("callUnit")
context(http: HttpClient, raise: Raise<E>)
suspend operator fun <E, O> Endpoint<Unit, E, O>.invoke(): O = client(http).invoke(raise)

@JvmName("callTotalUnit")
context(http: HttpClient)
suspend operator fun <O> Endpoint<Unit, Nothing, O>.invoke(): O = client(http).invoke()

// A stream is read in a block, as today.

@JvmName("callStream")
context(http: HttpClient, raise: Raise<E>)
suspend operator fun <I, E, A, R> Endpoint<I, E, Flow<A>>.invoke(input: I, block: suspend (Flow<A>) -> R): R = client(http).invoke(input, block)

@JvmName("callTotalStream")
context(http: HttpClient)
suspend operator fun <I, A, R> Endpoint<I, Nothing, Flow<A>>.invoke(input: I, block: suspend (Flow<A>) -> R): R = client(http).invoke(input, block)

@JvmName("callUnitStream")
context(http: HttpClient, raise: Raise<E>)
suspend operator fun <E, A, R> Endpoint<Unit, E, Flow<A>>.invoke(block: suspend (Flow<A>) -> R): R = client(http).invoke(block)

@JvmName("callTotalUnitStream")
context(http: HttpClient)
suspend operator fun <A, R> Endpoint<Unit, Nothing, Flow<A>>.invoke(block: suspend (Flow<A>) -> R): R = client(http).invoke(block)

// A secured endpoint: its credential is the one that the client was given for its security.

context(http: HttpClient, raise: Raise<E>)
suspend operator fun <C, I, E, O> http.Secured<C, I, E, O>.invoke(input: I): O = client(http, credential(http)).invoke(raise, input)

@JvmName("callSecuredUnit")
context(http: HttpClient, raise: Raise<E>)
suspend operator fun <C, E, O> http.Secured<C, Unit, E, O>.invoke(): O = client(http, credential(http)).invoke(raise)

private fun <C> http.Secured<C, *, *, *>.credential(http: HttpClient): suspend () -> C =
    http.credential(security) ?: error("${describe().lines().first()} is secured with $security, and this client was given no credential for it: `client.with($security) { … }`.")
