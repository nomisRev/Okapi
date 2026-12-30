package http

import arrow.core.raise.Raise
import kotlin.jvm.JvmName
import kotlinx.coroutines.flow.Flow
import kotlinx.io.bytestring.ByteString

// An endpoint is read in three ways: as a server, as a client, and as documentation (`describe`).
// The law that ties the first two: the client of the server of a function is that function.

/**
 * An endpoint, or a secured one, with its handler. [handle] answers `null` for a request of another method, or of a path of
 * another length or with other words where [operation]'s path has words: [Router] does not ask it about those.
 */
class Route internal constructor(
    val operation: Operation,
    internal val connect: Route? = null,
    internal val handle: suspend (Request) -> Response?,
)

/** Only a request that cannot be read is answered as malformed. A handler that fails is not. */
internal class Unreadable(val problems: List<Problem>) : Exception()

internal fun <A> Part<A, InRequest>.readOrRefuse(message: Incoming): A = try {
    read(message)
} catch (e: Rejected) {
    throw Unreadable(e.problems)
}

/**
 * How a server reads an input. A body that is read whole is read to its end first, and not past its limit:
 * a part reads a message that is here. A stream is handed over as it is.
 *
 * A body in a media type that the part refuses is not read: the part says 415 of the headers alone (RFC 9110, 15.5.16), and a client
 * does not have the server hold what it is going to refuse. A charset is left to the part, which can read more of them than it declares.
 */
internal fun <A> Part<A, InRequest>.receiver(): suspend (Incoming) -> A {
    val body = docs.firstOrNull { it.location == In.Body && !it.streamed }
    val limit = body?.readLimit(request = true)
    val mediaTypes = body?.mediaTypes.orEmpty().map { it.without("charset") }
    return { message ->
        val here = try {
            when {
                limit == null -> message
                message.body is Content.Stream && refused(message.headers, mediaTypes) -> message.with(Content.Bytes(ByteString()))
                else -> message.with(message.body.whole(limit))
            }
        } catch (e: TooLarge) {
            throw Unreadable([tooLarge(e.limit)])
        }
        readOrRefuse(here)
    }
}

private fun refused(headers: Headers, mediaTypes: List<MediaType>): Boolean {
    val text = headers[CONTENT_TYPE] ?: return false
    val said = MediaType.parseOrNull(text)
    return mediaTypes.isNotEmpty() && (said == null || mediaTypes.none { it.accepts(said) })
}

internal fun <E, O> Endpoint<*, E, O>.route(operation: Operation = this, handler: suspend Raise<E>.(Incoming) -> O): Route = Route(operation) { request ->
    match(request)?.let { message ->
        answer(request.accept) {
            val result = handler(message)
            // A successful handler may have ignored a constrained multipart body or caught a read failure.
            message.finishMultipart?.invoke()
            result
        }
    }
}

/** The response for what [block] gives or raises. A request that it could not read is answered as the errors say. */
internal inline fun <E, O> Endpoint<*, E, O>.answer(accept: List<String>, block: Raise<E>.() -> O): Response =
    answerResponse(accept, errors::malformedResponse) { encode(accept, block) }

/** A dispatch boundary owns malformed-input selection, independently of any result value type. */
internal inline fun answerResponse(
    accept: List<String>,
    malformed: (List<Problem>, List<String>) -> Response?,
    block: () -> Response,
): Response = try {
    block()
} catch (e: Unreadable) {
    malformed(e.problems, accept) ?: Response(
        e.problems.map { it.status }.distinct().singleOrNull() ?: Status.BadRequest,
        [CONTENT_TYPE to Utf8Text.text],
        Content(e.problems.joinToString("; ") { it.message }),
    )
}

internal fun responseRoute(
    operation: Operation,
    malformed: (List<Problem>, List<String>) -> Response?,
    handler: suspend (Incoming) -> Response,
): Route = Route(operation) { request ->
    operation.match(request)?.let { message ->
        answerResponse(request.accept, malformed) { handler(message) }
    }
}

/** The server: a function becomes a route. */
fun <I, E, O> Endpoint<I, E, O>.server(handler: suspend Raise<E>.(I) -> O): Route {
    val receive = input.receiver()
    return route { message -> handler(receive(message)) }
}

/**
 * The client: an HTTP client becomes the same function. The response is read whole before the function returns,
 * so the function is for a response that is read whole. A response that is a stream has a client that takes a block: see [Streaming].
 */
fun <I, E, O> Endpoint<I, E, O>.client(http: HttpClient): suspend Raise<E>.(I) -> O {
    requireWhole()
    return { input -> http.exchange(encode(input)) { decode(it) } }
}

