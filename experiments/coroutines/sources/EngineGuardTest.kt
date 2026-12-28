package experiment

import arrow.fx.coroutines.resourceScope
import http.*
import http.java.javaClient
import http.netty.nettyClient
import http.netty.nettyServer
import http.okhttp.okHttpClient
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.ByteString

class EngineGuardTest {
    private val request = Request(Method.GET, ["guard"])
    private val key = ContextKey.named<String>("engine")
    private val payload = ByteString(ByteArray(1024) { it.toByte() })

    @Test
    fun `clients survive partial consumption and cancellation with and without middleware`() = runBlocking {
        withTimeout(60_000) {
            resourceScope {
                val server = nettyServer({
                    Response(Status.Ok, body = Content(flow { repeat(32) { emit(payload) } }))
                }, host = "127.0.0.1")
                val url = "http://127.0.0.1:${server.port}"
                val clients = [nettyClient(url), javaClient(url), okHttpClient(url)]
                for (client in clients) {
                    for (mode in ["plain", "count", "stack"]) {
                        val traffic = StreamTraffic()
                        val configured = traffic.client(client, mode)
                        for (stop in ["first", "unread", "fail", "cancel"]) {
                            withContext(Context.root().with(key, stop).asContextElement()) {
                                verify(configured, stop)
                                val before = traffic.bytes
                                val data = configured.exchange(request) { it.body.toByteString() }
                                assertEquals(ByteString(ByteArray(32768) { it.toByte() }), data)
                                if (mode != "plain") assertEquals(32768L, traffic.bytes - before)
                                assertEquals(stop, Context.current().get(key))
                            }
                            assertNull(Context.current().get(key))
                        }
                    }
                }
            }
        }
    }

    private suspend fun verify(client: HttpClient, stop: String) {
        lateinit var escaped: Content
        var seen = 0
        val error = runCatching {
            client.exchange(request) { response ->
                assertIs<Content.Stream>(response.body)
                escaped = response.body
                when (stop) {
                    "first" -> assertTrue(escaped.chunks().first().size > 0)
                    "unread" -> Unit
                    else -> escaped.chunks().collect {
                        seen++
                        assertEquals(stop, Context.current().get(key))
                        yield()
                        assertEquals(stop, Context.current().get(key))
                        if (stop == "fail") throw IllegalArgumentException("downstream")
                        currentCoroutineContext().cancel(CancellationException("reader"))
                    }
                }
            }
        }.exceptionOrNull()
        when (stop) {
            "cancel" -> assertEquals("reader", assertIs<CancellationException>(error).message)
            "fail" -> assertEquals("downstream", assertIs<IllegalArgumentException>(error).message)
            else -> assertNull(error)
        }
        if (stop == "cancel" || stop == "fail") assertEquals(1, seen)
        assertFailsWith<StreamOver> { escaped.toByteString() }
        assertTrue(currentCoroutineContext().isActive)
    }
}
