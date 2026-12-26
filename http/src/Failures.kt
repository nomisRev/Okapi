package http

import kotlinx.io.IOException

// What a call fails with, in two families.
// - An IOException is the network's or the peer's: the same call can go well when it is made again, and a retry catches it.
// - An IllegalStateException is a mistake in the code that called: the same call fails again, and the code has to change.

/**
 * The network failed: nothing listens, the connection was lost, or a response did not arrive whole.
 * An ordinary HTTP response is returned whatever its status. A refused WebSocket has no session to return.
 */
open class ConnectionFailed(message: String, cause: Throwable? = null) : IOException(message, cause)

/** A peer declined a WebSocket handshake. Keep its fields without waiting for the response body. */
class WebSocketRefused(val status: Status, val headers: Headers) :
    ConnectionFailed("The server refused the WebSocket handshake with status ${status.code}")

/**
 * A stream sent more or fewer bytes than the length that it [said] (B3 in docs/engines.md). Its message says whether it was the stream of
 * a request or of a response. A stream that proxies one that was cut short is this, and so it is an [IOException]; it is not a
 * [ConnectionFailed], which a retry makes again: a stream is collected once.
 */
class LengthMismatch(what: String, val said: Long, val sent: Long) : IOException(
    if (sent > said) "The stream of the $what is longer than the $said bytes it said."
    else "The stream of the $what ended after $sent of the $said bytes it said.",
)

/** A streamed body was collected a second time: it is the connection, and not a copy of what came over it (B2 in docs/engines.md). */
class StreamConsumed : IllegalStateException("A streamed body is collected once: it is the connection, and not a copy of what came over it.")

/** A stream was read after the part of the call that it belongs to was over: the block of its response, or the response to its request. */
class StreamOver(message: String) : IllegalStateException(message)
