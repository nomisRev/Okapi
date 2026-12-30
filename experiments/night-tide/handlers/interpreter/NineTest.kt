package tickets

import arrow.core.raise.context.raise
import http.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class NineTest {
    @Test
    fun `candidate nine-error clients round trip every error with and without auth and input`() = runBlocking {
        var key = 0
        val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }
        val http = HttpClient(routes(
            NineBookings.check.server { input: Int -> nineResult(input) },
            NineBookings.current.server { nineResult(key) },
            NineBookings.secure.server(auth) { buyer, input ->
                assertEquals("Ada", buyer)
                if (input == 10) raise(Status.Unauthorized)
                nineResult(input)
            },
            NineBookings.secureCurrent.server(auth) { buyer ->
                assertEquals("Ada", buyer)
                if (key == 10) raise(Status.Unauthorized)
                nineResult(key)
            },
        ))
        val public = NineBookings.client(http)
        val bound = public.with(OfficeToken("Ada"))
        for ([input, status] in [204, 400, 404, 409, 410, 412, 429, 500, 503, 504].withIndex()) {
            key = input
            assertEquals(status, attempt({ public.check(key).code }, { s: Status -> s.code }))
            assertEquals(status, attempt({ public.current().code }, { s: Status -> s.code }))
            assertEquals(status, attempt({ bound.secure(key).code }, { s: Status -> s.code }))
            assertEquals(status, attempt({ bound.secureCurrent().code }, { s: Status -> s.code }))
        }
        key = 10
        assertEquals(401, attempt({ bound.secure(key).code }, { s: Status -> s.code }))
        assertEquals(401, attempt({ bound.secureCurrent().code }, { s: Status -> s.code }))
    }
}
