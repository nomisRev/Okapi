package http.netty

import arrow.fx.coroutines.resourceScope
import http.Content
import http.HeaderName
import http.HttpHandler
import http.Method.DELETE
import http.Method.PUT
import http.Origin
import http.Response
import http.Status
import http.cors
import kotlinx.io.bytestring.encodeToByteString
import http.with
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * [cors] as a browser reads it: a page served on one port calls an API on another, in headless Chrome, which enforces the
 * CORS protocol itself. Each call prints what the page could read, or `failed` when the browser refused it.
 *
 * Chrome is the one that the wasmJs tests run in. It is found in `CHROME_BIN`, at its place on macOS, or as `google-chrome`,
 * `chromium` or `chromium-browser` on the `PATH`; without it the test fails, and says so.
 */
class CorsBrowserTest {
    @Test
    fun `a page of another origin reads what cors allows and nothing else`() = runBlocking(Dispatchers.Default) {
        withTimeout(60.seconds) {
            resourceScope {
                val reached = ConcurrentLinkedQueue<String>()
                val api: HttpHandler = { request ->
                    reached += "${request.method.name} /${request.path.joinToString("/")}"
                    when (request.path.lastOrNull()) {
                        "self" -> Response(Status.Ok, [HeaderName.ContentType to "text/html"], Content.Bytes(own.encodeToByteString()))
                        "denied" -> Response(Status.Unauthorized, [HeaderName.WwwAuthenticate to "Bearer"], Content.Bytes("no".encodeToByteString()))
                        else -> Response(Status.Ok, ["X-Total" to "3", "X-Hidden" to "4"], Content.Bytes("ok".encodeToByteString()))
                    }
                }
                // The page's origin is known only once its server listens, and the API's servers need it: the page is a
                // handler that reads the API's port when it is asked for, after both listen.
                var apiPort = 0
                val page = nettyServer({ Response(Status.Ok, [HeaderName.ContentType to "text/html"], Content.Bytes(page(apiPort).encodeToByteString())) }, host = "127.0.0.1")
                val pageOrigin = Origin("http://127.0.0.1:${page.port.number}")
                val allowing = api.with(cors(origins = [pageOrigin], methods = [PUT], headers = ["X-Trace"], exposed = ["X-Total"], credentials = true))
                val other = api.with(cors(origins = [Origin("http://127.0.0.1:1")]))
                val server = nettyServer({ request -> if (request.path.firstOrNull() == "other") other(request) else allowing(request) }, host = "127.0.0.1")
                apiPort = server.port.number

                val read = withContext(Dispatchers.IO) { chrome("http://127.0.0.1:${page.port.number}/") }
                assertEquals(
                    listOf(
                        "get 200 ok total=3 hidden=null",
                        "denied 401 no",
                        "put 200 ok",
                        "credentialed 200 ok",
                        "delete failed",
                        "header failed",
                        "other failed",
                        "other-put failed",
                        "other-post failed",
                    ),
                    read,
                )
                // A refused preflight reaches no handler, and neither does a refused request: a form's POST is sent without a preflight.
                assertEquals(setOf("GET /a/users", "GET /a/denied", "PUT /a/users", "PUT /a/credentialed"), reached.toSet())

                // A page of the API's own origin is no cross-origin page: its POST, which says `Origin`, is served by routes
                // whose cors allows no origin of this server.
                reached.clear()
                assertEquals(listOf("own 200 ok"), withContext(Dispatchers.IO) { chrome("http://127.0.0.1:$apiPort/other/self") })
                assertEquals(setOf("GET /other/self", "POST /other/users"), reached.toSet())
            }
        }
    }

    private val own = """
        <html><body><pre id="out">waiting</pre><script>
        fetch('/other/users', { method: 'POST', body: 'x' })
          .then(async r => 'own ' + r.status + ' ' + await r.text(), () => 'own failed')
          .then(line => { document.getElementById('out').textContent = line; });
        </script></body></html>
    """.trimIndent()

    private fun page(apiPort: Int): String = """
        <html><body><pre id="out">waiting</pre><script>
        const api = 'http://127.0.0.1:$apiPort';
        const call = async (name, path, init) => {
          try {
            const r = await fetch(api + path, init);
            const text = await r.text();
            return name + ' ' + r.status + ' ' + text + (name === 'get' ? ' total=' + r.headers.get('X-Total') + ' hidden=' + r.headers.get('X-Hidden') : '');
          } catch (e) { return name + ' failed'; }
        };
        Promise.all([
          call('get', '/a/users'),
          call('denied', '/a/denied'),
          call('put', '/a/users', { method: 'PUT', headers: { 'X-Trace': 't1' } }),
          call('credentialed', '/a/credentialed', { method: 'PUT', credentials: 'include' }),
          call('delete', '/a/users', { method: 'DELETE' }),
          call('header', '/a/users', { method: 'PUT', headers: { 'X-Other': '1' } }),
          call('other', '/other/users'),
          call('other-put', '/other/users', { method: 'PUT' }),
          call('other-post', '/other/users', { method: 'POST', body: 'x' }),
        ]).then(lines => { document.getElementById('out').textContent = lines.join('\n'); });
        </script></body></html>
    """.trimIndent()

    /** The lines that the page at [url] wrote, after Chrome ran it. */
    private fun chrome(url: String): List<String> {
        val profile = Files.createTempDirectory("cors-chrome").toFile()
        try {
            val process = ProcessBuilder(
                chromeBinary(), "--headless=new", "--disable-gpu", "--no-first-run", "--no-default-browser-check",
                "--user-data-dir=${profile.absolutePath}", "--virtual-time-budget=10000", "--dump-dom", url,
            ).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            val dom = process.inputStream.bufferedReader().readText()
            check(process.waitFor(30, TimeUnit.SECONDS)) { "Chrome did not end." }
            val out = Regex("""<pre id="out">(.*?)</pre>""", RegexOption.DOT_MATCHES_ALL).find(dom)?.groupValues?.get(1)
                ?: error("Chrome wrote no page: $dom")
            return out.lines()
        } finally {
            profile.deleteRecursively()
        }
    }

    private fun chromeBinary(): String {
        System.getenv("CHROME_BIN")?.let { return it }
        val mac = "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
        if (File(mac).canExecute()) return mac
        val path = System.getenv("PATH").orEmpty().split(File.pathSeparator)
        for (name in listOf("google-chrome", "chromium", "chromium-browser")) {
            path.map { File(it, name) }.firstOrNull { it.canExecute() }?.let { return it.path }
        }
        error("This test needs Chrome, as the wasmJs tests do: set CHROME_BIN, or put google-chrome or chromium on the PATH.")
    }
}
