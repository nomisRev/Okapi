package tickets

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import http.*
import http.direct.Endpoint
import http.direct.returns

// Candidate capacity only. The default experiment still generates zero through three.
val nineErrors = errors(case(Status.BadRequest), case(Status.NotFound), case(Status.Conflict))
    .errors(case(Status.Gone), case(Status.PreconditionFailed), case(Status.TooManyRequests))
    .errors(case(Status.InternalServerError), case(Status.ServiceUnavailable), case(Status.GatewayTimeout))

object NineBookings : Group() {
    val check by Endpoint.post { "nine-public" / int("key") }.errors(nineErrors).returns(Status.NoContent)
    val current by Endpoint.get("nine-public-current").errors(nineErrors).returns(Status.NoContent)
    val secure by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "nine-secure" / int("key") }.errors(nineErrors).returns(Status.NoContent)
    val secureCurrent by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .get("nine-secure-current").errors(nineErrors).returns(Status.NoContent)
}

context(
    _: Raise<Status.BadRequest>, _: Raise<Status.NotFound>, _: Raise<Status.Conflict>,
    _: Raise<Status.Gone>, _: Raise<Status.PreconditionFailed>, _: Raise<Status.TooManyRequests>,
    _: Raise<Status.InternalServerError>, _: Raise<Status.ServiceUnavailable>, _: Raise<Status.GatewayTimeout>,
)
fun nineResult(key: Int): Status.NoContent = when (key) {
    1 -> raise(Status.BadRequest)
    2 -> raise(Status.NotFound)
    3 -> raise(Status.Conflict)
    4 -> raise(Status.Gone)
    5 -> raise(Status.PreconditionFailed)
    6 -> raise(Status.TooManyRequests)
    7 -> raise(Status.InternalServerError)
    8 -> raise(Status.ServiceUnavailable)
    9 -> raise(Status.GatewayTimeout)
    else -> Status.NoContent
}
