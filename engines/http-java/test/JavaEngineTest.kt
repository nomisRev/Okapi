package http.java

import arrow.fx.coroutines.resourceScope
import http.HttpClient
import http.HttpHandler
import http.Method.GET
import http.Request
import http.Response
import http.Scheme
import http.Status
import http.SocketResult.Value
import http.WebSocketMessage.Text
import http.engine.SocketContract
import http.engine.TestCertificates
import http.engine.WebSocketContract
import http.netty.nettyServer
import http.webSocket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** An [SSLContext] that trusts [TestCertificates.authority]. */
internal fun trusting(): SSLContext {
    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null, null)
        setCertificateEntry("ca", CertificateFactory.getInstance("X.509").generateCertificate(TestCertificates.authority.byteInputStream()))
    }
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
    return SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
}

/** All that an engine does, with the JDK's client against Netty's server, without TLS: HTTP/1.1. */
class JavaEngineTest : SocketContract() {
    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A = resourceScope {
        val server = nettyServer(handler, host = "127.0.0.1", context = context)
        block(javaClient("http://127.0.0.1:${server.port}"))
    }

    override suspend fun <A> toNobody(block: suspend (HttpClient) -> A): A = resourceScope {
        val port = resourceScope { nettyServer({ Response(Status.NoContent) }, host = "127.0.0.1").port }
        block(javaClient("http://127.0.0.1:$port"))
    }

    /** The JDK's client hands a response over when its request is all sent. */
    override fun `a request goes on as its response is read`() = Unit

    /** The response callback cannot precede upload completion for this client; the before-response failure test still runs. */
    override fun `a request whose stream fails after its response began fails the response with its exception`() = Unit

    /** Over HTTP/1.1 the JDK's client writes a head as US-ASCII: a character above U+007F goes out as `?` (H3 in docs/engines.md). */
    override fun `a header value of Latin-1 arrives as it was sent`() = Unit

    override val tabsBecomeSpaces = true
}

/** The same over TLS, where the JDK's client and Netty's server agree on HTTP/2. */
class JavaHttp2Test : SocketContract() {
    override val scheme: Scheme = Scheme.Https

    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A = resourceScope {
        val server = nettyServer(handler, host = "127.0.0.1", context = context, tls = TestCertificates.localhost)
        block(javaClient("https://127.0.0.1:${server.port}") { sslContext(trusting()) })
    }

    override suspend fun <A> toNobody(block: suspend (HttpClient) -> A): A = resourceScope {
        val port = resourceScope { nettyServer({ Response(Status.NoContent) }, host = "127.0.0.1").port }
        block(javaClient("https://127.0.0.1:$port") { sslContext(trusting()) })
    }

    /** The JDK's client hands a response over when its request is all sent, over HTTP/2 too. */
    override fun `a request goes on as its response is read`() = Unit

    /** The response callback cannot precede upload completion for this client; the before-response failure test still runs. */
    override fun `a request whose stream fails after its response began fails the response with its exception`() = Unit
}

class JavaWebSocketContractTest : WebSocketContract() {
    override val supportsProofs = false

    override suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A =
        JavaEngineTest().served(handler, block = block)
}

class JavaTlsWebSocketContractTest : WebSocketContract() {
    override val supportsProofs = false

    @Test
    fun `a peer close racing the end of the block keeps the result`() = runBlocking {
        withTimeout(15000) {
            served({ webSocket { send(Text("bye")) } }) { client ->
                repeat(30) {
                    assertEquals(Value(Text("bye")), client.webSocket(Request(GET, ["bye"])) { receive() })
                }
            }
        }
    }

    override suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A =
        JavaHttp2Test().served(handler, block = block)
}
