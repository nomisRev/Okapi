package observation

import arrow.core.raise.either
import http.*
import http.Method.GET
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest

private val item = Endpoint(GET, "items" / Path.int("id"), ok(text()), case(Status.NotFound, text()))

class TestTraceTest {
    @Test
    fun `a failed route check keeps its assertion and shows only the template and status`() = runTest {
        val route = item.server { id -> raise("private message $id") }
        val original = AssertionError("expected an item")
        val failure = assertFailsWith<AssertionError> {
            route.test {
                assertEquals("private message 9827", either { item(9827) }.leftOrNull())
                throw original
            }
        }
        assertSame(original, failure)
        assertEquals("HTTP test trace\n  #1 CLIENT GET /items/{id} → 404", failure.suppressedExceptions.single().message)
    }

    @Test
    fun `client test histories stay isolated and bounded during overlapping calls`() = runTest {
        val client = HttpClient { request ->
            yield()
            Response(if (request.method == GET) Status.Ok else Status.Forbidden)
        }
        suspend fun run(method: Method): String {
            val failure = assertFailsWith<AssertionError> {
                client.test {
                    coroutineScope {
                        repeat(40) {
                            launch {
                                contextOf<HttpClient>()(Request(method, ["private"], headers = ["Authorization" to "secret"]))
                            }
                        }
                    }
                    fail("deliberate")
                }
            }
            return failure.suppressedExceptions.single().message!!
        }
        val get = async { run(GET) }
        val post = async { run(Method.POST) }
        val first = get.await().lines()
        val second = post.await().lines()
        assertEquals("HTTP test trace (8 earlier operations omitted)", first.first())
        assertEquals(33, first.size)
        assertEquals(33, second.size)
        assertTrue(first.drop(1).all { it.endsWith("CLIENT GET <unknown> → 200") })
        assertTrue(second.drop(1).all { it.endsWith("CLIENT POST <unknown> → 403") })
    }

    @Test
    fun `a cancelled call is distinct from an error and does not replace cancellation`() = runTest {
        val cancelled = CancellationException("stopped")
        val client = HttpClient { throw cancelled }
        val failure = assertFailsWith<AssertionError> {
            client.test {
                assertSame(cancelled, assertFailsWith<CancellationException> { either { item(7) } })
                fail("deliberate")
            }
        }
        assertTrue(failure.suppressedExceptions.single().message!!.endsWith("→ cancelled"))
        assertTrue(cancelled.suppressedExceptions.isEmpty())
    }
}
