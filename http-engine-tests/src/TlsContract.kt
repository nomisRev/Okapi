package http.engine

import http.Certificate
import http.ConnectionFailed
import http.Content
import http.HttpClient
import http.HttpHandler
import http.Method.GET
import http.Method.POST
import http.Origin
import http.Request
import http.Response
import http.Scheme
import http.Status
import http.decodeToString
import http.toByteString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.asFlow

/**
 * What an engine does over TLS: an engine with a server that speaks it, and a client that can trust another CA, extends this.
 * The certificates are [TestCertificates].
 */
abstract class TlsContract {
    /**
     * Serves [handler] over TLS as [certificate] says, at `127.0.0.1`, and gives [block] a client of the engine for that server:
     * one that trusts [TestCertificates.authority] when [trusted], and only what its platform trusts when not.
     */
    abstract suspend fun <A> servedOverTls(handler: HttpHandler, certificate: Certificate, trusted: Boolean, block: suspend (HttpClient) -> A): A

    @Test
    fun `a request over TLS arrives as it was sent and its origin says https`() = live {
        val origins = mutableListOf<Origin?>()
        val sent = bytes(65_537)
        fun pieces() = listOf(sent.substring(0, 1), sent.substring(1, 16_385), sent.substring(16_385, sent.size)).asFlow()
        servedOverTls({ request ->
            origins += request.origin
            // The request is read whole before the answer: sending and reading at once is a rule of its own (C3), tested in SocketContract.
            val body = request.body.toByteString()
            Response(Status.Ok, body = if (body.size == 0) Content.Empty else Content(pieces()))
        }, TestCertificates.localhost, trusted = true) { http ->
            // A body larger than a record of TLS, both ways, in pieces of every size, and again on the same connection.
            repeat(2) {
                val response = http(Request(POST, listOf("echo"), body = Content(pieces())))
                assertEquals(Status.Ok, response.status)
                assertEquals(sent, response.body.toByteString())
            }
            assertEquals("", http(Request(GET, listOf("x"))).body.decodeToString())
        }
        assertEquals(3, origins.size)
        assertEquals(Scheme.Https to "127.0.0.1", assertNotNull(origins.first()).let { it.scheme to it.host })
    }

    @Test
    fun `a client does not believe a server whose CA it does not trust`() = live {
        val reached = CompletableDeferred<Unit>()
        servedOverTls({ reached.complete(Unit); Response(Status.Ok) }, TestCertificates.localhost, trusted = false) { http ->
            assertFailsWith<ConnectionFailed> { http(Request(GET, listOf("x"))) }
        }
        assertEquals(false, reached.isCompleted)
    }

    @Test
    fun `a client does not believe a certificate of another host`() = live {
        val reached = CompletableDeferred<Unit>()
        servedOverTls({ reached.complete(Unit); Response(Status.Ok) }, TestCertificates.elsewhere, trusted = true) { http ->
            assertFailsWith<ConnectionFailed> { http(Request(GET, listOf("x"))) }
        }
        assertEquals(false, reached.isCompleted)
    }
}
