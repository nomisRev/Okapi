package http.fetch

import http.Content
import http.Method
import http.Request
import http.Response
import http.Status
import http.decodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.test.runTest

class FetchTrailersTest {
    @Test
    fun `forwarding unavailable or captured empty trailers sends the body without an announcement`() = runTest {
        val upstream = http.HttpClient { Response(Status.Ok, body = Content("hello"), trailers = http.Trailers.received { http.Headers.Empty }) }
        val captured = upstream(Request(Method.GET, ["download"])).trailers
        for (trailers in [http.Trailers.Unavailable, captured]) {
            FetchEngineTest().served({ Response(Status.Ok, headers = ["Trailer" to "X-Old"], body = Content("hello"), trailers = trailers) },
                context = CoroutineExceptionHandler { _, _ -> }) { client ->
                val response = client(Request(Method.GET, ["download"]))
                assertEquals(Status.Ok, response.status)
                assertEquals("hello", response.body.decodeToString())
                assertEquals(null, response.headers["Trailer"])
            }
        }
    }

    @Test
    fun `the body is readable but trailers are explicitly unavailable`() = runTest {
        FetchEngineTest().served({ Response(Status.Ok, body = Content("hello")) }) { client ->
            val response = client(Request(Method.GET, ["download"]))
            assertEquals("hello", response.body.decodeToString())
            assertFailsWith<UnsupportedOperationException> { response.trailers.await() }
        }
    }

    @Test
    fun `sending trailers fails before the response is sent`() = runTest {
        val failed = CompletableDeferred<Throwable>()
        FetchEngineTest().served({ Response(Status.Ok, body = Content("hello"), trailers = ["X-End" to { error("not called") }]) },
            context = CoroutineExceptionHandler { _, failure -> failed.complete(failure) }) { client ->
            assertEquals(Status.InternalServerError, client(Request(Method.GET, ["download"])).status)
        }
        assertEquals(true, failed.await() is UnsupportedOperationException)
    }
}
