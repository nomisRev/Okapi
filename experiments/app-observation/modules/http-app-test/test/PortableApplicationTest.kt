package observation

import arrow.fx.coroutines.resource.context.install
import http.*
import http.app.Engine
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
        val failing = Engine<Unit>(client = { error("replaced client") }) { _, _ ->
            install({ Unit }) { _, _ -> events += "unbind" }
            error("failed bind")
        }.withClient {
            install({ HttpClient { error("no upstream") } }) { _, _ -> events += "close client" }
        }
        val failure = assertFailsWith<IllegalStateException> { app.use(failing) { error("must not serve") } }
        assertEquals("failed bind", failure.message)
        assertEquals(["unbind", "stop", "release", "close client"], events)
    }
}
