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

## WASI HTTP and authentication

The [component experiment](../experiments/wasi-http/README.md) runs two
typed routes through Wasmtime's HTTP host. Calls are bounded to 64 KiB per
body. A synchronous callback can drive a handler that completes immediately.
General suspension needs a way to resume the handler when a host resource
is ready.

The [0.6.0 optimal provider metadata](https://repo.maven.apache.org/maven2/dev/whyoleg/cryptography/cryptography-provider-optimal/0.6.0/cryptography-provider-optimal-0.6.0.module)
lists WasmJS only among Wasm variants. In a scratch build, enabling WASI
and omitting that dependency in `kmp-jwt` and `http-oauth` let all four
authentication modules compile. A WASI test with `cryptography-core` and
`cryptography-provider-base` installed a provider using
`CryptographySystem.setDefaultProvider` and verified its identity through
`CryptographyProvider.Default`.

A second probe implemented one-shot SHA-256 through a custom Wasm import.
The Node Preview 1 host supplied `node:crypto`. The existing `challenge`
function in `http-oauth/src/OAuthClient.kt` produced the expected PKCE
challenge from RFC 7636, appendix B. The verifier generator also ran using
the WASI random source. The HTTP component has no such crypto import.
Running the same provider under Wasmtime needs a host implementation or
a component supplying that function. JWT signatures and key decoding
remain untested on WASI.

In `research-frameworks/cryptography-kotlin` see
[`CryptographyProvider.kt`](https://github.com/whyoleg/cryptography-kotlin/blob/0.6.0/cryptography-core/src/commonMain/kotlin/CryptographyProvider.kt)
for the subclass opt-in and typed algorithm lookup, and
[`CryptographySystem.kt`](https://github.com/whyoleg/cryptography-kotlin/blob/0.6.0/cryptography-core/src/commonMain/kotlin/CryptographySystem.kt)
for installation during initialization.
[`CryptographyRandom.wasmWasi.kt`](https://github.com/whyoleg/cryptography-kotlin/blob/0.6.0/cryptography-random/src/wasmWasiMain/kotlin/CryptographyRandom.wasmWasi.kt)
already uses the host random source. [Upstream issue 15](https://github.com/whyoleg/cryptography-kotlin/issues/15)
tracks WASI in the provider roadmap.

## Next

1. Port the Fetch engine separately. The Kotlin/JS parser rejects inline
   optional chaining, nullish coalescing and async functions across five
   files. Exercise streaming, cancellation and handshake failures on both
   targets before sharing those paths. Keep browser bundles independent of ws.
2. Try a bounded outgoing WASI HTTP request. Check polling, cancellation
   and backpressure before advertising support for streaming responses.
3. Keep a custom provider separate. Start with a maintained backend for
   SHA-256 and ES256 verification with a public JWK. Test against the same
   tokens as the JVM. Signing and private key handling are separate work.
