package http.engine

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.recover
import arrow.core.raise.either
import http.Authentication
import http.Content
import http.Endpoint
import http.GeneratedApi
import http.Header
import http.Headers
import http.HttpClient
import http.HttpHandler
import http.Method.DELETE
import http.Method.GET
import http.Method.HEAD
import http.Method.POST
import http.Method.PUT
import http.Method.QUERY
import http.Output
import http.Pair
import http.Parts
import http.Path
import http.Query
import http.Request
import http.Security
import http.Status
import http.toByteString
import http.Triple
import http.case
import http.client
import http.decodeToString
import http.default
import http.div
import http.invoke
import http.json
import http.lines
import http.ok
import http.oneOf
import http.only
import http.optional
import http.returns
import http.errors
import http.exchange
import http.routes
import http.secured
import http.server
import http.stream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.Serializable

/**
 * Endpoints over an engine: the client of the server of a function is that function, with an engine between them too.
 * In memory there is none, and the same tests run there: an engine adds nothing to what an endpoint means.
 */
abstract class EndpointsContract : HttpContract() {
    @OptIn(http.CustomStatusCode::class)
    private object CustomRefusal : Status(499)

    /** Serves [handler], and gives [block] a client for it. */
    abstract suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A

    @Serializable
    data class User(val id: Int, val name: String)

    @Serializable
    data class Missing(val id: Int)

    enum class Refusal { Unauthorized, Forbidden }

    private val rename = Endpoint(
        PUT, "users" / Path.int("id") / "name",
        case(Status.Ok, Parts.Pair(json<User>(), Header.string("ETag"))),
        case(Status.NotFound, json<Missing>()),
    ) { id ->
        Parts.Triple(id, Header.string("If-Match").optional(), json<String>())
    }

    private val search = Endpoint(GET, "users", ok(json<List<User>>())) {
        Parts.Triple(Query.string("name"), Query.int("page").default(1), Header.string("X-Tag").list())
    }

    /** `QUERY`: a request that only reads, and has a body. */
    private val find = Endpoint(QUERY, "users/search", ok(json<List<User>>())) { json<User>() }

    private val changes = Endpoint(GET, "users/changes", ok(json.lines<User>()))

    private val upload = Endpoint(PUT, "files" / Path.string("name"), ok(json<Long>())) { name -> Parts.Pair(name, stream()) }

    private val import = Endpoint(POST, "users/import", ok(json<Int>())) { json<List<User>>().limit(1024) }

    @OptIn(GeneratedApi::class)
    private val refusal: Output<Refusal> = oneOf([only(case(Status.Unauthorized), Refusal.Unauthorized), only(case(Status.Forbidden), Refusal.Forbidden)]) { it.ordinal }

    private val me = Endpoint(GET, "me", ok(json<String>()), refusal).secured(Security.bearer())

    @Test
    fun `exact success and custom error objects survive the wire`() = live {
        val endpoint = Endpoint(GET, "typed" / Path.int("id"), case(Status.NoContent), case(CustomRefusal))
        val server = routes(endpoint.server { id ->
            if (id == 0) raise(CustomRefusal)
            Status.NoContent
        })
        served(server) { http ->
            val call: suspend arrow.core.raise.Raise<CustomRefusal>.(Int) -> Status.NoContent = endpoint.client(http)
            assertEquals(Either.Right(Status.NoContent), either<CustomRefusal, Status.NoContent> { call(1) })
            kotlin.test.assertSame(CustomRefusal, either<CustomRefusal, Status.NoContent> { call(0) }.leftOrNull())
        }
    }

