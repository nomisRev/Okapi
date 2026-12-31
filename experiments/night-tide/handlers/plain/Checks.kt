package checks

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import http.*
import tickets.*

private suspend fun mixed(client: OrdersClient) =
    attempt({ client.confirm(1) }, { s: Status -> s.code })

private suspend fun types(client: OrdersClient) {
    val broad: Any = mixed(client) // inferred
    val onlyInt: Int = mixed(client) // mixed result
    val forceInt: Int = attempt({ client.confirm(1) }, { s: Status -> s.code }) // forced int
    val code: Int = attempt({ client.confirm(1); 204 }, { s: Status -> s.code }) // both int
    attempt({ client.confirm(1) }, { _: Status.NotFound -> }) // missing auth
    attempt({ client.confirm(1) }, { _: Status.Unauthorized -> }) // missing business
    attempt({ client.confirm(1) }, { _: Status -> }, { _: Status.NotFound -> }) // overlap
    attempt({ client.chained(1) }, { _: Status.NotFound -> }) // chained retains first
    attempt({ client.together(1) }, { _: Status.NotFound -> }) // comma retains first
    attempt({ client.secureChain(1) }, { _: Status.NotFound -> }, { _: Status.Conflict -> }) // chain retains auth
}

private fun routes(auth: Authentication<OfficeToken, String, Status.Unauthorized>) {
    Orders.confirm.server(auth) { _, _ -> raise(Status.Unauthorized) } // direct auth
    Orders.confirm.server(auth) { _, _ -> raise(Status.NotFound) } // direct business
    Orders.confirm.server(auth) { _, _ -> raise(Status.Forbidden) } // undeclared
    Orders.confirm.server(auth) { _, _ -> raise(Status(401)) } // numeric
    Orders.chained.server { _ -> raise(Status.Conflict) } // wrong chain
    Orders.together.server { _ -> raise(Status.Conflict) } // wrong comma
    val both = Endpoint.secured(bearer).errors(case(Status.Unauthorized))
        .get("both").errors(case(Status.NotFound)).returns(Status.NoContent)
    val noBody = Authentication(bearer, unauthenticated = { Unit }) { it.value }
    both.server(noBody) { _ -> raise(Unit) } // same types
    Endpoint.secured(bearer).errors(Status.Unauthorized).errors(Status.NotFound) // two before method
}
