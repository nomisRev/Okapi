package impl

import bindings.invokeHandle

@OptIn(kotlin.wasm.ExperimentalWasmInterop::class)
@kotlin.wasm.WasmExport("wasi:http/incoming-handler@0.2.9#handle")
fun handle(request: Int, response: Int) = IncomingHandlerImpl.invokeHandle(request, response)
