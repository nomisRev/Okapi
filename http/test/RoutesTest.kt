package http

import http.Method.DELETE
import http.Method.GET
import http.Method.HEAD
import http.Method.POST
import http.Method.PUT
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** How `routes(…)` picks the route of a request. Each test pins one rule; the router may change, and these may not. */
class RoutesTest {
    private fun named(name: String, method: Method, path: String): Route = Endpoint(method, path, ok(text())).server { name }

    private fun <A> named(name: String, method: Method, path: Captures<*, A>): Route = Endpoint(method, path, ok(text())).server { name }

    /** Which route answered, or the status when none did. */
    private suspend fun HttpHandler.answer(method: Method, vararg path: String): String {
        val response = this(Request(method, path.toList()))
        return if (response.status == Status.Ok) response.body.toString() else "${response.status.code}"
    }

    private val me = named("me", GET, "users/me")
    private val byName = named("byName", GET, "users" / Path.string("name"))
    private val byId = named("byId", GET, "users" / Path.int("id"))

    @Test
    fun `a word answers before a capture whatever the order of the routes`() = runTest {
        // As OpenAPI says: a path without a template is matched before one with a template.
        assertEquals("me", routes(me, byName).answer(GET, "users", "me"))
        assertEquals("me", routes(byName, me).answer(GET, "users", "me"))
        // At the first segment where they differ: `/a/{y}` and `/{x}/b` both match `/a/b`, and `a` is a word in the first.
        val captureFirst = named("captureFirst", GET, Path.string("x") / "b")
        val wordFirst = named("wordFirst", GET, "a" / Path.string("y"))
        assertEquals("wordFirst", routes(captureFirst, wordFirst).answer(GET, "a", "b"))
        assertEquals("wordFirst", routes(wordFirst, captureFirst).answer(GET, "a", "b"))
    }

    @Test
    fun `a capture of a type answers before a plain string whatever the order of the routes`() = runTest {
        // A plain string takes every segment: given first, it would leave `byId` nothing to answer.
        assertEquals("byId", routes(byName, byId).answer(GET, "users", "7"))
        assertEquals("byId", routes(byId, byName).answer(GET, "users", "7"))
        assertEquals("byName", routes(byName, byId).answer(GET, "users", "ada"))
        // From the left, the first segment where one is a plain string decides: `/{a: Int}/{b}` before `/{a}/{b: Int}`.
        val intFirst = named("intFirst", GET, "pairs" / Path.int("a") / Path.string("b"))
        val intLast = named("intLast", GET, "pairs" / Path.string("a") / Path.int("b"))
        assertEquals("intFirst", routes(intLast, intFirst).answer(GET, "pairs", "1", "2"))
        assertEquals("intLast", routes(intLast, intFirst).answer(GET, "pairs", "x", "2"))
    }

    @Test
    fun `validation preserves string precedence and numeric overlap`() = runTest {
        val name = named("name", GET, "users" / Path.string("name").length(1, 8).pattern("[a-z0-9]"))
        val id = named("id", GET, "users" / Path.int("id").min(1).max(10))
        for (server in listOf(routes(name, id), routes(id, name))) {
            assertEquals("id", server.answer(GET, "users", "7"))
            assertEquals("name", server.answer(GET, "users", "11"))
            assertEquals("404", server.answer(GET, "users", "ABCDEFGHI"))
        }
        val number = named("number", GET, "users" / Path.long("number"))
        assertFailsWith<IllegalStateException> { routes(id, number) }
        assertFailsWith<IllegalStateException> { routes(number, id) }
        val code = Path.int("code").min(1).transform(Int::toString, String::toInt).length(1)
        assertFailsWith<IllegalStateException> { routes(named("code", GET, "users" / code), number) }
    }

    @Test
    fun `captures of two types that take the same segment are refused`() {
        val byNumber = named("byNumber", GET, "users" / Path.long("number"))
        val error = assertFailsWith<IllegalStateException> { routes(byId, byNumber) }
        assertEquals(
            "GET /users/{id} and GET /users/{number} can answer the same request, and neither is more specific: " +
                "a segment can be both an integer, {id}, and a long, {number}.",
            error.message,
        )
        // A capture that is not a plain string at a later segment does not order them: both take `/users/7/7`.
        assertFailsWith<IllegalStateException> {
            routes(named("a", GET, "users" / Path.int("id") / Path.int("x")), named("b", GET, "users" / Path.long("n") / Path.int("y")))
        }
        // A later segment that only one of two types takes keeps them apart: `/users/7/true` and `/users/7/7`.
        routes(named("a", GET, "users" / Path.int("id") / Path.boolean("x")), named("b", GET, "users" / Path.long("n") / Path.int("y")))
    }

