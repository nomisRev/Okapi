package checks

import http.*

@OptIn(CustomStatusCode::class)
private object QuotaExceeded : Status(460)
@OptIn(CustomStatusCode::class)
private object Alias : Status(460)
@OptIn(CustomStatusCode::class)
private object Different : Status(461)

private fun custom() {
    val endpoint = Endpoint.get("stock").errors(QuotaExceeded).returns(Status.NoContent)
    val proof: Endpoint<Unit, QuotaExceeded, Unit> = endpoint // custom type
    endpoint.server { raise(QuotaExceeded) } // custom
    endpoint.server { raise(Different) } // other custom
    endpoint.server { raise(Alias) } // same code
    endpoint.server { raise(Status(460)) } // custom numeric
}

private class Implicit(code: Int) : Status(code) // unmarked class
private object ImplicitObject : Status(461) // unmarked object

@OptIn(CustomStatusCode::class)
private class Explicit(code: Int) : Status(code)

@CustomStatusCode
private object Propagated : Status(462)

private fun use() {
    val status: Status = Explicit(460) // opted in
    val error: Status = Propagated // propagated
    val number = Status(460) // raw number
    val original = Status.NotFound // built in
}
