package http.netty

import arrow.fx.coroutines.resourceScope
import http.Content
import http.HeaderName
import http.HttpHandler
import http.Response
import http.Status
import http.Method.PUT
import http.Middleware
import http.Origin
import http.cors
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
                        "plain" -> html(page("", "plain"))
                        "submit" -> {
                            reached += "${request.method.name} /${request.path.joinToString("/")} ${request.headers[HeaderName.SecFetchSite]} ${request.headers[HeaderName.Origin]}"
                            Response(Status.Ok, body = Content.Bytes("ok".encodeToByteString()))
                        }
                        else -> Response(Status.NotFound)
                    }
                }
                // What arrives, before the protection: a refused request is in [sent] and not in [reached].
                val sent = ConcurrentLinkedQueue<String>()
                val seen: Middleware = { next -> { request -> if (request.path.lastOrNull() == "submit") sent += "${request.headers[HeaderName.Origin]}"; next(request) } }
                val server = nettyServer(api.with(seen, crossOriginProtection()), host = "127.0.0.1")
                apiPort = server.port.number
                val other = nettyServer({ html(page("http://127.0.0.1:$apiPort", "other")) }, host = "127.0.0.1")

                // A form of another site, the forgery that the middleware is for.
                assertEquals(listOf("other sent"), withContext(Dispatchers.IO) { Chrome.run("http://127.0.0.1:${other.port.number}/") })
                assertEquals(emptyList(), reached.toList())

                assertEquals(listOf("no-referrer sent"), withContext(Dispatchers.IO) { Chrome.run("http://127.0.0.1:$apiPort/page") })
                assertEquals(listOf("POST /submit same-origin null"), reached.toList())

                // Plain http on a host that is not localhost: Chrome sends no Sec-Fetch-Site (Fetch Metadata, 3), and Origin
                // decides. A form of the same origin says it and goes through; under no-referrer it says null and is refused,
                // as in Go; a page of another host is refused.
                reached.clear()
                val names = "--host-resolver-rules=MAP *.test 127.0.0.1"
                assertEquals(listOf("plain sent"), withContext(Dispatchers.IO) { Chrome.run("http://api.test:$apiPort/plain", names) })
                assertEquals(listOf("POST /submit null http://api.test:$apiPort"), reached.toList())
                assertEquals(listOf("no-referrer sent"), withContext(Dispatchers.IO) { Chrome.run("http://api.test:$apiPort/page", names) })
                // Chrome fires no load for this frame, so what reached the server is the answer.
                val far = nettyServer({ html(page("http://api.test:$apiPort", "other")) }, host = "127.0.0.1")
                withContext(Dispatchers.IO) { Chrome.run("http://other.test:${far.port.number}/", names) }
                assertEquals("http://other.test:${far.port.number}", sent.last())
                assertEquals(1, reached.size)
            }
        }
    }

    @Test
    fun `an origin that cors lets write is refused unless it is trusted too`() = runBlocking(Dispatchers.Default) {
        withTimeout(60.seconds) {
            resourceScope {
                var apiPort = 0
                val page = nettyServer({
                    html(
                        """
                        <html><body><pre id="out">waiting</pre><script>
                        const put = (name) => fetch('http://127.0.0.1:$apiPort/' + name, { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: '{}' })
                          .then(async r => name + ' ' + r.status + ' ' + await r.text(), () => name + ' failed');
                        Promise.all([put('apart'), put('trusted')]).then(lines => { document.getElementById('out').textContent = lines.join('\n'); });
                        </script></body></html>
                        """.trimIndent(),
                    )
                }, host = "127.0.0.1")
                val app = Origin("http://127.0.0.1:${page.port.number}")
                val ok: HttpHandler = { Response(Status.Ok, body = Content.Bytes("ok".encodeToByteString())) }
                val writes = cors(origins = [app], methods = [PUT], headers = [HeaderName.ContentType])
                val apart = ok.with(writes, crossOriginProtection())
                val trusted = ok.with(writes, crossOriginProtection(trusted = [app]))
                val server = nettyServer({ request -> if (request.path.firstOrNull() == "trusted") trusted(request) else apart(request) }, host = "127.0.0.1")
                apiPort = server.port.number
                assertEquals(
                    listOf("apart 403 A cross-origin request, as Sec-Fetch-Site says.", "trusted 200 ok"),
                    withContext(Dispatchers.IO) { Chrome.run("http://127.0.0.1:${page.port.number}/") },
                )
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
