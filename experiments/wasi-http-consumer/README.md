# Consume the WASI adapter from Maven

## Try an independent project

On macOS arm64 run `./kotlin do exportWasi`. Extract
`build/wasi-http/wasi-example.zip` outside the checkout and follow
[the included instructions](../../tools/wasi-package/example.md). The archive
contains the application, the Toolchain wrappers, a local Maven repository
and the packaging plugin. The consumer needs Python 3.9+, curl and network
access on first use. Only the producer needs Cargo to generate bindings.
Run `python3 package.py` in the extracted directory (`python package.py` on
Windows). The launcher selects the bundled Maven repository and gives the
JVM, Gradle and Kotlin dependency resolver a private home for this example.
Use a new directory for each export so fixed local versions cannot collide.

## Use the plugin in another Toolchain project

Run `./kotlin do packageWasiPlugin` on the producer. Extract
`build/wasi-http/wasi-component.zip` beside the consumer's `project.yaml`.
Keep the directory name `wasi-component`. Register it in both `modules` and
`plugins` as in [project.yaml](project.yaml). Enable it in the application's
[module.yaml](app/module.yaml) and supply the matching HTTP libraries from
Maven. The plugin archive contains the resolved HTTP WIT world, source and
tool checksums. The [application](app/src/Main.kt) supplies only its routes.
The plugin contributes a generated Kotlin source file to the build. Its
default handler is `impl.app`. See [handler configuration](../../http-wasi/README.md#a-component)
for other packages, property names and custom request buffering.

Run `./kotlin do packageWasi` in the consumer project. The command builds
`build/wasi-http/<module>.wasm` with the project's own Toolchain wrapper.
The [source plugin](../../tools/wasi-package/plugin) is local because
[Toolchain plugin publication](https://kotlin-toolchain.org/latest/user-guide/plugins/overview/#missing-functionality)
is still planned. Toolchain 0.15 has no [linked Wasm reference](https://kotlin-toolchain.org/latest/user-guide/plugins/topics/references/),
so the plugin invokes `build` with a separate build directory.

## Verify the consumer

On macOS arm64 run `./kotlin do testWasiConsumer` from the repository root.
Use the [component build prerequisites](../wasi-http/README.md#run).
Publishing the full `http` module also builds its macOS target.

The [test](../../tools/wasi-package/consumer.py) publishes `http`, `wasi-bindings`,
`wasi-dispatcher` and `http-wasi` twice, each time with a fresh producer
project and an empty Maven repository. It validates the POMs, Gradle module
metadata, WASI dependencies and KLIB checksums, then compares the SHA-256
digests of the two complete ZIPs. ZIP entries use fixed timestamps and modes.
The pinned example omits Maven's timestamped local resolver bookkeeping.

The test extracts the ZIP outside the checkout, removes the transitive
`wasi-bindings` KLIB and requires a resolution failure naming that file.
It restores the KLIB and runs the same `package.py` as the exported example.
Its [module](app/module.yaml) declares just `local.typedhttp:http-wasi:0.0.1`.
Those coordinates are private to the example.

Wasmtime serves a request to
`/hello?name=Ren%C3%A9` and the suspended handler must reply with `Hello René`.
The test then changes only the plugin's `handler` setting and rebuilds
without cleaning. The same request must reach the other handler and return
`Shop`. Neither build may write to the application module.
The temporary repository is removed and the validated component remains at
`build/wasi-http/consumer.wasm`.