    @Test
    fun `captures of types that take no segment in common answer in the order given`() = runTest {
        val byUuid = named("byUuid", GET, "users" / Path.uuid("uuid"))
        val server = routes(byUuid, byId)
        assertEquals("byId", server.answer(GET, "users", "7"))
        assertEquals("byUuid", server.answer(GET, "users", "123e4567-e89b-12d3-a456-426614174000"))
        // Of a scalar of your own nothing is known: it is tried in the order given.
        val even = Scalar("even", { it.toInt().also { n -> require(n % 2 == 0) } }, { it.toString() })
        val byEven = named("byEven", GET, "users" / Path("even", even))
        assertEquals("byEven", routes(byEven, byId).answer(GET, "users", "8"))
        assertEquals("byId", routes(byEven, byId).answer(GET, "users", "7"))
        assertEquals("byId", routes(byId, byEven).answer(GET, "users", "8"))
    }

    @Test
    fun `a word whose later capture does not parse passes the request to a capture`() = runTest {
        val mine = named("mine", GET, "users/me" / Path.int("n"))
        val pair = named("pair", GET, "users" / Path.string("name") / Path.string("x"))
        val server = routes(pair, mine)
        assertEquals("mine", server.answer(GET, "users", "me", "7"))
        assertEquals("pair", server.answer(GET, "users", "me", "seven"))
    }

    @Test
    fun `a capture that does not parse is another path`() = runTest {
        val server = routes(byId, byName)
        assertEquals("byId", server.answer(GET, "users", "7"))
        assertEquals("byName", server.answer(GET, "users", "ada"))
        // Not a 400: the type of a capture is part of the address, so `/users/ada` is a path that this server does not have.
        assertEquals("404", routes(byId).answer(GET, "users", "ada"))
    }

    @Test
    fun `a transform that refuses a segment passes it on and one that reads it as null keeps it`() = runTest {
        val positive = named("positive", GET, "users" / Path.int("id").transform({ require(it > 0); it }, { it }))
        val server = routes(positive, byName)
        assertEquals("positive", server.answer(GET, "users", "7"))
        assertEquals("byName", server.answer(GET, "users", "-7"))
        val none = Path.string("tag").transform({ it.takeIf { tag -> tag != "none" } }, { it ?: "none" })
        assertEquals("tagged", routes(named("tagged", GET, "tags" / none)).answer(GET, "tags", "none"))
    }

    @Test
    fun `a capture is parsed once when its route matches`() = runTest {
        var parsed = 0
        val counted = Path.int("id").transform({ parsed++; it }, { it })
        val server = routes(Endpoint(GET, "users" / counted, ok(text())).server { "user $it" })
        assertEquals("user 7", server.answer(GET, "users", "7"))
        assertEquals(1, parsed)
    }

    @Test
    fun `a route that matches answers even when it cannot read the request`() = runTest {
        // The path is matched, so the request is for this route: a query that is missing is a 400, and the next route is not asked.
        val paged = Endpoint(GET, "users" / Path.int("id"), ok(text())) { id -> Parts.Pair(id, Query.int("page")) }.server { "paged" }
        val server = routes(paged, byName)
        assertEquals("400", server.answer(GET, "users", "7"))
        assertEquals("byName", server.answer(GET, "users", "ada"))
    }

    @Test
    fun `the method is matched exactly`() = runTest {
        val server = routes(byId)
        // A path with routes for other methods is a 405, and a method in lower case is another method.
        assertEquals("405", server.answer(POST, "users", "7"))
        assertEquals("405", server.answer(Method("get"), "users", "7"))
        assertEquals("posted", routes(byId, named("posted", POST, "users" / Path.int("id"))).answer(POST, "users", "7"))
    }

    @Test
    fun `a HEAD is answered by the route of a GET`() = runTest {
        // RFC 9110, 9.1: every server answers HEAD where it answers GET. The engine sends no body (docs/engines.md, B5).
        val server = routes(byId)
        val get = server(Request(GET, ["users", "7"]))
        val head = server(Request(HEAD, ["users", "7"]))
        assertEquals(get.status, head.status)
        assertEquals(get.headers, head.headers)
        assertEquals("byId", server.answer(HEAD, "users", "7"))
        // A capture that does not parse is another path for a HEAD too.
        assertEquals("404", server.answer(HEAD, "users", "ada"))
    }

