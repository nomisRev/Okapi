package observation

import http.HttpClient
import http.Origin

/** Reuse this client's transport and middleware for calls to one origin. Configure credentials on the derived client. */
fun HttpClient.at(origin: Origin): HttpClient = with({ next ->
    { request ->
        require(request.origin == null || request.origin == origin) { "Request targets a different origin" }
        next(if (request.origin == null) request.copy(origin = origin) else request)
    }
})
