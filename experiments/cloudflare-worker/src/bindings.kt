@file:OptIn(ExperimentalWasmJsInterop::class)

import http.Endpoint
import http.HttpHandler
import http.Method.GET
import http.Method.PUT
import http.Path
import http.Status
import http.case
import http.div
import http.json
import http.ok
import http.routes
import http.server
import http.text
import kotlin.js.Promise
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable

// The bindings of this Worker, as `wrangler.toml` declares them. The user writes these, as for any JavaScript API.

external interface KvNamespace : JsAny {
    fun get(key: String): Promise<JsString?>
    fun put(key: String, value: String): Promise<JsAny?>
}

external interface Env : JsAny {
    /** A variable of `[vars]`, or a secret: a string. */
    val GREETING: String
    val NOTES: KvNamespace
}

/** A typed store over the binding: the API does not see `JsAny`. */
class Notes(private val kv: KvNamespace) {
    suspend fun get(id: String): String? = kv.get(id).await<JsString?>()?.toString()
    suspend fun put(id: String, text: String) { kv.put(id, text).await<JsAny?>() }
}

val greeting = Endpoint(GET, "greeting", ok(text()))
val readNote = Endpoint(GET, "notes" / Path.string("id"), ok(text()), case(Status.NotFound))
@Serializable
data class Note(val id: String, val text: String)

val writeNote = Endpoint(PUT, "notes", ok(text())) { json<Note>() }

/** The app is a function of what it needs, as `example.app(issuer)` is: here a greeting and a store. */
fun notes(hello: String, notes: Notes, afterResponse: AfterResponse): HttpHandler = routes(
    readNote.server { id -> notes.get(id) ?: raise(Status.NotFound) },
    writeNote.server { [id, text] ->
        notes.put(id, text)
        // After the response: the platform keeps the Worker for it, through `ctx.waitUntil`.
        afterResponse { delay(300); println("after the response: note $id has ${text.length} characters") }
        "saved"
    },
    greeting.server { hello },
)

private val serveNotes = worker<Env> { env, afterResponse -> notes(env.GREETING, Notes(env.NOTES), afterResponse) }

@JsExport
fun serveWorker(request: JsAny, env: Env, ctx: ExecutionContext): Promise<JsAny?> = serveNotes(request, env, ctx)