    @Test
    fun `a route of HEAD answers before the route of a GET`() = runTest {
        val server = routes(byId, named("head", HEAD, "users" / Path.int("id")))
        assertEquals("head", server.answer(HEAD, "users", "7"))
        assertEquals("byId", server.answer(GET, "users", "7"))
    }

    @Test
    fun `a path with routes for other methods is answered with 405 and the methods it has`() = runTest {
        val deleted = named("deleted", DELETE, "users" / Path.int("id"))
        val created = named("created", POST, "users")
        val server = routes(created, byId, deleted)
        val response = server(Request(PUT, ["users", "7"]))
        assertEquals(Status.MethodNotAllowed, response.status)
        // In the order of the first route of each method, and `HEAD` after `GET`, which answers it. `POST` has no route for this path.
        assertEquals(listOf("GET, HEAD, DELETE"), response.headers.all("Allow"))
        // Each path has its own methods.
        assertEquals(listOf("POST"), server(Request(PUT, ["users"])).headers.all("Allow"))
    }

    @Test
    fun `a path that no route has is answered with 404 and no Allow`() = runTest {
        val server = routes(byId, named("deleted", DELETE, "users" / Path.int("id")))
        // A capture that does not parse is another path: no method has `/users/ada`.
        val response = server(Request(PUT, ["users", "ada"]))
        assertEquals(Status.NotFound, response.status)
        assertEquals(emptyList(), response.headers.all("Allow"))
        assertEquals("404", server.answer(PUT, "posts", "7"))
    }

    @Test
    fun `every segment is matched and none is skipped`() = runTest {
        val server = routes(byId, me)
        assertEquals("404", server.answer(GET, "users", "7", ""))
        assertEquals("404", server.answer(GET, "users", "", "7"))
        assertEquals("404", server.answer(GET, "", "users", "7"))
        assertEquals("404", server.answer(GET, "users"))
        assertEquals("404", server.answer(GET, "users", "7", "posts"))
        assertEquals("404", server.answer(GET, "Users", "7"))
        assertEquals("404", server.answer(GET, "users", "Me"))
    }

    @Test
    fun `a capture takes the segment as the engine decoded it`() = runTest {
        // An escaped `/` stays in its segment (see `requestOrNull`): the capture gets it, and the path keeps its length.
        val server = routes(named("file", GET, "files" / Path.string("name")), byName)
        assertEquals("file", server.answer(GET, "files", "a/b"))
        // An empty segment is no capture: `/files/` is not the file "".
        assertEquals("404", server.answer(GET, "files", ""))
        assertEquals("byName", server.answer(GET, "users", "ada lovelace"))
    }

    @Test
    fun `the root is the path with no segments`() = runTest {
        val root = named("root", GET, "")
        val server = routes(root, byName)
        assertEquals("root", server.answer(GET))
        // `[""]` is `[]`: both are the target `/`. A trailing slash elsewhere is a segment of its own.
        assertEquals("root", server.answer(GET, ""))
    }

    @Test
    fun `a path under a prefix is matched as the whole path`() = runTest {
        val server = routes(named("v1", GET, "api/v1" / ("users" / Path.int("id"))), byId)
        assertEquals("v1", server.answer(GET, "api", "v1", "users", "7"))
        assertEquals("byId", server.answer(GET, "users", "7"))
        assertEquals("404", server.answer(GET, "api", "users", "7"))
    }

    @Test
    fun `two routes for the same requests are refused when they are made`() {
        val other = named("other", GET, "users" / Path.int("number"))
        val error = assertFailsWith<IllegalStateException> { routes(byId, other) }
        assertEquals("These routes answer the same requests: GET /users/{id} and GET /users/{number}.", error.message)
        // Another method, or a capture of another type, is another route.
        routes(byId, byName, named("post", POST, "users" / Path.int("id")))
    }

    @Test
    fun `a route outside a middleware is still found after a route inside one`() = runTest {
        var seen = 0
        val counted = byId.around { { next -> { request -> seen++; next(request) } } }
        val server = routes(counted, byName)
        assertEquals("byName", server.answer(GET, "users", "ada"))
        assertEquals("byId", server.answer(GET, "users", "7"))
        assertEquals(1, seen)
    }
}
