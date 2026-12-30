package samples.start

import arrow.core.raise.context.raise
import arrow.core.raise.either
import http.*
import http.Method.GET
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** What docs/start.md says each sample does. */
class StartTest {
    @Test
    fun `a nested group names its operations and keeps typed calls`() = runTest {
        assertEquals(["find", "rename", "ping"], Api.operations.map { it.documentation.id })
        val handler = routes(Api.users.rename.server { [id, name] ->
            val user = users[id] ?: raise(UserError.NotFound(id))
            user.copy(name = name)
        })
        val rename = Api.users.rename.client(HttpClient(handler))
        assertEquals(User(1, "Augusta"), either { rename(1 to "Augusta") }.getOrNull())
        assertEquals(UserError.NotFound(9), either { rename(9 to "Ada") }.leftOrNull())
    }

    @Test
    fun `the two health declarations agree on an empty 204`() = runTest {
        val handler = routes(health.server { Status.NoContent })
        val check: suspend () -> Status.NoContent = fluentHealth.client(HttpClient(handler))
        assertEquals(Status.NoContent, check())
        assertEquals(Response(Status.NoContent), handler(Request(GET, ["health"])))
    }

    @Test
    fun `the fluent lookup returns a user or raises the declared error`() = runTest {
        val handler = routes(lookup.server { id -> users[id] ?: raise(UserError.NotFound(id)) })
        val find = lookup.client(HttpClient(handler))
        assertEquals(User(1, "Ada"), either { find(1) }.getOrNull())
        assertEquals(UserError.NotFound(9), either { find(9) }.leftOrNull())
    }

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
