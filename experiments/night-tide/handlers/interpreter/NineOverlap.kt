private val eight = errors(payload<Unit>(Status.BadRequest), case(Status.NotFound), case(Status.Conflict))
    .errors(case(Status.Gone), case(Status.PreconditionFailed), case(Status.TooManyRequests))
    .errors(case(Status.InternalServerError), case(Status.ServiceUnavailable))

private val ninthCollision = Endpoint.get("nine").errors(eight).errors(payload<Unit>(Status.GatewayTimeout)).returns(Status.NoContent) // overlap: business error #1 (Unit)|business error #9 (Unit)
private val ninthAuthCollision = unit.get("nine-auth").errors(case(Status.BadRequest), case(Status.NotFound), case(Status.Conflict)).errors(case(Status.Gone), case(Status.PreconditionFailed)).errors(case(Status.TooManyRequests), case(Status.InternalServerError)).errors(case(Status.ServiceUnavailable), payload<Unit>(Status.GatewayTimeout)).returns(Status.NoContent) // overlap: authentication error (Unit)|business error #9 (Unit)
private val ninthValid = Endpoint.get("nine-valid").errors(eight).errors(case(Status.GatewayTimeout)).returns(Status.NoContent)
