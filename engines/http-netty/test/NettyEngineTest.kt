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
import http.engine.WebSocketContract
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
            block(nettyClient("https://127.0.0.1:${server.port}", trust = if (trusted) [TestCertificates.authority] else []))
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

    /** The response callback cannot precede upload completion for this client; the before-response failure test still runs. */
    override fun `a request whose stream fails after its response began fails the response with its exception`() = Unit
}

/** All that an engine does, over HTTP/2, with this engine's client and server: the version is agreed on over TLS. */
class NettyClientHttp2Test : SocketContract() {
    override val scheme: Scheme = Scheme.Https

    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A = resourceScope {
        val server = nettyServer(handler, host = "127.0.0.1", context = context, tls = TestCertificates.localhost)
        block(nettyClient("https://127.0.0.1:${server.port}", trust = [TestCertificates.authority]))
    }

    override suspend fun <A> toNobody(block: suspend (HttpClient) -> A): A = resourceScope {
        val port = resourceScope { nettyServer({ Response(Status.NoContent) }, host = "127.0.0.1").port }
        block(nettyClient("https://127.0.0.1:$port", trust = [TestCertificates.authority]))
    }
}

/** The same without TLS: both sides are told that the other speaks HTTP/2. */
class NettyClientH2cTest : SocketContract() {
    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A = resourceScope {
        val server = nettyServer(handler, host = "127.0.0.1", context = context, h2c = true)
        block(nettyClient("http://127.0.0.1:${server.port}", h2c = true))
    }

    override suspend fun <A> toNobody(block: suspend (HttpClient) -> A): A = resourceScope {
        val port = resourceScope { nettyServer({ Response(Status.NoContent) }, host = "127.0.0.1").port }
        block(nettyClient("http://127.0.0.1:$port", h2c = true))
    }
}

/** Bytes that no client of ours sends, on a socket of its own (issue 41, layer 4). */
class NettyBytesTest : http.engine.BytesContract() {
    override suspend fun <A> listening(handler: HttpHandler, block: suspend (port: Int) -> A): A = resourceScope {
        block(nettyServer(handler, host = "127.0.0.1").port.number)
    }

    override suspend fun exchange(port: Int, bytes: String): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        java.net.Socket("127.0.0.1", port).use { socket ->
            socket.getOutputStream().apply { write(bytes.toByteArray(Charsets.ISO_8859_1)); flush() }
            socket.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
        }
    }
}

class NettyWebSocketContractTest : WebSocketContract() {
    override suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A =
        NettyEngineTest().served(handler, block = block)
}

class NettyHttp2WebSocketContractTest : WebSocketContract() {
    override val method = http.Method.CONNECT

    override suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A =
        NettyClientHttp2Test().served(handler, block = block)
}

class NettyH2cWebSocketContractTest : WebSocketContract() {
    override val method = http.Method.CONNECT

    override suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A =
        NettyClientH2cTest().served(handler, block = block)
}
