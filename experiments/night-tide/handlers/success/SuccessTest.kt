package tickets

import arrow.core.raise.context.raise
import http.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

@OptIn(CustomStatusCode::class)
private object Queued : Status(299, "Queued")

private val typed: Endpoint<Unit, Nothing, Status.NoContent> =
    Endpoint.post("typed").returns(Status.NoContent)
private val described = unitCase(Status.NoContent).description("Hold released")
private val command: Endpoint<Unit, Nothing, Unit> = Endpoint.post("command").returns(described)
private val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }

class SuccessTest {
    @Test
    fun `status and Unit encode the same response and decode different values`() = runBlocking {
        val handler = routes(
            typed.server { Status.NoContent },
            command.server { Status.Conflict }, // Kotlin drops the last expression.
        )
        val http = HttpClient(handler)
        val confirm: suspend () -> Status.NoContent = typed.client(http)
        val release: suspend () -> Unit = command.client(http)
        assertSame(Status.NoContent, confirm())
        assertEquals(Unit, release())
        assertEquals(Status.NoContent, handler(command.encode(Unit)).status)
        val unexpected = typed.client(HttpClient { Response(Status.Accepted) })
        assertEquals(Status.Accepted, assertFailsWith<UnexpectedStatus> { unexpected() }.status)
    }

    @Test
    fun `generated clients can recover the whole exchange as a Status`() = runBlocking {
        val server = routes(Orders.confirm.server(auth) { _, key ->
            when (key) {
                1 -> raise(Status.Unauthorized)
                2 -> raise(Status.NotFound)
                else -> Status.NoContent
            }
        })
        val client = Orders.client(HttpClient(server)).with(OfficeToken("Ada"))
        for ([key, expected] in [Status.NoContent, Status.Unauthorized, Status.NotFound].withIndex()) {
            val status = attempt({ client.confirm(key) }, { s: Status -> s })
            assertSame(expected, status)
            assertEquals(expected.code, status.code)
            val code: Int = attempt({ client.confirm(key).code }, { s: Status -> s.code })
            assertEquals(expected.code, code)
        }
    }

    @Test
    fun `a custom success uses the endpoint value and a header keeps its own type`() = runBlocking {
        val accepted = Endpoint.post("queued").returns(Queued)
        val enqueue: suspend () -> Queued = accepted.client(HttpClient { Response(Status(299)) })
        assertSame(Queued, enqueue())
        val tag = Endpoint.post("tag").returns(case(Status.NoContent, Header.string("ETag")))
        val store: suspend () -> String = tag.client(HttpClient(routes(tag.server { "\"v2\"" })))
        assertEquals("\"v2\"", store())
    }
}

private fun <E> endpoint(path: String, error: Output<E>) =
    Endpoint.get(path).errors(error).returns(Status.NoContent)

private object Hidden
private object Absent

class ForwardTest {
    @Test
    fun `erasing an error can change its status through direct and generated clients`() = runBlocking {
        val http = HttpClient { Response(Status.Unauthorized) }
        val call = Sources.erased.client(http)
        val client = Sources.client(http)
        val a = endpoint("a", unitCase(Status.NotFound))
        val b = endpoint("b", unitCase(Status.NotFound))
        val proxy = routes(a.server { call() }, b.server { client.erased() })
        assertEquals(Status.NotFound, proxy(a.encode(Unit)).status)
        assertEquals(Status.NotFound, proxy(b.encode(Unit)).status)
    }

    @Test
    fun `typed forwarding preserves the status unless the handler explicitly maps it`() = runBlocking {
        var response: Status = Status.Unauthorized
        val client = Sources.client(HttpClient { Response(response) })
        val keep = Endpoint.get("keep").errors(Status.Unauthorized).returns(Status.NoContent)
        val hide = Endpoint.get("hide").errors(Status.NotFound).returns(Status.NoContent)
        val proxy = routes(
            keep.server { client.typed() },
            hide.server {
                attempt({ client.typed() }, { _: Status.Unauthorized -> raise(Status.NotFound) })
            },
        )
        assertEquals(Status.Unauthorized, proxy(keep.encode(Unit)).status)
        assertEquals(Status.NotFound, proxy(hide.encode(Unit)).status)
        response = Status.NoContent
        assertEquals(Status.NoContent, proxy(hide.encode(Unit)).status)
    }

    @Test
    fun `mapping both statuses to one domain type deliberately shares a Raise context`() = runBlocking {
        val source = endpoint("source", unitCase(Status.Unauthorized).transform({ Hidden }, {}))
        val alias = endpoint("alias", unitCase(Status.NotFound).transform({ Hidden }, {}))
        val local = endpoint("local", unitCase(Status.NotFound).transform({ Absent }, {}))
        val call = source.client(HttpClient { Response(Status.Unauthorized) })
        val proxy = routes(
            alias.server { call() },
            local.server { attempt({ call() }, { _: Hidden -> raise(Absent) }) },
        )
        assertEquals(Status.NotFound, proxy(alias.encode(Unit)).status)
        assertEquals(Status.NotFound, proxy(local.encode(Unit)).status)
    }
}
