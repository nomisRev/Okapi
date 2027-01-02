# WASI examples and tests

Start with the [HTTP component](examples/wasi-http/README.md) to serve typed
routes in Wasmtime, Spin or wasmCloud. The [HTTP adapter](../engines/http-wasi/README.md)
and [component plugin](../tools/wasi-component/) are shared by the demo and tests.

| To check | Start here |
|---|---|
| A live request, streaming or an access token | [Host tests](tests/hosts/test.py) |
| The same HTTP contracts as other engines | [Shared tests](tests/wasi-http-tests/README.md) |
| A standalone application with or without authentication | [Kotlin Toolchain consumer](tests/consumers/toolchain/README.md) |
| Dependency resolution and packaging with Gradle | [Gradle consumer](tests/consumers/gradle/README.md) |

Run `node scripts/test-web.mjs` from the repository root for the linked JS and WASI tests.
See [issue 58](https://github.com/nomisRev/Okapi/issues/58) for the original platform investigation.

The [runtime comparison](examples/wasi-http/runtimes.md) links to the
[jco](../tools/review/upstream-issues/jco/wasi-http/README.md) and
[WasmEdge](../tools/review/upstream-issues/wasmedge/wasi-http/README.md) probes.
