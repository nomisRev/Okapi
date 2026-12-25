package samples.start

import arrow.core.raise.either
import http.HttpClient
import http.Method.GET
import http.Request
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** What docs/start.md says each sample does. */
class StartTest {
    @Test
    fun `the client in memory gets the user of the server`() = runTest {
        assertEquals(User(1, "Ada"), inMemory())
    }

    @Test
    fun `the client over Netty gets the same user`() = runTest {
        assertEquals(User(2, "Grace"), overTheNetwork())
    }

    @Test
    fun `an unknown user is an exception of the handler`() = runTest {
        // A server engine answers it with 500: docs/engines.md, S4.
        assertFailsWith<NoSuchElementException> { app(Request(GET, ["users", "9"])) }
    }

    @Test
    fun `a raised error arrives at the client as the same value`() = runTest {
        context(HttpClient(strict)) {
            assertEquals("ADA", either { shout(1) }.getOrNull())
            assertEquals(UserError.NotFound(9), either { shout(9) }.leftOrNull())
        }
    }
}
