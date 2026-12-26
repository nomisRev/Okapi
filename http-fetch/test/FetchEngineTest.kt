@file:OptIn(ExperimentalWasmJsInterop::class)

package http.fetch

import http.Connection
import http.ConnectionFailed
import http.Content
import http.HttpClient
import http.HttpHandler
import http.Method.GET
import http.Method.HEAD
import http.Origin
import http.Request
import http.Response
import http.Security
import http.Status
import http.WebSocketCredential
import http.WebSocketEndpoint
import http.client
import http.connection
import http.decodeToString
import http.engine.EndpointsContract
import http.engine.EngineContract
import kotlin.coroutines.CoroutineContext
import kotlin.js.Promise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.io.bytestring.encodeToByteString

/**
 * A `fetch` that calls [handler] and that has no network: what a binding to another service is on Cloudflare Workers.
 * The `Request` and the `Response` are the runtime's own, so everything of this engine is between the client and the handler but the network.
 * Like `fetch`, it gives up the body of the response when the request is aborted.
 */
private fun withoutNetwork(handler: (JsAny) -> Promise<JsAny?>): JsAny = js(
    """(async (url, init) => {
        const response = await handler(new Request(url, init));
        init.signal.addEventListener('abort', () => { if (response.body && !response.body.locked) response.body.cancel().catch(() => {}); });
        return response;
    })""",
)

/**
 * What a service binding of Cloudflare is: an object with a `fetch` method, which throws "Illegal invocation" when it is
 * called without the binding as its `this`.
 */
private fun binding(fetch: JsAny): JsAny = js(
    """(() => {
        const binding = { fetch(url, init) { if (this !== binding) throw new TypeError('Illegal invocation'); return fetch(url, init); } };
        return binding;
    })()""",
)

/** A `fetch` that answers as one does after it undid a coding: [text] as the body, and the headers that the server sent with the coded bytes. */
private fun decoded(text: String, coding: String, sent: Int): JsAny = js(
    """(async (url, init) => {
        const response = new Response(new TextEncoder().encode(text), { status: 200, headers: { 'content-type': 'text/plain' } });
        const headers = new Headers({ 'content-type': 'text/plain', 'content-encoding': coding, 'content-length': String(sent) });
        Object.defineProperty(response, 'headers', { value: headers });
        return response;
    })""",
)

private suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + context)
    try {
        return block(fetchClient("https://service.example", withoutNetwork(fetchHandler(scope, handler))))
    } finally {
        scope.cancel()
    }
}

/** The tests run in a browser, where nothing can listen. So the client is given the handler of the server as its `fetch`. */
class FetchEngineTest : EngineContract() {
    override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A =
        http.fetch.served(handler, context, block)

    @Test
    fun `a browser refuses a bound WebSocket before signing`() = runTest {
        val bearer = Security.bearer()
        val chat = WebSocketEndpoint("chat").secured(bearer)
        val client = fetchClient("https://example.com").sending(bearer, {
            WebSocketCredential("bound") { fail("signed a proof the browser cannot send") }
        }) { fail("HTTP request") }
        assertFailsWith<IllegalStateException> { chat.client(client) { fail("opened") } }
    }

    @Test
    fun `a function that a platform calls knows where the request was sent and not who is calling`() = runTest {
        val seen = CompletableDeferred<Pair<Connection?, Origin?>>()
        served({ request ->
            seen.complete(connection() to request.origin)
            Response(Status.NoContent)
        }) { http -> assertEquals(Status.NoContent, http(Request(GET, ["x"])).status) }
        assertEquals(null to Origin("https://service.example"), seen.await())
        assertEquals(true, seen.await().second?.secure)
    }

    @Test
    fun `a handler that fails ends neither the other exchanges nor the scope it was given`() = runTest {
        val reported = CompletableDeferred<Throwable>()
        // A job that is no supervisor: a child that fails would cancel it, and every exchange with it.
        val scope = CoroutineScope(Job() + Dispatchers.Default + CoroutineExceptionHandler { _, failure -> reported.complete(failure) })
        try {
            val http = fetchClient("https://service.example", fetch = withoutNetwork(fetchHandler(scope) { request ->
                if (request.path == ["fails"]) error("the handler failed") else Response(Status.NoContent)
            }))
            assertEquals(Status.InternalServerError, http(Request(GET, ["fails"])).status)
            assertEquals("the handler failed", reported.await().message)
            assertEquals(Status.NoContent, http(Request(GET, ["fine"])).status)
            assertTrue(scope.isActive)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a request that does not say where it goes is sent to the page or is refused`() = runTest {
        val seen = CompletableDeferred<Origin?>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val http = fetchClient(fetch = withoutNetwork(fetchHandler(scope) { request -> seen.complete(request.origin); Response(Status.NoContent) }))
            val page = pageOrigin()
            if (page == null) {
                assertTrue("origin" in assertFailsWith<IllegalArgumentException> { http(Request(GET, ["x"])) }.message!!)
            } else {
                assertEquals(Status.NoContent, http(Request(GET, ["x"])).status)
                assertEquals(Origin(page), seen.await())
            }
            // A request that says it is sent there, with or without a page.
            assertEquals(Status.NoContent, http(Request(GET, ["x"], origin = Origin("https://elsewhere.example:8443"))).status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a response that the runtime decoded does not say the length and the coding of what was sent`() = runTest {
        // What `fetch` hands over for a response with a coding: the bytes after the coding is undone, and the headers of before.
        val gzipped: JsAny = decoded("hello, hello, hello", "gzip", 39)
        val response = fetchClient("https://service.example", fetch = gzipped)(Request(GET, ["x"]))
        assertEquals(["text/plain"], response.headers.all("content-type"))
        assertFalse("content-encoding" in response.headers || "content-length" in response.headers)
        assertEquals("hello, hello, hello", response.body.decodeToString())
    }

    @Test
    fun `a service binding is a fetch for a client`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val http = fetchClient("https://service.example", fetch = binding(withoutNetwork(fetchHandler(scope) { Response(Status.NoContent) })))
            assertEquals(Status.NoContent, http(Request(GET, ["x"])).status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `what fetch cannot send is refused before it is sent`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            var called = 0
            val http = fetchClient("https://service.example", fetch = withoutNetwork(fetchHandler(scope) { called++; Response(Status.NoContent) }))
            // A URL removes them, and the request would go to `/secret`.
            for (segment in [".", ".."]) assertFailsWith<IllegalArgumentException>(segment) { http(Request(GET, ["files", segment, "secret"])) }
            for (method in [GET, HEAD]) {
                assertFailsWith<IllegalArgumentException>("$method") { http(Request(method, ["x"], body = Content("a body"))) }
                assertFailsWith<IllegalArgumentException>("$method") { http(Request(method, ["x"], body = Content(flowOf("a body".encodeToByteString())))) }
            }
            assertEquals(0, called)
            // Three dots, and dots in a longer segment, are nothing special to a URL.
            assertEquals(Status.NoContent, http(Request(GET, ["...", "../a"])).status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `nobody who listens is a connection that failed`() = runTest {
        // The `fetch` of the browser, and a port where nothing listens.
        withContext(Dispatchers.Default) { assertFailsWith<ConnectionFailed> { fetchClient("http://127.0.0.1:9")(Request(GET, ["x"])) } }
    }
}

class FetchEndpointsTest : EndpointsContract() {
    override suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A =
        http.fetch.served(handler, kotlin.coroutines.EmptyCoroutineContext, block)
}
