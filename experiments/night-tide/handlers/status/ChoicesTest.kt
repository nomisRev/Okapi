package tickets

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either
import arrow.core.raise.context.raise
import http.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

@OptIn(CustomStatusCode::class)
private object Limited : Status(460, "Limited")

@OptIn(CustomStatusCode::class)
private class CustomStatus(code: Int) : Status(code)

private val buyers = Authentication(bearer, unauthenticated = { Status.Unauthorized }) {
    if (it.value == "expired") raise(Status.Unauthorized)
    it.value
}

private fun inventory() = routes(
    Stock.availability.server { key ->
        if (key == 1) raise(Status.NotFound)
        if (key == 2) raise(CapacityReached)
    },
    Stock.reserve.server(buyers) { _, key ->
        when (key) {
            1 -> raise(Status.NotFound)
            2 -> raise(Status.Conflict)
            3 -> raise(Status.Gone)
            else -> Unit
        }
    },
)

context(_: Access<Status.Unauthorized>, _: Raise<Status.Gone>, _: Raise<Status.NotFound>)
private suspend fun StockClient.tryReserve(key: Int): Either<Status.Conflict, Unit> =
    attempt(Status.Conflict) { reserve(key) }

class ChoicesTest {
    @Test
    fun `two names for one code use the endpoint and never mutate the cache`() = runBlocking<Unit> {
        val raw = Status(460)
        assertSame(raw, Status(460))
        assertNull(raw.reason)
        assertIs<CustomStatus>(CustomStatus(460))
        assertFalse(raw is CustomStatus)
        assertTrue(raw !== Limited && raw !== CapacityReached)
        val http = HttpClient { Response(Status(460)) }
        val other = Endpoint.get { "other" / int("key") }
            .errors(Status.NotFound, Limited).returns(Status.NoContent)
        val first = Stock.client(http)
        val second = other.client(http)
        assertSame(CapacityReached, attempt(Status.NotFound) {
            attempt(CapacityReached) { first.availability(2) }
        }.getOrNull()?.leftOrNull())
        assertSame(Limited, attempt(Status.NotFound) {
            attempt(Limited) { second(2) }
        }.getOrNull()?.leftOrNull())
        val byType: Either<Status.NotFound, Either<Limited, Unit>> = either { either { second(2) } }
        assertEquals(Either.Right(Either.Left(Limited)), byType)
        assertSame(raw, Status(460))
        assertFailsWith<IllegalStateException> {
            Endpoint.get("duplicate").errors(Limited, Status.NotFound, CapacityReached)
        }
    }

    @Test
    fun `a generated client proxies all statuses regardless of declaration order`() = runBlocking<Unit> {
        assertEquals(listOf("availability", "reserve"), Stock.operations.map { it.documentation.id })
        val target = Stock.client(HttpClient(inventory()))
        val proxy = Endpoint.secured(bearer).errors(Status.Unauthorized)
            .post { "proxy" / int("key") }
            .errors(Status.Gone, Status.NotFound, Status.Conflict).returns(Status.NoContent)
        val handler = routes(proxy.server(buyers) { subject, key ->
            target.with(OfficeToken(if (subject == "rejected") "expired" else subject)).reserve(key)
        })
        val statuses = listOf(Status.NoContent, Status.NotFound, Status.Conflict, Status.Gone)
        for ([key, status] in statuses.withIndex()) {
            assertEquals(status, handler(proxy.encode(key, OfficeToken("Ada"))).status)
        }
        assertEquals(Status.Unauthorized, handler(proxy.encode(1, OfficeToken("rejected"))).status)
    }

    @Test
    fun `the caller selects which status to recover and access is independent`() = runBlocking<Unit> {
        val client = Stock.client(HttpClient(inventory()))
        val signed = Endpoint.secured(bearer).errors(Status.Unauthorized)
        val noConflict = signed.post { "one" / int("key") }
            .errors(Status.Gone, Status.NotFound).returns(Status.NoContent)
        val noGone = signed.post { "two" / int("key") }
            .errors(Status.Conflict, Status.NotFound).returns(Status.NoContent)
        var conflicts = 0
        var gone = 0
        val proxy = routes(
            noConflict.server(buyers) { _, key ->
                val token = if (key == 0) "expired" else "Ada"
                if (client.with(OfficeToken(token)).tryReserve(key) is Either.Left) conflicts++
            },
            noGone.server(buyers) { _, key ->
                val office = client.with(OfficeToken("Ada"))
                if (attempt(Status.Gone) { office.reserve(key) } is Either.Left) gone++
            },
        )
        val ada = OfficeToken("Ada")
        assertEquals(Status.Unauthorized, proxy(noConflict.encode(0, ada)).status)
        assertEquals(Status.NotFound, proxy(noConflict.encode(1, ada)).status)
        assertEquals(Status.NoContent, proxy(noConflict.encode(2, ada)).status)
        assertEquals(Status.Gone, proxy(noConflict.encode(3, ada)).status)
        assertEquals(Status.NotFound, proxy(noGone.encode(1, ada)).status)
        assertEquals(Status.Conflict, proxy(noGone.encode(2, ada)).status)
        assertEquals(Status.NoContent, proxy(noGone.encode(3, ada)).status)
        assertEquals(1, conflicts)
        assertEquals(1, gone)
    }

    @Test
    fun `no input and an existing context for the recovered status`() = runBlocking<Unit> {
        val public = Endpoint.get("public")
            .errors(Status.NotFound, Status.Conflict).returns(Status.NoContent)
        val plain = public.client(HttpClient { Response(Status.Conflict) })
        val plainProxy = routes(public.server { plain() })
        assertEquals(Status.Conflict, plainProxy(public.encode(Unit)).status)
        val signed = Endpoint.secured(bearer).errors(Status.Unauthorized)
        val two = signed.get("two")
            .errors(Status.Gone, Status.Conflict).returns(Status.NoContent)
        val three = signed.get("three")
            .errors(Status.NotFound, Status.Conflict, Status.Gone).returns(Status.NoContent)
        val target = HttpClient { Response(Status.Conflict) }.with(bearer) { OfficeToken("Ada") }
        val call = three.client(target)
        val pair = two.client(target)
        var recovered = false
        val proxy = routes(
            two.server(buyers) { _ -> pair() },
            three.server(buyers) { subject ->
                assertEquals("Ada", subject)
                val result = attempt(Status.Conflict) { call() }
                recovered = result == Either.Left(Status.Conflict)
            },
        )
        assertEquals(Status.Conflict, proxy(two.encode(Unit, OfficeToken("Ada"))).status)
        assertEquals(Status.NoContent, proxy(three.encode(Unit, OfficeToken("Ada"))).status)
        assertTrue(recovered)
    }
}
