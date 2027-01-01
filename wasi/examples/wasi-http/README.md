# A typed HTTP endpoint in a WASI component

Wasmtime, Spin or wasmCloud's `wash dev` accepts a connection and invokes the component's
`wasi:http/incoming-handler@0.2.9`. [Main.kt](src/Main.kt) uses
[http-wasi](../../../engines/http-wasi/README.md) to serve ordinary typed-http routes.
The host owns the listener and outgoing sockets.
See the [runtime comparison](runtimes.md) for the same components on
Spin, wasmCloud, Node and WasmEdge.

## Run

Use the repository's Kotlin Toolchain wrapper, Python 3.9 or later, Cargo and
curl. The demo also needs the Rust WASI target. Its live tests use Node to
sign ES256 and RS256 tokens. To build both components from the repository root run

```sh
rustup target add wasm32-wasip2
./kotlin do packageWasi
./kotlin do packageWasiTests
python3 -B wasi/tests/wasi-http-tests/test_shared_libraries.py -v
```

To run the tests directly, use

```sh
python3 -B wasi/tests/wasi-http-tests/test_wit.py -v
python3 wasi/tests/hosts/test.py -v
python3 wasi/tests/wasi-http-tests/test.py -v
```

The live tests run the corresponding package command themselves. On Windows
x64 use `python` and `.\kotlin.bat` in PowerShell in place of `python3` and
`./kotlin`. To leave the server running after a build, use

```sh
build/wasi-http/wasmtime serve --addr 127.0.0.1:8080 -S cli -W gc,exceptions,function-references build/wasi-http/server.wasm
```

In another terminal try

```sh
curl -i 'http://127.0.0.1:8080/hello?name=Ren%C3%A9'
curl -i -H 'Content-Type: application/octet-stream' --data-binary 'hello' http://127.0.0.1:8080/echo
curl -N http://127.0.0.1:8080/events
curl -i http://127.0.0.1:8080/me
```

## Bearer authentication

The [two protected routes](src/Crypto.kt) return the verified subject as plain text.
Each uses its own key source. Neither falls back to the other.

| Route | Host configuration | Verification |
| --- | --- | --- |
| `GET /me` | `VERIFY_JWK` | One [public JWK](src/TrustedKey.kt), P-256 for ES256 or RSA for RS256 |
| `GET /me/jwks` | `JWKS_PORT` | ES256 and RS256 keys fetched from the controlled issuer on loopback |

