package tickets

import http.*

private val refusal = case(Status.Conflict, json<Refusal>()).description("Seat unavailable")
private val expiredHold = case(Status.Gone).transform({ Expired }, {})

object Mixed : Group() {
    val confirm by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "mixed" / int("key") }
        .errors(Status.NotFound)
        .errors(refusal)
        .errors(expiredHold)
        .returns(Status.NoContent)

    val check by Endpoint.post { "check" / int("key") }
        .errors(refusal)
        .errors(expiredHold)
        .errors(Status.NotFound)
        .returns(ok(json<Order>()))
}
