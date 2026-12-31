@file:OptIn(ExperimentalWasmJsInterop::class, kotlin.js.ExperimentalJsExport::class)

import http.Endpoint
import http.Method.GET
import http.Path
import http.cloudflare.workerApp
import http.div
import http.ok
import http.routes
import http.server
import http.text

external interface Env : JsAny {
    val GREETING: String
}

// Endpoint
//   .get { "hello" / string("name") }
//   .ok(text())
val hello = Endpoint(
  GET,
  "hello" / Path.string("name"),
  ok(text())
)

@JsExport
fun worker() = workerApp<Env> { env ->
    routes(hello.server { name -> "${env.GREETING}, $name!" })
}

fun main() {}
