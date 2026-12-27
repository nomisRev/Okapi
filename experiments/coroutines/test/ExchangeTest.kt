package experiment

import http.*
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.io.bytestring.encodeToByteString

// These expectations stay fixed when the scratch project changes HttpClient.exchange.
class ExchangeTest {
    private val request = Request(Method.GET, ["test"])

    @Test
    fun `a child of the call can read its stream before cleanup`() = runBlocking {
        val client = HttpClient { Response(Status.Ok, body = Content(flowOf("ok".encodeToByteString()))) }
        val release = CompletableDeferred<Unit>()
        var returned = false
        var body: String? = null
        val caller = launch(start = CoroutineStart.UNDISPATCHED) {
            client.exchange(request) { response ->
                CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
                    release.await()
                    body = try {
                        response.body.decodeToString()
                    } catch (_: StreamOver) {
                        "StreamOver"
                    }
                }
                Unit
            }
            returned = true
        }
        val early = returned
        release.complete(Unit)
        caller.join()
        assertEquals(false to "ok", early to body)
        assertTrue(returned)
    }

    @Test
    fun `a reader cancelling the current job fails only its own call`() = runBlocking {
        val client = HttpClient { Response(Status.Ok) }
        var caught = false
        val caller = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                client.exchange(request) { currentCoroutineContext().job.cancel() }
            } catch (_: CancellationException) {
                caught = true
            }
        }
        caller.join()
        assertEquals(true to false, caught to caller.isCancelled)
    }

    @Test
    fun `a suspending wire restores the enclosing trace`() {
        val key = ContextKey.named<String>("exchange")
        val client = HttpClient {
            yield()
            assertEquals("call", Context.current().get(key))
            Response(Status.Ok)
        }
        runBlocking {
            withContext(Context.root().with(key, "call").asContextElement()) { client(request) }
            assertNull(Context.current().get(key))
        }
        assertNull(Context.current().get(key))
    }
}
