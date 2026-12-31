package samples.bound

import arrow.core.raise.recover
import http.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class BoundClientsTest {
    @Test fun `the bound sample recovers a live error and forwards authentication`() = runTest {
        var asked = 0
        suspend fun call(token: String, id: Int): List<String> = recover({ recover({
            validate(HttpClient(samples.scoped.application), { asked++; token }, id).map { it.field }
        }) { _: Status.NotFound -> ["missing"] } }) { _: Status.Unauthorized -> ["unauthorized"] }
        assertEquals([], call("Ada", 1))
        assertEquals(["missing"], call("Ada", 0))
        assertEquals(["title", "date"], call("Ada", 2))
        assertEquals(["unauthorized"], call("denied", 2))
        assertEquals(4, asked)
    }

    @Test fun `the bound sample retains public call shapes and supplies its field once`() = runTest {
        var sent = 0
        publicCalls(Office.client(HttpClient { sent++; Response(Status.NoContent) }))
        assertEquals(5, sent)
    }
}
