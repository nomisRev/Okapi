# Kotlin/JS and WASI

Run `node scripts/test-web.mjs` as well as `./kotlin test`. Use Node 22.22.2
or a newer release with Zstandard in `node:zlib`. For the live Kotlin/JS and WasmJS engine
matrix run `scripts/test-live.sh` with Node, npm, Bun and Deno installed.

## What runs

* Kotlin/JS builds the HTTP library, Fetch, OpenAPI, JWT, OAuth, OIDC, Brotli and
  Zstandard. Each linked test application gets a separate Node process.
  In a browser give each application its own page, since sharing a global
  between separately linked copies of the Kotlin runtime broke coroutines.
  Compression uses the host codecs. A browser without Zstandard window
  control must reject that coding.
* `http-fetch` shares its production sources across Kotlin/JS and WasmJS.
  Promise callbacks work with both compilers. In Kotlin/JS 2.5.0 a
  `Unit` function using inline `js("void call()")` lost the call, so the
  adapter calls it directly. The live tests import their independent
  [JavaScript peers](../../../engines/live/http-fetch-live/peer.mjs) from both backends.
  The Node and Bun JavaScript runs preload `require` for KotlinX IO.
* WASI Preview 1 builds the library and OpenAPI. Both JS and WASI also run
  the in-memory endpoint contract in `http-engine-tests`. The runner preopens only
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

## WASI component packaging

