package tickets

import http.*

data class Declined(val reason: Refusal)

val missingHold = case(Status.NotFound).description("Unknown hold")
    .malformed { Status.NotFound }
val declinedHold = case(Status.Conflict, json<Refusal>())
    .transform(::Declined, Declined::reason).description("Declined hold")
val expiredBooking = case(Status.Gone, fixed(Expired)).description("Expired hold")

// PREFIX_DECLARATION

object Reused : Group() {
    val assembled by Endpoint.post { "assembled" / int("key") }
        // ALL_USE
        .returns(Status.NoContent)

    val check by Endpoint.post { "reused" / int("key") }.id("checkBooking")
        // PREFIX_USE
        .errors(expiredBooking)
        .returns(Status.NoContent)

    val secure by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "secure-reused" / int("key") }.id("secureBooking")
        // PREFIX_USE
        .errors(expiredBooking)
        .returns(Status.NoContent)
}
