package tickets

import http.*

data object Released

private inline fun <reified S : Status> describedStatus(status: S, text: String): StatusCase<S> =
    case(status).description(text)

val bookingErrors = Cases.BookingError(
    unknownHold = describedStatus(Status.NotFound, "Unknown hold"),
    rejected = case(Status.Conflict, json<BookingError.Rejected>()),
)

object Bookings : Group() {
    val release by Endpoint.post { "release" / int("key") }
        .errors(bookingErrors)
        .returns(case(Status.NoContent, fixed(Released)).description("Released"))
}
