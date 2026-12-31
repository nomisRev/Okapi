package tickets

import kotlinx.coroutines.async
import http.*
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.*

class ForwardTest {
    @Test
    fun `status shorthand is a Unit response and preserves checks on overlapping statuses`() = runBlocking<Unit> {
        val accepted: Endpoint<Unit, Nothing, Unit> = Endpoint.post("queue").returns(Status.Accepted)
        val cancel: Endpoint<Unit, Unit, Unit> = Endpoint.post("cancel")
            .errors(Status.NotFound).returns(Status.NoContent)
        val handler = routes(accepted.server { }, cancel.server { raise(Unit) })
        assertEquals(Status.Accepted, handler(accepted.encode(Unit)).status)
        assertEquals(Status.NotFound, handler(cancel.encode(Unit)).status)
        assertFailsWith<IllegalStateException> {
            Endpoint.get("duplicate").errors(Status.NotFound).returns(Status.NotFound)
        }
    }

    @Test
    fun `typed examples keep the operation id and select each error independently`() {
        val reserve = Office.holds.reserve.documentation
        assertEquals("reserve", reserve.id)
        assertEquals(listOf(null, Status.Conflict), reserve.examples.map { it.status })
        assertEquals(kotlinx.serialization.json.JsonPrimitive("SoldOut"), reserve.examples.last().body)
        assertEquals("2500", Prices.quote.documentation.examples.single().body.toString())

        val documented = Office.holds.confirm
            .accessErrorExample(Unauthorized)
            .sharedErrorExample(Missing)
            .errorExample(Expired)
        val statuses = documented.operation.documentation.examples.map { it.status }
        assertEquals(listOf(Status.Unauthorized, Status.NotFound, Status.Conflict), statuses)
        assertTrue(Office.holds.confirm.operation.documentation.examples.isEmpty())
        assertSame(bearer, documented.security)
        assertEquals("confirm", documented.operation.documentation.id)
    }

    @Test
    fun `the nested group registers all endpoints once`() {
        val operations = Office.operations.map { it.documentation.id }
        assertEquals(5, operations.size)
        assertEquals(setOf("reserve", "confirm", "release", "account", "updates"), operations.toSet())
    }

    @Test
    fun `a valid browser principal can still get a typed denial upstream`() = runBlocking {
        val cookie = Security.apiKey(Cookie.string("buyer"))
        val users = Authentication(cookie, unauthenticated = { Unauthorized }) { it }
        val office = Office.client(HttpClient { Response(Status.Unauthorized) }).with(OfficeToken("expired"))
        val release by Endpoint.secured(cookie).errors(denied)
            .post { "api/holds" / int("key") / "release" }
            .errors(missing).returns(Status.NoContent)
        var sent = false
        val route = release.server(users.propagateAccessErrors()) { _, key ->
            sent = true
            office.holds.release(key)
        }
        val origin = Origin("https://store.example")
        val request = release.encode(2, "buyer")
        val browser = HttpClient(routes(route))
        val absent = request.copy(origin = origin, headers = ["Origin" to origin.toString()])
        assertEquals(Status.Unauthorized, browser(absent).status)
        assertFalse(sent)
        val response = browser(request.copy(origin = origin,
            headers = request.headers + ("Origin" to origin.toString())))
        assertTrue(sent)
        assertEquals(Status.Unauthorized, response.status)
    }

    @Test
    fun `collectors get separate exchanges`() = runBlocking {
        var calls = 0
        val service = Office.updates.server { flowOf(Availability(++calls, 24)) }
        val feed = Office.updates.client(HttpClient(routes(service))).asFlow()
        assertEquals(0, calls)
        assertEquals(1, feed.first().remaining)
        assertEquals(2, feed.first().remaining)
    }
}

