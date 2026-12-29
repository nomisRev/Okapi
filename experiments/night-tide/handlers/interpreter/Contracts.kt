package tickets

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import http.*
import http.direct.secured
import http.direct.returns

object Interpreted : Group() {
    val secure by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "secure-reused" / int("key") }.id("secureBooking")
        .errors(commonErrors).errors(expiredBooking).returns(Status.NoContent)

    val guarded by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post("guarded").parameters { json<Int>() }
        .errors(missingHold, declinedHold, expiredBooking).returns(Status.NoContent)
}

// These compile-checked signatures are the application boundary under review.
context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>, _: Raise<Declined>, _: Raise<Expired>)
suspend fun confirmBooking(buyer: String, key: Int): Status.NoContent = when (key) {
    1 -> raise(Status.NotFound)
    2 -> raise(Declined(Refusal.SoldOut))
    3 -> raise(Expired)
    4 -> raise(Status.Unauthorized)
    else -> Status.NoContent
}

fun bookingHandler(): suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>) (String, Int) -> Status.NoContent =
    { buyer, key -> confirmBooking(buyer, key) }

fun bookingCall(http: HttpClient): suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>) (Int) -> Status.NoContent =
    Interpreted.secure.client(http)
