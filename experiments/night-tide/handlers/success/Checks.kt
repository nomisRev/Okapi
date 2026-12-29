package checks

import http.*
import tickets.*

private suspend fun release() {}
private val typed = Endpoint.post("typed").returns(Status.NoContent)
private val described = Endpoint.post("documented").returns(case(Status.NoContent).description("Released"))
private val shortcut = Endpoint.post("shortcut").returns(noContent())

private fun checkHandlers(http: HttpClient) {
    val upstream = Endpoint.post("upstream").returns(Status.Accepted).client(http)
    typed.server { release(); Status.NoContent }
    typed.server { release() } // Unit handler
    typed.server { Status.Accepted } // wrong success
    typed.server { Status.Conflict } // wrong error
    typed.server { upstream() } // wrong upstream
    described.server { Status.Conflict } // described
    shortcut.server { Status.Accepted } // shortcut
}

private suspend fun mixed(client: OrdersClient) =
    attempt({ client.confirm(1) }, { s: Status -> s.code })

private suspend fun checkClient(client: OrdersClient) {
    val code: Int = mixed(client) // mixed
    val status: Status = attempt({ client.confirm(1) }, { s: Status -> s })
}

private suspend fun arrow.core.raise.Raise<Status.Unauthorized>.helper(client: SourcesClient) =
    client.typed()

private fun <E> endpoint(error: Output<E>) =
    Endpoint.get("local").errors(error).returns(Status.NoContent)

private object Hidden
private object Absent

private fun forwarding(http: HttpClient) {
    val call = Sources.typed.client(http)
    val client = Sources.client(http)
    val local = Endpoint.get("local").errors(Status.NotFound).returns(Status.NoContent)
    local.server { call() } // direct
    local.server { client.typed() } // generated
    local.server { helper(client) } // helper
    endpoint(case(Status.NotFound)).server { client.documented() } // both cases
    val upstream = endpoint(unitCase(Status.Unauthorized).transform({ Hidden }, {}))
    val localDomain = endpoint(unitCase(Status.NotFound).transform({ Absent }, {}))
    val domain = upstream.client(http)
    localDomain.server { domain() } // domain
}
