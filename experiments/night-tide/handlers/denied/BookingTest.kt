package tickets

import http.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

internal enum class BookingResult { Confirmed, SignIn, MissingHold, Refresh }

class BookingTest {
    @Test
    fun `one attempt handles both channels on the generated client`() = runBlocking {
        var status: Status = Status.NoContent
        val client = HoldsProbe.client(HttpClient { Response(status) }).with(OfficeToken("Ada"))
        for ([code, expected] in listOf(
            Status.NoContent to BookingResult.Confirmed,
            Status.Unauthorized to BookingResult.SignIn,
            Status.NotFound to BookingResult.MissingHold,
            Status.Conflict to BookingResult.Refresh,
        )) {
            status = code
            assertEquals(expected, client.book(1))
        }
    }
}
