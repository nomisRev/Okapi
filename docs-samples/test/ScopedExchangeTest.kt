package samples.scoped

import arrow.core.raise.recover
import http.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ScopedExchangeTest {
    @Test fun `the scoped sample recovers streamed problems and forwards authentication and missing documents`() = runTest {
        val seen = mutableListOf<ValidationProblem>()
        suspend fun call(token: String, id: Int): String = recover({ recover({
            val client = HttpClient(application).with(bearer) { token }
            if (validateDocument(client, id) { seen += it }) "accepted" else "invalid"
        }) { _: Status.NotFound -> "missing" } }) { _: Status.Unauthorized -> "unauthorized" }
        assertEquals("accepted", call("Ada", 1))
        assertEquals("missing", call("Ada", 0))
        assertEquals("unauthorized", call("wrong", 2))
        assertEquals("invalid", call("Ada", 2))
        assertEquals(["title", "date"], seen.map { it.field })
    }

    @Test fun `the given sample retains the shared version and recovers its error stream`() = runTest {
        val seen = mutableListOf<ValidationProblem>()
        suspend fun call(id: Int, version: Int): String = recover({
            if (validateVersioned(HttpClient(application), id, version) { seen += it }) "accepted" else "invalid"
        }) { _: Status.NotFound -> "missing" }
        assertEquals("accepted", call(1, 7))
        assertEquals("missing", call(0, 7))
        assertEquals("missing", call(1, 9))
        assertEquals("invalid", call(2, 7))
        assertEquals(["title", "date"], seen.map { it.field })
    }
}
