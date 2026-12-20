package http.engine

import http.HttpClient
import http.HttpHandler

/** Without an engine: the client is made of the handler. */
class InMemoryEndpointsTest : EndpointsContract() {
    override suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A = block(HttpClient(handler))
}
