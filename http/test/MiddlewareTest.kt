package http

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either
import http.Method.DELETE
import http.Method.GET
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.io.bytestring.ByteString
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor

// The four places of a middleware, each as a user writes it. `Middleware`, `with`, `around` and `response` are the library.
// The middlewares themselves are written here: the library ships only `cors` (CorsTest).

private fun logged(log: (String) -> Unit): Middleware = { next ->
    { request -> next(request).also { log("${request.method} /${request.path.joinToString("/")} ${it.status}") } }
}

// Three that only a client has a use for.

/** Every request is under a path: the `/v2` of an API. */
private fun under(vararg segments: String): Middleware = { next -> { request -> next(request.copy(path = segments.toList() + request.path)) } }

private fun header(name: String, value: String): Middleware = { next -> { request -> next(request.copy(headers = request.headers + (name to value))) } }

/**
 * A request is sent again when sending it twice is the same as sending it once, and when its body is still here:
 * after a network that failed, and after a server that said to come back.
 */
private fun retried(times: Int): Middleware = { next ->
    { request ->
        val again = request.method in setOf(Method.GET, Method.HEAD, Method.PUT, Method.DELETE) && request.body !is Content.Stream
        var left = if (again) times else 0
        var answer: Response? = null
        while (answer == null) {
            val response = try {
                next(request)
            } catch (e: ConnectionFailed) {
                if (left-- > 0) continue else throw e
            }
            if (response.status == Status.ServiceUnavailable && left-- > 0) {
                // The response is not handed on, so its body is let go of here.
                response.body.discard()
            } else {
                answer = response
            }
        }
        answer
    }
}

/** What a middleware on the wire knows that a handler may want. It is in the coroutine, so the handler asks for it and may get nothing. */
private class RequestId(val value: String) : AbstractCoroutineContextElement(RequestId) {
    companion object Key : CoroutineContext.Key<RequestId>
}

private fun requestIds(next: () -> String): Middleware = { handler ->
    { request ->
        val id = request.headers["X-Request-Id"] ?: next()
        val response = withContext(RequestId(id)) { handler(request) }
        response.copy(headers = response.headers + ("X-Request-Id" to id))
    }
}

private class Transaction(val log: MutableList<String>)

context(transaction: Transaction)
private fun insert(name: String) {
    transaction.log += "insert $name"
}

/**
 * The third place: around the function, and not on the wire. What it gives the handler is a context of the handler,
 * so a handler that needs a transaction is not a route without this.
 */
private fun <I, E, O> transactional(log: MutableList<String>, handler: suspend context(Transaction) Raise<E>.(I) -> O): suspend Raise<E>.(I) -> O = { input ->
    log += "begin"
    try {
        handler(Transaction(log), this, input).also { log += "commit" }
    } catch (e: Throwable) {
        log += "rollback"
        throw e
    }
}

class MiddlewareTest {
    @Serializable
    data class TooMany(val retryAfter: Int)

    private val tooMany = case(Status.TooManyRequests, json<TooMany>())

    private val greet = Endpoint(GET, "hello" / Path.string("name"), ok(json<String>()), tooMany) { name -> name }

    private val hello = greet.server { name -> if (name == "Nobody") raise(TooMany(1)) else "Hello, $name" }

    // 1. On the wire.

    @Test
    fun `a middleware on the wire is the same one around a server and around a client`() = runTest {
        val seen = ArrayList<String>()
        val server = routes(hello).with(logged { seen += "server: $it" })
        val call = greet.client(HttpClient(server).with(logged { seen += "client: $it" }))
        val answer: Either<TooMany, String> = either { call("Ada") }
        assertEquals(Either.Right("Hello, Ada"), answer)
        assertEquals(listOf("server: GET /hello/Ada 200", "client: GET /hello/Ada 200"), seen)
    }

    @Test
    fun `the first middleware sees a request first and its response last`() = runTest {
        val seen = ArrayList<String>()
        fun named(name: String): Middleware = { next -> { request -> seen += "$name: request"; next(request).also { seen += "$name: response" } } }
        val response = routes(hello).with(named("first"), named("second"))(Request(GET, listOf("hello", "Ada")))
        assertEquals(Status.Ok, response.status)
        assertEquals(listOf("first: request", "second: request", "second: response", "first: response"), seen)
    }

