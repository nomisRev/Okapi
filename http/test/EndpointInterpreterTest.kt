package http

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.recover
import http.cache.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.io.bytestring.encodeToByteString
import kotlin.test.*

class EndpointInterpreterTest {
    private val bearer = Security.bearer()
    private val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { token: String ->
        if (token != "Ada") raise(Status.Unauthorized)
        token
    }

    @Test fun `omitted input and explicit Unit have different function signatures`() = runTest {
        val absent = Endpoint.get("absent").returns(Status.NoContent)
        val unit = Endpoint.get("unit").parameters { fixed(Unit) }.returns(Status.NoContent)
        val secured = Endpoint.secured(bearer).errors(Status.Unauthorized)
        val securedAbsent = secured.get("secured-absent").returns(Status.NoContent)
        val securedUnit = secured.get("secured-unit").parameters { fixed(Unit) }.returns(Status.NoContent)
        val app = HttpClient(routes(
            absent.server { Status.NoContent },
            unit.server { input: Unit -> assertEquals(Unit, input); Status.NoContent },
            securedAbsent.server(auth) { principal -> assertEquals("Ada", principal); Status.NoContent },
            securedUnit.server(auth) { principal, input: Unit -> assertEquals("Ada", principal); assertEquals(Unit, input); Status.NoContent },
        )).with(bearer) { "Ada" }
        val noArgument: suspend () -> Status.NoContent = absent.client(app)
        val unitArgument: suspend (Unit) -> Status.NoContent = unit.client(app)
        val securedNoArgument: suspend context(Raise<Status.Unauthorized>) () -> Status.NoContent = securedAbsent.client(app)
        val securedUnitArgument: suspend context(Raise<Status.Unauthorized>) (Unit) -> Status.NoContent = securedUnit.client(app)
        assertSame(Status.NoContent, noArgument())
        assertSame(Status.NoContent, unitArgument(Unit))
        recover({
            assertSame(Status.NoContent, securedNoArgument())
            assertSame(Status.NoContent, securedUnitArgument(Unit))
        }) { _: Status.Unauthorized -> fail("Accepted credential was refused") }
    }

    @Test fun `reusable paths without captures also omit the input argument`() = runTest {
        val path = Path("health")
        val direct = Endpoint.get(path).returns(Status.NoContent)
        val built = Endpoint.get { path }.returns(Status.NoContent)
        val explicit = Endpoint.get(path).parameters { fixed(Unit) }.returns(Status.NoContent)
        val http = HttpClient(routes(direct.server { Status.NoContent }))
        val directCall: suspend () -> Status.NoContent = direct.client(http)
        val builtCall: suspend () -> Status.NoContent = built.client(http)
        val explicitCall: suspend (Unit) -> Status.NoContent = explicit.client(http)
        assertSame(Status.NoContent, directCall())
        assertSame(Status.NoContent, builtCall())
        assertSame(Status.NoContent, explicitCall(Unit))
        val secure = Endpoint.secured(bearer).errors(Status.Unauthorized)
        val secured = secure.get(path).returns(Status.NoContent)
        val securedBuilt = secure.get { path }.returns(Status.NoContent)
        val securedHttp = HttpClient(routes(secured.server(auth) { _: String -> Status.NoContent })).with(bearer) { "Ada" }
        val securedCall: suspend context(Raise<Status.Unauthorized>) () -> Status.NoContent = securedBuilt.client(securedHttp)
        recover({ assertSame(Status.NoContent, securedCall()) }) { _: Status.Unauthorized -> fail("Accepted credential was refused") }
    }

