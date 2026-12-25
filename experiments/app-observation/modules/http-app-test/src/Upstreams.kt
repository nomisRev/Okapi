package observation

import http.HttpHandler
import http.Origin

/** Dispatch by origin before routing by path. A test must explicitly supply every destination. */
fun upstreams(vararg hosts: Pair<Origin, HttpHandler>): HttpHandler {
    val handlers = hosts.toMap()
    require(handlers.size == hosts.size) { "Duplicate upstream origin" }
    return { request ->
        val handler = handlers[request.origin] ?: error("No test upstream for ${request.origin}")
        handler(request)
    }
}
