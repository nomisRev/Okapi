# 57. DPoP at the WebSocket handshake, phases 1–5

**Keep the negotiated signing hook and the single pre-open retry.** The
[shared suite](../../../engines/http-engine-tests/src@webSockets/WebSocketProof.kt) now exercises
signed handshakes, refusals and success nonces across the supported engines.
Keep server nonce issuance opt-in and independent of client support.

This reviews all five phases. [WebSocket clients](55-websocket-clients.md) describes the API.
[Streaming limits](56-streaming-limits.md) records the runtime probes.
The comparison covers all 50 checkouts at the commits in the
[source index](../research-frameworks/README.md), checked against their local
HEADs. The evidence paths below start in `tools/review/research-frameworks/`. The comparison
is a source review. It does not establish interoperability or rule out features
in other files, versions or modules missing from sparse checkouts.

## 1. Sign the actual opening request

Keep `http/src/WebSocket.kt` responsible for handing the selected request to
`auth/http-oauth/src/AccessTokens.kt` and `auth/http-oauth/src/DPoP.kt`. A route declared
as GET may open with CONNECT. Sign the method on the wire, the public HTTP(S)
URI without query or fragment and the hash of the presented access token
([RFC 9449 §4.2](https://www.rfc-editor.org/rfc/rfc9449.html#section-4.2)).
Verify before opening the session. A proxy translating CONNECT to GET must
verify at the original boundary or preserve trusted original request data.
Accepting either method for the same proof would lose method binding.

Keep the direct credential restriction for bound tokens. A composed security
value needs an explicit way to identify which input supplies the access token.
A fallback to Bearer would discard the key binding. Keep origin checks before
presenting credentials and document the need to supply an origin when the API
does not name a resource.

| Local evidence | What it tells us |
|---|---|
| `oauth4webapi/src/index.ts:2472–2525` | Proof construction takes a method, uses origin plus pathname, adds the token hash and looks up a nonce by origin. Our separate issuer and API entries also handle a shared origin. |
| `nimbus-oauth-sdk/src/main/java/com/nimbusds/oauth2/sdk/dpop/DPoPProofFactory.java:95–120` and `nimbus-oauth-sdk/src/main/java/com/nimbusds/oauth2/sdk/http/HTTPRequest.java:75–100` | The factory accepts a method string, URI, token and optional nonce. The HTTP helper's method enum is narrower. A proof API alone tells us little about CONNECT transport support. |
| `duende-samples/BFF/v3/DPoP/DPoP.Api/DPoP/DPoPJwtBearerEvents.cs:25–70` | The sample checks the incoming method and public target components and supports a DPoP-only policy. Check the target the verifier actually sees behind a proxy. |
| `spring-security/oauth2/oauth2-resource-server/src/main/java/org/springframework/security/oauth2/server/resource/web/authentication/BearerTokenAuthenticationFilter.java:172` | The Bearer handler rejects a DPoP-bound token. Keep this invariant even where ordinary Bearer tokens are allowed. |
| `nimbus-jose-jwt/src/main/java/com/nimbusds/jose/jwk/JWK.java:551–569` | JWK thumbprints are a key primitive. The verified token binding and HTTP claims belong in the resource verifier. |

## 2. Negotiate first in Netty

Keep the split in `engines/http-netty/src/Client.kt` and
`engines/http-netty/src/WebSocketClient.kt`. HTTP/1.1 uses GET and a validated 101.
HTTP/2 needs the peer's extended CONNECT setting, CONNECT with
`:protocol = websocket` and a successful 2xx. A preference for HTTP/2 alone
cannot choose the proof. Follow [RFC 8441 §§3–5](https://www.rfc-editor.org/rfc/rfc8441.html#section-3).
The h2c tests exercise framing. Use TLS for deployed OAuth credentials
([RFC 9449 §11](https://www.rfc-editor.org/rfc/rfc9449.html#section-11)).

| Local evidence | What it tells us |
|---|---|
| `axum/axum/src/extract/ws.rs:425–536` | Explicit GET and extended CONNECT branches check different handshake fields and return different success responses. This is the closest server transport comparison. |
| `spring-framework/spring-webflux/src/main/java/org/springframework/web/reactive/socket/server/support/HandshakeWebSocketService.java:174–204` | Accepts GET and CONNECT and limits the Upgrade, Connection and key checks to GET. |
| `ktor/ktor-client/ktor-client-core/common/src/io/ktor/client/plugins/websocket/builders.kt:30–80` and `http4s/client/shared/src/main/scala/org/http4s/client/websocket/WSClient.scala:45–68` | Request builders expose a method with GET as the default. Neither builder excerpt establishes the eventual negotiated method. |
| `rsocket-kotlin/rsocket-transports/ktor-websocket-client/src/commonMain/kotlin/io/rsocket/kotlin/transport/ktor/websocket/client/WebSocketClientTransport.kt:57` | Opens the Ktor session before adapting it to an RSocket connection. Handshake signing belongs below that adaptation. |

Retain the real proof and wrong-key tests across HTTP/1.1, h2c and TLS in
`engines/http-netty/test/NettyWebSocketDPoPTest.kt`, including HTTP/1.1 selected when
HTTP/2 was preferred. Keep the missing-setting and cancellation checks in
`engines/http-netty/test/WebSocketClientTest.kt`.

## 3. Retry one challenge before the session opens

Phase 3 adds refusal status and headers, a shared challenge parser in
`auth/http-oauth/src/DPoPNonce.kt` and a per-handshake nonce in `Proofs.socket`.
Keep the following contract across engines.

1. For a resource, require 401, a DPoP challenge with the exact error
   `use_dpop_nonce` and one valid `DPoP-Nonce` field
   ([RFC 9449 §9](https://www.rfc-editor.org/rfc/rfc9449.html#section-9)).
   An issuer's JSON 400 is a separate exchange. Match the parameter within its
   challenge, including quoted strings and multiple challenges
   ([RFC 9110 §11.6.1](https://www.rfc-editor.org/rfc/rfc9110.html#section-11.6.1)).
2. Release the refused exchange before the next attempt. Open a new HTTP/2
   stream or a new HTTP/1.1 handshake. Use the same access token, a fresh proof
   and the nonce from this challenge even when another call updates the cache.
   A second refusal ends the call. The single retry is a local bound.
3. Save a valid nonce from a validated success for the next API call. Keep the
   issuer's entry separate. Never run the session block twice, renew a token on
   an arbitrary refusal, follow a redirect with the proof or replay frames.

| Local evidence | What it tells us |
|---|---|
| `oauth4webapi/test/dpop.test.ts:120–180` | Tests challenge ordering, quoted pairs, a Bearer challenge with the same error and a different DPoP error. These are useful regressions for both HTTP and WebSocket clients. |
| `openid-client/src/index.ts:4419–4425` and `openid-client/src/index.ts:4666–4714` | Bounds the nonce retry and excludes a readable stream from replay. The corresponding socket boundary is the start of the session. |
| `duende-foss/access-token-management/src/AccessTokenManagement/Internal/Resiliency.cs:43–77` and `duende-foss/access-token-management/src/AccessTokenManagement/AccessTokenRequestHandler.cs:104–126` | Carries the challenge nonce on the individual request and saves nonces from other responses. Its separate renewal path for other 401s would expand the socket retry policy. |
| `zio-http/zio-http/jvm/src/main/scala/zio/http/netty/client/WebSocketClientInboundHandler.scala:40–65` | Distinguishes a 101 response from a handshake exception. A caller that needs to challenge must retain refusal headers too. |
| `orpc/packages/client/src/adapters/websocket/transport.ts:15–42` and `http4k/core/client/websocket/src/main/kotlin/org/http4k/client/WebsocketClient.kt:23–40` | Reconnection is a separate configurable behavior. Leave reconnecting an established session to the application. |

The most useful regression is two concurrent challenges at the same origin.
Each retry must use its own nonce. Also exercise a refusal without a completed
body, cancellation while retrying, and an accepted session whose block throws.
The last case must never start another handshake.

## 4. Extend clients according to observable capabilities

We tested the same challenge, success, repeated refusal and redirect on the
JVM and in the Wasm live program with Node 22.22.2 and Deno 2.9.6. A client
that cannot prevent reuse of a proof refuses the bound call before signing.

| Transport | Method to sign | Read a 401 challenge | Read a nonce on success |
|---|---|---|---|
| Netty | GET or CONNECT | Tested | Tested |
| OkHttp | GET | Tested | Tested |
| Node and Deno with ws | GET | Tested | Tested |
| Node and Deno with node:http2 and ws | CONNECT | Tested | Tested |
| JDK | Disabled due to retries | API exposes refusal | Unavailable |
| Native Deno WebSocket | Disabled due to method changes | Unavailable | Unavailable |
| Browser WebSocket | Cannot send proof headers | Unavailable | Unavailable |

OkHttp 5.5.1 can repeat a 503 with `Retry-After: 0` even with connection
retries off. See `okhttp/okhttp/src/commonJvmAndroid/kotlin/okhttp3/internal/http/RetryAndFollowUpInterceptor.kt`
in the indexed revision. WebSocket calls skip network interceptors. Our
[per-call guard](../../../engines/http-okhttp/src/WebSocket.kt) records the follow-up
decision and stops the next send when OkHttp loads cookies. This depends on
callback order. Keep the [live regression](../../../engines/http-okhttp/test/OkHttpTest.kt)
when upgrading OkHttp.

| Client | Recommendation and evidence |
|---|---|
| OkHttp | Sign GET. `okhttp/okhttp/src/commonJvmAndroid/kotlin/okhttp3/internal/ws/RealWebSocket.kt:157–185` forces HTTP/1.1 and delivers a failed HTTP response to the failure callback before cleanup. Copy status and headers there. Use the response from `onOpen` for success. |
| Node with ws over HTTP/1.1 | Sign GET. `ws/lib/websocket.js:983–1016` leaves cleanup to an `unexpected-response` listener when present and emits `upgrade` before validation. Dispose of the refused exchange and stage success headers until `open`. `effect/packages/platform/node/src/NodeWS.ts:18–40` preserves cleanup while observing refusal status. `effect/packages/effect/src/socket/Socket.ts:416–435` shows why a status alone cannot supply the challenge nonce. |
| Node and Deno compatibility over HTTP/2 | In [connectNode](../../../engines/http-fetch/src/NodeWebSocketClient.kt), defer CONNECT signing until `enableConnectProtocol` and check cancellation again after signing. Pass status and the [raw response fields](https://nodejs.org/api/http2.html#event-response) to the handshake so duplicate nonce fields remain detectable. Dispose of the refused stream and its dedicated session before retrying. Keep [the ws tunnel adapter](52-node-websocket.md) responsible for framing after acceptance. |
| JDK | [WebSocketHandshakeException.getResponse](https://docs.oracle.com/en/java/javase/25/docs/api/java.net.http/java/net/http/WebSocketHandshakeException.html#getResponse()) exposes a failed handshake. The [open callback](https://docs.oracle.com/en/java/javase/25/docs/api/java.net.http/java/net/http/WebSocket.Listener.html#onOpen(java.net.http.WebSocket)) receives the socket alone. The [Temurin 25.0.5 probe](../upstream-issues/openjdk/1-websocket-repeat/ISSUE.md) reproduced two GETs with one proof after a lost response. Avoid changing process-wide retry settings. |
| Browser | The [standard constructor](https://websockets.spec.whatwg.org/#the-websocket-interface) accepts a URL and protocols. It provides no custom handshake header channel. Reject a bound credential before opening. Never move a token or proof into a query or subprotocol. |
| Deno and other runtimes | [Deno exposes additional options](https://docs.deno.com/api/web/websockets/). The [native constructor probe](../upstream-issues/deno/1-websocket-repeats-refused-get-as-connect/ISSUE.md) showed a refused GET repeated as CONNECT with the original headers. Use the Node compatibility path for signed calls. |

## 5. Separate optional server nonces and replay checks

The [verifier](../../../auth/http-oauth/src/DPoP.kt) returns `DPoP.Proof.Invalid`,
`UseNonce` or `Valid`. The [route](../../../http/src/Security.kt) emits a 401
challenge before accepting GET or CONNECT. The server can return a nonce
on a successful HTTP response, a 101 or a successful CONNECT. Nonce issuance
is off by default.

The [policy](../../../auth/http-oauth/src/DPoPNonces.kt) keeps the current and previous
values per origin and verified key. Concurrent requests can share a nonce.
The verifier requires a separate atomic replay store and keeps each proof ID
until the later of the proof and nonce expiry. Instances serving the same API
must share both stores ([RFC 9449 §§9, 11.1](https://www.rfc-editor.org/rfc/rfc9449.html#section-11.1)).

The [common tests](../../../auth/http-oauth/test/DPoPServerNonceTest.kt) cover expiry,
overlap, key and origin isolation, HTTP retries and concurrent replay.
The [live contract](../../../engines/http-engine-tests/src@webSockets/WebSocketProof.kt) exercises
the challenge and rejects an exact replay on each supported transport.

| Local evidence | What it tells us |
|---|---|
| `quarkus/extensions/oidc/runtime/src/main/java/io/quarkus/oidc/DPoPNonceProvider.java` and `quarkus/extensions/oidc/runtime/src/main/java/io/quarkus/oidc/runtime/OidcIdentityProvider.java:353–365` | A provider supplies request-specific nonce policy. The resource layer constructs the 401 challenge. Keep transport formatting outside the policy. |
| `nimbus-oauth-sdk/src/main/java/com/nimbusds/oauth2/sdk/dpop/verifiers/DPoPCommonVerifier.java:224–259` | Distinguishes nonce and proof failures and checks token hash and key binding. Give the verifier a result that can retain those distinctions. |
| `spring-security/oauth2/oauth2-jose/src/main/java/org/springframework/security/oauth2/jwt/DPoPProofReplayValidator.java:33–78` | A cache and time window govern replay checks. Make the storage boundary explicit for multi-instance deployments. |

## Other indexed sources and their limits

These excerpts answer narrower questions about where to attach security or
which data the application can see. They do not establish end-to-end DPoP
over extended CONNECT.

| Local evidence | Relevance to the decision |
|---|---|
| `hono/adapters/cloudflare-workers/src/websocket.ts` and `elysia/src/adapter/bun/index.ts:497–564` | The Workers adapter creates a pair and returns 101. The Bun adapter runs a hook before upgrade. These are server acceptance boundaries. |
| `fastapi/docs/en/docs/advanced/websockets.md:103–115` and `micronaut-security/security/src/main/java/io/micronaut/security/websockets/AuthenticationWebSocketStateBinder.java:37` | Security dependencies and authentication from the originating request support authenticating before handing control to session code. |
| `tapir/doc/endpoint/websockets.md` and `ktor-typed-endpoint/core/src/commonMain/kotlin/io/github/hayatoyagi/ktortyped/EndpointContract.kt` | Stream capabilities, message codecs and endpoint contracts describe the application boundary. Leave protocol negotiation in the engine. |
| `tapik/core/src/commonMain/kotlin/Method.kt:23–24`, `swift-url-routing/Sources/URLRouting/Method.swift` and `ts-rest/libs/ts-rest/core/src/lib/dsl.ts:75–95` | Tapik represents CONNECT, the Swift GET parser also accepts HEAD, and ts-rest splits queries and mutations. A route's method abstraction need not identify the wire method. |
| `endpoints4s/fetch/client/src/main/scala/endpoints4s/fetch/Endpoints.scala:275–302` and `servant/servant/src/Servant/API/BasicAuth.hs:21–27` | Fetch request construction and typed Basic authentication describe ordinary HTTP inputs. Neither excerpt establishes browser socket header control. |
| `aspnetcore-security/src/Security/Authentication/JwtBearer/src/JwtBearerHandler.cs:53–70` and `microsoft-identity-web/src/Microsoft.Identity.Web/WebApiExtensions/MicrosoftIdentityWebApiServiceCollectionExtensions.cs` | Token extraction hooks and authentication scheme registration are separate from verifying a proof for a negotiated method. |
| `helidon/security/providers/oidc/src/main/java/io/helidon/security/providers/oidc/OidcProvider.java:304–336` and `hono-middleware/packages/oidc-auth/src/index.ts:533` | Outbound token handling and delegating the authorization code exchange cover other parts of the OAuth flow. |
| `keycloak/services/src/main/java/org/keycloak/protocol/oidc/endpoints/TokenEndpoint.java:153–159` and `authlib/authlib/oauth2/rfc9728/models.py:61–62` | Issuer DPoP handling and advertised resource metadata each answer a different question from resource-side handshake enforcement. |
| `openiddict-core/src/OpenIddict.Server/OpenIddictServerHandlers.Introspection.cs:749–760` and `zitadel-oidc/pkg/client/rp/key_binding.go:47–69` | Introspection distinguishes tokens with confirmation claims. Experimental ID token key binding signs a different exchange. Preserve the access token's own binding rules. |
| `oauth2-rs/oauth2/src/endpoint.rs:23–32`, `openidconnect-rs/src/lib.rs:662–670` and `sttp-oauth2/oauth2-cache-cats/src/main/scala/com/ocadotechnology/sttp/oauth2/cache/cats/CachingAccessTokenProvider.scala` | A single-call HTTP adapter, its re-export and a scope-based token cache can support token acquisition. A socket attempt needs its own fresh proof even on a cache hit. |
| `arrow/README.md`, `keep/README.md`, `kotlin-toolchain/README.md`, `kotlinx.serialization/README.md` and `native-builds/README.md` | Functional APIs, language proposals, build tooling, serialization and native packaging concern the implementation environment. They supply no handshake policy for this comparison. |
| `kompressor/README.md`, `brotli/README.md`, `kzstd/README.md` and `zstd/lib/zstd.h` | Compression codecs concern payloads. The opening proof binds the method, target and access token independently of payload compression. |
