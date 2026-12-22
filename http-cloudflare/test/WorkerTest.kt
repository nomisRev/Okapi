@file:OptIn(ExperimentalWasmJsInterop::class)

package http.cloudflare

import http.Endpoint
import http.Method.GET
import http.ok
import http.routes
import http.server
import http.text
import kotlin.js.Promise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.await
import kotlinx.coroutines.test.runTest

private external interface Env : JsAny {
    val greeting: String
}

private fun env(greeting: String): Env = js("({ greeting })")
private fun request(): JsAny = js("new Request('https://worker.example/hello')")
private fun body(response: JsAny): Promise<JsString> = js("response.text()")
private fun context(): ExecutionContext = js("({ tasks: [], waitUntil(p) { this.tasks.push(p) } })")
private fun tasks(ctx: ExecutionContext): Int = js("ctx.tasks.length")
private fun join(ctx: ExecutionContext): Promise<JsAny?> = js("Promise.all(ctx.tasks)")

private val hello = Endpoint(GET, "hello", ok(text()))

private suspend fun Worker.call(env: Env, ctx: ExecutionContext = context()): String {
    val response = fetch(request(), env, ctx).await<JsAny?>()
    return body(checkNotNull(response)).await<JsString>().toString()
}

class WorkerTest {
    @Test fun reusesRoutesUntilTheBindingsChange() = runTest {
        var builds = 0
        val app = workerApp<Env> { env ->
            builds++
            routes(hello.server { env.greeting })
        }
        val first = env("first")
        assertEquals("first", app.call(first))
        assertEquals("first", app.call(first))
        assertEquals(1, builds)
        assertEquals("second", app.call(env("second")))
        assertEquals(2, builds)
    }

    @Test fun waitUntilBelongsToTheCurrentRequestAndDoesNotHoldItsResponse() = runTest {
        val gate = CompletableDeferred<Unit>()
        var completed = 0
        val app = workerApp {
            routes(hello.server {
                background { gate.await(); completed++ }
                "sent"
            })
        }
        val env = env("same")
        val first = context()
        val second = context()
        assertEquals("sent", app.call(env, first))
        assertEquals("sent", app.call(env, second))
        assertFalse(gate.isCompleted)
        assertEquals(0, completed)
        assertEquals(1, tasks(first))
        assertEquals(1, tasks(second))
        gate.complete(Unit)
        join(first).await<JsAny?>()
        join(second).await<JsAny?>()
        assertEquals(2, completed)
    }

    @Test fun backgroundRequiresAnInvocation() = runTest {
        assertFailsWith<IllegalStateException> { background {} }
    }
}
