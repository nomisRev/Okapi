package http.netty

import arrow.fx.coroutines.resourceScope
import http.ConnectionFailed
import http.Method.GET
import http.Request
import http.Response
import http.Status
import http.engine.TestCertificates
import io.netty.handler.ssl.ClientAuth
import io.netty.handler.ssl.util.InsecureTrustManagerFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import http.Port
import http.connection
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

/** A coroutine that resumes late, as one does on a busy machine: the server has answered, or closed the connection, by then. */
internal object Late : CoroutineDispatcher() {
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "late").apply { isDaemon = true } }
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        thread.execute { Thread.sleep(50); block.run() }
    }
}

class ClientClosedTest {
    @Test
    fun `a rejected client certificate remains a connection failure when setup resumes late`() = runBlocking(Late) {
        withTimeout(30.seconds) {
            resourceScope {
                val server = nettyServer({ error("A client without a certificate must not send a request") },
                    host = "127.0.0.1", tls = TestCertificates.localhost,
                    ssl = { trustManager(InsecureTrustManagerFactory.INSTANCE).clientAuth(ClientAuth.REQUIRE) })
                val http = nettyClient("https://127.0.0.1:${server.port}", trust = [TestCertificates.authority])
                repeat(5) { assertFailsWith<ConnectionFailed>("attempt $it") { http(Request(GET, ["x"])) } }
            }
        }
    }

    @Test
    fun `a server that is not believed is a connection that failed`() = runBlocking(Late) {
        resourceScope {
            val server = nettyServer({ Response(Status.Ok) }, host = "127.0.0.1", tls = TestCertificates.localhost)
            val http = nettyClient("https://127.0.0.1:${server.port}", trust = [])
            repeat(5) { assertFailsWith<ConnectionFailed>("attempt $it") { http(Request(GET, ["x"])) } }
        }
    }

    @Test
    fun `a connection is used again when the caller resumes before its sending does`() = runBlocking(Late) {
        // The response is all here before the coroutine that sent the request has resumed: the connection is free all the same.
        val ports = CopyOnWriteArrayList<Port?>()
        resourceScope {
            val server = nettyServer({ ports += connection()?.port; Response(Status.Ok) }, host = "127.0.0.1")
            val http = nettyClient("http://127.0.0.1:${server.port}")
            repeat(5) { http(Request(GET, ["x"])) }
        }
        assertEquals(1, ports.toSet().size, "$ports")
    }
}