    @Test fun `comma chains and reusable prefixes preserve the same error codecs`() = runTest {
        val conflict = case(Status.Conflict, Header.int("Revision"))
        val shared = errors(Status.NotFound, conflict)
        val comma = Endpoint.get("item").errors(Status.NotFound, conflict, Status.Gone).returns(Status.NoContent)
        val chained = Endpoint.get("item").errors(Status.NotFound).errors(conflict).errors(Status.Gone).returns(Status.NoContent)
        val reused = Endpoint.get("item").errors(shared).errors(errors(Status.Gone)).returns(Status.NoContent)
        assertEquals(comma.describe(), chained.describe())
        assertEquals(comma.describe(), reused.describe())
        val server = routes(comma.server { raise(17) })
        val call: suspend context(Raise<Status.NotFound>, Raise<Int>, Raise<Status.Gone>) () -> Status.NoContent = reused.client(HttpClient(server))
        val revision = recover({
            recover({ recover({ call(); -1 }) { _: Status.NotFound -> -2 } }) { _: Status.Gone -> -3 }
        }) { value: Int -> value }
        assertEquals(17, revision)
        assertEquals("17", server(Request(Method.GET, ["item"])).headers["Revision"])
    }

    @Test fun `error examples use the actual codec and metadata survives grouping`() {
        val missing = case(Status.NotFound, text())
        val group = object : Group() {
            val read by Endpoint.get("read").errors(missing).errors(Status.Gone)
                .returns(ok(text())).errorExample(missing, "unknown").responseExample("found")
                .documented(summary = "Read").id("explicit")
            val alias by read
        }
        assertSame(group.read, group.alias)
        assertSame(group.read, group.operations.single())
        assertEquals("explicit", group.read.documentation.id)
        assertEquals("Read", group.read.documentation.summary)
        assertEquals([Status.NotFound, Status.Ok], group.read.documentation.examples.map { it.status })
        assertFailsWith<IllegalArgumentException> { group.read.errorExample(case(Status.NotFound, text()), "different codec") }
    }

    @Test fun `authentication rejects before body decoding and business malformed responses retain their codec`() = runTest {
        var reads = 0
        val badInput = case(Status.UnprocessableContent, text()).malformed { problems -> problems.joinToString { it.message } }
        val endpoint = Endpoint.secured(bearer).errors(Status.Unauthorized)
            .post("secure").parameters { json<Int>() }.errors(Status.NotFound, badInput).returns(Status.NoContent)
        val app = routes(endpoint.server(auth) { _, value -> if (value == 0) raise(Status.NotFound); Status.NoContent })
        fun request(token: String) = Request(Method.POST, ["secure"],
            headers = ["Authorization" to "Bearer $token", "Content-Type" to "application/json"],
            body = Content(flow { reads++; emit("broken".encodeToByteString()) }))
        val refused = app(request("wrong"))
        assertEquals(Status.Unauthorized, refused.status)
        assertContains(refused.headers["WWW-Authenticate"].orEmpty(), "Bearer")
        assertEquals(0, reads)
        val malformed = app(request("Ada"))
        assertEquals(Status.UnprocessableContent, malformed.status)
        assertEquals(1, reads)
        assertTrue(malformed.body.decodeToString().isNotEmpty())
    }

    @Test fun `authentication scopes and step-up still precede the handler`() = runTest {
        val oauth = Security.oauth2(clientCredentials("https://issuer.example/token"))
        val endpoint = Endpoint.secured(oauth, "write").errors(Status.Unauthorized).post("write")
            .errors(Status.NotFound).returns(Status.NoContent)
        var calls = 0
        val scopeAuth: Authentication<String, String, Status.Unauthorized> = Authentication(oauth, granted = { _: String -> emptySet<String>() }) { it }
        val app = routes(endpoint.server(scopeAuth) { _ -> calls++; Status.NoContent })
        val refusal = app(Request(Method.POST, ["write"], headers = ["Authorization" to "Bearer Ada"]))
        assertEquals(Status.Forbidden, refusal.status)
        assertContains(refusal.headers["WWW-Authenticate"].orEmpty(), "insufficient_scope")
        assertEquals(0, calls)
        assertFailsWith<IllegalStateException> {
            endpoint.stepUp(StepUp(["mfa"])).server(scopeAuth) { _ -> Status.NoContent }
        }
    }