class OutboundTest {
    @Test
    fun `a provider runs once per protected call and never for public updates`() = runBlocking {
        var requested = 0
        val sent = mutableListOf<String?>()
        val feed = routes(Office.updates.server { flowOf(Availability(1, 2)) })
        val office = Office.client(HttpClient { request ->
            sent += request.headers["Authorization"]
            if (request.method == Method.GET) feed(request) else Response(Status.NoContent)
        })
        val client = office.with { OfficeToken("token-${++requested}") }
        assertEquals(1, client.updates.asFlow().first().remaining)
        assertEquals(0, requested)
        repeat(2) { index ->
            val result = arrow.core.raise.either<Unauthorized, arrow.core.Either<Missing, Unit>> {
                client.holds.release.attempt(index)
            }
            assertEquals(arrow.core.Either.Right(arrow.core.Either.Right(Unit)), result)
        }
        assertEquals(listOf(null, "Bearer token-1", "Bearer token-2"), sent)
        assertEquals(2, requested)
    }

    @OptIn(GeneratedApi::class)
    @Test
    fun `a shared Kotlin credential type does not imply a shared security scheme`() {
        val token = Security.bearer()
        val cookie = Security.apiKey(Cookie.string("buyer"))
        val mixed = object : Group() {
            val first by Endpoint.secured(token).errors(denied).get("one").returns(noContent())
            val second by Endpoint.secured(cookie).errors(denied).get("two").returns(noContent())
        }
        assertFailsWith<IllegalArgumentException> { mixed.clientSecurity(mixed.first.security) }
    }

    @Test
    fun `two concurrent buyers reuse one transport with isolated credentials`() = runBlocking {
        val origin = Origin("https://office.example")
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val other = kotlinx.coroutines.CompletableDeferred<Unit>()
        val upstream = HttpClient { request ->
            assertEquals(origin, request.origin)
            when (request.headers["Authorization"]) {
                "Bearer first" -> {
                    entered.complete(Unit)
                    other.await()
                    assertEquals("/v1/holds/1/release", request.target())
                }
                "Bearer second" -> {
                    entered.await()
                    assertEquals("/v1/holds/2/release", request.target())
                    other.complete(Unit)
                }
                else -> error("wrong credential")
            }
            Response(Status.NoContent)
        }
        val public = context(upstream) { Office.client(origin) }
        kotlinx.coroutines.withTimeout(5000L) {
            val tasks = listOf("first", "second").mapIndexed { i, token ->
                async {
                    val result = arrow.core.raise.either<Unauthorized, arrow.core.Either<Missing, Unit>> {
                        val office = public.with(OfficeToken(token))
                        office.holds.release.attempt(i + 1)
                    }
                    assertEquals(arrow.core.Either.Right(arrow.core.Either.Right(Unit)), result)
                }
            }
            tasks.forEach { it.await() }
        }
    }

    @Test
    fun `streaming forwards a captured input`() = runBlocking {
        val source = Endpoint.get { "source" / int("key") }.returns(ok(json.lines<Int>()))
        val target = Endpoint.get { "target" / int("index") }.returns(ok(json.lines<Int>()))
        val client = source.client(HttpClient(routes(source.server { key -> flowOf(key) })))
        val web = target.client(HttpClient(routes(target.server(client))))
        assertEquals(7, web(7) { it.first() })
    }

    @Test
    fun `a declared stream failure completes by default or produces fallback values`() = runBlocking {
        val source = Endpoint.get("source").errors(missing).returns(ok(json.lines<Int>()))
        val target = Endpoint.get("target").returns(ok(json.lines<Int>()))
        val client = source.client(HttpClient { Response(Status.NotFound) })
        assertEquals(emptyList(), client.asFlow().toList())
        assertEquals(emptyList(), client.asFlow(onError = null).toList())
        val web = target.client(HttpClient(routes(target.server(client) { error ->
            assertSame(Missing, error)
            flowOf(8, 9)
        })))
        assertEquals(listOf(8, 9), web.asFlow().toList())
        val broken = source.client(HttpClient { error("transport") })
        val thrown = assertFailsWith<IllegalStateException> {
            broken.asFlow { flowOf(0) }.toList()
        }
        assertEquals("transport", thrown.message)
    }

    @Test
    fun `stopping collection unwinds the open response`() = runBlocking {
        var closed = false
        val source = Endpoint.get("source").returns(ok(json.lines<Int>()))
        val route = source.server {
            flow {
                try {
                    emit(1)
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    closed = true
                }
            }
        }
        val values = source.client(HttpClient(routes(route))).asFlow()
        assertEquals(1, kotlinx.coroutines.withTimeout(5000L) { values.first() })
        assertTrue(closed)
    }
}
