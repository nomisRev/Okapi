package observation

import arrow.fx.coroutines.resource.context.install
import http.*
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest

private val message = Endpoint(Method.GET, "message", ok(text()))
private val read = Span("read message")

class PortableApplicationTest {
    @Test
    fun `one application can be served and recorded with fresh resources`() = runTest {
        val events = mutableListOf<String>()
        val app = application {
            val value = install({ "hello" }) { _, _ -> events += "release" }
            serve {
                server.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        events += "stop"
                    }
                }
                val api: Routes = [message.server { read { value } }]
                api + health(Readiness("sample") { true })
            }
        }
        app.test {
            assertEquals("hello", message())
            assertEquals(Status.Ok, contextOf<HttpClient>()(Request(Method.GET, ["health", "ready"])).status)
        }
        val trace = app.record { assertEquals("hello", message()) }
        assertEquals(trace.server(message).single().id, trace.spans(read).single().parent)
        assertEquals(["stop", "release", "stop", "release"], events)
    }

    @Test
    fun `failed startup closes the listener before workers and resources`() = runTest {
        val events = mutableListOf<String>()
        val app = serve {
            install({ Unit }) { _, _ -> events += "release" }
            server.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    events += "stop"
                }
            }
            []
        }
        @OptIn(ApplicationHostApi::class)
        suspend fun start(): Unit = app.host<Unit, Unit>(
            upstream = HttpClient { error("no upstream") },
            bind = { _ ->
                install({ Unit }) { _, _ -> events += "unbind" }
                error("failed bind")
            },
        ) { error("must not serve") }
        val failure = assertFailsWith<IllegalStateException> { start() }
        assertEquals("failed bind", failure.message)
        assertEquals(["unbind", "stop", "release"], events)
    }
}
