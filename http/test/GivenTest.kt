package http

import arrow.core.Either
import arrow.core.raise.either
import arrow.core.raise.ensure
import http.Method.GET
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class GivenTest {
    private enum class Refusal { Forbidden }

    @OptIn(GeneratedApi::class)
    private val refusal: Output<Refusal> = only(case(Status.Forbidden), Refusal.Forbidden)

    private val version = Header.int("Api-Version")

    @Test
    fun `a part that is no credential is given once and the handler gets it as it is`() = runTest {
        val greet = Endpoint(GET, "hello" / Path.string("name"), ok(json<String>()), refusal).given(version)
        val server = routes(
            greet.server { version, name ->
                ensure(version in 1..2) { Refusal.Forbidden }
                "Hello, $name, from v$version"
            },
        )

        // Said once for a client. The functions take what is left: the input.
        val http = HttpClient(server)
        val hello = greet.client(http) { 2 }
        val future = greet.client(http) { 3 }
        val answers: List<Either<Refusal, String>> = listOf(either { hello("Ada") }, either { future("Ada") })
        assertEquals(listOf(Either.Right("Hello, Ada, from v2"), Either.Left(Refusal.Forbidden)), answers)
        assertEquals(Request(GET, listOf("hello", "Ada"), headers = listOf("Api-Version" to "2", acceptsJson)), greet.encode("Ada", 2))
    }

    @Test
    fun `a request that lacks what is given and what is input is told both`() = runTest {
        val search = Endpoint(GET, "search", ok(json<String>()), refusal) { Query.int("page") }.given(version)
        val server = routes(search.server { version, page -> "v$version page $page" })
        assertEquals(jsonResponse(Status.Ok, "\"v2 page 3\""), server(Request(GET, listOf("search"), query = listOf("page" to "3"), headers = listOf("Api-Version" to "2"))))
        val neither = server(Request(GET, listOf("search"), query = listOf("page" to "x")))
        assertEquals(Status.BadRequest, neither.status)
        val said = neither.body.decodeToString()
        assertEquals(listOf(true, true), listOf("Api-Version", "page").map { it in said }, said)
    }

    @Test
    fun `an endpoint without an input and one that answers with a stream are given a part as well`() = runTest {
        val ping = Endpoint(GET, "ping", ok(json<Int>()), refusal).given(version)
        val count = Endpoint(GET, "count" / Path.int("upTo"), ok(json.lines<Int>()), refusal).given(version)
        val watch = Endpoint(GET, "watch", ok(json.lines<Int>()), refusal).given(version)
        val http = HttpClient(
            routes(
                ping.server { version -> version },
                count.server { version, upTo -> flow { repeat(upTo) { emit(it * version) } } },
                watch.server { version -> flow { emit(version) } },
            ),
        )
        val pinged = ping.client(http) { 2 }
        val counting = count.client(http) { 2 }
        val watching = watch.client(http) { 2 }
        val block = count.streaming(http) { 3 }
        val answers: List<Either<Refusal, Any>> = listOf(
            either { pinged() },
            either { counting(3) { it.toList() } },
            either { watching { it.toList() } },
            either { block(3) { it.toList() } },
        )
        assertEquals(listOf(Either.Right(2), Either.Right(listOf(0, 2, 4)), Either.Right(listOf(2)), Either.Right(listOf(0, 3, 6))), answers)
    }

    @Test
    fun `an endpoint that is given a part is an operation like any other and says the part`() {
        val greet = Endpoint(GET, "hello" / Path.string("name"), ok(json<String>()), refusal)
        val given: Operation = greet.given(Parts.Pair(version, Query.string("region").optional()))
        assertEquals("GET /hello/{name}", "${given.method} ${given.path}")
        val plain = greet.describe().lines()
        assertEquals(plain.take(1) + "  header Api-Version: integer" + "  query region: string (optional)" + plain.drop(1), given.describe().lines())
    }

    @Test
    fun `what the input reads too and what is input are refused when the value is created`() {
        val twice = assertFailsWith<IllegalStateException> {
            Endpoint(GET, "hello", ok(json<String>()), refusal) { Header.int("api-version") }.given(version)
        }
        assertEquals("GET /hello: what it is given and the input together: the request reads the header 'Api-Version' twice.", twice.message)
        val body = assertFailsWith<IllegalStateException> { Endpoint(GET, "hello", ok(json<String>()), refusal).given(json<Int>()) }
        assertEquals("GET /hello: an endpoint is given a header or a query parameter, and this part is a body. The body of a request is the input of its endpoint.", body.message)
    }
}
