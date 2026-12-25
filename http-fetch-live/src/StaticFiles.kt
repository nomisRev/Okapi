@file:OptIn(ExperimentalWasmJsInterop::class)

import arrow.fx.coroutines.resourceScope
import http.HttpHandler
import http.Response
import http.Status
import http.fetch.nodeServer
import http.staticFiles
import http.with
import kotlin.js.Promise
import kotlin.uuid.Uuid
import kotlinx.coroutines.await
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.writeString

internal fun nodeFiles(): TestResult = runTest {
    val root = Path(SystemTemporaryDirectory, Uuid.random().toString())
    val file = Path(root, "index.html")
    SystemFileSystem.createDirectories(root)
    try {
        SystemFileSystem.sink(file).buffered().use { it.writeString("héllo".repeat(30000)) }
        resourceScope {
            val app: HttpHandler = { Response(Status.Accepted) }
            val server = nodeServer(app.with(staticFiles(["public"], root)), host = "127.0.0.1")
            checkFiles(server.port.number).await()
            Unit
        }
    } finally {
        SystemFileSystem.delete(file, mustExist = false)
        SystemFileSystem.delete(root)
    }
}

private fun checkFiles(port: Int): Promise<JsAny?> = js(
    """(async () => {
        const assert = await import('node:assert/strict');
        const base = 'http://127.0.0.1:' + port + '/public/';
        const page = await fetch(base + 'index.html');
        assert.equal(page.headers.get('content-type'), 'text/html');
        assert.equal(await page.text(), 'héllo'.repeat(30000));
        assert.equal((await fetch(base + 'missing')).status, 404);
    })()""",
)
