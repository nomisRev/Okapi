package tickets

import arrow.core.raise.context.raise
import http.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

internal suspend fun HoldsProbeClient.book(key: Int): BookingResult = attempt(
    { confirm(key); BookingResult.Confirmed },
    { _: Expired -> BookingResult.Refresh },
    { _: Missing -> BookingResult.MissingHold },
    { _: AccessDenied<Status.Unauthorized> -> BookingResult.SignIn },
)

class DeniedTest {
    @Test
    fun `the wrapped error retains the declared value and can propagate`() = runBlocking {
        val client = HoldsProbe.client(HttpClient { Response(Status.Unauthorized) }).with(OfficeToken("Ada"))
        val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }
        var seen = false
        val proxy = routes(HoldsProbe.confirm.server(auth) { _, key ->
            attempt({ client.confirm(key) }, { denied: AccessDenied<Status.Unauthorized> ->
                assertSame(Status.Unauthorized, denied.error)
                seen = true
                raise(denied)
            })
        })
        assertEquals(Status.Unauthorized, proxy(HoldsProbe.confirm.encode(1, OfficeToken("Ada"))).status)
        assertTrue(seen)
    }
}
