package http

import arrow.core.raise.Raise
import kotlin.jvm.JvmName

/** A typed path shared by the client and both server handshakes (RFC 6455, 4 and RFC 8441, 5). */
class WebSocketEndpoint<I, E> internal constructor(internal val get: Endpoint<I, E, Response>) {
    fun <C> secured(security: Security<C, Security.Kind>): SecuredWebSocketEndpoint<C, I, E> =
        SecuredWebSocketEndpoint(get.secured(security))

    fun <C> secured(security: Security<C, Security.Scoped>, scope: String, vararg scopes: String): SecuredWebSocketEndpoint<C, I, E> =
        SecuredWebSocketEndpoint(get.secured(security, scope, *scopes))
}

/** The server checks the credential before opening the session. [E] describes a refusal by authentication. */
class SecuredWebSocketEndpoint<C, I, E> internal constructor(internal val get: Secured<C, I, E, Response>)

fun WebSocketEndpoint(path: String): WebSocketEndpoint<Unit, Status.Unauthorized> = WebSocketEndpoint(path, case(Status.Unauthorized))

fun <I> WebSocketEndpoint(path: Captures<*, I>): WebSocketEndpoint<I, Status.Unauthorized> = WebSocketEndpoint(path, case(Status.Unauthorized))

fun <E> WebSocketEndpoint(path: String, errors: Output<E>): WebSocketEndpoint<Unit, E> =
    WebSocketEndpoint(Endpoint(Method.GET, path, Upgrade, errors))

fun <I, E> WebSocketEndpoint(path: Captures<*, I>, errors: Output<E>): WebSocketEndpoint<I, E> =
    WebSocketEndpoint(Endpoint(Method.GET, path, Upgrade, errors))

// The engine writes the successful handshake and owns the upgraded connection.
private object Upgrade : Output<Response>() {
    override val cases: List<CaseDoc> = [CaseDoc(Status.SwitchingProtocols, [])]
    override fun select(value: Response): Case<Response> = error("The engine writes the WebSocket handshake.")
    override fun encode(value: Response, accept: List<String>): Response = value
    override fun decoder(status: Status): (suspend (Response) -> Response)? = null
}

private fun Route.andConnect(other: Route): Route = Route(operation, other, handle)

fun <I, E> WebSocketEndpoint<I, E>.server(
    trusted: Set<Origin> = [],
    maxMessageBytes: Int = 65536,
    handle: suspend context(Raise<SocketEnd>) WebSocketSession.(I) -> Unit,
): Route {
    fun route(endpoint: Endpoint<I, E, Response>) = endpoint.server { input ->
        webSocket(trusted, maxMessageBytes) { handle(input) }
    }
    return route(get).andConnect(route(get.connect()))
}

fun <C, P, I, E> SecuredWebSocketEndpoint<C, I, E>.server(
    authentication: Authentication<C, P, E>,
    trusted: Set<Origin> = [],
    maxMessageBytes: Int = 65536,
    handle: suspend context(Raise<SocketEnd>) WebSocketSession.(P, I) -> Unit,
): Route {
    fun route(endpoint: Secured<C, I, E, Response>) = endpoint.server(authentication) { principal, input ->
        webSocket(trusted, maxMessageBytes) { handle(principal, input) }
    }
    return route(get).andConnect(route(Secured(get.security, get.scopes, get.endpoint.connect(), get.stepUp)))
}

@JvmName("serverOfSecuredSocketOfUnit")
fun <C, P, E> SecuredWebSocketEndpoint<C, Unit, E>.server(
    authentication: Authentication<C, P, E>,
    trusted: Set<Origin> = [],
    maxMessageBytes: Int = 65536,
    handle: suspend context(Raise<SocketEnd>) WebSocketSession.(P) -> Unit,
): Route = server(authentication, trusted, maxMessageBytes) { principal, _ -> handle(principal) }

suspend fun <I, E, A> WebSocketEndpoint<I, E>.client(
    http: HttpClient,
    input: I,
    maxMessageBytes: Int = 65536,
    block: suspend context(Raise<SocketEnd>) WebSocketSession.() -> A,
): SocketResult<A> = http.webSocket(get.encode(input), maxMessageBytes, block)

suspend fun <E, A> WebSocketEndpoint<Unit, E>.client(
    http: HttpClient,
    maxMessageBytes: Int = 65536,
    block: suspend context(Raise<SocketEnd>) WebSocketSession.() -> A,
): SocketResult<A> = client(http, Unit, maxMessageBytes, block)

/** Send one credential to the client's configured origin. No HTTP retry or response middleware runs a socket block. */
suspend fun <C, I, E, A> SecuredWebSocketEndpoint<C, I, E>.client(
    http: HttpClient,
    input: I,
    maxMessageBytes: Int = 65536,
    block: suspend context(Raise<SocketEnd>) WebSocketSession.() -> A,
): SocketResult<A> {
    val credential = get.security.handshake(http)()
    // RFC 9449, 7.1–2. An unbound token is only acceptable if the API also takes bearer tokens.
    val scheme = get.security.scheme
    check(scheme !is DPoP || scheme.orBearer || credential.proof != null) { "This WebSocket needs a DPoP proof" }
    // The engine sees the target before it asks for headers. Keep proof-bound credentials out of that URL.
    check(credential.proof == null || get.security.docs.none { it.location == In.Query }) {
        "A WebSocket proof needs a credential carried in headers"
    }
    return http.webSocket(get.encode(input, credential.value), maxMessageBytes, credential.proof, block)
}

suspend fun <C, E, A> SecuredWebSocketEndpoint<C, Unit, E>.client(
    http: HttpClient,
    maxMessageBytes: Int = 65536,
    block: suspend context(Raise<SocketEnd>) WebSocketSession.() -> A,
): SocketResult<A> = client(http, Unit, maxMessageBytes, block)
