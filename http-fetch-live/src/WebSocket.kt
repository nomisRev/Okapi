@file:OptIn(ExperimentalWasmJsInterop::class)

import arrow.fx.coroutines.resourceScope
import http.Content
import http.HttpHandler
import http.Response
import http.Status
import http.engine.TestCertificates
import http.fetch.nodeServer
import http.webSocket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.await
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest

internal fun nodeWebSockets(): TestResult = runTest {
    resourceScope {
        val stopped = CompletableDeferred<Unit>()
        val echo: HttpHandler = { request ->
            when (request.path.singleOrNull()) {
                "echo" -> webSocket { while (true) send(receive() ?: break) }
                "wait" -> webSocket {
                    try {
                        awaitCancellation()
                    } finally {
                        stopped.complete(Unit)
                    }
                }
                "method" -> Response(Status.Ok, body = Content(request.method.name))
                else -> Response(Status.Unauthorized, body = Content("refused"))
            }
        }
        val server = nodeServer(echo, host = "127.0.0.1", webSockets = true)
        val secure = nodeServer(echo, host = "127.0.0.1", webSockets = true, tls = TestCertificates.localhost)
        exercise(server.port.number, secure.port.number, TestCertificates.authority).await()
        stopped.await()
    }
}
