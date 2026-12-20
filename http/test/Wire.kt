package http

// What the tests say often about a message on the wire.

internal val asJson = "Content-Type" to "application/json"

internal val acceptsJson = "Accept" to "application/json"

/** A response with a JSON body, as a server of this library writes it: the headers of the parts, then the media type. */
internal fun jsonResponse(status: Status, body: String, vararg headers: Pair<String, String>): Response =
    Response(status, headers.toList() + asJson, Content(body))

internal fun <A> Part<A, *>.sent(value: A, accept: List<String> = emptyList()): Outgoing = Outgoing(accept).also { write(value, it) }

internal fun Outgoing.arrives(): Incoming = Incoming(captures, query, headers, body)

internal fun message(body: String, contentType: String? = null): Incoming =
    Incoming(emptyMap(), emptyList(), listOfNotNull(contentType?.let { "Content-Type" to it }), Content(body))
