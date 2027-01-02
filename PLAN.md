# Plan

The core, server applications and features each have a track. The items in each track are in the order the work should happen.

How to track:

- **Tick a box when the work is committed and `./kotlin test` is green** on the JVM, Wasm and macOS. `-p jvm` alone is not enough: a test name with a comma stops only the macOS test build, because Kotlin/Native refuses one.
- **An item without a link has no issue yet.** Write one in `tools/review/design/` before starting, with the decisions it needs.

The numbers come from the OpenAPI-kt corpus (run `census-2026-12-03`: 2,528 API descriptions with 100,978 operations), counted on 2026-12-20.

## Core

Every later item reads headers and media types, so the three type changes come first. Each feature that is built before them makes them more expensive.

- [x] **`Status`, `Scheme` and `Port` are types**, and collection literals are on. See [Domain types without allocation](#domain-types-without-allocation).
- [x] **`Method` is an open set** ([issue 1](tools/review/design/1-method-is-open.md), small).
- [x] **`MediaType` instead of strings** ([issue 2](tools/review/design/2-media-type.md), medium).
- [x] **A `Headers` type** ([issue 3](tools/review/design/3-headers.md), large). It changes `Security.kt` and `Part.kt`.
- [x] **CR, LF and NUL are stripped from a header when it is made** ([issue 5](tools/review/design/5-header-validation.md), small), as http4k does. Undone by issue 19: the runtime of the engine refuses them.
- [x] **Awkward inputs in the contract of the engines** ([issue 6](tools/review/design/6-engine-laws.md), small): tables of requests, responses, cuts of a body and bad characters in headers, which every engine runs.
- [x] **`HEAD` for every `GET`, and `405 Method Not Allowed` with `Allow`** ([issue 10](tools/review/design/10-head-and-405.md), small).
- [x] **The scopes of an endpoint are dropped by an authentication that does not take them** ([issue 7](tools/review/design/7-oauth-scopes-dropped.md), small). A token without the scope is let in.
- [x] **`http-jwt`: a key set that hangs, an audience that is not checked, a key that throws** ([issue 8](tools/review/design/8-jwt-hardening.md), small).
- [x] **TLS** ([issue 16](tools/review/design/16-tls.md), medium), on the Netty server and client, and the Node and Deno servers. Without it the JVM has no client of ours for an `https` address, so `http-jwt` cannot fetch a real key set there. The `fetch` client speaks `https` already, but trusts only what its runtime trusts.
- [x] **The Netty client stops sending a request when the response comes first** ([issue 17](tools/review/design/17-netty-client-stops-sending.md), small): an answer that streams the request back hangs.
- [x] **A value is read in one spelling only** ([issue 12](tools/review/design/12-reading-values-strictly.md), medium): numbers, media types, events, paths and credentials.
- [x] **Where the engines break their contract** ([issue 11](tools/review/design/11-engine-contract-gaps.md), medium), with a test in `http-engine-tests` for each.
- [x] **Shapes that `http-ksp` and `http-checker` get wrong** ([issue 13](tools/review/design/13-ksp-and-checker-shapes.md), small).
- [x] **Documentation that no longer says what the code does** ([issue 14](tools/review/design/14-docs-drift.md), small).
- [x] **Kotlin/JS and WASI** ([issue 58](tools/review/design/58-js-wasi.md)). Run linked library tests, exercise Fetch on JS and WasmJS with Node, Bun and Deno, and check the experimental WASI HTTP component against shared contracts.
- [x] **Spaces at the ends of a header value, and characters beyond ASCII** ([issue 18](tools/review/design/18-header-value-ends-and-non-ascii.md), small). Decided: a value goes to the engine as it is, and the Netty server answers 500 for one that Netty refuses, as Ktor and Spring do.
- [x] **Checks in `http` that the engines or the application should make** ([issue 19](tools/review/design/19-too-strict-in-the-core.md), small), after a comparison with http4k, Ktor, Spring, Go and ASP.NET Core.
- [x] **Timeouts, and engines configured with their platform's own types** ([issue 21](tools/review/design/21-timeouts.md)). Defaults are the platform's, but `idleTimeout` on `nettyServer` is 75 s; `headersTimeout` is off until it is given.
- [x] **A client that goes on sending after a whole answer**, as RFC 9112, 9.5 asks ([issue 17](tools/review/design/17-netty-client-stops-sending.md), at the end). On Netty; its bound is `lingeringTimeout`.
- [ ] **HTTP/2, and then HTTP/3**, on the engines that we run ourselves: Netty first (`netty-codec-http2`; HTTP/3 with `netty-codec-http3` over QUIC), and the Node server (`node:http2`). Deno and `fetch` speak what their runtime speaks. HTTP/2 needs TLS with ALPN, which issue 16 left at `http/1.1`. In HTTP/2 an exchange is a stream of a connection ([`docs/engines.md`](docs/engines.md), S6). [Issue 23](tools/review/design/23-http2.md): the Netty server and client speak it, and the clients `http-java` (the JDK's) and `http-okhttp` delegate to theirs; the Node server speaks it with TLS. Next is HTTP/3.
- [ ] **An engine for native.** `http` and `http-jwt` build for macOS, and no engine runs there. The candidate for a server is Kronos (Linux, io_uring), on which the `fast-http-experiment` spike serves a `GET`. It needs a Linux target in `http`.
- [x] **An endpoint called as it is, with the client in the context**: `context(http) { UserApi.get(7) }`, and in a function `context(_: HttpClient, _: Raise<ApiError>)`. See the [original sketch](https://github.com/nomisRev/Okapi/blob/383aac913ed21f30bc1886b2ff16319deb7c3116/experiments/app-edge/README.md).
- [x] **A credential that a client is given once**: `client.with(bearer) { token() }`, which a call with the client in the context sends. A client that was given none fails when the call is made, and `endpoint.client(http) { credential }` still takes its own. Open: an error that says it before the call, and the value of a `given` endpoint, which has no such call yet.
- [ ] **`given` and `secured` on one endpoint.** Today a part next to a credential is written into the security: `oauth.with(version)`.
- [ ] **A capture in a path prefix as a part of a security** (`/subscriptions/{id}/…`).
- [x] **A route inside `around { }` parses its captures twice** ([issue 15](tools/review/design/15-around-parses-twice.md)). Closed as a documented cost: not parsing twice would cost every request 88 B on the JVM.
- [ ] **Run-time checks that the FIR checker can make.** Two are known: a body or a capture of a path given to `with` or `given`, and a stream that is carried out of its block. It makes a third: `client(http)`, and a call without a block, of an endpoint with a stream in its response, where the type shows the stream.

What else the engines lack is listed in [`docs/engines.md`](docs/engines.md) under "Not built": a limit on the pool of the Netty client, `Forwarded` as a middleware, and the lifecycle hooks of a Workers-style platform.

The [Night Tide record](https://github.com/nomisRev/Okapi/blob/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/night-tide/PLAN.md)
covers the independent error handlers and scoped responses. The remaining
[same-module KSP check](tools/review/upstream-issues/kotlin-toolchain/ksp-common/README.md)
isolates generated declarations in common code. [Issue 85](https://github.com/nomisRev/Okapi/issues/85)
tracks the original handler designs.

## Server applications

The [application design](https://github.com/nomisRev/Okapi/issues/30) compares the direct launcher in
[app-edge](https://github.com/nomisRev/Okapi/blob/383aac913ed21f30bc1886b2ff16319deb7c3116/experiments/app-edge/README.md) with the reusable service and test host in
[app-observation](https://github.com/nomisRev/Okapi/blob/383aac913ed21f30bc1886b2ff16319deb7c3116/experiments/app-observation/README.md). Keep startup and shutdown
separate from the [observation work](https://github.com/nomisRev/Okapi/issues/69).

- [x] **Functional configuration** ([issue 28](tools/review/design/28-kmp-config.md)). [kmp-config](kmp-config/README.md) includes a common core and separate JSON, YAML, TOML and HTTP adapters.
- [x] **Secret managers** ([issue 38](tools/review/design/38-vaults.md)). [Load configuration](kmp-config/vault/README.md) from AWS Secrets Manager, HashiCorp Vault KV v2 and Azure Key Vault.
- [ ] **Check and explain configuration before startup** ([issue 29](tools/review/design/29-config-commands.md)).
- [ ] **Server startup and shutdown** ([issue 30](tools/review/design/30-server-app.md)). Acquire resources in order and release them in reverse.
- [ ] **Request IDs and structured logging** ([issue 31](tools/review/design/31-request-logging.md)).
- [ ] **Liveness and readiness routes** ([issue 32](tools/review/design/32-health.md)).
- [ ] **Request metrics** ([issue 33](tools/review/design/33-metrics.md)).
- [ ] **Netty and Node distributions** ([issue 34](tools/review/design/34-server-distributions.md)). Run an application with one dependency.

## Features

- [x] **Value validation and field counts** ([issue 27](tools/review/design/27-validation.md)). [Rules](docs/validation.md) apply on read and write. `Doc.constraints` and `Doc.occurrences` keep value rules and field counts separate for the OpenAPI schema work.
- [x] **URL-encoded form bodies** ([issue 24](tools/review/design/24-form.md)). [Typed fields](docs/forms.md) form one request body and combine with captures, query parameters and headers.
- [x] **Multipart forms and file uploads** ([issue 25](tools/review/design/25-multipart.md)). [Read a complete record or stream sections](docs/forms.md) with shared validation and generated case mappings.
- [x] **OpenAPI from the endpoints** ([issue 4](tools/review/design/4-openapi.md)). [Generate an OpenAPI 3.2 document](docs/openapi.md) with typed parameters, schemas, streams, declared and automatic responses, security and operation metadata. See the [example](examples/example/testResources/openapi.json).
- [x] **Server-rendered HTML with Compose** ([issue 20](tools/review/design/20-compose-html.md)). A shared HTML body and an optional JVM renderer. [Run the example](docs/compose-html.md) for a profile, a typed 404 and links to search results. Forms and Wasm hydration can follow independently.
- [x] **OAuth 2 and OpenID Connect clients** ([issue 35](tools/review/design/35-oauth.md)). [`http-oauth`](docs/oauth.md) supports authorization code with PKCE, client credentials, device authorization and refresh. It discovers issuer metadata (RFC 8414), supports `private_key_jwt` and verifies DPoP proofs with optional resource server nonces. `OAuthClient` validates ID tokens for `openid` logins. `http-oidc` adds typed claims, UserInfo and logout. Pending logins and sessions share a server-side store. `InMemorySessions()` uses the application clock unless given an explicit clock.
- [ ] **A JWT library without HTTP: `kmp-jwt` under `http-jwt`** ([issue 26](tools/review/design/26-jwt-without-http.md)). Split: `kmp-jwt` is the package `io.github.nomisrev.jwt`, built for 14 platforms, and `http-jwt` keeps `Jwks(issuer: HttpClient)`. The verifier names its algorithms (RFC 8725, 3.1) and refuses bytes that are not UTF-8. `Jwks(issuer)` reads the keys in the first request that needs them, behind a `Mutex`, as Auth0's `JwkProvider`; a read at the start was built and taken back. An independent review against the RFCs and the libraries of Rust, Go and Elixir is in [26-jwt-review.md](tools/review/design/26-jwt-review.md). Repaired after it: a header or claims that are not JSON by the grammar are refused (RFC 7515, 10.12), and the reads of the keys are limited by a bucket as `JwkProvider`'s (`attempts`, one more every `retry`). `keys.read()` reads them when the application asks: before the first request, or in a coroutine of its own. Parked: what a Worker gets in the place of the lock (issue 22). Open: which additions (PEM, reading without verifying, thumbprint) are wanted. The issue compares what is here with five other libraries and with the RFCs.
- [x] **CORS as a middleware** ([issue 36](tools/review/design/36-cors.md)). [`cors`](http/src/Cors.kt) around `routes(…)` lets a page of another origin read the API, tested in headless Chrome.
- [x] **Protection against cross-site requests** ([issue 39](tools/review/design/39-cross-origin-protection.md)). [`crossOriginProtection`](http/src/CrossOrigin.kt) refuses a form's `POST` of another site, with Go's rules (`Sec-Fetch-Site`, then `Origin` against `Host`).
- [ ] **Origins said once, and paths as patterns** ([issue 40](tools/review/design/40-origins-and-path-patterns.md)): the two keep their own origins, as Spring and Ktor (decided); open: a subtree or a prefix with captures as a pattern.
- [x] **A test plan for the text of URLs, origins and headers** ([issue 41](tools/review/design/41-text-of-urls-test-plan.md)): oracles from WPT and the RFCs, laws on generated input, raw bytes through every engine, mutation testing.
- [x] **Properties, fuzzing and mutation testing of the text of URLs** ([issue 42](tools/review/design/42-properties-fuzzing-mutation.md)): a generator of our own, laws on every input, Jazzer and PIT by hand on the JVM.
- [ ] **Claims: asked of a provider, and required of a token** ([issue 44](tools/review/design/44-claims-design.md)): `require` on a verifier and on `OpenIdClient` is built; step-up on an endpoint (RFC 9470) is built for an API, its client and a browser session.
- [x] **Response compression on JVM, macOS Arm64 and Wasm/JS** with [gzip](tools/review/design/46-compression.md) and optional [Brotli](tools/review/design/50-brotli.md) and [Zstandard](tools/review/design/51-zstd.md) modules. Wasm codecs depend on the host.
- [ ] **XML as a format.** 33 APIs (1.3%) have an operation that takes only XML, and 6,721 operations (8.2% of those with a response body) can answer in it.
- [ ] **Cookies.** No operation in the corpus has a cookie parameter, and 4 APIs take an API key from a cookie. They belong with sessions for browsers.
- [x] **Server-sent events with metadata** ([issue 49](tools/review/design/49-server-sent-events.md)).
- [x] **WebSocket [clients and servers](tools/review/design/55-websocket-clients.md)** over [HTTP/1.1](tools/review/design/47-websockets.md) and [HTTP/2](tools/review/design/53-http2-websockets.md) where supported. The optional RSocket transport remains open.
- [x] **[Static files in common code](tools/review/design/54-multiplatform-files.md)** from a public directory on the [JVM](tools/review/design/48-static-files.md), macOS and Node, or embedded bytes on all targets.
- [ ] **AsyncAPI.**
- [x] **[Scalar, Swagger UI and Redoc](docs/openapi.md#interactive-documentation)** on the OpenAPI document ([issue 37](tools/review/design/37-interactive-docs.md)). Serve the page and document as routes or export them for static hosting.
- [ ] **A documentation site** on GitHub Pages ([issue 43](tools/review/design/43-documentation-site.md)): MkDocs, with samples that `./kotlin test` compiles. The guides are up; the API reference waits for a Dokka that reads Kotlin 2.5.

[Conditional writes](https://github.com/nomisRev/Okapi/issues/71) remain under review. The
[comparison branch](https://github.com/nomisRev/Okapi/tree/design/71-conditional-endpoints/experiments/conditional-endpoints)
exercises an explicit 428 response and typed errors supplied by request parts.

## Parked

Decided for later. None of these starts without a new decision.

- One compiler plugin in place of KSP plus the checker.
- A benchmark of io_uring through Panama against Netty.
- [Cloudflare Workers](https://github.com/nomisRev/Okapi/issues/22). The [engine prototype](https://github.com/nomisRev/Okapi/tree/design/22-cloudflare/http-cloudflare) covers bindings and request-scoped work.
- [Shared issuer keys](https://github.com/nomisRev/Okapi/issues/26). The [coordination branch](https://github.com/nomisRev/Okapi/tree/design/26-shared-jwks/experiments/jwks-sharing) compares stores for short-lived WASI guests.
- The drafts in `tools/review/upstream-issues/`: they wait for a review, and nothing is filed before it.

## Domain types without allocation

The goal is that every value with a meaning in HTTP has a type of its own instead of a bare `Int` or `String`, and that the hot path of an engine allocates nothing extra for it.

The rules this plan follows:

- **A domain primitive is a `@JvmInline value class` over one field.** At run time it is the field: `Response.status` compiles to an `int`.
- **A type that only checks its value has a public constructor** with `require(valid(…))` in `init`: `Method("PURGE")`, `Status(299)`. **A type that normalises its value has a private constructor and an `operator fun invoke` in a `companion object`**, named `parse` on the JVM with `@JvmName`: `MediaType("Text/CSV")` holds `text/csv`. An `init` block cannot change the value, and the private constructor makes sure every value is normal. A caller writes both alike.
- **A closed set is an enum, and an open set is a value class.** An open set gets named constants and a `valid(...)` function in its companion. Engines call `valid(...)` on what came over the wire before building the value, so the wire never produces an `IllegalArgumentException`, and no nullable boxed value is made.
- **Experimental Kotlin 2.5.0 features are welcome**, as long as they don't make the binaries pre-release (see the language features section below).
- **Call sites may break.** The code isn't public yet: fix our own modules and move on.

### Done

- **`Status`** (`http/src/Status.kt`). An open set of the numbers 100–599, with the IANA-registered statuses as constants. It also has `Status.Kind` for the first digit (a closed set), `reason`, and `bodiless`. It is used in `Response`, `Case`, `CaseDoc`, `UnexpectedStatus`, `Problem`, the routers and all engines. A number is no longer accepted where a status is expected: `case(404, …)` is a compile error that names `Status.NotFound`.
- **`Scheme`** (an enum of `Http` and `Https`) and **`Port`** (1–65535) are used in `Origin`, `Connection` and `Server`. A server listens on `port: Port? = null`, where `null` means any free port.
- **Wire values that aren't statuses** now fail as `ConnectionFailed`. That covers a browser's opaque redirect (status 0 in the fetch client) and a status outside 100–599 in the Netty client.
- **Collection literals** are on in every module.
- **`Method`** is an open set ([issue 1](tools/review/design/1-method-is-open.md)): a value class over `String`, with `QUERY`. The constants are in a companion block (`CompanionBlocks`), so `import http.Method.*` and a bare `GET` work.
- **`MediaType`** ([issue 2](tools/review/design/2-media-type.md)): one normalised `String`, parameters kept, case as RFC 9110 says.
- **`Headers`** and **`QueryParameters`** ([issue 3](tools/review/design/3-headers.md)), next to the part constructors `Header` and `Query`, as http4k has them. A flat list: `benchmarks/headers` measured it against `List<Pair>`, http4s's fields and a case-insensitive map. There is no `HeaderName` type: custom equality is ignored on native (see below), so names stay `String` and are compared without case inside `Headers`.

## Kotlin 2.5.0 language features

Measured on 2026-12-19 with the 2.5.0 compiler.

| Feature | Status | Why |
|---|---|---|
| `CollectionLiterals` | on | `[a, b]` for `List` and `Set`, and for any type with `operator fun of`. Map literals don't parse. Binaries stay release (`xi=48`). |
| `-Xname-based-destructuring=complete` | on | `(a, b) = x` reads the properties `a` and `b` of `x`, and a name that `x` does not have is an error. `[a, b] = x` reads its first and second component. The bytecode is that of the old `(a, b)`. |
| `FullValueClasses` | off | Without `@JvmInline`, a value class is an ordinary identity class on the JVM, so it allocates. With `@JvmInline`, the bytecode is identical with or without the flag. The only effect is the pre-release bit (`xi` 48 → 50), and a release compiler refuses to read such binaries. Revisit when the JVM can flatten these classes (Valhalla). |
| Multi-field `@JvmInline` | not available | Refused: "exactly one primary constructor parameter". This is why `Origin` stays a data class. |
| `CompanionBlocks` | on | `companion { … }` makes real static members, so `import X.*` works with no companion instance. A `when` over them doesn't box. Works on JVM, Wasm and macOS. Binaries stay release (`xi=48`). **A caller needs the flag too**: `Method.GET`, a bare `GET` and `M.GET` in a `when` are all refused without it. Kept on purpose (2026-12-20): the feature is expected to stabilise soon, and moving to it later would break call sites and binaries. |
| `CustomEqualsInValueClasses` | off | The custom `equals` is honoured on JVM and Wasm, without boxing for `==`. On macOS (native) it is ignored by `==` and `when` and honoured only when the value is boxed, so a comparison depends on how it is written. Binaries stay release. Unusable while `http` targets native. Adding `FullValueClasses` makes Wasm and native ignore it everywhere, boxed values included. Still broken on native in 2.5.20-dev-9017. That nightly refuses it together with full value classes. |