/** An endpoint that cannot fail needs no `Raise`. */
@JvmName("clientOfTotal")
fun <I, O> Endpoint<I, Nothing, O>.client(http: HttpClient): suspend (I) -> O {
    requireWhole()
    return { input -> http.exchange(encode(input)) { output.decode(it) } }
}

/** An endpoint without an input takes no argument. */
@JvmName("clientOfUnit")
fun <E, O> Endpoint<Unit, E, O>.client(http: HttpClient): suspend Raise<E>.() -> O {
    requireWhole()
    return { http.exchange(encode(Unit)) { decode(it) } }
}

@JvmName("clientOfTotalUnit")
fun <O> Endpoint<Unit, Nothing, O>.client(http: HttpClient): suspend () -> O {
    requireWhole()
    return { http.exchange(encode(Unit)) { output.decode(it) } }
}

// A response that is a stream is read in a block, so its client is not a function of the input alone: it is a [Streaming].
// Which of the two an endpoint gets is said by its type. There is one of these for each of the four above,
// so that the compiler finds one that fits best.

@JvmName("clientOfStream")
fun <I, E, A> Endpoint<I, E, Flow<A>>.client(http: HttpClient): Streaming<I, E, Flow<A>> = streaming(http)

@JvmName("clientOfTotalStream")
fun <I, A> Endpoint<I, Nothing, Flow<A>>.client(http: HttpClient): Streaming<I, Nothing, Flow<A>> = streaming(http)

@JvmName("clientOfUnitStream")
fun <E, A> Endpoint<Unit, E, Flow<A>>.client(http: HttpClient): Streaming<Unit, E, Flow<A>> = streaming(http)

@JvmName("clientOfTotalUnitStream")
fun <A> Endpoint<Unit, Nothing, Flow<A>>.client(http: HttpClient): Streaming<Unit, Nothing, Flow<A>> = streaming(http)

/**
 * The client that takes a block, for any endpoint: the block gets the output, and a stream in it is read there.
 * It is what [client] is for a response that is a `Flow`. A response that has a stream inside a larger value, a download
 * with the name of its file in a header, is not a `Flow` by its type, and this is its client.
 */
fun <I, E, O> Endpoint<I, E, O>.streaming(http: HttpClient): Streaming<I, E, O> = Streaming(
  http,
  { input, handler -> handler(encode(input)) },
  { decode(it) }
)

/** A function returns after its response was read, so it cannot hand out a stream. Checked once, when the client is made. */
internal fun Endpoint<*, *, *>.requireWhole() {
    check(whole) {
        "$this: a part of its response is a stream, and a stream is read in a block. Its client is `streaming(http)`, and not `client(http)`."
    }
}

/** As [requireWhole], for a call without a block. A call has no moment before it, so this is checked for each one. */
internal fun Endpoint<*, *, *>.requireWholeCall() {
    check(whole) { "$this: a part of its response is a stream, and a stream is read in a block: `endpoint(input) { response -> … }`." }
}

// The call: with an `HttpClient` in the context, an endpoint is called as the function that it describes.
// `context(client) { UserApi.get(7) }`, and in a function of an application:
//
//     context(_: HttpClient, _: Raise<ApiError>)
//     suspend fun rename(id: Int, name: String): User = UserApi.rename(id to NewUser(name))
//
// It is what `client(http)` makes, without the step in between. An error of the endpoint is raised in the `Raise<E>` of the
// context, so `either { UserApi.get(7) }` finds the error type by itself, and a caller with errors of its own says what
// becomes of it: `withError({ it.toMine() }) { UserApi.get(7) }`.
//
// One client is in a context. A program that calls two APIs says which one it means around the calls, `context(github) { … }`,
// or makes its functions with `client(http)`.

/** The whole response of this endpoint to [input], from the client in the context. */
context(http: HttpClient, raise: Raise<E>)
suspend operator fun <I, E, O> Endpoint<I, E, O>.invoke(input: I): O {
    requireWholeCall()
    return http.exchange(encode(input)) { decode(it) }
}

/** An endpoint that cannot fail needs no `Raise`. */
@JvmName("callOfTotal")
context(http: HttpClient)
suspend operator fun <I, O> Endpoint<I, Nothing, O>.invoke(input: I): O {
    requireWholeCall()
    return http.exchange(encode(input)) { output.decode(it) }
}

/** An endpoint without an input takes no argument. */
@JvmName("callOfUnit")
context(http: HttpClient, raise: Raise<E>)
suspend operator fun <E, O> Endpoint<Unit, E, O>.invoke(): O {
    requireWholeCall()
    return http.exchange(encode(Unit)) { decode(it) }
}

