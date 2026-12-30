package http.oauth

import arrow.core.Either
import arrow.core.raise.either
import arrow.core.raise.recover
import http.Origin
import http.WebSocketClient
import http.WebSocketEndpoint
import http.client
import http.case
import http.text
import http.with
import http.Authentication
import http.Content
import http.Endpoint
import http.HttpClient
import http.Method.GET
import http.Request
import http.Response
import http.Security
import http.Status
import http.StepUpRequired
import http.clientCredentials
import http.decodeToString
import http.invoke
import http.json
import http.ok
import http.routes
import http.secured
import http.server
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class AccessTokensTest {
    private class Now(var instant: Instant) : Clock {
        override fun now(): Instant = instant
    }

    private val clock = Now(Instant.parse("2026-12-23T12:00:00Z"))

    /** An issuer that numbers its tokens, lets each live 300 seconds, and answers when [gate] lets it. */
    private class Counting {
        var asked = 0
        var gate: CompletableDeferred<Unit>? = null
        var answer: ((Int, String) -> Response)? = null
        val bodies = mutableListOf<String>()
        val http = HttpClient { request ->
            val body = request.body.decodeToString()
            bodies += body
            val number = ++asked
            gate?.await()
            answer?.invoke(number, body)
                ?: Response(Status.Ok, ["Content-Type" to "application/json"], Content("""{"access_token":"token-$number","token_type":"Bearer","expires_in":300}"""))
        }
    }

    @Test
    fun `a socket asks for a current token once and never retries a refused handshake`() = runTest {
        val tokens = app.clientCredentialsTokens(["a"], clock = clock)
        val security = Security.bearer()
        val chat = WebSocketEndpoint("chat").secured(security)
        val sent = mutableListOf<String>()
        val client = HttpClient(WebSocketClient { request, _, _ ->
            sent += request.headers["Authorization"]!!
            throw IllegalArgumentException("refused")
        }, Origin("https://chat.example")) { error("HTTP request") }
        val elsewhere = client.with(security, tokens, Origin("https://other.example"))
        assertFailsWith<IllegalStateException> { chat.client(elsewhere) { error("opened") } }
        assertEquals(0, issuer.asked)
        val authorized = client.with(security, tokens, Origin("https://chat.example"))
        repeat(2) {
            assertFailsWith<IllegalArgumentException> { chat.client(authorized) { error("opened") } }
            clock.instant += 301.seconds
        }
        assertEquals(["Bearer token-1", "Bearer token-2"], sent)
    }

    private val issuer = Counting()
    private val app = OAuthClient(issuer.http, ClientAuthentication.Basic("app", "secret"))

    @Test
    fun `a token is asked once and kept until it is about to run out`() = runTest {
        val tokens = app.clientCredentialsTokens(["a"], clock = clock)
        assertEquals(0, issuer.asked)
        assertEquals(Either.Right("token-1"), attempt { tokens.token() })
        clock.instant += 239.seconds
        assertEquals(Either.Right("token-1"), attempt { tokens.token() })
        // 60 seconds before the issuer's time is over it is renewed.
        clock.instant += 1.seconds
        assertEquals(Either.Right("token-2"), attempt { tokens.token() })
        assertEquals(listOf("grant_type=client_credentials&scope=a", "grant_type=client_credentials&scope=a"), issuer.bodies)
    }

    @Test
    fun `a client of an API sends the token that is kept`() = runTest {
        val me = Endpoint(GET, "me", ok(json<String>())).secured(oauth, "a")
        val api = HttpClient(routes(me.server(Authentication(oauth, granted = { setOf("a") }) { token -> token }) { token -> token }))
        val tokens = app.clientCredentialsTokens(clock = clock)
        val calling = api.with(oauth) { tokens.tokenOrThrow() }
        suspend fun call(): String? = either<Nothing, String> { context(calling) { me() } }.getOrNull()
        assertEquals("token-1", call())
        assertEquals("token-1", call())
        // The API refused it before its time: the next call has a new one.
        tokens.forget()
        assertEquals("token-2", call())
        assertEquals(2, issuer.asked)
    }

    @Test
    fun `callers that find no token together make one request`() = runTest {
        val tokens = app.clientCredentialsTokens(clock = clock)
        issuer.gate = CompletableDeferred()
        val callers = List(10) { async { tokens.tokenOrThrow() } }
        repeat(20) { yield() }
        assertEquals(1, issuer.asked)
        issuer.gate!!.complete(Unit)
        assertEquals(List(10) { "token-1" }, callers.awaitAll())
        assertEquals(1, issuer.asked)
    }

    @Test
    fun `a refusal is raised to its caller and not remembered`() = runTest {
        val tokens = app.clientCredentialsTokens(clock = clock)
        issuer.answer = { _, _ -> Response(Status.Unauthorized, ["Content-Type" to "application/json"], Content("""{"error":"invalid_client"}""")) }
        assertEquals(Either.Left(OAuthError("invalid_client")), attempt { tokens.token() })
        assertEquals(OAuthError("invalid_client"), assertFailsWith<OAuthException> { tokens.tokenOrThrow() }.problem)
        issuer.answer = null
        assertEquals(Either.Right("token-3"), attempt { tokens.token() })
    }

    @Test
    fun `a request that was sent is finished when its caller is cancelled`() = runTest {
        // The issuer rotates: the refresh token that was sent is spent, so the answer must not be lost (RFC 9700, 2.2.2).
        issuer.answer = { number, _ -> refreshed(number, "refresh-$number") }
        val written = mutableListOf<Tokens>()
        val tokens = app.userTokens(Tokens("user-0", "Bearer", 300, "refresh-0"), clock.instant - 300.seconds, clock = clock) { written += it }
        issuer.gate = CompletableDeferred()
        val first = launch { tokens.tokenOrThrow() }
        repeat(5) { yield() }
        val second = async { tokens.tokenOrThrow() }
        repeat(5) { yield() }
        first.cancel()
        repeat(5) { yield() }
        issuer.gate!!.complete(Unit)
        first.join()
        assertEquals(true, first.isCancelled)
        // The one that waited has the answer of the request of the cancelled one, and the application was told.
        assertEquals("user-1", second.await())
        assertEquals(listOf("grant_type=refresh_token&refresh_token=refresh-0"), issuer.bodies)
        assertEquals(listOf("refresh-1"), written.map { it.refreshToken })
    }

    @Test
    fun `tokens that the application could not write are kept all the same`() = runTest {
        issuer.answer = { number, _ -> refreshed(number, "refresh-$number") }
        var fail = true
        val tokens = app.userTokens(Tokens("user-0", "Bearer", 300, "refresh-0"), clock.instant - 300.seconds, clock = clock) { if (fail) throw IllegalStateException("the store is down") }
        assertFailsWith<IllegalStateException> { tokens.tokenOrThrow() }
        fail = false
        assertEquals("user-1", tokens.tokenOrThrow())
        clock.instant += 300.seconds
        assertEquals("user-2", tokens.tokenOrThrow())
        assertEquals(listOf("grant_type=refresh_token&refresh_token=refresh-0", "grant_type=refresh_token&refresh_token=refresh-1"), issuer.bodies)
    }

    @Test
    fun `a token of a short life is kept for half of it`() = runTest {
        issuer.answer = { number, _ -> Response(Status.Ok, ["Content-Type" to "application/json"], Content("""{"access_token":"token-$number","token_type":"Bearer","expires_in":60}""")) }
        val tokens = app.clientCredentialsTokens(clock = clock)
        assertEquals("token-1", tokens.tokenOrThrow())
        clock.instant += 29.seconds
        assertEquals("token-1", tokens.tokenOrThrow())
        clock.instant += 1.seconds
        assertEquals("token-2", tokens.tokenOrThrow())
    }

    @Test
    fun `a token that was renewed already is not forgotten for the old one`() = runTest {
        val tokens = app.clientCredentialsTokens(clock = clock)
        val old = tokens.tokenOrThrow()
        tokens.forget(old)
        assertEquals("token-2", tokens.tokenOrThrow())
        // A second caller that the API refused with the old token.
        tokens.forget(old)
        assertEquals("token-2", tokens.tokenOrThrow())
        assertEquals(2, issuer.asked)
    }

    // ---- The tokens of a user (RFC 6749, 6)

    private fun refreshed(number: Int, refresh: String?) = Response(
        Status.Ok, ["Content-Type" to "application/json"],
        Content("""{"access_token":"user-$number","token_type":"Bearer","expires_in":300${if (refresh == null) "" else ""","refresh_token":"$refresh""""}}"""),
    )

    @Test
    fun `the tokens of a user are renewed with the refresh token and told to the application`() = runTest {
        // The issuer rotates at the first renewal, and at the second it sends no new refresh token.
        issuer.answer = { number, _ -> refreshed(number, if (number == 1) "refresh-1" else null) }
        val written = mutableListOf<Tokens>()
        val tokens = app.userTokens(Tokens("user-0", "Bearer", 300, "refresh-0"), clock.instant, clock = clock) { written += it }
        assertEquals(Either.Right("user-0"), attempt { tokens.token() })
        clock.instant += 300.seconds
        assertEquals(Either.Right("user-1"), attempt { tokens.token() })
        clock.instant += 300.seconds
        assertEquals(Either.Right("user-2"), attempt { tokens.token() })
        assertEquals(listOf("grant_type=refresh_token&refresh_token=refresh-0", "grant_type=refresh_token&refresh_token=refresh-1"), issuer.bodies)
        // What is written is what the next renewal needs: the refresh token that is in use.
        assertEquals(listOf(Tokens("user-1", "Bearer", 300, "refresh-1"), Tokens("user-2", "Bearer", 300, "refresh-1")), written)
    }

    @Test
    fun `a renewed token is used by nobody before the application was told of it`() = runTest {
        issuer.answer = { number, _ -> refreshed(number, "refresh-$number") }
        // Writing the tokens to the session takes a while.
        val written = CompletableDeferred<Unit>()
        val tokens = app.userTokens(Tokens("user-0", "Bearer", 300, "refresh-0"), clock.instant - 300.seconds, clock = clock) { written.await() }
        val first = async { attempt { tokens.token() } }
        runCurrent()
        // A call that comes meanwhile waits: the refresh token that the issuer just spent the old one for is not kept anywhere yet (RFC 9700, 2.2.2).
        val second = async { attempt { tokens.token() } }
        runCurrent()
        assertEquals(listOf(false, false), listOf(first.isCompleted, second.isCompleted))
        written.complete(Unit)
        assertEquals(listOf(Either.Right("user-1"), Either.Right("user-1")), listOf(first.await(), second.await()))
        assertEquals(1, issuer.bodies.size)
    }

    @Test
    fun `a token that lives for no time is asked for again`() = runTest {
        issuer.answer = { number, _ -> Response(Status.Ok, ["Content-Type" to "application/json"], Content("""{"access_token":"app-$number","token_type":"Bearer","expires_in":0}""")) }
        val tokens = app.clientCredentialsTokens(clock = clock)
        assertEquals(listOf(Either.Right("app-1"), Either.Right("app-2")), listOf(attempt { tokens.token() }, attempt { tokens.token() }))
    }

    @Test
    fun `tokens that were kept somewhere are as old as they are`() = runTest {
        issuer.answer = { number, _ -> refreshed(number, null) }
        val tokens = app.userTokens(Tokens("user-0", "Bearer", 300, "refresh-0"), obtained = clock.instant - 250.seconds, clock = clock)
        assertEquals(Either.Right("user-1"), attempt { tokens.token() })
    }

    @Test
    fun `a user whose token ran out and cannot be renewed logs in again`() = runTest {
        val without = app.userTokens(Tokens("user-0", "Bearer", 300), clock.instant, clock = clock)
        assertEquals(Either.Right("user-0"), attempt { without.token() })
        clock.instant += 300.seconds
        assertEquals(Either.Left(LoginOver), attempt { without.token() })
        assertEquals(0, issuer.asked)

        issuer.answer = { _, _ -> Response(Status.BadRequest, ["Content-Type" to "application/json"], Content("""{"error":"invalid_grant"}""")) }
        val revoked = app.userTokens(Tokens("user-0", "Bearer", 300, "refresh-0"), obtained = clock.instant - 300.seconds, clock = clock)
        assertEquals(Either.Left(OAuthError("invalid_grant")), attempt { revoked.token() })
    }

    @Test
    fun `a token whose life the issuer does not say is used until it is forgotten`() = runTest {
        issuer.answer = { number, _ -> Response(Status.Ok, ["Content-Type" to "application/json"], Content("""{"access_token":"token-$number","token_type":"Bearer"}""")) }
        val tokens = app.clientCredentialsTokens(clock = clock)
        assertEquals(Either.Right("token-1"), attempt { tokens.token() })
        clock.instant += (365 * 24 * 3600).seconds
        assertEquals(Either.Right("token-1"), attempt { tokens.token() })
        tokens.forget()
        assertEquals(Either.Right("token-2"), attempt { tokens.token() })
    }

    // ---- A client of an API

    private val oauth = Security.oauth2(clientCredentials("https://id.example.com/token"))
    private val secret = Endpoint(GET, "secret", ok(text()), case(Status.Unauthorized)).secured(oauth, "a")

    @Test
    fun `an API that no longer takes the token is asked once more with a new one`() = runTest {
        val tokens = app.clientCredentialsTokens(clock = clock)
        var good = "token-2"
        val sent = mutableListOf<String?>()
        val api = HttpClient { request ->
            sent += request.headers["Authorization"]
            if (request.headers["Authorization"] == "Bearer $good") Response(Status.Ok, ["Content-Type" to "text/plain"], Content("hello")) else Response(Status.Unauthorized)
        }.with(oauth, tokens)
        assertEquals(Either.Right("hello"), either<Status.Unauthorized, String> { context(api) { secret() } })
        assertEquals(listOf<String?>("Bearer token-1", "Bearer token-2"), sent)
        assertEquals(2, issuer.asked)
        // The token that was renewed is the one that is kept.
        assertEquals(Either.Right("hello"), either<Status.Unauthorized, String> { context(api) { secret() } })
        assertEquals(2, issuer.asked)
        // An API that takes no token of this client is asked twice, and its answer is given.
        good = "none"
        sent.clear()
        assertEquals(Either.Left(Status.Unauthorized), either<Status.Unauthorized, String> { context(api) { secret() } })
        assertEquals(listOf<String?>("Bearer token-2", "Bearer token-3"), sent)
    }

    @Test
    fun `a request that is not a call of the security is not these tokens' to send`() = runTest {
        val tokens = app.clientCredentialsTokens(clock = clock)
        val sent = mutableListOf<String?>()
        val api = HttpClient { request -> sent += request.headers["Authorization"]; Response(Status.Unauthorized) }.with(oauth, tokens)
        // A request by hand, with a token of another credential and with one of these: neither is sent again, nor renewed.
        assertEquals(Status.Unauthorized, api(Request(GET, listOf("secret"), headers = ["Authorization" to "Bearer of-another"])).status)
        assertEquals(listOf<String?>("Bearer of-another"), sent)
        assertEquals(0, issuer.asked)
        val token = tokens.tokenOrThrow()
        assertEquals(Status.Unauthorized, api(Request(GET, listOf("secret"), headers = ["Authorization" to "Bearer $token"])).status)
        assertEquals(listOf<String?>("Bearer of-another", "Bearer $token"), sent)
        assertEquals(1, issuer.asked)
    }

    @Test
    fun `a 401 that asks for another login of the user is not answered with a new token`() = runTest {
        val tokens = app.clientCredentialsTokens(clock = clock)
        val sent = mutableListOf<String?>()
        val asking = "Bearer error=\"insufficient_user_authentication\", max_age=\"300\""
        val api = HttpClient { request -> sent += request.headers["Authorization"]; Response(Status.Unauthorized, headers = ["WWW-Authenticate" to asking]) }
            .with(oauth, tokens)
        assertEquals("300", assertFailsWith<StepUpRequired> { either<Status.Unauthorized, String> { context(api) { secret() } } }.stepUp.maxAge?.inWholeSeconds?.toString())
        assertEquals(listOf<String?>("Bearer token-1"), sent)
        assertEquals(1, issuer.asked)
    }

    @Test
    fun `a 401 is the answer when no new token can be had`() = runTest {
        // The tokens of a user without a refresh token: nothing renews them.
        val tokens = app.userTokens(Tokens("only", "Bearer"), clock.now(), clock = clock)
        val api = HttpClient { Response(Status.Unauthorized) }.with(oauth, tokens)
        assertEquals(Either.Left(Status.Unauthorized), either<Status.Unauthorized, String> { context(api) { secret() } })
    }

    @Test
    fun `a credential raises where the call has a Raise for it`() = runTest {
        val tokens = app.clientCredentialsTokens(clock = clock)
        issuer.answer = { _, _ -> Response(Status.Unauthorized, ["Content-Type" to "application/json"], Content("""{"error":"invalid_client"}""")) }
        val reached = mutableListOf<String>()
        val wire = HttpClient { request -> reached += request.method.toString(); Response(Status.Ok, ["Content-Type" to "text/plain"], Content("hello")) }
        val answer: Either<OAuthProblem, String> = attempt {
            val api = wire.with(oauth) { tokens.token() }
            recover({ context(api) { secret() } }) { _: Status.Unauthorized -> "refused" }
        }
        assertEquals(Either.Left(OAuthError("invalid_client")), answer)
        assertEquals(emptyList(), reached)
    }
}
