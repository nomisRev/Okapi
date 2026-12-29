package tickets

import http.*

data object Released

val bookingErrors = Cases.BookingError(
    unknownHold = case(Status.NotFound).description("Unknown hold"),
    rejected = case(Status.Conflict, json<BookingError.Rejected>()),
)

object Bookings : Group() {
    val release by Endpoint.post { "release" / int("key") }
        .errors(bookingErrors)
        .returns(case(Status.NoContent).asValue(Released).description("Released"))
}
