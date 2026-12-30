package samples.errors

import arrow.core.raise.recover
import http.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ErrorsTest {
    @Test fun `the documented handler and client preserve each declared error`() = runTest {
        val client = releaseClient(HttpClient(application).with(bearer) { "Ada" })
        suspend fun call(key: Int): String = recover({ recover({ recover({ recover({
            client(key).code.toString()
        }) { _: Status.NotFound -> "404" } }) { declined: Declined -> declined.reason } }) { _: Status.Gone -> "410" } }) { _: Status.Unauthorized -> "401" }
        assertEquals("204", call(1))
        assertEquals("404", call(0))
        assertEquals("Already paid", call(2))
        assertEquals("410", call(3))
        assertEquals(Status.NoContent, Reservations.health.client(HttpClient(application))())
        assertEquals(Status.NoContent, Reservations.refresh.client(HttpClient(application))(Unit))
    }
}