    @Test
    fun `independent errors retain their own codecs through an authenticated engine call`() = live {
        val bearer = Security.bearer()
        val endpoint = Endpoint.secured(bearer).errors(Status.Unauthorized)
            .get { "independent" / int("id") }
            .errors(Status.NotFound, case(Status.Conflict, json<Missing>()))
            .returns(Status.NoContent)
        val authentication = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { token: String ->
            if (token != "Ada") raise(Status.Unauthorized)
            token
        }
        val server = routes(endpoint.server(authentication) { principal, id ->
            assertEquals("Ada", principal)
            when (id) {
                0 -> raise(Status.NotFound)
                2 -> raise(Missing(id))
            }
            Status.NoContent
        })
        served(server) { http ->
            suspend fun result(token: String, id: Int): String {
                val call: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Missing>) (Int) -> Status.NoContent =
                    endpoint.client(http) { token }
                return recover({
                    recover({
                        recover({ call(id); "done" }) { error: Missing -> "missing ${error.id}" }
                    }) { _: Status.NotFound -> "not found" }
                }) { _: Status.Unauthorized -> "unauthorized" }
            }
            assertEquals("done", result("Ada", 1))
            assertEquals("not found", result("Ada", 0))
            assertEquals("missing 2", result("Ada", 2))
            assertEquals("unauthorized", result("wrong", 2))
        }
    }

    @Test
    fun `the client of the server of a function is that function`() = live {
        val server = routes(rename.server { [id, ifMatch, name] -> if (id == 7) User(id, name) to "after ${ifMatch ?: "nothing"}" else raise(Missing(id)) })
        served(server) { http ->
            val call = rename.client(http)
            suspend fun renamed(id: Int, ifMatch: String?, name: String): Either<Missing, Pair<User, String>> = either { call(Triple(id, ifMatch, name)) }
            assertEquals(Either.Right(User(7, "Ada Lovelace ✓") to "after v1"), renamed(7, "v1", "Ada Lovelace ✓"))
            assertEquals(Either.Right(User(7, "Ada") to "after nothing"), renamed(7, null, "Ada"))
            assertEquals(Either.Left(Missing(8)), renamed(8, null, "Ada"))
        }
    }

    @Test
    fun `a query and a header that is a list arrive as they were given`() = live {
        val server = routes(search.server { [name, page, tags] -> [User(page, name), User(tags.size, tags.joinToString("+"))] })
        served(server) { http ->
            val call = search.client(http)
            assertEquals([User(1, "ad a & b=c"), User(2, "x+y")], call(Triple("ad a & b=c", 1, ["x", "y"])))
            assertEquals([User(3, "é"), User(0, "")], call(Triple("é", 3, [])))
        }
    }

    @Test
    fun `a HEAD is answered by the route of a GET without a body and a DELETE by 405`() = live {
        val server = routes(search.server { [name, _, _] -> [User(1, name)] })
        served(server) { http ->
            val get = http(Request(GET, ["users"], ["name" to "ada"]))
            val head = http(Request(HEAD, ["users"], ["name" to "ada"]))
            assertEquals(Status.Ok, head.status)
            assertEquals(get.headers["Content-Type"], head.headers["Content-Type"])
            assertEquals(0, head.body.toByteString().size)
            val delete = http(Request(DELETE, ["users"]))
            assertEquals(Status.MethodNotAllowed, delete.status)
            assertEquals(["GET", "HEAD"], delete.headers.all("Allow").flatMap { it.split(",") }.map { it.trim() })
        }
    }

    @Test
    fun `a request of QUERY carries a body in both directions`() = live {
        val server = routes(find.server { example -> [example, User(example.id + 1, example.name.reversed())] })
        served(server) { http ->
            assertEquals([User(1, "Ada"), User(2, "adA")], find.client(http)(User(1, "Ada")))
        }
    }

    @Test
    fun `a stream of values arrives while it is produced`() = live {
        val read = progress()
        val server = routes(changes.server {
            flow {
                emit(User(1, "first"))
                // The second value is not made before the client has read the first one.
                read.await()
                emit(User(2, "second"))
            }
        })
        served(server) { http ->
            val call = changes.client(http)
            val seen = ArrayList<User>()
            call { users ->
                users.collect {
                    seen += it
                    read.advance()
                }
            }
            assertEquals([User(1, "first"), User(2, "second")], seen)
        }
    }

    @Test
    fun `a stream of bytes is an upload`() = live {
        val chunks = List(300) { bytes(1000, seed = it) }
        val server = routes(upload.server { [name, bytes] ->
            var size = name.length.toLong()
            bytes.collect { size += it.size }
            size
        })
        served(server) { http -> assertEquals(300_005L, upload.client(http)("a.bin" to chunks.asFlow())) }
    }

    @Test
    fun `a secured endpoint lets in who its authentication lets in`() = live {
        val letIn = Authentication(Security.bearer(), unauthenticated = { Refusal.Unauthorized }) { token -> if (token == "open-sesame") "ada" else raise(Refusal.Unauthorized) }
        served(routes(me.server(letIn) { who -> who })) { http ->
            suspend fun whoIs(token: String): Either<Refusal, String> {
                val call = me.client(http) { token }
                return either { call() }
            }
            assertEquals(Either.Right("ada"), whoIs("open-sesame"))
            assertEquals(Either.Left(Refusal.Unauthorized), whoIs("let-me-in"))
        }
    }

    @Test
    fun `a body over its limit is refused and the server goes on`() = live {
        served(routes(import.server { it.size })) { http ->
            val call = import.client(http)
            val large = "[" + (1..2000).joinToString(",") { """{"id":$it,"name":"user $it"}""" } + "]"
            val json: Headers = ["Content-Type" to "application/json"]
            // With its length said, the body is refused before a byte of it is read.
            assertEquals(Status.ContentTooLarge, http(Request(POST, ["users", "import"], headers = json, body = Content(large))).status)
            assertEquals(2, call([User(1, "a"), User(2, "b")]))
            // Without, it is read up to the limit.
            val pieces = large.chunked(1000).map { Content(it) }.asFlow()
            val streamed = Content(flow { pieces.collect { piece -> emit((piece as Content.Bytes).bytes) } })
            assertEquals(Status.ContentTooLarge, http(Request(POST, ["users", "import"], headers = json, body = streamed)).status)
            assertEquals(1, call([User(1, "a")]))
        }
    }

    @Test
    fun `a request that cannot be read is told why`() = live {
        served(routes(search.server { [] }, rename.server { raise(Missing(0)) })) { http ->
            val unreadable = http(Request(GET, ["users"], query = ["page" to "two"]))
            assertEquals(Status.BadRequest, unreadable.status)
            val why = unreadable.body.decodeToString()
            assertTrue("query 'name'" in why && "query 'page'" in why, why)
            assertEquals(Status.NotFound, http(Request(PUT, ["users", "seven", "name"])).status)
            assertEquals(Status.NotFound, http(Request(GET, ["nowhere"])).status)
        }
    }
    @Test
    fun `scoped recovery reads an authenticated error stream before its producer finishes`() = live {
        val bearer = Security.bearer()
        val endpoint = Endpoint.secured(bearer).errors(Status.Unauthorized)
            .get { "scoped" / int("id") }
            .errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<Int>()))
            .returns(Status.NoContent)
        val authentication = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { token: String ->
            if (token != "Ada") raise(Status.Unauthorized)
            token
        }
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        val server = routes(endpoint.server(authentication) { _, id ->
            if (id == 0) raise(Status.NotFound)
            if (id == 2) raise(flow { emit(10); kotlinx.coroutines.yield(); emit(20); finish.await(); emit(30) })
            Status.NoContent
        })
        served(server) { http ->
            suspend fun call(token: String, id: Int): List<Int> = endpoint.exchange(http.with(bearer) { token }, id) { response ->
                recover({ recover({ recover({ response.decode(); [204] }) { _: Status.NotFound -> [404] } }) {
                    _: Status.Unauthorized -> [401]
                } }) { problems: kotlinx.coroutines.flow.Flow<Int> ->
                    // This must complete while the producer is still waiting for EOF permission.
                    assertTrue(!finish.isCompleted)
                    val first = problems.take(2).toList()
                    assertTrue(!finish.isCompleted)
                    first
                }
            }
            try {
                assertEquals([204], call("Ada", 1))
                assertEquals([404], call("Ada", 0))
                assertEquals([401], call("wrong", 2))
                assertEquals([10, 20], call("Ada", 2))
            } finally { finish.complete(Unit) }
        }
    }

}
