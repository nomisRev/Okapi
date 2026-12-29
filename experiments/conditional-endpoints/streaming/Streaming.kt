package http.cache.experiment.direct

import http.*
import http.cache.*
import http.cache.experiment.ReadRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow

/** Ordinary readers use the same Streaming callback as any streamed endpoint. */
fun <I, E, A> ConditionalEndpoint<I, E, Flow<A>>.valueStream(client: HttpClient): Streaming<I, E, Flow<A>> =
    Streaming(client, { input, send -> send(encode(ReadRequest(input))) }) { response ->
        decode(response).requireValue()
    }

/** Ordinary negotiation and evaluation. Only collection invokes the producer. */
suspend fun <A> Responder.stream(
    metadata: CacheMetadata,
    produce: suspend FlowCollector<A>.() -> Unit,
): Reply<Flow<A>> = invoke(metadata) { flow(produce) }
