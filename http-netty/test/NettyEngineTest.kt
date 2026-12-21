package http.netty

import arrow.fx.coroutines.resourceScope
import http.Certificate
import http.HttpClient
import http.HttpHandler
import http.Response
import http.Scheme
import http.Status
import http.engine.EndpointsContract
import http.engine.SocketContract
import http.engine.TestCertificates
import http.engine.TlsContract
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

class NettyTlsTest : TlsContract() {
    override suspend fun <A> servedOverTls(handler: HttpHandler, certificate: Certificate, trusted: Boolean, block: suspend (HttpClient) -> A): A =
        resourceScope {
            val server = nettyServer(handler, host = "127.0.0.1", tls = certificate)
            block(nettyClient("https://127.0.0.1:${server.port}", trust = if (trusted) listOf(TestCertificates.authority) else emptyList()))
        }
}

/** All that an engine does, over HTTP/2: the server is this engine's, and the client is the JDK's. */
class NettyHttp2Test : SocketContract() {
    override val scheme: Scheme = Scheme.Https

    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A = resourceScope {
        val server = nettyServer(handler, host = "127.0.0.1", context = context, tls = TestCertificates.localhost)
        block(jdkClient(server.port.number))
    }

    override suspend fun <A> toNobody(block: suspend (HttpClient) -> A): A = resourceScope {
        val port = resourceScope { nettyServer({ Response(Status.NoContent) }, host = "127.0.0.1").port }
        block(jdkClient(port.number))
    }

    /** The JDK's client gives a response when its request is all sent. The server is asked for this in [Http2Test], with frames. */
    override fun `a request goes on as its response is read`() = Unit
}
