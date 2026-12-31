package tickets

import http.*

object Orders : Group() {
    val chained by Endpoint.post { "chained" / int("key") }
        .errors(Status.Unauthorized).errors(Status.NotFound)
        .returns(Status.NoContent)

    val together by Endpoint.post { "together" / int("key") }
        .errors(Status.Unauthorized, Status.NotFound)
        .returns(Status.NoContent)

    private val signed = Endpoint.secured(bearer).errors(Status.Unauthorized)

    val confirm by signed.post { "confirm" / int("key") }
        .errors(Status.NotFound)
        .returns(Status.NoContent)

    val secureChain by signed.post { "secure-chain" / int("key") }
        .errors(Status.NotFound).errors(Status.Conflict)
        .returns(Status.NoContent)

    val securePair by signed.post { "secure-pair" / int("key") }
        .errors(Status.NotFound, Status.Conflict)
        .returns(Status.NoContent)
}