    @Test
    fun `a client takes the same middleware as a server`() = runTest {
        var failures = 2
        val seen = ArrayList<Request>()
        val network: HttpHandler = { request ->
            if (failures-- > 0) throw ConnectionFailed("The network is down", null)
            seen += request
            if (request.path.take(1) == listOf("v2")) routes(hello)(request.copy(path = request.path.drop(1))) else Response(Status.NotFound)
        }
        val call = greet.client(HttpClient(network).with(under("v2"), header("User-Agent", "test/1"), retried(2)))
        val answer: Either<TooMany, String> = either { call("Ada") }
        assertEquals(Either.Right("Hello, Ada"), answer)
        assertEquals(listOf("v2", "hello", "Ada"), seen.single().path)
        assertEquals(["test/1"], seen.single().headers.all("User-Agent"))
    }

    @Test
    fun `a middleware that does not hand a response on can let go of its body at once`() = runTest {
        var held = 0
        var calls = 0
        // The body of the 503 is a stream that never ends: a connection that somebody has to give back.
        val busy = Content(flow<ByteString> {
            held++
            try {
                awaitCancellation()
            } finally {
                held--
            }
        })
        val network: HttpHandler = { request -> if (calls++ == 0) Response(Status.ServiceUnavailable, body = busy) else routes(hello)(request) }
        val call = greet.client(HttpClient(network).with(retried(1)))
        val answer: Either<TooMany, String> = either { call("Ada") }
        assertEquals(Either.Right("Hello, Ada"), answer)
        assertEquals(2 to 0, calls to held)
    }

    // 2. Around a route.

    @Test
    fun `a middleware around a route is told which operation it is around`() = runTest {
        val counts = LinkedHashMap<String, Int>()
        fun counted(operation: Operation): Middleware = { next ->
            { request -> next(request).also { counts["$operation ${it.status}"] = (counts["$operation ${it.status}"] ?: 0) + 1 } }
        }
        val health = Endpoint(GET, "health", ok(json<String>()))
        val server = routes(listOf(hello, health.server { "up" }).around(::counted))
        val paths = listOf(listOf("hello", "Ada"), listOf("hello", "Grace"), listOf("hello", "Nobody"), listOf("health"), listOf("nowhere"))
        assertEquals(listOf(Status.Ok, Status.Ok, Status.TooManyRequests, Status.Ok, Status.NotFound), paths.map { server(Request(GET, it)).status })
        // One line for each operation and status, however many names there were. A request for no route is counted by no route.
        assertEquals(mapOf("GET /hello/{name} 200" to 2, "GET /hello/{name} 429" to 1, "GET /health 200" to 1), counts)
    }

    @Test
    fun `a middleware around a route does not see a request whose capture does not parse`() = runTest {
        val seen = ArrayList<String>()
        fun watched(operation: Operation): Middleware = { next -> { request -> seen += "$operation"; next(request) } }
        val byId = Endpoint(GET, "users" / Path.int("id"), ok(json<String>())).server { id -> "id $id" }
        val byName = Endpoint(GET, "users" / Path.string("name"), ok(json<String>())).server { name -> "name $name" }
        val server = routes(listOf(byId.around(::watched), byName))
        assertEquals(listOf(Status.Ok, Status.Ok), listOf("7", "ada").map { server(Request(GET, listOf("users", it))).status })
        // `ada` is not an Int: for the route of {id} it is another path, and its middleware never hears of it.
        assertEquals(listOf("GET /users/{id}"), seen)
    }

    private enum class Refusal { Unauthorized, Forbidden }

    @OptIn(GeneratedApi::class)
    private val refusal: Output<Refusal> = oneOf(listOf(only(case(Status.Unauthorized), Refusal.Unauthorized), only(case(Status.Forbidden), Refusal.Forbidden))) { it.ordinal }

