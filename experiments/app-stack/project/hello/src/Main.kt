package hello

import http.Endpoint
import http.Method.GET
import http.app.netty
import http.app.serverApp
import http.ok
import http.routes
import http.server
import http.text

val hello = Endpoint(GET, "hello", ok(text()))

fun main() = serverApp(netty()) { routes(hello.server { "Hello" }) }
