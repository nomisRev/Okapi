package http

import arrow.core.raise.recover
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow

/**
 * Each collection opens a fresh exchange. A declared failure completes the flow by
 * default. Recovery runs after the exchange closes. Exceptions and cancellation propagate.
 */
fun <I, E, T> Streaming<I, E, Flow<T>>.asFlow(
    input: I,
    onError: (suspend (E) -> Flow<T>)? = null,
): Flow<T> = channelFlow {
    recover({
        this@asFlow(input) { values -> values.collect { send(it) } }
    }) { failure: E ->
        onError?.invoke(failure)?.collect { send(it) }
    }
}.buffer(0)

fun <E, T> Streaming<Unit, E, Flow<T>>.asFlow(
    onError: (suspend (E) -> Flow<T>)? = null,
): Flow<T> = asFlow(Unit, onError)

/** The downstream status has already been selected when the upstream flow is collected. */
fun <I, E, T> Endpoint<I, Nothing, Flow<T>>.server(
    stream: Streaming<I, E, Flow<T>>,
    onError: (suspend (E) -> Flow<T>)? = null,
): Route = server { input -> stream.asFlow(input, onError) }
