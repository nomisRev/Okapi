package tickets

import arrow.core.raise.Raise
import arrow.core.Either
import http.*
import http.direct.secured
import http.direct.returns
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.io.bytestring.encodeToByteString

class InterpreterTest {
    private val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }

    @Test
    fun `direct and tagged interpreters emit the same responses and OpenAPI`() = runBlocking {
        val directRoute = Interpreted.secure.server(auth, bookingHandler())
        assertSame(Interpreted.secure, directRoute.operation)
        val direct = routes(directRoute)
        val tagged = routes(Reused.secure.server(auth, bookingHandler()))
        for (key in 0..4) {
            val request = Interpreted.secure.encode(key, OfficeToken("Ada"))
            val actual = direct(request)
            val expected = tagged(request)
            assertEquals(expected.status, actual.status)
            assertEquals(expected.headers, actual.headers)
            assertEquals(expected.body.decodeToString(), actual.body.decodeToString())
        }
        val malformed = Request(Method.POST, ["secure-reused", "bad"], headers = ["Authorization" to "Bearer Ada"])
        assertEquals(Status.NotFound, direct(malformed).status)
        assertEquals(tagged(malformed).status, direct(malformed).status)
        val info = ApiInfo("Bookings", "1")
        assertEquals(openApi(info, [Reused.secure.base.operation]), openApi(info, [Interpreted.secure]))
        val value = Declined(Refusal.SoldOut)
        val oldExample = Reused.secure.base.errorExample(Either.Right(Either.Left(value)), "sold")
        val newExample = Interpreted.secure.errorExample(declinedHold, value, "sold")
        assertEquals(openApi(info, [oldExample.operation]), openApi(info, [newExample]))
    }

    @Test
    fun `generated client raises each declared type and expiry alone can be recovered`() = runBlocking {
        val client = Interpreted.client(HttpClient(routes(Interpreted.secure.server(auth, bookingHandler()))))
            .with(OfficeToken("Ada"))
        val call: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>) (Int) -> Status.NoContent = client.secure
        for ([key, expected] in ["204", "404", "SoldOut", "expired", "401"].withIndex()) {
            val actual = attempt(
                { call(key).code.toString() },
                { s: Status -> s.code.toString() },
                { d: Declined -> d.reason.name },
                { _: Expired -> "expired" },
            )
            assertEquals(expected, actual)
        }
        context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>, _: Raise<Declined>)
        suspend fun recoverExpiry(key: Int): Status.NoContent =
            attempt({ client.secure(key) }, { _: Expired -> Status.NoContent })
        val recovered = attempt(
            { recoverExpiry(3).code }, { s: Status -> s.code }, { _: Declined -> 409 },
        )
        assertEquals(204, recovered)
        assertEquals(404, attempt({ recoverExpiry(1).code }, { s: Status -> s.code }, { _: Declined -> 409 }))
    }

    @Test
    fun `authentication rejects before collecting a request body and retains its challenge`() = runBlocking {
        var read = false
        var entered = false
        val handler = routes(Interpreted.guarded.server(auth) { _, _ -> entered = true; Status.NoContent })
        val response = handler(Request(Method.POST, ["guarded"], headers = ["Content-Type" to "application/json"],
            body = Content(flow { read = true; emit("1".encodeToByteString()) })))
        assertEquals(Status.Unauthorized, response.status)
        assertNotNull(response.headers["WWW-Authenticate"])
        assertFalse(read)
        assertFalse(entered)
    }

    @Test
    fun `bound clients keep credentials isolated and consult providers for every call`() = runBlocking {
        val seen = mutableListOf<String>()
        val raw = HttpClient(routes(Interpreted.secure.server(auth) { buyer, _ -> yield(); seen += buyer; Status.NoContent }))
        val api = Interpreted.client(raw)
        var token = OfficeToken("Ada")
        val ada = api.with { token }
        val grace = api.with(OfficeToken("Grace"))
        [ada, grace].map { bound -> async {
            attempt({ bound.secure(0) }, { _: Status -> fail("Unexpected status") },
                { _: Declined -> fail("Unexpected refusal") }, { _: Expired -> fail("Unexpected expiry") })
        } }.awaitAll()
        token = OfficeToken("Ada-new")
        attempt({ ada.secure(0) },
            { _: Status -> fail("Unexpected status") }, { _: Declined -> fail("Unexpected refusal") },
            { _: Expired -> fail("Unexpected expiry") })
        val original: Set<String> = ["Ada", "Grace"]
        assertEquals(original, seen.take(2).toSet())
        assertEquals("Ada-new", seen.last())
    }

    @Test
    fun `cancellation and transport exceptions escape without becoming declared failures`() = runBlocking {
        val cancelled = CancellationException("cancelled handler")
        val handler = routes(Interpreted.secure.server(auth) { _, _ -> throw cancelled })
        assertSame(cancelled, assertFailsWith<CancellationException> { handler(Interpreted.secure.encode(0, OfficeToken("Ada"))) })
        val failed = IllegalStateException("transport failure")
        val client = Interpreted.client(HttpClient { throw failed }).with(OfficeToken("Ada"))
        val escaped = assertFailsWith<IllegalStateException> {
            attempt({ client.secure(0) }, { _: Status -> fail("Caught status") },
                { _: Declined -> fail("Caught refusal") }, { _: Expired -> fail("Caught expiry") })
        }
        // Coroutine stack-trace recovery may copy this exception; its type and message escape unchanged.
        assertEquals(failed.message, escaped.message)
    }

    @Test
    fun `undeclared responses remain unexpected`(): Unit = runBlocking {
        val client = Interpreted.client(HttpClient { Response(Status.Accepted) }).with(OfficeToken("Ada"))
        assertFailsWith<UnexpectedStatus> {
            attempt({ client.secure(0) }, { _: Status -> fail("Caught status") },
                { _: Declined -> fail("Caught refusal") }, { _: Expired -> fail("Caught expiry") })
        }
    }

    @Test
    fun `cancelling an active client call cancels its handler and runs cleanup`() = runBlocking {
        withTimeout(5.seconds) {
            val entered = CompletableDeferred<Unit>()
            var cleaned = false
            val handler = routes(Interpreted.secure.server(auth) { _, _ ->
                try { entered.complete(Unit); awaitCancellation() } finally { cleaned = true }
            })
            val client = Interpreted.client(HttpClient(handler)).with(OfficeToken("Ada"))
            val call = launch {
                attempt({ client.secure(0) }, { _: Status -> fail("Caught status") },
                    { _: Declined -> fail("Caught refusal") }, { _: Expired -> fail("Caught expiry") })
            }
            entered.await()
            call.cancelAndJoin()
            assertTrue(cleaned)
        }
    }

    @Test
    fun `scope and step-up checks still precede body decoding`() = runBlocking {
        val oauth = Security.oauth2(authorizationCode("https://id.example/authorize", "https://id.example/token"))
        val endpoint = Endpoint.secured(oauth, "pay").errors(Status.Unauthorized)
            .post("pay").parameters { json<Int>() }
            .errors(missingHold, declinedHold, expiredBooking).returns(Status.NoContent)
        var read = false
        var entered = false
        fun request() = Request(Method.POST, ["pay"], headers = ["Authorization" to "Bearer token", "Content-Type" to "application/json"],
            body = Content(flow { read = true; emit("1".encodeToByteString()) }))
        val denied = Authentication<String, String, Status.Unauthorized>(oauth, granted = { emptySet() }) { it }
        val forbidden = routes(endpoint.server(denied) { _, _ -> entered = true; Status.NoContent })(request())
        assertEquals(Status.Forbidden, forbidden.status)
        assertContains(forbidden.headers["WWW-Authenticate"].orEmpty(), "insufficient_scope")
        val scopes: Set<String> = ["pay"]
        val password = Authentication<String, String, Status.Unauthorized>(oauth, granted = { scopes },
            login = { Login("password", Clock.System.now()) }) { it }
        val elevated = endpoint.stepUp(StepUp(acr = ["mfa"]))
        val transport = HttpClient(routes(elevated.server(password) { _, _ -> entered = true; Status.NoContent }))
        val challenged = transport(request())
        assertEquals(Status.Unauthorized, challenged.status)
        assertNotNull(StepUp.asked(challenged.headers))
        val call = elevated.client(transport.with(oauth) { "token" })
        assertFailsWith<StepUpRequired> {
            attempt({ call(1) }, { _: Status -> fail("Caught status") },
                { _: Declined -> fail("Caught refusal") }, { _: Expired -> fail("Caught expiry") })
        }
        assertFalse(read)
        assertFalse(entered)
    }
}
