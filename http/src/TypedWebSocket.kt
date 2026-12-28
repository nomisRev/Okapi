package http

import kotlin.jvm.JvmName
import kotlinx.io.bytestring.decodeToString
import kotlinx.io.bytestring.encodeToByteString
import kotlinx.serialization.StringFormat

/** A WebSocket with one complete value per message. A normal close reads as null. */
class TypedWebSocket<R : Any, S : Any> internal constructor(
    private val socket: WebSocket,
    private val incoming: MessageCodec<R>,
    private val outgoing: MessageCodec<S>,
) {
    suspend fun receive(): R? = socket.receive()?.let(incoming::decode)
    suspend fun send(value: S) = socket.send(outgoing.encode(value))
}

// RFC 6455, 5.6. A text message is UTF-8. A binary message carries the codec's bytes as is.
internal class MessageCodec<A : Any>(private val body: Body<A>) {
    val doc = body.docs.single()
    private val text = when (val schema = doc.schema) {
        is Schema.Described -> schema.format is StringFormat
        is Schema.Primitive -> schema.type == Schema.Type.String
        else -> false
    }

    init {
        require(doc.mediaTypes.size == 1) { "A WebSocket message has no Content-Type to select a codec." }
    }

    fun decode(message: WebSocketMessage): A {
        if (text != (message is WebSocketMessage.Text)) {
            val expected = if (text) "text" else "binary"
            throw Rejected([Problem(In.Body, "body", false, "expected a $expected WebSocket message")])
        }
        val bytes = when (message) {
            is WebSocketMessage.Text -> message.text.encodeToByteString()
            is WebSocketMessage.Binary -> message.bytes
        }
        doc.limit?.let { if (bytes.size > it) throw Rejected([tooLarge(it)]) }
        return body.read(Incoming(emptyMap(), QueryParameters.Builder().build(), Headers.Empty, Content.Bytes(bytes)))
    }

    fun encode(value: A): WebSocketMessage {
        val bytes = (body.written(value).body as Content.Bytes).bytes
        return if (text) WebSocketMessage.Text(bytes.decodeToString()) else WebSocketMessage.Binary(bytes)
    }
}

/** [incoming] and [outgoing] are always from the server's perspective. */
sealed class WebSocketOperation<I, R : Any, S : Any> protected constructor(
    val handshake: Operation,
    receive: Body<R>,
    send: Body<S>,
) : Operation by handshake {
    internal val reader = MessageCodec(receive)
    internal val writer = MessageCodec(send)
    val incoming: Doc get() = reader.doc
    val outgoing: Doc get() = writer.doc

    internal fun route(raw: Route): Route = Route(this, raw.connect, raw.handle)

    internal abstract suspend fun <A> open(http: HttpClient, input: I, maxMessageBytes: Int, block: suspend WebSocket.() -> A): A

    /** The client writes what the server reads and reads what the server writes. */
    suspend fun <A> client(
        http: HttpClient,
        input: I,
        maxMessageBytes: Int = 65536,
        block: suspend TypedWebSocket<S, R>.() -> A,
    ): A = open(http, input, maxMessageBytes) { TypedWebSocket(this, writer, reader).block() }
}

suspend fun <R : Any, S : Any, A> WebSocketOperation<Unit, R, S>.client(
    http: HttpClient,
    maxMessageBytes: Int = 65536,
    block: suspend TypedWebSocket<S, R>.() -> A,
): A = client(http, Unit, maxMessageBytes, block)

/** Declare the codecs once, in server order. Text and string formats use text messages, other bodies use binary. */
fun <I, E, R : Any, S : Any> WebSocketEndpoint<I, E>.messages(receive: Body<R>, send: Body<S>) =
    TypedWebSocketEndpoint(this, receive, send)

fun <C, I, E, R : Any, S : Any> SecuredWebSocketEndpoint<C, I, E>.messages(receive: Body<R>, send: Body<S>) =
    SecuredTypedWebSocketEndpoint(this, receive, send)

class TypedWebSocketEndpoint<I, E, R : Any, S : Any> internal constructor(
    private val socket: WebSocketEndpoint<I, E>,
    private val receive: Body<R>,
    private val send: Body<S>,
) : WebSocketOperation<I, R, S>(socket.get, receive, send) {
    fun <C> secured(security: Security<C, Security.Kind>) = socket.secured(security).messages(receive, send)

    fun <C> secured(security: Security<C, Security.Scoped>, scope: String, vararg scopes: String) =
        socket.secured(security, scope, *scopes).messages(receive, send)

    fun documented(
        summary: String? = documentation.summary,
        description: String? = documentation.description,
        tags: List<String> = documentation.tags,
        id: String? = documentation.id,
        deprecated: Boolean = documentation.deprecated,
    ) = WebSocketEndpoint(socket.get.documented(summary, description, tags, id, deprecated)).messages(receive, send)

    fun server(
        trusted: Set<Origin> = [],
        maxMessageBytes: Int = 65536,
        handle: suspend TypedWebSocket<R, S>.(I) -> Unit,
    ): Route = route(socket.server(trusted, maxMessageBytes) { input -> TypedWebSocket(this, reader, writer).handle(input) })

    internal override suspend fun <A> open(http: HttpClient, input: I, maxMessageBytes: Int, block: suspend WebSocket.() -> A) =
        socket.client(http, input, maxMessageBytes, block)
}

class SecuredTypedWebSocketEndpoint<C, I, E, R : Any, S : Any> internal constructor(
    private val socket: SecuredWebSocketEndpoint<C, I, E>,
    private val receive: Body<R>,
    private val send: Body<S>,
) : WebSocketOperation<I, R, S>(socket.get, receive, send) {
    fun documented(
        summary: String? = documentation.summary,
        description: String? = documentation.description,
        tags: List<String> = documentation.tags,
        id: String? = documentation.id,
        deprecated: Boolean = documentation.deprecated,
    ) = SecuredWebSocketEndpoint(socket.get.documented(summary, description, tags, id, deprecated)).messages(receive, send)

    fun <P> server(
        authentication: Authentication<C, P, E>,
        trusted: Set<Origin> = [],
        maxMessageBytes: Int = 65536,
        handle: suspend TypedWebSocket<R, S>.(P, I) -> Unit,
    ): Route = route(socket.server(authentication, trusted, maxMessageBytes) { principal, input ->
        TypedWebSocket(this, reader, writer).handle(principal, input)
    })

    internal override suspend fun <A> open(http: HttpClient, input: I, maxMessageBytes: Int, block: suspend WebSocket.() -> A) =
        socket.client(http, input, maxMessageBytes, block)
}

@JvmName("serverOfSecuredTypedSocketOfUnit")
fun <C, P, E, R : Any, S : Any> SecuredTypedWebSocketEndpoint<C, Unit, E, R, S>.server(
    authentication: Authentication<C, P, E>,
    trusted: Set<Origin> = [],
    maxMessageBytes: Int = 65536,
    handle: suspend TypedWebSocket<R, S>.(P) -> Unit,
): Route = server(authentication, trusted, maxMessageBytes) { principal, _ -> handle(principal) }
