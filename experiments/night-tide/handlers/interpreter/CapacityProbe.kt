package probe

import http.*
import http.direct.Endpoint
import http.direct.PublicBuilder
import http.direct.returns

private val nine = errors(case(Status.BadRequest), case(Status.NotFound), case(Status.Conflict))
    .errors(case(Status.Gone), case(Status.PreconditionFailed), case(Status.TooManyRequests))
    .errors(case(Status.InternalServerError), case(Status.ServiceUnavailable), case(Status.GatewayTimeout))
// Reusable descriptions and unfinished builders may be larger than the interpreter capacity.
private val ten = nine.errors(case(Status.BadGateway))
private val eleven = ten.errors(case(Status.NotImplemented))
private val unfinished = Endpoint.get("unfinished").errors(ten)

private val publicTen = Endpoint.get("ten").errors(ten).returns(Status.NoContent) // capacity: 10
private val securedTen = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized).get("ten").errors(ten).returns(Status.NoContent) // capacity: 10
private val publicEleven = Endpoint.get("eleven").errors(eleven).returns(case(Status.NoContent)) // capacity: 11
private fun <E> factory(last: Output<E>) = Endpoint.get("factory").errors(nine).errors(last)
private val substituted = factory(case(Status.BadGateway)).returns(Status.NoContent) // capacity: 10

private val publicNine = Endpoint.get("nine").errors(nine).returns(Status.NoContent)
private val authPlusNine = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized).get("auth-nine").errors(nine).returns(Status.NoContent)

// An unrelated user extension named returns is not an HTTP finisher.
private fun unrelated() {
    fun <D : ErrorDescription> PublicBuilder<InputAbsent, Unit, D>.returns(text: String) = text
    unfinished.returns("custom")
}
