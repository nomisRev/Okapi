package http.netty

import http.Status
import io.netty.handler.codec.http.HttpResponseStatus

// Cache only canonical codes with known phrases. Custom phrases never change this mapping.
private val canonical = Array(500) { offset ->
    val status = Status(offset + 100)
    status.reason?.let { HttpResponseStatus.valueOf(status.code, it) }
}

internal fun Status.nettyStatus(): HttpResponseStatus {
    val cached = canonical[code - 100]
    if (cached != null && cached.reasonPhrase() == reason) return cached
    return reason?.let { HttpResponseStatus.valueOf(code, it) } ?: HttpResponseStatus.valueOf(code)
}
