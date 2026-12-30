package tickets

import http.*
import http.direct.Endpoint
import http.direct.returns

object OpenBookings : Group() {
    val zero by Endpoint.post { "public-zero" / int("key") }.returns(Status.NoContent)
    val one by Endpoint.post { "public-one" / int("key") }.errors(Status.NotFound).returns(Status.NoContent)
    val two by Endpoint.post { "public-two" / int("key") }.errors(commonErrors).returns(Status.NoContent)
    val three by Endpoint.post { "public-three" / int("key") }
        .errors(missingHold).errors(declinedHold, expiredBooking).returns(Status.NoContent)

    val noZero by Endpoint.get("public-no-zero").returns(Status.NoContent)
    val noOne by Endpoint.get("public-no-one").errors(missingHold).returns(Status.NoContent)
    val noTwo by Endpoint.get("public-no-two").errors(missingHold, declinedHold).returns(Status.NoContent)
    val noThree by Endpoint.get("public-no-three")
        .errors(commonErrors.errors(expiredBooking)).returns(Status.NoContent)
    val unitInput by Endpoint.post("explicit-unit").parameters { fixed(Unit) }.returns(Status.NoContent)
    val body by Endpoint.post("public-body").parameters { json<Int>() }
        .errors(missingHold, declinedHold).returns(Status.NoContent)
}

object BoundBookings : Group() {
    val health by Endpoint.get("health").returns(Status.NoContent)
    val zero by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "secure-zero" / int("key") }.returns(Status.NoContent)
    val one by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "secure-one" / int("key") }.errors(missingHold).returns(Status.NoContent)
    val two by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "secure-two" / int("key") }.errors(missingHold).errors(declinedHold).returns(Status.NoContent)
    val three by Endpoint.secured(bearer).errors(Status.Unauthorized)
        .post { "secure-three" / int("key") }.errors(missingHold, declinedHold, expiredBooking).returns(Status.NoContent)

    val noZero by Endpoint.secured(bearer).errors(Status.Unauthorized).get("secure-no-zero").returns(Status.NoContent)
    val noOne by Endpoint.secured(bearer).errors(Status.Unauthorized).get("secure-no-one")
        .errors(missingHold).returns(Status.NoContent)
    val noTwo by Endpoint.secured(bearer).errors(Status.Unauthorized).get("secure-no-two")
        .errors(commonErrors).returns(Status.NoContent)
    val noThree by Endpoint.secured(bearer).errors(Status.Unauthorized).get("secure-no-three")
        .errors(missingHold).errors(declinedHold).errors(expiredBooking).returns(Status.NoContent)
    val unitInput by Endpoint.secured(bearer).errors(Status.Unauthorized).post("secure-unit")
        .parameters { fixed(Unit) }.errors(commonErrors).returns(Status.NoContent)
}