@JvmName("callOfTotalUnit")
context(http: HttpClient)
suspend operator fun <O> Endpoint<Unit, Nothing, O>.invoke(): O {
    requireWholeCall()
    return http.exchange(encode(Unit)) { output.decode(it) }
}

/**
 * The response of this endpoint to [input] for as long as [block] runs, and what [block] made of it: the call for a response
 * that is a stream, `UserApi.export { users -> users.toList() }`, or that has one inside. The stream is read inside [block], and it is
 * over when [block] is: see [HttpClient.exchange]. An error of the endpoint is raised before [block] is called.
 */
@JvmName("callInBlock")
context(http: HttpClient, raise: Raise<E>)
suspend operator fun <I, E, O, R> Endpoint<I, E, O>.invoke(input: I, block: suspend (O) -> R): R =
    http.exchange(encode(input)) { block(decode(it)) }

@JvmName("callOfTotalInBlock")
context(http: HttpClient)
suspend operator fun <I, O, R> Endpoint<I, Nothing, O>.invoke(input: I, block: suspend (O) -> R): R =
    http.exchange(encode(input)) { block(output.decode(it)) }

@JvmName("callOfUnitInBlock")
context(http: HttpClient, raise: Raise<E>)
suspend operator fun <E, O, R> Endpoint<Unit, E, O>.invoke(block: suspend (O) -> R): R =
    http.exchange(encode(Unit)) { block(decode(it)) }

@JvmName("callOfTotalUnitInBlock")
context(http: HttpClient)
suspend operator fun <O, R> Endpoint<Unit, Nothing, O>.invoke(block: suspend (O) -> R): R =
    http.exchange(encode(Unit)) { block(output.decode(it)) }

// A client has `Raise<E>` as its receiver, like a handler, so `either { get(1) }` finds the error type by itself.
// The two below call it where `Raise<E>` is a context parameter: `context(_: Raise<ApiError>) suspend fun load(id: Int) = get(id)`.
// A function type with a context would serve both, but the compiler (2.5.0) does not find the error type of
// `either { val user = get(1); … }` from a call of such a value.

context(raise: Raise<E>)
suspend operator fun <I, E, O> (suspend Raise<E>.(I) -> O).invoke(input: I): O = this(raise, input)

@JvmName("invokeWithoutInput")
context(raise: Raise<E>)
suspend operator fun <E, O> (suspend Raise<E>.() -> O).invoke(): O = this(raise)

/** As [routes], for routes that are a list: `routes(api.around(::counted))`. */
fun routes(routes: List<Route>): HttpHandler = routes(*routes.toTypedArray())

/**
 * The most specific route whose path matches answers. Segment by segment from the left, a word wins over a capture,
 * `/users/me` over `/users/{name}`, and a capture of a type wins over a plain string, `/users/{id: Int}` over `/users/{name}`.
 * A capture that does not parse is another path. Refused when the routes are made: two routes for the same requests,
 * and two that can answer the same request with neither more specific, `/users/{id: Int}` and `/users/{n: Long}`.
 *
 * A `HEAD` that no route answers is answered by the route of `GET`, as RFC 9110, 9.1 requires of a server, and the
 * engine sends no body. A path that has routes, but none of the request's method, is answered with 405 and an `Allow`
 * that lists the methods it has. Any other request is answered with 404.
 */
fun routes(vararg routes: Route): HttpHandler {
    // RFC 8441, 5. Index both actual methods so CONNECT reaches authentication unchanged.
    val all = if (routes.none { it.connect != null }) routes else routes.flatMap { listOfNotNull(it, it.connect) }.toTypedArray()
    val twice = all.groupBy { it.operation.method to it.operation.path.shape() }.filterValues { it.size > 1 }.values
    check(twice.isEmpty()) { "These routes answer the same requests: " + twice.joinToString("; ") { same -> same.joinToString(" and ") { it.operation.toString() } } + "." }
    val router = Router(all)
    // The handlers are called here, and not in the router, so that a request allocates no continuation of its own for the search.
    return { request ->
        router.answer(request)
            ?: (if (request.method == Method.HEAD) router.answer(request.copy(method = Method.GET)) else null)
            ?: router.allowed(request.path).let { allowed ->
                if (allowed.isEmpty()) NOT_FOUND else Response(Status.MethodNotAllowed, ["Allow" to allowed.joinToString(", ") { it.name }])
            }
    }
}

/** The answer of the route of [request], or `null` when none has one. Inline, so that it is no continuation of its own. */
private suspend inline fun Router.answer(request: Request): Response? {
    val found = search(request)
    if (found >= 0) return this[found].handle(request)
    if (found == Router.SEVERAL) for (route in several(request)) route.handle(request)?.let { return it }
    return null
}

private val NOT_FOUND = Response(Status.NotFound)
