package http

// What the tests say often about a message on the wire.

internal val asJson = "Content-Type" to "application/json"

internal val acceptsJson = "Accept" to "application/json"

/** A response with a JSON body, as a server of this library writes it: the headers of the parts, then the media type. */
internal fun jsonResponse(status: Status, body: String, vararg headers: Pair<String, String>): Response =
    Response(status, Headers.of(*headers) + asJson, Content(body))

/** The value of the one field, as `single()` of a list: it fails for none, and for more than one. */
internal fun Headers.single(): String {
    require(size == 1) { "Expected one header, and there are $size: $this" }
    return value(0)
}

internal fun <A> Part<A, *>.sent(value: A, accept: List<String> = emptyList()): Outgoing = Outgoing(accept).also { write(value, it) }

internal fun Outgoing.arrives(): Incoming = Incoming(captures, query.build(), headers.build(), body)

internal fun message(body: String, contentType: String? = null): Incoming =
    Incoming(emptyMap(), [], if (contentType == null) [] else ["Content-Type" to contentType], Content(body))
