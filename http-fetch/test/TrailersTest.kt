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
