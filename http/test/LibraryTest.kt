package http

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either
import http.Method.GET
import http.Method.PUT
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The library by itself, with no generated code: this runs on every platform the library is built for. */
class LibraryTest {
    private val rename = Endpoint(
        PUT, "users" / Path.int("id") / "name",
        case(Status.Ok, Parts.Pair(json<String>(), Header.string("ETag"))),
        case(Status.NotFound, json<String>()),
    ) { id ->
        Parts.Triple(id, Header.string("If-Match").optional(), json<String>())
    }

    @Test
    fun `the client of the server of a function is that function`() = runTest {
        assertTrue(rename.roundTrips(Triple(7, "v1", "Ada"), Either.Right("Ada" to "v2")))
        assertTrue(rename.roundTrips(Triple(7, null, "Ada"), Either.Left("user 7")))
    }

    @Test
    fun `a request is laid out as declared`() {
        assertEquals(
            // A body says its media type, and a client says which ones it reads in the responses.
            Request(PUT, listOf("users", "7", "name"), headers = ["If-Match" to "v1", asJson, acceptsJson], body = Content("\"Ada\"")),
            rename.encode(Triple(7, "v1", "Ada")),
        )
    }

    @Test
    fun `a path that does not match is another path`() = runTest {
        val get = Endpoint(GET, "users" / Path.int("id"), ok(json<String>()))
        val active = Endpoint(GET, "users/active", ok(json<String>()))
        val server = routes(get.server { "user $it" }, active.server { "the active ones" })
        assertEquals(Content("\"user 3\""), server(Request(GET, listOf("users", "3"))).body)
        assertEquals(Content("\"the active ones\""), server(Request(GET, listOf("users", "active"))).body)
        assertEquals(Status.NotFound, server(Request(GET, listOf("users", "3", "x"))).status)
    }
}

/** The law, for one input and one result: the server sees [input], and the client gets [result] back. */
private suspend fun <I, E, O> Endpoint<I, E, O>.roundTrips(input: I, result: Either<E, O>): Boolean {
    var seen: Any? = null
    val call: suspend Raise<E>.(I) -> O = { sent -> decode(routes(server { seen = it; result.bind() })(encode(sent))) }
    return either { call(input) } == result && seen == input
}
