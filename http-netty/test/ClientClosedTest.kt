package http.netty

import arrow.fx.coroutines.resourceScope
import http.ConnectionFailed
import http.Method.GET
import http.Request
import http.Response
import http.Status
import http.engine.TestCertificates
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

class ClientClosedTest {
    // A coroutine that resumes late, as one does on a busy machine: the server has closed the connection by then.
    private object Late : CoroutineDispatcher() {
        private val thread = Executors.newSingleThreadExecutor { Thread(it, "late").apply { isDaemon = true } }
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            thread.execute { Thread.sleep(50); block.run() }
        }
    }

    @Test
    fun `a server that is not believed is a connection that failed`() = runBlocking(Late) {
        resourceScope {
            val server = nettyServer({ Response(Status.Ok) }, host = "127.0.0.1", tls = TestCertificates.localhost)
            val http = nettyClient("https://127.0.0.1:${server.port}", trust = emptyList())
            repeat(5) { assertFailsWith<ConnectionFailed>("attempt $it") { http(Request(GET, listOf("x"))) } }
        }
    }

    @Test
    fun `a connection is used again when the caller resumes before its sending does`() = runBlocking(Late) {
        // The response is all here before the coroutine that sent the request has resumed: the connection is free all the same.
        val ports = CopyOnWriteArrayList<Port?>()
        resourceScope {
            val server = nettyServer({ ports += connection()?.port; Response(Status.Ok) }, host = "127.0.0.1")
            val http = nettyClient("http://127.0.0.1:${server.port}")
            repeat(5) { http(Request(GET, listOf("x"))) }
        }
        assertEquals(1, ports.toSet().size, "$ports")
    }
}
