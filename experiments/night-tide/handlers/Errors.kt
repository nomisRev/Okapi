package checks

import arrow.core.raise.context.raise
import http.*
import http.HttpError.*
import tickets.bearer
import tickets.OfficeToken

fun typed() {
    val auth = Authentication(bearer, unauthenticated = { Unauthorized }) { it.value }
    val delete = Endpoint.secured(bearer).errors(Unauthorized)
        .post { "api" / int("key") }.errors(NotFound).returns(Status.NoContent)
    val inferred: AuthenticatedEndpoint<OfficeToken, Int, Unauthorized, NotFound, Unit> = delete // exact
    delete.server(auth) { _, _ -> raise(Status(404)) } // numeric
    delete.server(auth) { _, _ -> raise(Unauthorized) } // authorized
    delete.server(auth) { _, _ -> raise(NotFound) } // missing
    delete.server(auth) { _, _ -> raise(Conflict) } // conflict
    val raw: Status = Status.NotFound
    delete.server(auth) { _, _ -> raise(raw) } // raw
    delete.errorExample(Unauthorized) // swapped
    delete.accessErrorExample(NotFound) // reversed
    val widened: HttpError<*> = NotFound
    delete.server(auth) { _, _ -> raise(widened) } // widened
    val units = Endpoint.secured(bearer).errors(case(Status.Unauthorized))
        .post { "api" / int("key") }.errors(case(Status.NotFound)).returns(Status.NoContent)
    val noBody = Authentication(bearer, unauthenticated = { Unit }) { it.value }
    val upstream = units.client(HttpClient { Response(Status.Unauthorized) }.with(bearer) { OfficeToken("Ada") })
    val other = Endpoint.secured(bearer).errors(Unauthorized)
        .post { "api" / int("key") }.errors(case(Status.NotFound)).returns(Status.NoContent)
    other.server(auth) { _, key -> upstream(key) } // collapsed
    units.server(noBody) { _, _ -> raise(Unit) } // ambiguous
}

private data object Released

private fun typedSuccess() {
    val released = case(Status.NoContent).transform({ Released }, {})
    val endpoint = Endpoint.post("typed").returns(released)
    endpoint.server { Released } // successful
    endpoint.server { Status.Conflict } // wrong success
}
