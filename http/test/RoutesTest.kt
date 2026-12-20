package http

import http.Method.GET
import http.Method.HEAD
import http.Method.POST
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
    fun `routes of one shape answer in the order they were given`() = runTest {
        // `/users/{name}` and `/users/{id}` differ only in the type of a capture: neither is more specific.
        assertEquals("byName", routes(byName, byId).answer(GET, "users", "7"))
        assertEquals("byId", routes(byId, byName).answer(GET, "users", "7"))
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
        assertEquals("404", routes(byId).answer(GET, "users", "ada"))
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
        // 405 with `Allow` is planned. Today a path with routes for other methods is a 404.
        assertEquals("404", server.answer(POST, "users", "7"))
        // A GET does not answer a HEAD.
        assertEquals("404", server.answer(HEAD, "users", "7"))
        assertEquals("404", server.answer(Method("get"), "users", "7"))
        assertEquals("posted", routes(byId, named("posted", POST, "users" / Path.int("id"))).answer(POST, "users", "7"))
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
        assertEquals("file", server.answer(GET, "files", ""))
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
