package http.okhttp

import arrow.fx.coroutines.resourceScope
import http.HttpClient
import http.HttpHandler
import http.Response
import http.Scheme
import http.Status
import http.engine.SocketContract
import http.engine.TestCertificates
import http.engine.WebSocketContract
import http.netty.nettyServer
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.CoroutineContext
import okhttp3.OkHttpClient

/** Trusts [TestCertificates.authority]. */
internal fun OkHttpClient.Builder.trusting() {
    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null, null)
        setCertificateEntry("ca", CertificateFactory.getInstance("X.509").generateCertificate(TestCertificates.authority.byteInputStream()))
    }
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }.trustManagers.single() as X509TrustManager
    sslSocketFactory(SSLContext.getInstance("TLS").apply { init(null, [trust], null) }.socketFactory, trust)
}

/** All that an engine does, with OkHttp against Netty's server, without TLS: HTTP/1.1. The contract wants a redirect as it was sent, and the client that is built here does not follow one. */
class OkHttpEngineTest : SocketContract() {
    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A = resourceScope {
        val server = nettyServer(handler, host = "127.0.0.1", context = context)
        block(okHttpClient("http://127.0.0.1:${server.port}"))
    }

    override suspend fun <A> toNobody(block: suspend (HttpClient) -> A): A = resourceScope {
        val port = resourceScope { nettyServer({ Response(Status.NoContent) }, host = "127.0.0.1").port }
        block(okHttpClient("http://127.0.0.1:$port"))
    }

    /** OkHttp hands a response over when its request is all sent. */
    override fun `a request goes on as its response is read`() = Unit

    /** The response callback cannot precede upload completion for this client; the before-response failure test still runs. */
    override fun `a request whose stream fails after its response began fails the response with its exception`() = Unit

    /** OkHttp refuses a header value outside of US-ASCII (H3 in docs/engines.md). */
    override fun `a header value of Latin-1 arrives as it was sent`() = Unit
}

/** The same over TLS, where OkHttp and Netty's server agree on HTTP/2. */
class OkHttpHttp2Test : SocketContract() {
    override val scheme: Scheme = Scheme.Https

    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A = resourceScope {
        val server = nettyServer(handler, host = "127.0.0.1", context = context, tls = TestCertificates.localhost)
        block(okHttpClient("https://127.0.0.1:${server.port}") { trusting() })
    }

    override suspend fun <A> toNobody(block: suspend (HttpClient) -> A): A = resourceScope {
        val port = resourceScope { nettyServer({ Response(Status.NoContent) }, host = "127.0.0.1").port }
        block(okHttpClient("https://127.0.0.1:$port") { trusting() })
    }

    /** OkHttp hands a response over when its request is all sent. */
    override fun `a request goes on as its response is read`() = Unit

    /** The response callback cannot precede upload completion for this client; the before-response failure test still runs. */
    override fun `a request whose stream fails after its response began fails the response with its exception`() = Unit

    /** OkHttp refuses a header value outside of US-ASCII (H3 in docs/engines.md). */
    override fun `a header value of Latin-1 arrives as it was sent`() = Unit
}

/** The same with duplex: the stream of a request goes on as its response is read, which OkHttp does over HTTP/2. */
class OkHttpDuplexTest : SocketContract() {
    override val scheme: Scheme = Scheme.Https

    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A = resourceScope {
        val server = nettyServer(handler, host = "127.0.0.1", context = context, tls = TestCertificates.localhost)
        block(okHttpClient("https://127.0.0.1:${server.port}", duplex = true) { trusting() })
    }

    override suspend fun <A> toNobody(block: suspend (HttpClient) -> A): A = resourceScope {
        val port = resourceScope { nettyServer({ Response(Status.NoContent) }, host = "127.0.0.1").port }
        block(okHttpClient("https://127.0.0.1:$port", duplex = true) { trusting() })
    }
    /** OkHttp refuses a header value outside of US-ASCII (H3 in docs/engines.md). */
    override fun `a header value of Latin-1 arrives as it was sent`() = Unit
}

class OkHttpWebSocketContractTest : WebSocketContract() {
    override suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A =
        OkHttpEngineTest().served(handler, block = block)
}

class OkHttpTlsWebSocketContractTest : WebSocketContract() {
    override suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A =
        OkHttpHttp2Test().served(handler, block = block)
}
