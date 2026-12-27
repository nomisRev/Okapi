# Consume the WASI adapter from Maven

On macOS arm64 run `./kotlin do testWasiConsumer` from the repository root.
Use the [component build prerequisites](../wasi-http/README.md#run).
This app needs only host Cargo for WIT generation. Publishing the full
`http` module also builds its macOS target.

The [test](../../tools/wasi-package/consumer.py) publishes `http`, `wasi-bindings`,
`wasi-dispatcher` and `http-wasi` into an empty temporary Maven repository.
It deletes the producer project before compiling [the app](app/src/Main.kt).
Its [module](app/module.yaml) declares just `local.typedhttp:http-wasi:0.0.1`.
Those coordinates are private to the test.

The app supplies the component export. Packaging still uses the shared HTTP
WIT world and the repository's tools. Wasmtime serves a request to
`/hello?name=Ren%C3%A9` and the suspended handler must reply with `Hello René`.
The temporary repository is removed and the validated component remains at
`build/wasi-http/consumer.wasm`.
