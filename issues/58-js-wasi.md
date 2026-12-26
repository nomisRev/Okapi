# Kotlin/JS and WASI

Run `node scripts/test-web.mjs` as well as `./kotlin test`. Use Node 22.22.2
or a newer release with Zstandard in `node:zlib`. For the live WasmJS engine
matrix run `scripts/test-live.sh` with Node, npm, Bun and Deno installed.

## What runs

* Kotlin/JS builds the HTTP library, OpenAPI, JWT, OAuth, OIDC, Brotli and
  Zstandard. Each linked test application gets a separate Node process.
  In a browser give each application its own page, since sharing a global
  between separately linked copies of the Kotlin runtime broke coroutines.
  Compression uses the host codecs. A browser without Zstandard window
  control must reject that coding.
* WASI Preview 1 builds the library and OpenAPI. The runner preopens only
  a temporary directory as `/public` for the KotlinX IO static files test.
  Only this target depends on [ArchiveKodec 0.2.0](https://github.com/yuroyami/ArchiveKodec/blob/v0.2.0/docs/compression.md).
  Its streaming encoder flushes one gzip member as the response arrives.
* Bun runs the existing Node adapter with HTTP/2 and proof-bound WebSockets.
  Its Fetch client collapses [leading slashes](../upstream-issues/bun/fetch-path.mjs).
  Refuse those requests before sending them. Its FormData writer also adds
  `charset=utf-8` to an empty text/plain Blob. Check that exact type on input
  and keep both output checks.

## Why a script

Toolchain 0.15 links JS and WASI tests. [KTC-5607](https://youtrack.jetbrains.com/issue/KTC-5607)
covers the missing JS test task diagnostic. [KTC-4649](https://youtrack.jetbrains.com/issue/KTC-4649)
scoped WASI support to compilation and linking.

A plugin can run a process, but [task dependencies](https://kotlin-toolchain.org/latest/user-guide/plugins/topics/tasks/)
need matching inputs and outputs. The [module references](https://kotlin-toolchain.org/latest/user-guide/plugins/topics/references/)
expose no linked web test. A trial command with two `@Input` paths under
`build/artifacts/CompiledWebArtifact` warned that neither file had a producer.
Both files were missing on a clean build. After running `linkJsTest` and
`linkWasmWasiTestDebug` by hand the command found both. Invoke the linker
tasks first so stale output cannot pass.

When changing the runner, try a failing test after a suspension and a suite
with only an ignored test. Both must fail the command. Kotlin's WASI runner
can exit successfully after reporting a failure through TeamCity messages.

## Next

1. Port the Fetch engine separately. The Kotlin/JS parser rejects inline
   optional chaining, nullish coalescing and async functions across five
   files. Exercise streaming, cancellation and handshake failures on both
   targets before sharing those paths. Keep browser bundles independent of ws.
2. Try one bounded request and response with a
   [WASI HTTP component](https://github.com/Kotlin/sample-wasi-http-kotlin/tree/9fa5b53c74046a27f3f3e15e743832d2ba57dfb3).
   Preview 1 library tests exercise no HTTP host. Authentication also needs
   a provider. The [0.6.0 provider metadata](https://repo.maven.apache.org/maven2/dev/whyoleg/cryptography/cryptography-provider-optimal/0.6.0/cryptography-provider-optimal-0.6.0.module)
   lists WasmJS only among Wasm variants.
