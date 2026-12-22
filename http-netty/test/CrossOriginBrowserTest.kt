package http.netty

import arrow.fx.coroutines.resourceScope
import http.Content
import http.HeaderName
import http.HttpHandler
import http.Response
import http.Status
import http.crossOriginProtection
import http.with
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.encodeToByteString

/**
 * [crossOriginProtection] with what Chrome sends: a page of another origin posts a form to the API, which must not reach the
 * handler, and a page of the API's own origin posts one under `Referrer-Policy: no-referrer`, which says `Origin: null`, and
 * must. Chrome is found as [Chrome] says.
 */
class CrossOriginBrowserTest {
    @Test
    fun `a form of another origin reaches no handler and one of the same origin does`() = runBlocking(Dispatchers.Default) {
        withTimeout(60.seconds) {
            resourceScope {
                val reached = ConcurrentLinkedQueue<String>()
                var apiPort = 0
                val api: HttpHandler = { request ->
                    when (request.path.lastOrNull()) {
                        "page" -> html(page("", "no-referrer"), referrerPolicy = "no-referrer")
                        "submit" -> {
                            reached += "${request.method.name} /${request.path.joinToString("/")} ${request.headers[HeaderName.SecFetchSite]} ${request.headers[HeaderName.Origin]}"
                            Response(Status.Ok, body = Content.Bytes("ok".encodeToByteString()))
                        }
                        else -> Response(Status.NotFound)
                    }
                }
                val server = nettyServer(api.with(crossOriginProtection()), host = "127.0.0.1")
                apiPort = server.port.number
                val other = nettyServer({ html(page("http://127.0.0.1:$apiPort", "other")) }, host = "127.0.0.1")

                // A form of another site, the forgery that the middleware is for.
                assertEquals(listOf("other sent"), withContext(Dispatchers.IO) { Chrome.run("http://127.0.0.1:${other.port.number}/") })
                assertEquals(emptyList(), reached.toList())

                assertEquals(listOf("no-referrer sent"), withContext(Dispatchers.IO) { Chrome.run("http://127.0.0.1:$apiPort/page") })
                assertEquals(listOf("POST /submit same-origin null"), reached.toList())
            }
        }
    }

    private fun html(text: String, referrerPolicy: String? = null): Response = Response(
        Status.Ok,
        if (referrerPolicy == null) [HeaderName.ContentType to "text/html"] else [HeaderName.ContentType to "text/html", "Referrer-Policy" to referrerPolicy],
        Content.Bytes(text.encodeToByteString()),
    )

    /** A page that submits a form to [api]`/submit` into a frame, and writes [name] when the frame has the answer. */
    private fun page(api: String, name: String): String = """
        <html><body><pre id="out">waiting</pre>
        <form id="form" method="post" action="$api/submit" target="answer"><input name="a" value="1"></form>
        <iframe name="answer"></iframe>
        <script>
        const frame = document.querySelector('iframe');
        frame.addEventListener('load', () => { document.getElementById('out').textContent = '$name sent'; });
        document.getElementById('form').submit();
        </script></body></html>
    """.trimIndent()
}