    @Test
    fun `a middleware around a route reads what the operation declares`() = runTest {
        val oauth = Security.oauth2(clientCredentials("https://id.example.com/token"))
        val remove = Endpoint(DELETE, "users" / Path.int("id"), noContent(), refusal).secured(oauth, "users:write")
        val users = Authentication(oauth, granted = { setOf("users:write") }, unauthenticated = { Refusal.Unauthorized }) { token -> token }

        // Only what asks for scopes is audited, and the audit says which: the middleware is made for each operation, once.
        val audit = ArrayList<String>()
        fun audited(operation: Operation): Middleware =
            if (operation !is Secured<*, *, *, *> || operation.scopes.isEmpty()) { next -> next }
            else { next -> { request -> next(request).also { audit += "$operation ${operation.scopes} -> ${it.status}" } } }

        val server = routes(listOf(hello, remove.server(users) { _, _ -> }).around(::audited))
        val requests = listOf(Request(GET, listOf("hello", "Ada")), remove.encode(7, "token"), Request(DELETE, listOf("users", "7")))
        assertEquals(listOf(Status.Ok, Status.NoContent, Status.Unauthorized), requests.map { server(it).status })
        assertEquals(listOf("DELETE /users/{id} [users:write] -> 204", "DELETE /users/{id} [users:write] -> 401"), audit)
    }

    // 3. Around the function of a handler.

    @Test
    fun `what a middleware gives a handler is in the type of the handler`() = runTest {
        val log = ArrayList<String>()
        val call = greet.client(HttpClient(routes(greet.server(transactional(log) { name ->
            insert(name)
            if (name == "Nobody") raise(TooMany(1))
            "Hello, $name"
        }))))
        val answers: List<Either<TooMany, String>> = listOf(either { call("Ada") }, either { call("Nobody") })
        assertEquals(listOf(Either.Right("Hello, Ada"), Either.Left(TooMany(1))), answers)
        // An error that the handler raises is a rollback, like one that it throws.
        assertEquals(listOf("begin", "insert Ada", "commit", "begin", "insert Nobody", "rollback"), log)
    }

    @Test
    fun `what a middleware on the wire knows comes to a handler as a lookup that can miss`() = runTest {
        // This is why the third place is not the coroutine context: the handler compiles with the middleware and without it.
        val route = greet.server { name -> "Hello, $name, in ${currentCoroutineContext()[RequestId]?.value ?: "no request that I know of"}" }
        val with = greet.client(HttpClient(routes(route).with(requestIds { "r-1" })))
        val without = greet.client(HttpClient(routes(route)))
        val answers: List<Either<TooMany, String>> = listOf(either { with("Ada") }, either { without("Ada") })
        assertEquals(listOf(Either.Right("Hello, Ada, in r-1"), Either.Right("Hello, Ada, in no request that I know of")), answers)
        // And the id is on the response, which is what the wire is for.
        assertEquals("r-1", routes(route).with(requestIds { "r-1" })(Request(GET, listOf("hello", "Ada"))).headers["X-Request-Id"])
    }

    // 4. What the client has to know.

    @Test
    fun `a middleware that answers by itself answers with a case of the API`() = runTest {
        var permits = 1
        val limited: Middleware = { next -> { request -> if (permits-- > 0) next(request) else tooMany.response(TooMany(30), accept = request.accept) } }
        val call = greet.client(HttpClient(routes(hello).with(limited)))
        val answers: List<Either<TooMany, String>> = listOf(either { call("Ada") }, either { call("Ada") })
        // Not an unexpected status: the error of the endpoint, as a value.
        assertEquals(listOf(Either.Right("Hello, Ada"), Either.Left(TooMany(30))), answers)
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun `the answer of a middleware is written in the format that is accepted`() {
        val either = json or Format(MediaType.Application.Cbor, Cbor)
        val busy = case(Status.TooManyRequests, either<TooMany>())
        fun mediaType(vararg accept: String): String =
            busy.response(TooMany(30), accept = accept.toList()).headers.single()
        assertEquals(listOf("application/json", "application/cbor"), listOf(mediaType(), mediaType("application/cbor")))
        assertEquals(jsonResponse(Status.TooManyRequests, """{"retryAfter":30}"""), busy.response(TooMany(30)))
    }
}
