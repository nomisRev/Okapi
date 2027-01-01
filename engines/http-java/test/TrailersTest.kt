package http.java

import http.Content
import http.ConnectionFailed
import http.Method
import http.Request
import http.Response
import http.Status
import http.decodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest

class JavaTrailersTest {
    @Test
    fun `the body is readable but trailers are explicitly unavailable`() = runTest {
        JavaEngineTest().served({ Response(Status.Ok, body = Content("hello")) }) { client ->
            val response = client(Request(Method.GET, ["download"]))
            assertEquals("hello", response.body.decodeToString())
            assertFailsWith<UnsupportedOperationException> { response.trailers.await() }
        }
    }

    @Test
    fun `the JDK rejects HTTP1 trailer fields`() = runTest {
        JavaEngineTest().served({ Response(Status.Ok, body = Content("hello"), trailers = ["X-End" to { "yes" }]) }) { client ->
            assertFailsWith<ConnectionFailed> { client(Request(Method.GET, ["download"])) }
        }
    }

    @Test
    fun `HTTP2 trailer fields do not prevent reading the body`() = runTest {
        JavaHttp2Test().served({ Response(Status.Ok, body = Content("hello"), trailers = ["X-End" to { "yes" }]) }) { client ->
            val response = client(Request(Method.GET, ["download"]))
            assertEquals("hello", response.body.decodeToString())
            assertFailsWith<UnsupportedOperationException> { response.trailers.await() }
        }
    }
}
