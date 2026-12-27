package impl

import http.*
import kotlinx.coroutines.delay

private val hello = Endpoint(Method.GET, "hello", ok(text())) { Query.string("name") }

val app = routes(
    hello.server { name ->
        delay(1)
        "Hello $name"
    },
)
