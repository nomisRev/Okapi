package tickets

import arrow.core.Either
import arrow.core.raise.Raise
import http.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

private suspend fun Raise<Missing>.release(subject: String, key: Int) {
    if (subject != "Ada" || key == 0) raise(Missing)
}

private suspend fun proxy(access: Raise<Unauthorized>, missing: Raise<Missing>, subject: String, key: Int) {
    if (subject != "Ada") access.raise(Unauthorized)
    if (key == 0) missing.raise(Missing)
}

private suspend fun same(access: Raise<Unit>, local: Raise<Unit>, subject: String, key: Int) {
    if (subject == "expired") access.raise(Unit)
    if (key == 0) local.raise(Unit)
}

class HandlerTest {
    @Test
    fun `explicit Raise arguments distinguish two Unit failures`() = runBlocking {
        val auth = Authentication(bearer, unauthenticated = { Unit }) { it.value }
        val call = Endpoint.secured(bearer).errors(Status.Unauthorized)
            .post { "api" / int("key") }.errors(Status.NotFound).returns(Status.NoContent)
        val ordinary = routes(call.server(auth) { _, _ -> raise(Unit) })
        val handler = routes(call.server(auth.propagateAccessErrors(), ::same))
        assertEquals(Status.NotFound, ordinary(call.encode(1, OfficeToken("Ada"))).status)
        assertEquals(Status.Unauthorized, handler(call.encode(1, OfficeToken("expired"))).status)
        assertEquals(Status.NotFound, handler(call.encode(0, OfficeToken("Ada"))).status)
        assertEquals(Status.NoContent, handler(call.encode(1, OfficeToken("Ada"))).status)
    }

    private val tokens = Authentication(bearer, unauthenticated = { Unauthorized }) { token ->
        if (token.value == "invalid") raise(Unauthorized)
        token.value
    }

    @Test
    fun `a handler reference can be narrow or propagate the declared access failure`() = runBlocking {
        val endpoint = Office.holds.release
        val local = routes(endpoint.server(tokens, Raise<Missing>::release))
        val remote = routes(endpoint.server(tokens.propagateAccessErrors(), ::proxy))
        val request = endpoint.encode(3, OfficeToken("Ada"))
        for (handler in listOf(local, remote)) {
            assertEquals(Status.NoContent, handler(request).status)
            assertEquals(Status.NotFound, handler(endpoint.encode(0, OfficeToken("Ada"))).status)
            assertEquals(Status.Unauthorized, handler(endpoint.encode(3, OfficeToken("invalid"))).status)
        }
        val other = endpoint.encode(3, OfficeToken("Ben"))
        assertEquals(Status.NotFound, local(other).status)
        assertEquals(Status.Unauthorized, remote(other).status)
    }

    @Test
    fun `a Unit input and Nothing business error still allow a rejected upstream token`() = runBlocking {
        val account = Office.account
        val upstream = Office.client(HttpClient { Response(Status.Unauthorized) }).with(OfficeToken("expired"))
        val handler = routes(account.server(tokens.propagateAccessErrors()) { _ -> upstream.account() })
        assertEquals(Status.Unauthorized, handler(account.encode(Unit, OfficeToken("Ada"))).status)
    }

    @Test
    fun `only expiry is recovered by the handler`() = runBlocking {
        var recovered = 0
        var status = Status.Unauthorized
        val upstream = Office.client(HttpClient { Response(status) }).with(OfficeToken("token"))
        val local = Endpoint.secured(bearer).errors(denied)
            .post { "confirm" / int("key") }.errors(missing).returns(Status.NoContent)
        val route = local.server(tokens.propagateAccessErrors()) { _, key ->
            val result: Either<Expired, Ticket> = upstream.holds.confirm.attempt(key)
            if (result is Either.Left) recovered++
        }
        val handler = routes(route)
        val confirm = Office.holds.confirm
        val passthrough = routes(confirm.server(tokens.propagateAccessErrors()) { _, key ->
            upstream.holds.confirm(key)
        })
        for (refusal in listOf(Status.Unauthorized, Status.NotFound, Status.Conflict)) {
            status = refusal
            assertEquals(refusal, passthrough(confirm.encode(1, OfficeToken("Ada"))).status)
            assertEquals(0, recovered)
            val expected = if (refusal == Status.Conflict) Status.NoContent else refusal
            assertEquals(expected, handler(local.encode(1, OfficeToken("Ada"))).status)
        }
        assertEquals(1, recovered)
    }

    @Test
    fun `the verifier runs before body decoding for both bindings`() = runBlocking {
        var reads = 0
        val endpoint = Endpoint.secured(bearer).errors(denied).post("orders")
            .parameters { text().transform({ reads++; it }, { it }) }
            .returns(Status.NoContent)
        val ordinary = routes(endpoint.server(tokens) { _, _ -> })
        val propagating = routes(endpoint.server(tokens.propagateAccessErrors()) { _, _ -> })
        for (handler in listOf(ordinary, propagating)) {
            val rejected = handler(endpoint.encode("body", OfficeToken("invalid")))
            assertEquals(Status.Unauthorized, rejected.status)
            assertNotNull(rejected.headers["WWW-Authenticate"])
        }
        assertEquals(0, reads)
        assertEquals(Status.NoContent, propagating(endpoint.encode("body", OfficeToken("Ada"))).status)
        assertEquals(1, reads)
    }

    @Test
    fun `OAuth scope and login challenges precede decoding with either binding`() = runBlocking {
        val oauth = Security.oauth2(clientCredentials("https://id.example/token"))
        val auth = Authentication(oauth,
            granted = { token: String -> if (token == "limited") emptySet() else setOf("pay") },
            login = { token -> Login(if (token == "weak") "password" else "mfa") },
            unauthenticated = { Unauthorized },
            insufficientLogin = { Unauthorized },
        ) { token -> token }
        var reads = 0
        val pay = Endpoint.secured(oauth, "pay").errors(denied).post("pay")
            .parameters { text().transform({ reads++; it }, { it }) }
            .returns(Status.NoContent).stepUp(StepUp(acr = ["mfa"]))
        val local = routes(pay.server(auth) { _, _ -> })
        val proxy = routes(pay.server(auth.propagateAccessErrors()) { _, _ -> })
        for (handler in listOf(local, proxy)) {
            val limited = handler(pay.encode("body", "limited"))
            assertEquals(Status.Forbidden, limited.status)
            assertContains(limited.headers["WWW-Authenticate"].orEmpty(), "insufficient_scope")
            val weak = handler(pay.encode("body", "weak"))
            assertEquals(Status.Unauthorized, weak.status)
            assertContains(weak.headers["WWW-Authenticate"].orEmpty(), "insufficient_user_authentication")
            assertEquals(0, reads)
            assertEquals(Status.NoContent, handler(pay.encode("body", "strong")).status)
            assertEquals(1, reads)
            reads = 0
        }
    }
}
