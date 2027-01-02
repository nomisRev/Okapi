# Consume the WASI adapter from Maven

## Try an independent project

On macOS arm64 run `./kotlin do exportWasi`. Extract
`build/wasi-http/wasi-example.zip` outside the checkout and follow
[the included instructions](../../../../tools/wasi-package/example.md). The archive
contains the application, the Toolchain wrappers, a local Maven repository
and the packaging plugin. The consumer needs Python 3.9+, curl and network
access on first use. Only the producer needs Cargo to generate bindings.
Run `python3 package.py` in the extracted directory (`python package.py` on
Windows). The launcher selects the bundled Maven repository and gives the
JVM, Gradle and Kotlin dependency resolver a private home for this example.
Use a new directory for each export so fixed local versions cannot collide.

## Try a protected endpoint

Use Rust 1.92.0 from rustup on the producer. Install its `wasm32-wasip2`
target with `rustup target add wasm32-wasip2`. The add-on includes the
standard library notices from the Rust installation and the license files
of the locked target dependencies. Run `./kotlin do exportWasiCrypto` to produce
`build/wasi-http/wasi-example-crypto.zip`. The [instructions](../../../../tools/wasi-package/example-crypto.md)
use Node to sign short-lived example tokens. The [handler](../toolchain-crypto/app/src/Main.kt)
verifies them with a host-supplied public P-256 or RSA key and requires the `profile`
scope for `GET /me`. The consumer uses a prebuilt backend and needs no Cargo.

In an existing Toolchain project, extract the output of
`./kotlin do packageWasiCrypto` (`build/wasi-http/wasi-crypto-0.0.1.zip`)
next to the HTTP plugin so `wasi-component`, `wasi-crypto` and `project.yaml`
share a directory. Enable `crypto: true` under `plugins.wasi-component` and
declare the matching Maven dependencies as in the
[authenticated module](../toolchain-crypto/app/module.yaml). The HTTP
plugin defaults to `crypto: false`, so an ordinary HTTP application needs
only the HTTP plugin and its own HTTP dependencies.

## Use the plugin in another Toolchain project

Run `./kotlin do packageWasiPlugin` on the producer. Extract
`build/wasi-http/wasi-component.zip` beside the consumer's `project.yaml`.
Keep the directory name `wasi-component`. Register it in both `modules` and
`plugins` as in [project.yaml](project.yaml). Enable it in the application's
[module.yaml](app/module.yaml) and supply the matching HTTP libraries from
Maven. The plugin archive contains the resolved HTTP WIT world, source and
tool checksums. The [application](app/src/Main.kt) supplies only its routes.
The plugin contributes a generated Kotlin source file to the build. Its
default handler is `impl.app`. See [handler configuration](../../../../engines/http-wasi/README.md#a-component)
for other packages, property names and custom request buffering.

Run `./kotlin do packageWasi` in the consumer project. The command builds
`build/wasi-http/<module>.wasm` with the project's own Toolchain wrapper.
The [source plugin](../../../../tools/wasi-package/plugin) is local because
[Toolchain plugin publication](https://kotlin-toolchain.org/latest/user-guide/plugins/overview/#missing-functionality)
is still planned. Toolchain 0.15 has no [linked Wasm reference](https://kotlin-toolchain.org/latest/user-guide/plugins/topics/references/),
so the plugin invokes `build` with a separate build directory.

## Verify the consumer

On macOS arm64 run `./kotlin do testWasiConsumer` from the repository root.
Use the [component build prerequisites](../../../examples/wasi-http/README.md#run).
Publishing the full `http` module also builds its macOS target.

The [test](../../../../tools/wasi-package/consumer.py) publishes `http`, `wasi-bindings`,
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

`./kotlin do testWasiCryptoConsumer` repeats the independent exports and
isolated builds for the protected endpoint. It removes the transitive
`cryptography-provider-wasi` KLIB before the first resolution, restores
it after the expected failure, packages the example and sends requests
through Wasmtime. The resulting component is `build/wasi-http/consumer-crypto.wasm`.
