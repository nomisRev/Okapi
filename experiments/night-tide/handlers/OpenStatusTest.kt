package tickets

import arrow.core.Either
import http.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

@OptIn(CustomStatusCode::class)
private object QuotaExceeded : Status(460, "Quota Exceeded")
@OptIn(CustomStatusCode::class)
private object SameCode : Status(460)
@OptIn(CustomStatusCode::class)
private class Variable(code: Int) : Status(code)

class OpenStatusTest {
    @Test
    fun `a consumer can add a singleton and recover it from the wire`() = runBlocking {
        val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }
        val call = Endpoint.secured(bearer).errors(Status.Unauthorized)
            .post { "api" / int("key") }.errors(QuotaExceeded).returns(Status.NoContent)
        val server = routes(call.server(auth) { _, _ -> raise(QuotaExceeded) })
        val request = call.encode(1, OfficeToken("Ada"))
        assertEquals(460, server(request).status.code)
        // Simulate a transport that knows the number but has never seen this object's class.
        val http = HttpClient { Response(Status(server(it).status.code)) }.with(bearer) { OfficeToken("Ada") }
        val client = call.client(http)
        val result: Either<Status.Unauthorized, Either<QuotaExceeded, Unit>> =
            eitherAccess { client.attempt(1) }
        val failure = (result as Either.Right).value.leftOrNull()
        assertSame(QuotaExceeded, failure)
        assertEquals("Quota Exceeded", failure?.reason)
    }

    @Test
    fun `wire equality and duplicate checks use the number`() {
        assertSame(Status.NotFound, Status(404))
        assertEquals<Status>(QuotaExceeded, Status(460))
        assertEquals<Status>(QuotaExceeded, SameCode)
        assertEquals(1, setOf<Status>(QuotaExceeded, SameCode, Status(460)).size)
        assertFailsWith<IllegalStateException> {
            Endpoint.secured(bearer).errors(QuotaExceeded)
                .get("stock").errors(SameCode).returns(Status.NoContent)
        }
        assertFailsWith<IllegalArgumentException> { Variable(600) }
        assertFailsWith<IllegalArgumentException> { Status(99) }
    }

    @Test
    fun `dynamic codes are explicit and broad typed errors fail at assembly`() {
        val raw: Status = Status.NotFound
        assertFailsWith<IllegalArgumentException> { Endpoint.get("a").errors(raw) }
        assertFailsWith<IllegalArgumentException> { Endpoint.get("b").errors(Status(460)) }
        val dynamic: Endpoint<Unit, Unit, Unit> =
            Endpoint.get("c").errors(case(Status(460))).returns(Status.NoContent)
        assertEquals(Status(460), dynamic.errorExample(Unit).documentation.examples.single().status)
    }

    @Test
    fun `without the checker a different instance fails on write`() = runBlocking<Unit> {
        val status = Variable(460)
        val shortcut = Endpoint.get("test").errors(status).returns(Status.NoContent)
        val server = routes(shortcut.server { raise(Variable(461)) })
        assertFailsWith<IllegalArgumentException> { server(shortcut.encode(Unit)) }
        val call: Endpoint<Unit, Unit, Unit> =
            Endpoint.get("test").errors(case(status)).returns(Status.NoContent)
        assertSame(status, call.errorExample(Unit).documentation.examples.single().status)
    }
}
