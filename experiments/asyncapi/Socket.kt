package http

import kotlinx.io.bytestring.decodeToString

// Compiled inside a private copy of http to access the handshake and the body wire.
fun <I, E, R : Any, S> WebSocketEndpoint<I, E>.messages(receive: Body<R>, send: Body<S>) =
    SocketContract(this, receive, send)

class SocketContract<I, E, R : Any, S>(
    private val socket: WebSocketEndpoint<I, E>,
    private val receive: Body<R>,
    private val send: Body<S>,
) {
    val handshake: Operation get() = socket.get
    val incoming = receive.docs.single()
    val outgoing = send.docs.single()

    init {
        for (doc in [incoming, outgoing]) {
            require(doc.mediaTypes.single() == MediaType.Application.Json && doc.limit == null)
        }
    }

    fun server(handle: suspend Conversation<R, S>.(I) -> Unit): Route = socket.server { input ->
        Conversation(this, receive, send).handle(input)
    }
}

class Conversation<R : Any, S>(
    private val socket: WebSocket,
    private val incoming: Body<R>,
    private val outgoing: Body<S>,
) {
    suspend fun receive(): R? {
        val message = socket.receive() ?: return null
        require(message is WebSocketMessage.Text)
        return incoming.read(Incoming(emptyMap(), QueryParameters.Builder().build(), Headers.Empty, Content(message.text)))
    }

    suspend fun send(value: S) {
        val bytes = outgoing.written(value).body as Content.Bytes
        socket.send(WebSocketMessage.Text(bytes.bytes.decodeToString()))
    }
}
