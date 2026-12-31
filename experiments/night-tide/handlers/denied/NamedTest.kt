package tickets

import http.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.*

internal suspend fun HoldsProbeClient.book(key: Int): BookingResult = attempt(
    { confirm(key); BookingResult.Confirmed },
    { _: Expired -> BookingResult.Refresh },
    { _: Missing -> BookingResult.MissingHold },
    denied = { _: Status.Unauthorized -> yield(); BookingResult.SignIn },
)

class NamedTest {
    @Test
    fun `only the named handler sees access even with a catch-all`() = runBlocking {
        var status: Status = Status.NoContent
        val client = HoldsProbe.client(HttpClient { Response(status) }).with(OfficeToken("Ada"))
        for (code in listOf(Status.Unauthorized, Status.NotFound, Status.Conflict)) {
            status = code
            val result = attempt(
                { client.confirm(1); "ok" },
                { _: Any -> "business" },
                denied = { error: Status.Unauthorized ->
                    assertSame(Status.Unauthorized, error)
                    "denied"
                },
            )
            assertEquals(if (code == Status.Unauthorized) "denied" else "business", result)
        }
    }

    @Test
    fun `only access with an inputless operation`() = runBlocking {
        val client = Office.client(HttpClient { Response(Status.Unauthorized) }).with(OfficeToken("Ada"))
        val result = attempt({ client.account(); "ok" }, denied = { _: Unauthorized -> "denied" })
        assertEquals("denied", result)
    }
}
