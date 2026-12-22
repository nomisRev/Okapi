package pages

import arrow.fx.coroutines.resourceScope
import http.netty.nettyServer
import http.routes
import http.server
import http.target
import kotlinx.coroutines.awaitCancellation

private val users = listOf(User(1, "Zoë & Ada"), User(2, "Grace Hopper"))

val pages = routes(
    detail.server { id ->
        val user = users.find { it.id == id } ?: raise(missing(id))
        profile(user)
    },
    search.server { query ->
        results(Results(query, users.filter { it.name.contains(query, ignoreCase = true) }))
    },
)

suspend fun main() {
    resourceScope {
        val server = nettyServer(pages, host = "127.0.0.1")
        println("http://127.0.0.1:${server.port}${detail.encode(1).target()}")
        awaitCancellation()
    }
}
