package http.netty

import arrow.fx.coroutines.resourceScope
import http.HttpClient
import http.HttpHandler
import http.Response
import http.Status
import http.engine.EndpointsContract
import http.engine.SocketContract
import kotlin.coroutines.CoroutineContext

class NettyEngineTest : SocketContract() {
    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A =
        resourceScope {
            val server = nettyServer(handler, host = "127.0.0.1", context = context)
            block(nettyClient("http://127.0.0.1:${server.port}"))
        }

    override suspend fun <A> toNobody(block: suspend (HttpClient) -> A): A = resourceScope {
        // A port that was free a moment ago: a server had it, and has stopped.
        val port = resourceScope { nettyServer({ Response(Status.NoContent) }, host = "127.0.0.1").port }
        block(nettyClient("http://127.0.0.1:$port"))
    }
}

class NettyEndpointsTest : EndpointsContract() {
    override suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A = resourceScope {
        val server = nettyServer(handler, host = "127.0.0.1")
        block(nettyClient("http://127.0.0.1:${server.port}"))
    }
}
