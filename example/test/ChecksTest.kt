package example

import http.*
import http.Method.GET
import http.Method.PUT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * What the compiler cannot see is checked when the value is created: an API object that is wrong fails
 * the first time it is touched, in every test and at start-up, and not on some request later.
 */
class ChecksTest {
    private fun refused(message: String, block: () -> Any?) =
        assertEquals(message, assertFailsWith<IllegalStateException> { block() }.message)

    // ───────────── a path and its block ─────────────

    // The checker reads a block that is written in the call, and these three would not compile there (see MisuseTest).
    // Here each block is a value, which the checker does not read, so it is the library that answers.

    private val leavesOut: (Part<Int, InRequest>) -> Part<NewUser, InRequest> = { json() }

    private val twice: (Part<Int, InRequest>) -> Part<Pair<Int, Int>, InRequest> = { id -> Parts.Pair(id, id) }

    private val crossed: (Part<String, InRequest>, Part<String, InRequest>) -> Part<Branches, InRequest> =
        { name, owner -> Parts.Branches(owner = owner, name = name, prefix = Query.string("prefix").default("")) }

    @Test
    fun `a block that leaves a capture out`() = refused(
        "PUT /users/{id}: the path has the capture 'id', but the input does not use it, so a client could not fill it in.",
    ) { Endpoint(PUT, "users" / Path.int("id"), ok(json<User>()), leavesOut) }

    @Test
    fun `a block that uses a capture twice`() = refused("A record reads the path 'id' twice.") {
        Endpoint(GET, "users" / Path.int("id"), ok(json<User>()), twice)
    }

    @Test
    fun `a block that crosses two captures`() = refused(
        "Branches.owner is filled from the capture 'name'. In a record, a capture has the name of its property.",
    ) { Endpoint(GET, "repos" / Path.string("owner") / Path.string("name") / "branches", ok(json<List<String>>()), crossed) }

    @Test
    fun `a capture twice in one path`() = refused(
        "The path /users/{id}/friends/{id} has the captures [id] more than once.",
    ) { "users" / Path.int("id") / "friends" / Path.int("id") }

    /** What only a mistake on purpose can do: a capture carried out of the block it was handed to. */
    private fun <A> stolen(capture: Capture<A>): Part<A, InRequest> {
        val out = ArrayList<Part<A, InRequest>>()
        val steal: (Part<A, InRequest>) -> Part<A, InRequest> = { part -> out += part; part }
        Endpoint(GET, "x" / capture, ok(json<String>()), steal)
        return out.single()
    }

    @Test
    fun `a capture carried to a path that does not have it`() = refused(
        "PUT /users: the input uses the capture 'id', but the path does not have it.",
    ) {
        val id = stolen(Path.int("id"))
        Endpoint(PUT, "users", ok(json<User>())) { Parts.SaveUser(id = id, ifMatch = Header.string("If-Match").optional(), user = json()) }
    }

    @Test
    fun `a capture carried to a path that has it with another type`() = refused(
        "GET /users/{id}: the capture 'id' is integer in the path and string in the input.",
    ) {
        val id = stolen(Path.string("id"))
        val other: (Part<Int, InRequest>) -> Part<Pair<String, Int>, InRequest> = { Parts.Pair(id, Query.int("depth")) }
        Endpoint(GET, "users" / Path.int("id"), ok(json<User>()), other)
    }

    // ───────────── statuses, messages, routes ─────────────

    @Test
    fun `a status twice in one sum`() = refused(
        "The statuses [404] are declared more than once, so a response with one of them cannot be told apart.",
    ) { Cases.ApiError(notFound = case(Status.NotFound, json()), invalid = case(Status.NotFound, json()), unauthorized = case(Status.Unauthorized), forbidden = case(Status.Forbidden)) }

    @Test
    fun `a status that is a success and an error`() = refused(
        "GET /users/{id}: the statuses [200] are both a success and an error.",
    ) { Endpoint(GET, "users" / Path.int("id"), ok(json<User>()), Cases.ApiError(notFound = case(Status.Ok, json()), invalid = case(Status.UnprocessableContent, json()), unauthorized = case(Status.Unauthorized), forbidden = case(Status.Forbidden))) }

    @Test
    fun `the success and the errors swapped`() = refused(
        "GET /users/{id}: the success has only the statuses [404, 422, 401, 403] and the errors only [200]. Are the two swapped?",
    ) { Endpoint(GET, "users" / Path.int("id"), apiError, ok(json<User>())) }

    @Test
    fun `two bodies in one message`() = refused("A record reads the body twice.") { Parts.Pair(json<User>(), json<NewUser>()) }

    @Test
    fun `a body and a stream in one message`() = refused("A record reads the body twice.") { Parts.Pair(json<User>(), stream()) }

    @Test
    fun `a header for the media type next to the body that says it`() = refused(
        "A record reads the header 'Content-Type', and that is the media type of its body: the body reads and writes it.",
    ) { Parts.Pair(Header.string("Content-Type"), json<User>()) }

    @Test
    fun `one query parameter twice in one message`() = refused("A record reads the query 'page' twice.") {
        Parts.Page(number = Query.int("page"), size = Query.int("page"))
    }

    @Test
    fun `a number that is not a status`() = assertEquals(
        "42 is not an HTTP status: a status is a number from 100 to 599.",
        assertFailsWith<IllegalArgumentException> { Status(42) }.message,
    )

    @Test
    fun `two routes for the same requests`() = refused(
        "These routes answer the same requests: GET /users/{id} and GET /users/{userId}.",
    ) {
        val other = Endpoint(GET, "users" / Path.int("userId"), ok(json<User>()))
        routes(UserApi.get.server { User(it, "x") }, other.server { User(it, "x") })
    }

    @Test
    fun `a credential that the input reads too`() = refused(
        "GET /me: the security and the input together: the request reads the header 'Authorization' twice.",
    ) { Endpoint(GET, "me", ok(json<User>())) { Header.string("Authorization") }.secured(bearer) }

    @Test
    fun `a header that a security has twice`() = refused("The security 'bearer with header authorization' reads the header 'Authorization' twice.") {
        bearer.with(Header.string("authorization"))
    }

    // A security and what an endpoint is given take any part, so the compiler lets a body in. A body is input.

    @Test
    fun `a body as a part of a security`() = refused(
        "bearer: a security takes a header or a query parameter, and this part is a body. The body of a request is the input of its endpoint.",
    ) { bearer.with(json<NewUser>()) }

    @Test
    fun `a body as a part that an endpoint is given`() = refused(
        "GET /health: an endpoint is given a header or a query parameter, and this part is a body. The body of a request is the input of its endpoint.",
    ) { health.given(json<NewUser>()) }
}
