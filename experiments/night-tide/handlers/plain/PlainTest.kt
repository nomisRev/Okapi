package tickets

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import http.*
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlinx.serialization.json.jsonObject
import kotlinx.coroutines.runBlocking
import kotlin.test.*

private val ada = OfficeToken("Ada")
private val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }

private suspend fun OrdersClient.code(key: Int): Int =
    attempt({ confirm(key); Status.NoContent.code }, { s: Status -> s.code })

private suspend fun OrdersClient.mixed(key: Int) =
    attempt({ confirm(key) }, { s: Status -> s.code })

class PlainTest {
    @Test
    fun `a broad callback handles either status and Unit stays Unit`() = runBlocking {
        var status: Status = Status.NoContent
        val client = Orders.client(HttpClient { Response(status) }).with(ada)
        for (code in listOf(Status.NoContent, Status.Unauthorized, Status.NotFound)) {
            status = code
            assertEquals(code.code, client.code(1))
            val result: Status = attempt({ client.confirm(1); Status.NoContent }, { s: Status -> s })
            assertSame(code, result)
            val mixed = client.mixed(1)
            assertEquals<Any>(if (code == Status.NoContent) Unit else code.code, mixed)
        }
    }

    @Test
    fun `a handler can reject credentials and the server still challenges`() = runBlocking {
        var entered = 0
        val proxy = routes(Orders.confirm.server(auth) { _, key ->
            entered++
            when (key) {
                1 -> raise(Status.Unauthorized)
                2 -> raise(Status.NotFound)
                else -> Unit
            }
        })
        val request = Orders.confirm.encode(1, ada)
        val missing = proxy(request.copy(headers = Headers.Empty))
        assertEquals(Status.Unauthorized, missing.status)
        assertEquals(0, entered)
        assertEquals("Bearer", missing.headers["WWW-Authenticate"])
        val rejected = proxy(request)
        assertEquals(Status.Unauthorized, rejected.status)
        assertContains(rejected.headers["WWW-Authenticate"].orEmpty(), "invalid_token")
        assertEquals(1, entered)
        assertEquals(Status.NotFound, proxy(Orders.confirm.encode(2, ada)).status)
    }
}

private typealias PairCall = suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>) (Int) -> Unit
private typealias TripleCall = suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Status.Conflict>) (Int) -> Unit

context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>)
private fun checkKey(key: Int) {
    if (key == 1) raise(Status.Unauthorized)
    if (key == 2) raise(Status.NotFound)
}

context(_: Raise<Status.Unauthorized>)
private suspend fun OrdersClient.exists(key: Int): Boolean =
    attempt({ confirm(key); true }, { _: Status.NotFound -> false })

class CompositionTest {
    @Test
    fun `chained and comma spellings preserve types through KSP and real routing`() = runBlocking {
        val server = routes(
            Orders.chained.server { key -> checkKey(key) },
            Orders.together.server { key -> checkKey(key) },
            Orders.confirm.server(auth) { _, key -> checkKey(key) },
            Orders.securePair.server(auth) { _, key ->
                checkKey(key)
                if (key == 3) raise(Status.Conflict)
            },
            Orders.secureChain.server(auth) { _, key ->
                checkKey(key)
                if (key == 3) raise(Status.Conflict)
            },
        )
        val public = Orders.client(HttpClient(server))
        val signed = public.with(ada)
        val pairs: List<PairCall> = listOf(public.chained, public.together, signed.confirm)
        val triples: List<TripleCall> = listOf(signed.secureChain, signed.securePair)
        for (call in pairs) {
            for ([key, expected] in listOf(204, 401, 404).withIndex()) {
                assertEquals(expected, attempt({ call(key); 204 }, { s: Status -> s.code }))
            }
        }
        for (call in triples) {
            for ([key, expected] in listOf(204, 401, 404, 409).withIndex()) {
                assertEquals(expected, attempt({ call(key); 204 }, { s: Status -> s.code }))
            }
        }
        for ([key, expected] in listOf("found", "login", "missing").withIndex()) {
            val result = attempt(
                { if (signed.exists(key)) "found" else "missing" },
                { _: Status.Unauthorized -> "login" },
            )
            assertEquals(expected, result)
        }
    }

    @Test
    fun `a broad handler only recovers declared errors`() = runBlocking<Unit> {
        val unexpected = Orders.client(HttpClient { Response(Status.Conflict) }).with(ada)
        assertEquals(Status.Conflict, assertFailsWith<UnexpectedStatus> { unexpected.code(1) }.status)
        val boom = IllegalStateException("transport")
        val failed = Orders.client(HttpClient { throw boom }).with(ada)
        assertEquals("transport", assertFailsWith<IllegalStateException> { failed.code(1) }.message)
    }

    @Test
    fun `OpenAPI preserves the security boundary and all response codes`() {
        val paths = openApi(ApiInfo("Orders", "1"), Orders.operations).getValue("paths").jsonObject
        fun operation(name: String) = paths.getValue("/$name/{key}").jsonObject.getValue("post").jsonObject
        val public = operation("chained")
        val secured = operation("secure-chain")
        assertEquals(public["responses"], operation("together")["responses"])
        assertEquals(secured["responses"], operation("secure-pair")["responses"])
        assertEquals(setOf("204", "401", "404"), public.getValue("responses").jsonObject.keys)
        // The secured operation also advertises malformed credentials.
        assertEquals(setOf("204", "400", "401", "404", "409"), secured.getValue("responses").jsonObject.keys)
        assertFalse("security" in public)
        assertTrue("security" in secured)
    }

    @Test
    fun `wire collisions fail with either spelling and across auth and business`() {
        assertFailsWith<IllegalStateException> {
            Endpoint.get("a").errors(Status.NotFound).errors(Status.NotFound)
        }
        assertFailsWith<IllegalStateException> {
            Endpoint.get("b").errors(Status.NotFound, Status.NotFound)
        }
        assertFailsWith<IllegalStateException> {
            Endpoint.secured(bearer).errors(Status.Unauthorized)
                .get("c").errors(Status.Unauthorized).returns(Status.NoContent)
        }
    }
}

class PlainBoundaryTest {
    @Test
    fun `a broad status callback can deliberately recover an upstream 401`() = runBlocking {
        val remote = Orders.client(HttpClient { Response(Status.Unauthorized) }).with(ada)
        val seen = mutableListOf<Status>()
        val server = routes(Orders.confirm.server(auth) { _, key ->
            attempt({ remote.confirm(key) }, { s: Status -> seen.add(s); Unit })
        })
        val request = Orders.confirm.encode(1, ada)
        assertEquals(Status.Unauthorized, server(request.copy(headers = Headers.Empty)).status)
        assertTrue(seen.isEmpty())
        assertEquals(Status.NoContent, server(request).status)
        assertEquals(listOf<Status>(Status.Unauthorized), seen)
    }

    @Test
    fun `same payload type still silently collapses when a caller supplies just one context`() = runBlocking {
        val ambiguous = Endpoint.secured(bearer).errors(case(Status.Unauthorized))
            .post { "unsafe" / int("key") }.errors(case(Status.NotFound)).returns(Status.NoContent)
        val remote = ambiguous.client(HttpClient { Response(Status.Unauthorized) }.with(bearer) { ada })
        val downstream = Endpoint.post { "proxy" / int("key") }
            .errors(case(Status.NotFound)).returns(Status.NoContent)
        val proxy = routes(downstream.server { key -> remote(key) })
        assertEquals(Status.NotFound, proxy(downstream.encode(1)).status)
    }
}
