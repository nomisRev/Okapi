package tickets

import http.*

fun unitCase(status: Status): Case<Unit> = case(status)

object Sources : Group() {
    val typed by Endpoint.get("source").errors(Status.Unauthorized).returns(Status.NoContent)
    val erased by Endpoint.get("erased").errors(unitCase(Status.Unauthorized)).returns(Status.NoContent)
    val documented by Endpoint.get("documented")
        .errors(case(Status.Unauthorized).description("Sign in"))
        .returns(Status.NoContent)
}
