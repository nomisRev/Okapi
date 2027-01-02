package http

// Middleware: what is done around a handler, for every request, by someone who is not the handler.
// It has four places, and they differ in who has to know that it is there:
//
// 1. Nobody but the wire: a [Middleware] around a handler. It is the same value around a server, around a client and in a test:
//    `routes(…).with(logged)`, `client.with(retried(2))`.
// 2. The operation, and not its values: a middleware around a route, which is told the operation of that route: [around].
//    A metric is counted for `GET /users/{id}`, and not for `/users/7`.
// 3. The handler needs a value from it: that is a function around the handler, and not a middleware.
//    The value is a parameter or a context of the handler, so a handler that needs it is not a route without it:
//    `get.server(transactional { id -> … })`. Nothing of this file is needed for it.
// 4. The client has to know: then it is in the endpoint, where the client and the documentation read it.
//    A middleware that answers by itself answers with a case that the API declares: [response].

/**
 * Around a handler, on the wire: it gets the handler that comes after it, and it is the handler that comes before.
 * `{ next -> { request -> next(request).also { log(request, it) } } }`.
 *
 * It sees messages, and no endpoint: a request for `/users/7` and not for `GET /users/{id}`, a body as bytes and not as a value.
 * So it can do what is true of any message: log it, time it, compress it, send it again, add a header, answer in place of the handler.
 * A value for the handler does not come from here: see the third place above.
 *
 * A middleware that gets a response and does not hand it on, as a retry does, has nothing to close.
 * Around a server such a response is a value that nobody reads. Around an [HttpClient] its stream is a connection,
 * and the client lets go of it when the call ends. To give the connection back sooner, [discard] the body.
 */
typealias Middleware = (HttpHandler) -> HttpHandler

/**
 * This handler inside [middleware]. The first one is the outermost: it sees a request first, and its response last.
 * `routes(…).with(logged, compressed)` logs what was sent before it was compressed.
 */
fun HttpHandler.with(vararg middleware: Middleware): HttpHandler = middleware.foldRight(this) { outer, inner -> outer(inner) }

internal fun Operation.answers(request: Request): Boolean = request.method == method && path.matches(request.path)

/**
 * This route inside the middleware that [middleware] makes for its operation: `get.server { … }.around { operation -> counted(operation) }`.
 *
 * [middleware] is called once, when the route is made, and not for every request. What it is told is the operation as it was declared:
 * the method, the path with its captures as names, the security and the scopes of a [Secured] one, the part of a [Given] one,
 * and what [Operation.describe] says.
 *
 * The middleware sees only the requests of this route. A request that no route answers is seen by none of them:
 * what is true of every request is a [Middleware] around [routes].
 *
 * To know that the request is this route's, its path is matched before the middleware runs, and again by the route. So a typed
 * capture, such as `Path.uuid("id")`, is parsed twice in a route inside a middleware, and once in any other.
 */
fun Route.around(middleware: (Operation) -> Middleware): Route {
    // The route is asked only for a request that it answers, so it has an answer. See
    // https://github.com/nomisRev/Okapi/issues/15 and benchmarks/routing/README.md for the cost of matching twice.
    val route: HttpHandler = { request -> handle(request) ?: Response(Status.NotFound) }
    // Both WebSocket handshakes expose the HTTP operation, including its security and scopes.
    val wrapped = middleware((operation as? WebSocketOperation<*, *, *>)?.handshake ?: operation)(route)
    return Route(operation, connect?.around(middleware)) { request -> if (operation.answers(request)) wrapped(request) else null }
}

/** Each of these routes inside the middleware that [middleware] makes for its operation. */
fun Iterable<Route>.around(middleware: (Operation) -> Middleware): List<Route> = map { it.around(middleware) }

/**
 * The response that carries [value], as the handler of an endpoint with this output answers it:
 * `apiError.response(TooManyRequests(retryAfter = 30), accept = request.accept)`.
 *
 * It is for a middleware that answers by itself. Its answer is then a case that the API declares, so a typed client reads it
 * as the error that it is, and not as an [UnexpectedStatus]. The status, the headers and the body are those of the case of [value].
 *
 * [accept] is what the caller said that it reads, and it matters only for a body that can be in more than one format:
 * such a body is written in the format that is asked for, and without [accept] in the first one.
 */
fun <O> Output<O>.response(value: O, accept: List<String> = []): Response = encode(value, accept)

/** What a request says that it reads: the values of its `Accept` headers. */
val Request.accept: List<String> get() = headers.all("Accept")
