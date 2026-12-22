@file:OptIn(ExperimentalWasmJsInterop::class, kotlin.js.ExperimentalJsExport::class)

import http.Endpoint
import http.Method.DELETE
import http.Method.GET
import http.Method.POST
import http.Method.PUT
import http.Path
import http.Status
import http.case
import http.cloudflare.KvNamespace
import http.cloudflare.background
import http.cloudflare.delete
import http.cloudflare.get
import http.cloudflare.put
import http.cloudflare.workerApp
import http.div
import http.json
import http.lines
import http.noContent
import http.ok
import http.routes
import http.server
import http.text
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import kotlinx.serialization.Serializable

external interface Env : JsAny {
    val GREETING: String
    val NOTES: KvNamespace
}

@Serializable
data class Note(val id: String, val text: String)

private val hello = Endpoint(GET, "hello", ok(text()))
private val read = Endpoint(GET, "notes" / Path.string("id"), ok(text()), case(Status.NotFound))
private val write = Endpoint(PUT, "notes", noContent()) { json<Note>() }
private val remove = Endpoint(DELETE, "notes" / Path.string("id"), noContent())
private val later = Endpoint(POST, "later", noContent()) { json<Note>() }
private val shared = Endpoint(GET, "shared" / Path.string("id"), ok(text()))
private val locked = Endpoint(GET, "locked" / Path.string("id"), ok(text()))
private val ticks = Endpoint(GET, "ticks", ok(json.lines<Int>()))
private val hold = Endpoint(GET, "hold", ok(json.lines<Int>()))
private val fail = Endpoint(GET, "fail", ok(text()))

@JsExport
fun worker() = workerApp<Env> { env ->
    val ready = CompletableDeferred<Unit>()
    var arrivals = 0
    val lock = Mutex()
    routes(
        hello.server { env.GREETING },
        read.server { id -> env.NOTES.get(id) ?: raise(Unit) },
        write.server { (id, value) -> env.NOTES.put(id, value) },
        remove.server { id -> env.NOTES.delete(id) },
        later.server { (id, value) ->
            background {
                delay(150)
                env.NOTES.put(id, value)
            }
        },
        // Twelve requests on one isolate. Only the last one releases the first eleven.
        // Each waiter must be able to perform its own I/O after it resumes (issue 22).
        shared.server { id ->
            if (++arrivals == 12) ready.complete(Unit)
            ready.await()
            env.NOTES.get(id) ?: error("Missing note")
        },
        locked.server { id ->
            lock.withLock {
                delay(25)
                repeat(100) { yield() }
                env.NOTES.get(id) ?: error("Missing note")
            }
        },
        ticks.server {
            flow {
                emit(0)
                lock.withLock {
                    delay(30)
                    emit(1)
                }
                emit(2)
            }
        },
        // A client leaving early must release the same mutex used by /locked.
        hold.server {
            flow {
                lock.withLock {
                    var i = 0
                    while (true) {
                        emit(i++)
                        delay(15)
                    }
                }
            }
        },
        fail.server { error("Deliberate handler failure") },
    )
}

fun main() {}
