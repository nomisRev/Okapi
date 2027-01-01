package tickets

import http.*

@Cases
sealed interface BookingError {
    data object UnknownHold : BookingError
    data object SoldOut : BookingError
}

val bookingErrors = Cases.BookingError(
    unknownHold = case(Status.NotFound),
    soldOut = case(Status.Conflict),
)
