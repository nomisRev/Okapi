package tickets

import http.*

// No opt-in is needed to reference the resulting status or to bind a generated client.
@OptIn(CustomStatusCode::class)
object CapacityReached : Status(460, "Capacity reached")

object Stock : Group() {
    val availability by Endpoint.get { "stock" / int("key") }
        .errors(Status.NotFound, CapacityReached)
        .returns(Status.NoContent)

    val reserve by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "reserve" / int("key") }
        .errors(Status.NotFound, Status.Conflict, Status.Gone)
        .returns(Status.NoContent)
}

object HoldsProbe : Group() {
    private val expired = case(Status.Conflict).transform({ Expired }, {})
    val confirm by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "confirm" / int("key") }.peers(missing, expired)
        .returns(Status.NoContent)
}