Run `./kotlin do packageWasi` for the demo or `./kotlin do packageWasiTests`
for the engine contracts. The [plugin](../../wasi-component/plugin.yaml)
passes both generated Kotlin and resolved WIT to the packaging task.
Toolchain 0.15 has no plugin reference to a linked Wasm app. Packaging
therefore calls the linker in a separate Toolchain project on every run.
This keeps Rust out of ordinary builds and lets the inner build track
changes to the HTTP sources. See the [commands and prerequisites](../../../wasi/examples/wasi-http/README.md#build-the-components).

### Shared HTTP bindings

Both apps use Kotlin generated from the [HTTP world](../../../wasi/wasi-bindings/world.wit).
The demo also includes the [crypto world](../../../wasi/cryptography-provider-wasi/world.wit).
Its imports compile in `wasi/examples/wasi-http` under `bindings.crypto`.
Each component embeds its complete world. After packaging both apps,
[compare the KLIBs](../../../wasi/tests/wasi-http-tests/test_shared_libraries.py)
for `wasi-bindings`, `wasi-dispatcher` and `http-wasi` byte for byte.

The [entry generator](../../wasi-package/entrypoint.py) connects a
top-level handler to the exported `wasi:http/incoming-handler@0.2.9#handle`
function. The Toolchain plugin contributes generated Kotlin sources and the
Gradle fixture registers the same generator on `wasmWasiMain`. The two
in-tree builds generate the entry in their disposable application projects.
The demo keeps its custom buffering policy. The contracts and standalone
app expose ordinary HTTP handlers.

`./kotlin do testWasiConsumer` compares two independent exports of all
four libraries and builds a
[separate application](../../../wasi/tests/consumers/toolchain/README.md)
outside this checkout. Only `http-wasi` is a direct dependency.
`./kotlin do exportWasi` keeps a copy of the project, wrappers, plugin and
local publications in `build/wasi-http/wasi-example.zip`. For an existing
project, `./kotlin do packageWasiPlugin` exports just the source plugin
with its matching WIT and packaging tools.

The [Gradle test](../../../wasi/tests/consumers/gradle/README.md) compiles
the same source with Kotlin Multiplatform. It checks the WASI variants on
both Gradle classpaths and exercises the linked application in Wasmtime.
Both consumers must fail to resolve a missing transitive `wasi-bindings`
KLIB before the restored project can pass. Gradle also links offline.
The [Linux rebuild](../../../wasi/examples/wasi-http/README.md#reproduce-the-build)
checks both components, the plugin, the crypto add-on and the shared KLIBs without network access.

CI runs the publication tests in sequence on macOS arm64 because publishing
`http` includes its native target. On Linux arm64 Toolchain could not
provision the Kotlin/Native compiler. Concurrent publications in separate
checkouts can also lose the shared Kotlin/Native compiler during extraction.
The Linux and Windows consumer jobs take the exported project from macOS
and test both builds without rebuilding the Rust backend.

[Gobley's UniFFI plugin](https://gobley.dev/docs/gradle-plugins/uniffi/)
generates stubs for `wasmWasi`. Its
[Rust Wasm target](https://github.com/gobley/gobley/blob/8f9108f637f06a4564deff0b996de31691c9a361/build-logic/gobley-gradle/src/main/kotlin/rust/targets/RustWasmTarget.kt)
uses `wasm32-unknown-unknown`. Keep the WIT boundary for the
`wasm32-wasip2` backend.

### Cross-platform WASI HTTP tests

The [WASI workflow](../../../.github/workflows/wasi.yml) builds on Ubuntu and
runs [both prebuilt components](../../../wasi/examples/wasi-http/README.md#run-prebuilt-components)
with Wasmtime on Linux, macOS and Windows. Linux and macOS also run Spin
and the local wasmCloud development host, [wash dev](../../../wasi/tests/hosts/wash_host.py).
The [driver](../../../wasi/tests/hosts/runtime_host.py)
uses a timer to bound the wait for the host's listening address. On Windows,
[Python selectors](https://docs.python.org/3/library/selectors.html) accept
only sockets and cannot watch a subprocess pipe.

An independent Windows job runs both Python drivers from source. Each driver
invokes `kotlin.bat` before starting Wasmtime. Staging copies directories and resolves generator
symlinks inside the source archive. The pinned [Wasmtime](https://github.com/bytecodealliance/wasmtime/releases/tag/v52.0.1)
and [wasm-tools](https://github.com/bytecodealliance/wasm-tools/releases/tag/v1.264.0)
releases include Windows x64 ZIPs. [WAC](https://github.com/bytecodealliance/wac/releases/tag/v0.12.1)
ships the x64 executable as `wac-cli-x86_64-pc-windows-gnu` without a suffix.

## WASI HTTP and authentication

The [component experiment](../../../wasi/examples/wasi-http/README.md) runs typed
routes through Wasmtime, Spin or `wash dev`. A dispatcher per request resumes
suspended handlers when a clock, stream or outgoing response becomes ready.
The [client](../../../engines/http-wasi/README.md) can read the response during an upload.
The demo sets `maxBodyBytes` to 64 KiB for the two buffered calls. The duplex
route forwards a stream without a total byte limit. A separate route reads one
SSE event and releases the feed. Run `python3 wasi/tests/hosts/test.py -v`
separately from the Toolchain suite.

`python3 wasi/tests/wasi-http-tests/test.py -v` builds a second component
without crypto. It uses [the dispatcher](../../../wasi/wasi-dispatcher/src/WasiLoop.kt)
and [HTTP adapter](../../../engines/http-wasi/src/WasiHandler.kt) with a different WIT world.
Each shared contract runs its client and server in separate host processes.
A [per-case directory](../../../wasi/tests/wasi-http-tests/README.md)
lets each peer signal when it has read an event or part of a file. The driver
also sends the raw requests from `BytesContract`.
See [the observed host differences](../../../docs/engines.md#81-servers).

The [0.6.0 optimal provider metadata](https://repo.maven.apache.org/maven2/dev/whyoleg/cryptography/cryptography-provider-optimal/0.6.0/cryptography-provider-optimal-0.6.0.module)
lists WasmJS only among Wasm variants. In a scratch build, enabling WASI
and omitting that dependency in `kmp-jwt` and `http-oauth` let all four
authentication modules compile. A WASI test with `cryptography-core` and
`cryptography-provider-base` installed a provider using
`CryptographySystem.setDefaultProvider` and verified its identity through
`CryptographyProvider.Default`.

A second probe implemented one-shot SHA-256 through a custom Wasm import.
The Node Preview 1 host supplied `node:crypto`. The existing `challenge`
function in `auth/http-oauth/src/OAuthClient.kt` produced the expected PKCE
challenge from RFC 7636, appendix B. The verifier generator also ran using
the WASI random source.

On Wasmtime the [separate provider](../../../wasi/cryptography-provider-wasi/README.md)
calls a RustCrypto component through WIT. The HTTP experiment uses the
existing `kmp-jwt` verifier with a trusted public JWK. Tests compare SHA-256
with Python and verify Node-signed ES256 and RS256 tokens, including rejection of a
wrong key, expired token and wrong audience.

`kmp-jwt`, `http-jwt`, `http-oauth` and `http-oidc` now target `wasmWasi`.
Only the other targets depend on `cryptography-provider-optimal`. The demo
installs its provider once per instance. It runs the same public
[ES256](../../../kmp-jwt/test/Es256.kt) and [RS256](../../../kmp-jwt/test/Rs256.kt)
fixtures as the JVM, including malformed JWKs and signature failures.
The provider supports SHA-256 hashing, P-256 and RSA verification with
2048–8192-bit RSA keys. The OAuth client and OIDC targets still need live component tests.

The [protected routes](../../../wasi/examples/wasi-http/README.md#bearer-authentication)
use the same `Authentication` and `secured` APIs as other engines. The host
supplies one public key for `/me` and a [controlled issuer](../../../wasi/examples/wasi-http/README.md#controlled-issuer)
port for `/me/jwks`. The latter reads ES256 and RS256 keys with the existing
`http-jwt` client over WASI HTTP. A failed initial lookup gives 503 without
a challenge. An unknown key after a successful fetch gives 401.
The [live tests](../../../wasi/tests/hosts/test.py) check the status, challenge
and response body with disposable Node-signed tokens.

The [independent project](../../../wasi/examples/wasi-http/README.md#use-the-provider-in-another-project)
uses the same application and isolated Maven repository for Kotlin Toolchain
and Gradle. The opt-in `wasi-crypto` library installs the provider. The
matching add-on supplies a prebuilt backend, so the consumer needs no Rust.
The plain HTTP plugin requires neither the provider nor the add-on.

In `tools/review/research-frameworks/cryptography-kotlin` see
[`CryptographyProvider.kt`](https://github.com/whyoleg/cryptography-kotlin/blob/0.6.0/cryptography-core/src/commonMain/kotlin/CryptographyProvider.kt)
for the subclass opt-in and typed algorithm lookup, and
[`CryptographySystem.kt`](https://github.com/whyoleg/cryptography-kotlin/blob/0.6.0/cryptography-core/src/commonMain/kotlin/CryptographySystem.kt)
for installation during initialization.
[`CryptographyRandom.wasmWasi.kt`](https://github.com/whyoleg/cryptography-kotlin/blob/0.6.0/cryptography-random/src/wasmWasiMain/kotlin/CryptographyRandom.wasmWasi.kt)
already uses the host random source. [Upstream issue 15](https://github.com/whyoleg/cryptography-kotlin/issues/15)
tracks WASI in the provider roadmap.

## Next

The [lifetime probes](../../../wasi/examples/wasi-http/jwks-lifetime.md) found no
cross-request key reuse on Wasmtime, Spin or `wash dev`. Within one instance
the [JWKS policy](26-jwt-without-http.md#what-a-later-read-does-to-the-callers-of-that-moment)
now limits the use of stale keys and supports [conditional reads](26-jwt-without-http.md#conditional-reads-of-issuer-keys).
Decide whether to share issuer keys across requests before issuer discovery.
Signing and private key handling are separate work.
