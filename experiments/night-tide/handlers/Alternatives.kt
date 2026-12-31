package checks

import arrow.core.raise.context.raise
import http.*
import tickets.Stock
import tickets.StockClient
import tickets.OfficeToken
import tickets.CapacityReached

private fun multiple(auth: Authentication<OfficeToken, String, Status.Unauthorized>, remote: StockClient) {
    val api = Endpoint.secured(tickets.bearer).errors(Status.Unauthorized)
    val smaller = api.post { "stock" / int("key") }
        .errors(Status.NotFound, Status.Gone).returns(Status.NoContent)
    Stock.reserve.server(auth) { _, _ -> raise(Status.Gone) } // valid business
    Stock.reserve.server(auth) { _, _ -> raise(Status.Forbidden) } // extra status
    Stock.reserve.server(auth) { _, _ -> raise(Status.Unauthorized) } // business access
    Stock.availability.server { _ -> raise(CapacityReached) } // custom from other module
    Stock.availability.server { _ -> raise(Status(460)) } // numeric alias
    smaller.server(auth) { _, key -> remote.reserve(key) } // unhandled conflict
    smaller.server(auth) { _, key -> attempt(Status.Gone) { remote.reserve(key) } } // wrong recovery
    smaller.server(auth) { _, key -> attempt(Status.Conflict) { remote.reserve(key) } } // correct recovery
    val unprotected = Endpoint.post { "public" / int("key") }
        .errors(Status.NotFound, Status.Conflict, Status.Gone).returns(Status.NoContent)
    unprotected.server { key -> remote.reserve(key) } // no access
}
