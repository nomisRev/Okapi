package impl

import bindings.IncomingHandler
import bindings.invokeHandle
import http.*
import http.wasi.wasiHandler
import kotlinx.coroutines.delay

private val hello = Endpoint(Method.GET, "hello", ok(text())) { Query.string("name") }
private val app = routes(
    hello.server { name ->
        delay(1)
        "Hello $name"
    },
)

object IncomingHandlerImpl : IncomingHandler by wasiHandler(app)

@OptIn(kotlin.wasm.ExperimentalWasmInterop::class)
@kotlin.wasm.WasmExport("wasi:http/incoming-handler@0.2.9#handle")
fun handle(request: Int, response: Int) = IncomingHandlerImpl.invokeHandle(request, response)