    @Test fun `credentials stay with their scheme and are not sent on public calls`() = runTest {
        val protected = Endpoint.secured(bearer).errors(Status.Unauthorized).get("protected")
            .errors(Status.NotFound).returns(ok(text()))
        val public = Endpoint.get("public").returns(ok(text()))
        val seen = mutableListOf<String?>()
        val identity: Authentication<String, String, Status.Unauthorized> = Authentication(bearer) { token: String -> token }
        val app = routes(protected.server(identity) { it }, public.server { "public" })
        val http = HttpClient { request -> seen += request.headers["Authorization"]; app(request) }
        val ada = http.with(bearer) { "Ada" }
        val grace = http.with(bearer) { "Grace" }
        recover({ recover({
            assertEquals("Ada", protected.client(ada)())
            assertEquals("Grace", protected.client(grace)())
            assertEquals("public", public.client(ada)())
        }) { _: Status.NotFound -> fail("Unexpected business error") } }) { _: Status.Unauthorized -> fail("Unexpected auth error") }
        assertEquals(listOf("Bearer Ada", "Bearer Grace", null), seen)
    }

    @Test fun `ordinary exceptions and cancellation do not become declared business errors`() = runTest {
        val endpoint = Endpoint.get("fail").errors(Status.NotFound, Status.Conflict).returns(Status.NoContent)
        val failure = IllegalStateException("handler failed")
        val route = endpoint.server { yield(); throw failure }
        assertSame(failure, assertFailsWith<IllegalStateException> { route.handle(Request(Method.GET, ["fail"])) })
        val cancelled = endpoint.server { yield(); throw CancellationException("cancelled") }
        assertFailsWith<CancellationException> { cancelled.handle(Request(Method.GET, ["fail"])) }
    }

    @Test fun `scoped clients close streams after early collection`() = runTest {
        var closed = false
        val endpoint = Endpoint.get("stream").errors(Status.NotFound, Status.Conflict).returns(ok(json.lines<Int>()))
        val http = HttpClient { Response(Status.Ok, ["Content-Type" to "application/x-ndjson"], Content(flow {
            try {
                emit("1\n".encodeToByteString())
                yield()
                emit("2\n".encodeToByteString())
            } finally { closed = true }
        })) }
        assertFailsWith<IllegalStateException> { endpoint.client(http) }
        recover({ recover({
            assertEquals([1], endpoint.streaming(http).call { it.take(1).toList() })
        }) { _: Status.NotFound -> fail("Not found") } }) { _: Status.Conflict -> fail("Conflict") }
        assertTrue(closed)
    }

    @Test fun `a raised stream is refused before it can escape its response scope`() = runTest {
        val endpoint = Endpoint.get("streamed-error").errors(case(Status.NotFound, json.lines<Int>()))
            .returns(Status.NoContent)
        var sent = false
        val http = HttpClient { sent = true; Response(Status.NotFound) }
        val failure = assertFailsWith<IllegalStateException> {
            recover({ endpoint.streaming(http).call { it } }) { _: kotlinx.coroutines.flow.Flow<Int> -> Status.NoContent }
        }
        assertContains(failure.message.orEmpty(), "a raised error leaves the response scope")
        assertFalse(sent)
    }

    @Test fun `given fields retain independent errors and conditional responses`() = runTest {
        val endpoint = Endpoint.get("conditional").parameters { conditions() }
            .errors(Status.NotFound, Status.Conflict).returns(conditional(text())).given(Header.int("Version"))
        val route = endpoint.server { version, _ ->
            if (version == 0) raise(Status.NotFound)
            Conditional.PreconditionFailed
        }
        val call = endpoint.client(HttpClient(routes(route))) { 2 }
        recover({ recover({
            assertSame(Conditional.PreconditionFailed, call(Conditions()))
        }) { _: Status.NotFound -> fail("Not found") } }) { _: Status.Conflict -> fail("Conflict") }
    }

    @Test fun `duplicate statuses and multiple malformed handlers fail at declaration time`() {
        assertFailsWith<IllegalStateException> {
            Endpoint.secured(bearer).errors(Status.Unauthorized).get("x").errors(Status.Unauthorized).returns(Status.NoContent)
        }
        assertFailsWith<IllegalStateException> {
            Endpoint.get("x").errors(Status.NotFound, Status.Gone).errors(Status.NotFound).returns(Status.NoContent)
        }
        assertFailsWith<IllegalStateException> {
            errors(case(Status.NotFound).malformed { Status.NotFound }, case(Status.Gone).malformed { Status.Gone })
        }
    }
}