Both routes accept access tokens from `https://issuer.example` for `wasi-demo` with an
expiry, a nonempty `sub` and the `profile` scope. The token must have
`typ` of `at+jwt` or `application/at+jwt`. A key in the token cannot select
the verifier. This example covers a subset of [RFC 9068](https://www.rfc-editor.org/rfc/rfc9068.html#section-2.1).

To try it with disposable credentials, run the live tests against the built
component. [Node](../../tests/hosts/tokens.mjs) generates a fresh key pair and signs the
tokens. The private key stays in Node. Use only test tokens on loopback.
Use TLS for deployed bearer authentication ([RFC 6750, 5.2](https://www.rfc-editor.org/rfc/rfc6750.html#section-5.2)).

```sh
python3 -B wasi/tests/hosts/test.py --prebuilt -v -k bearer -k rs256 -k crypto_contract -k jwks
```

| Request | Status | `WWW-Authenticate` |
| --- | --- | --- |
| No credentials or another scheme | 401 | `Bearer` |
| Empty bearer credential | 400 | `Bearer error="invalid_request"` |
| Token fails verification, including an unknown `kid` after a successful fetch | 401 | `Bearer error="invalid_token"` |
| Verified token lacks `profile` | 403 | `Bearer error="insufficient_scope", scope="profile"` |
| Required key lookup failed or was blocked by the retry delay or read budget | 503 | None |

### Controlled issuer

The [live test](../../tests/hosts/test.py) serves a public key set at
`http://127.0.0.1:<JWKS_PORT>/jwks.json`. The host configures the port.
The issuer claim stays fixed at `https://issuer.example` and never supplies a URL.
This HTTP fixture is for loopback tests only. It does not perform discovery.

The component uses [`http.jwt.Jwks`](../../../auth/http-jwt/src/Jwks.kt) with
[`wasiClient`](../../../engines/http-wasi/src/WasiClient.kt). The client requests
`application/json` and `application/jwk-set+json` without forwarding the
caller's credentials. The key set may be up to 256 KiB. A one-second lookup
timeout leaves time to report a 503 within the demo's two-second request budget.
The tests start a fresh host for each failing issuer response.

To run just these cases after building `server.wasm`, use

```sh
python3 -B wasi/tests/hosts/test.py --prebuilt -v -k jwks
```

[`jwks.mjs`](../../tests/hosts/jwks.mjs) generates both key pairs and the signed test tokens.
Only public keys and tokens leave Node.

In the [cache and rotation measurements](jwks-lifetime.md), Wasmtime, Spin
and `wash dev` each fetched keys for every valid request. The lookup budget
and cached keys applied only within one component invocation on these hosts.

## Run prebuilt components

The [WASI workflow](../../../.github/workflows/wasi.yml) builds both components
once on Linux. The live jobs use those files with Wasmtime 52.0.1 on Linux,
macOS and Windows. Linux and macOS also run Spin 4.4.0 and `wash dev` 2.14.0.
A separate Windows x64 job generates
bindings, builds both apps, compares their shared libraries and runs the
live tests on the Windows-built components.

To reproduce a runtime job, put `server.wasm` and `tests.wasm` in
`build/wasi-http/`. The jobs use Python 3.13, Node 22 and curl.
From the repository root run

```sh
python -B wasi/tests/hosts/test_host.py -v
python wasi/tests/hosts/test.py --prebuilt -v
python wasi/tests/wasi-http-tests/test.py --prebuilt -v
```

Wasmtime is the default. To run the same assertions on Spin, use

```sh
python -B -m unittest discover -s wasi/tests/hosts -p "test_spin*.py" -v
python -B wasi/tests/hosts/test.py --runtime spin --prebuilt -v
python -B wasi/tests/wasi-http-tests/test.py --runtime spin --prebuilt -v
```

To run them on the local wasmCloud development host, use

```sh
python -B wasi/tests/hosts/test_wash_host.py -v
python -B wasi/tests/hosts/test.py --runtime wash --prebuilt -v
python -B wasi/tests/wasi-http-tests/test.py --runtime wash --prebuilt -v
```

With `--prebuilt` each driver requires a nonempty component, skips Kotlin,
Rust and WIT generation and installs only the selected host. The drivers
verify the pinned download on every run for
[Wasmtime](../../../tools/wasi-package/releases.sha256),
[Spin](../../tests/hosts/spin_release.py) and [wash](../../tests/hosts/wash_release.py).
Once the archive is cached in `build/wasi-http/cache`, set `WASI_OFFLINE=1`
to require a cache hit. Omit `--prebuilt` to build the component first.

The [Spin adapter](../../tests/hosts/spin_host.py) and the [wash adapter](../../tests/hosts/wash_host.py) use
POSIX process groups and symbolic links on Linux and macOS, x64 and ARM64.
The Linux wash binary requires glibc. Each host gets a temporary project.
Outbound HTTP is limited to the loopback ports for the case. Each `wash dev`
process compiles the component before it can serve requests, so the CI
job allows an hour for the two suites. No wasmCloud cluster is required.
Only the Wasmtime demo forces 1 KiB write permits. See the
[raw HTTP checks](../../tests/wasi-http-tests/README.md#raw-http) for parser differences.

## Build the components

The [Toolchain plugin](../../../tools/wasi-component/plugin.yaml) generates
bindings per library and resolves a WIT world per application. Run either
package command directly. Toolchain runs the generators as needed.
All paths in the table are relative to `build/wasi-http/`.

| `./kotlin do` | Generated sources and WIT | Package command | Validated output |
| --- | --- | --- | --- |
| `generateWit` | `http/bindings`, `crypto/bindings`, `server/wit` | `packageWasi` | `server.wasm` |
| `generateWitTests` | `http/bindings`, `tests/wit` | `packageWasiTests` | `tests.wasm` |

The build uses [Kotlin's HTTP sample](https://github.com/Kotlin/sample-wasi-http-kotlin/tree/9fa5b53c74046a27f3f3e15e743832d2ba57dfb3)
for its resolved WIT dependencies and [Kotlin's binding generator](https://github.com/Kotlin/wit-bindgen/tree/2a4877c7a2c486700501b79b76fde0ad75aee4e2)
for the [shared HTTP world](../../wasi-bindings/world.wit).
[The generator](../../../tools/wasi-wit/generate.py) checks the source archives
and uses Cargo's lockfile. The [binding test](../../tests/wasi-http-tests/test_wit.py)
checks reproducibility. After building both apps, the
[library test](../../tests/wasi-http-tests/test_shared_libraries.py) compares the
compiled `wasi-bindings`, `wasi-dispatcher` and `http-wasi` libraries byte for byte.

[Packaging](../../../tools/wasi-package/package.py) links each app in its own
Toolchain project. wasm-tools 1.264.0 checks the complete application
world when embedding it. Generation alone checks each library's world.
Of these two apps, only [the demo](world.wit) imports crypto. It builds `http-jwt`, `kmp-jwt` and
`cryptography-provider-wasi` from their module descriptors and uses
[WAC](https://github.com/bytecodealliance/wac) 0.12.1 to plug in the
[Rust component](../../cryptography-provider-wasi/README.md).
The [engine tests](../../tests/wasi-http-tests/world.wit) need only host Cargo for
binding generation. Ordinary `./kotlin test` does not package either app.

The [release checksums](../../../tools/wasi-package/releases.sha256) cover
macOS and Linux on arm64 and x86_64 and Windows on x86_64, including
Wasmtime 52.0.1 and its Preview 1 reactor adapter.
Downloads are cached under `build/wasi-http/cache`.
If verification fails, remove the named cache file and retry. Tested with
Rust 1.92.0 on macOS and Linux arm64.

## Use the provider in another project

On macOS arm64 with Rust 1.92.0 from rustup and the `wasm32-wasip2` target,
run `./kotlin do exportWasiCrypto` to create
`build/wasi-http/wasi-example-crypto.zip`. Extract it outside the checkout.
The [instructions](../../../tools/wasi-package/example-crypto.md) show how to
build the same protected `GET /me` route with [Kotlin Toolchain](../../tests/consumers/toolchain/README.md#try-a-protected-endpoint)
or [Gradle](../../tests/consumers/gradle/README.md#opt-in-to-bearer-verification).
Both resolve the seven local libraries from the archive's Maven repository.
Only the producer builds Rust. Consumers download pinned Wasm tools on first use.

`./kotlin do packageWasiCrypto` produces the add-on alone at
`build/wasi-http/wasi-crypto-0.0.1.zip`. It includes the prebuilt component,
resolved WIT, composition scripts and third-party notices. Its manifest checks
the version, interface and hashes of the backend and WIT before composition.
Use a trusted copy of the archive since the manifest travels with it.
The plain HTTP plugin and its four libraries remain usable on their own.

## Reproduce the build

Run `python3 -B wasi/tests/wasi-http-tests/test_reproducibility.py -v`.
The [test](../../tests/wasi-http-tests/test_reproducibility.py) compares two clean
builds under different absolute paths. It checks both components, the plugin
and add-on ZIPs, the four HTTP KLIBs for each app and the demo's
`cryptography-provider-wasi`, `kmp-jwt` and `http-jwt` KLIBs. It copies pinned
downloads between builds and recompiles the generator. Kotlin uses relative
source paths in the libraries and Rust remaps Cargo and checkout paths.
Release builds strip Rust symbols because LLVM can append a different
numeric suffix to an internal function name under another checkout path.

To compare against an existing build, first set `JAVA_HOME` to a JDK 25
installation. A fresh Toolchain project can otherwise request the JDK
catalog even after a previous project downloaded its JDK. Run

```sh
./kotlin do packageWasi
./kotlin do packageWasiTests
./kotlin do packageWasiPlugin
./kotlin do packageWasiCrypto
python3 -B wasi/tests/wasi-http-tests/test_crypto_package.py -v
python3 -B wasi/tests/wasi-http-tests/test_reproducibility.py --offline --existing -v
```

`--offline` sets `CARGO_NET_OFFLINE=true` and `WASI_OFFLINE=1`. Every WASI
archive must be cached and pass its checksum. The Linux workflow also runs
the rebuild in a network namespace with only loopback, covering Kotlin and
the wrapper. Compare outputs on the same host with the same tools.
Independent macOS and Linux builds produced different component hashes.
The workflow distributes one build so every runtime job uses identical bytes.

## When a handler suspends

The host calls a synchronous function. A handler can return immediately.
If it waits for a clock, a stream or an outgoing HTTP response,
[WasiLoop](../../wasi-dispatcher/src/WasiLoop.kt) runs other ready continuations for this request.
When the queue empties it calls [WASI poll](https://github.com/WebAssembly/wasi-io/blob/main/wit/poll.wit)
with the pending subscriptions. The host wakes the loop when at least one
is ready. Completion and cancellation both release the subscription.
`GET /slow` cancels a five-second delay after 20 ms, then resumes again.
There is no general scheduler for external callbacks or detached work.

The route has two seconds to produce a response. That deadline excludes
reading the buffered request and collecting the response stream. After
setting the status and headers the component can only end a failed stream.
A disconnect becomes visible on the next failed host I/O operation.
When an upload is still arriving, the adapter sends the response and
then discards up to 64 KiB of remaining input for up to 250 ms. This
gives an early 413 time to reach the client before closing the request.

## What the tests exercise

* `POST /echo` requires a nonempty binary body. Buffered bodies have a
  64 KiB limit. One extra byte distinguishes an exact fit from an oversized
  upload even without a content length.
* `GET /empty` checks the unbuffered path. If the first read reports EOF,
  the handler sees `Content.Empty` and returns 204. It returns 400 for a
  stream, even if the host [reports EOF on a later read](../../../tools/review/upstream-issues/jco/wasi-http/README.md#empty-get).
* `POST /stream` echoes binary data before the upload finishes. It has no
  total size limit. Reads and writes use at most 16 KiB per call and obey
  the [host's write permits](https://github.com/WebAssembly/wasi-io/blob/main/wit/streams.wit).
  The adapter flushes between flow elements and finishes the stream at its declared length.
  `GET /events` sends two SSE ticks 350 ms apart.
* `GET /proxy?name=Ada` and `POST /relay` use the typed
  [WASI client](../../../engines/http-wasi/src/WasiClient.kt) to call `/hello` and `/echo` on
  `127.0.0.1`. Supply `--env UPSTREAM_PORT=...` to Wasmtime or these routes
  return 503. Both routes set a 64 KiB limit in each direction and read
  their responses in full.
* `POST /duplex` and `GET /first` use the same host-selected port with
  no total byte limit. The first forwards the upload to `/stream` and
  relays its response as it arrives. The test peer changes the case of
  ASCII letters. The test sends `AbC` and waits for `aBc` before sending
  another 128 KiB. The second route reads one event from `/events` and
  releases the upstream connection while the feed is still open.
* `GET /check-crypto` runs the shared [ES256](../../../kmp-jwt/test/Es256.kt)
  and [RS256](../../../kmp-jwt/test/Rs256.kt) tests
  and [provider checks](src/ProviderChecks.kt) against the composed backend.
* `POST /sha256` hashes binary data. `POST /verify` reads a compact JWT as
  `text/plain` and returns `valid` or `invalid`. Without a trusted public JWK
  from `--env VERIFY_JWK=...` it returns `unconfigured`. The issuer is
  `https://issuer.example` and the audience is `wasi-demo`.
  [`GET /me` and `GET /me/jwks`](#bearer-authentication) require bearer authentication.
  There is no signing or WebSocket engine.
