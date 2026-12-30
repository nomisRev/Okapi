package tickets

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import http.*
import http.direct.Endpoint
import http.direct.returns

data class StaleRevision(val tag: String)
val staleRevision = case(Status.PreconditionFailed, Header.string("Revision"))
    .transform(::StaleRevision, StaleRevision::tag)
val fourErrors = commonErrors.errors(expiredBooking).errors(staleRevision)
val fiveErrors = fourErrors.errors(case(Status.TooManyRequests))
val sixErrors = fiveErrors.errors(case(Status.InternalServerError))
val sevenErrors = sixErrors.errors(case(Status.ServiceUnavailable))
val eightErrors = sevenErrors.errors(case(Status.GatewayTimeout))

object IntermediateBookings : Group() {
    val check4 by Endpoint.post { "public-4" / int("key") }.errors(commonErrors).errors(expiredBooking, staleRevision).returns(Status.NoContent)
    val current4 by Endpoint.get("public-current-4").errors(fourErrors).returns(Status.NoContent)
    val secure4 by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "secure-4" / int("key") }.errors(commonErrors).errors(expiredBooking, staleRevision).returns(Status.NoContent)
    val secureCurrent4 by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .get("secure-current-4").errors(fourErrors).returns(Status.NoContent)
    val check5 by Endpoint.post { "public-5" / int("key") }.errors(fourErrors).errors(Status.TooManyRequests).returns(Status.NoContent)
    val current5 by Endpoint.get("public-current-5").errors(fiveErrors).returns(Status.NoContent)
    val secure5 by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "secure-5" / int("key") }.errors(fourErrors).errors(Status.TooManyRequests).returns(Status.NoContent)
    val secureCurrent5 by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .get("secure-current-5").errors(fiveErrors).returns(Status.NoContent)
    val check6 by Endpoint.post { "public-6" / int("key") }.errors(fourErrors).errors(case(Status.TooManyRequests), case(Status.InternalServerError)).returns(Status.NoContent)
    val current6 by Endpoint.get("public-current-6").errors(sixErrors).returns(Status.NoContent)
    val secure6 by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "secure-6" / int("key") }.errors(fourErrors).errors(case(Status.TooManyRequests), case(Status.InternalServerError)).returns(Status.NoContent)
    val secureCurrent6 by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .get("secure-current-6").errors(sixErrors).returns(Status.NoContent)
    val check7 by Endpoint.post { "public-7" / int("key") }.errors(sixErrors).errors(Status.ServiceUnavailable).returns(Status.NoContent)
    val current7 by Endpoint.get("public-current-7").errors(sevenErrors).returns(Status.NoContent)
    val secure7 by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "secure-7" / int("key") }.errors(sixErrors).errors(Status.ServiceUnavailable).returns(Status.NoContent)
    val secureCurrent7 by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .get("secure-current-7").errors(sevenErrors).returns(Status.NoContent)
    val check8 by Endpoint.post { "public-8" / int("key") }.errors(sixErrors).errors(case(Status.ServiceUnavailable), case(Status.GatewayTimeout)).returns(Status.NoContent)
    val current8 by Endpoint.get("public-current-8").errors(eightErrors).returns(Status.NoContent)
    val secure8 by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "secure-8" / int("key") }.errors(sixErrors).errors(case(Status.ServiceUnavailable), case(Status.GatewayTimeout)).returns(Status.NoContent)
    val secureCurrent8 by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .get("secure-current-8").errors(eightErrors).returns(Status.NoContent)
}

context(_: Raise<Status.NotFound>, _: Raise<Declined>, _: Raise<Expired>, _: Raise<StaleRevision>)
fun fourResult(key: Int): Status.NoContent = when (key) {
    1 -> raise(Status.NotFound)
    2 -> raise(Declined(Refusal.SoldOut))
    3 -> raise(Expired)
    4 -> raise(StaleRevision("v-old"))
    else -> Status.NoContent
}

context(_: Raise<Status.NotFound>, _: Raise<Declined>, _: Raise<Expired>, _: Raise<StaleRevision>, _: Raise<Status.TooManyRequests>)
fun fiveResult(key: Int): Status.NoContent = if (key == 5) raise(Status.TooManyRequests) else fourResult(key)

context(_: Raise<Status.NotFound>, _: Raise<Declined>, _: Raise<Expired>, _: Raise<StaleRevision>, _: Raise<Status.TooManyRequests>, _: Raise<Status.InternalServerError>)
fun sixResult(key: Int): Status.NoContent = if (key == 6) raise(Status.InternalServerError) else fiveResult(key)

context(_: Raise<Status.NotFound>, _: Raise<Declined>, _: Raise<Expired>, _: Raise<StaleRevision>, _: Raise<Status.TooManyRequests>, _: Raise<Status.InternalServerError>, _: Raise<Status.ServiceUnavailable>)
fun sevenResult(key: Int): Status.NoContent = if (key == 7) raise(Status.ServiceUnavailable) else sixResult(key)

context(_: Raise<Status.NotFound>, _: Raise<Declined>, _: Raise<Expired>, _: Raise<StaleRevision>, _: Raise<Status.TooManyRequests>, _: Raise<Status.InternalServerError>, _: Raise<Status.ServiceUnavailable>, _: Raise<Status.GatewayTimeout>)
fun eightResult(key: Int): Status.NoContent = if (key == 8) raise(Status.GatewayTimeout) else sevenResult(key)
