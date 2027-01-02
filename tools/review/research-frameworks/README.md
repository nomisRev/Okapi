# research-frameworks

Sources of other frameworks and libraries, to read when we compare a design: a claim about one of them cites a path here.
Everything but this file and `oauth-matrix.md` (what each of them builds of OAuth and OpenID Connect) is ignored by git. A link points at a checkout in `~/Developer`; the rest are shallow clones, some of a few folders only.

See [HTTP as a value](https://github.com/nomisRev/Okapi/blob/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/http-values/Research.md) for endpoint declarations and grouping.
See [Rich errors and Raise](https://github.com/nomisRev/Okapi/blob/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/http-values/fluent/rich/README.md) for the Kotlin compiler comparison.
See [Compression and WebSocket limits](https://github.com/nomisRev/Okapi/issues/56) for the runtime probes and source comparisons.
See [DPoP at the WebSocket handshake](https://github.com/nomisRev/Okapi/issues/57) for the five design phases and evidence from all 50 checkouts.
See [OpenAPI derivation](https://github.com/nomisRev/Okapi/blob/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/openapi-derivation/README.md) for unions, inherited fields and serializer metadata in six frameworks.
See [OpenAPI viewers](../../../documentations/http-openapi/viewers/README.md) for rendering and sending requests with Scalar, Swagger UI and Redoc CE.
See [Typed examples](https://github.com/nomisRev/Okapi/blob/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/openapi-examples/README.md) for request and response examples in six frameworks and the endpoint encoder experiment.
See [Forms, streams and binary examples](https://github.com/nomisRev/Okapi/blob/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/openapi-body-examples/README.md) for field projection, finite stream fixtures and what three viewers send.
See [AsyncAPI derivation](https://github.com/nomisRev/Okapi/blob/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/asyncapi/README.md) for HTTP streams, typed WebSockets and the source of each message contract.
See [JWKS refresh fairness](https://github.com/nomisRev/Okapi/blob/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/jwks-refresh/README.md) for rotation, read budgets and issuer outages.

| Folder | Origin | Commit | Date |
|---|---|---|---|
| `arrow` (tag 2.3.0) | https://github.com/arrow-kt/arrow.git | 4c85819 | 2026-10-26 |
| `aspnetcore` (only: src/OpenApi) | https://github.com/dotnet/aspnetcore.git | 62f6ef6 | 2026-12-25 |
| `aspnetcore-security` (only: src/Security) | https://github.com/dotnet/aspnetcore.git | e37ba07 | 2026-12-23 |
| `authlib` | https://github.com/authlib/authlib.git | fad2222 | 2026-12-21 |
| `axum` (link) | https://github.com/tokio-rs/axum.git | b04b298 | 2026-12-17 |
| `ballerina-asyncapi` | https://github.com/ballerina-platform/asyncapi-tools.git | 52142d3 | 2026-11-29 |
| `brotli` (v1.2.1, c/include) | https://github.com/google/brotli.git | db24a98 | 2026-10-21 |
| `cryptography-kotlin` (tag 0.6.0) | https://github.com/whyoleg/cryptography-kotlin.git | 25a3dc4 | 2026-04-01 |
| `duende-foss` | https://github.com/DuendeSoftware/foss.git | f6cf6ce | 2026-12-16 |
| `duende-samples` | https://github.com/DuendeSoftware/samples.git | 665f55a | 2026-12-22 |
| `effect` | https://github.com/Effect-TS/effect.git | ca5495d | 2026-12-25 |
| `elysia` | https://github.com/elysiajs/elysia.git | 80f63b9 | 2026-12-20 |
| `endpoints4s` | https://github.com/endpoints4s/endpoints4s.git | b96923f | 2026-11-14 |
| `fastapi` (link) | https://github.com/fastapi/fastapi.git | 48f3584 | 2026-12-19 |
| `faststream` | https://github.com/airtai/faststream.git | 3045ce7 | 2026-12-27 |
| `gobley` | https://github.com/gobley/gobley.git | 8f9108f | 2026-10-02 |
| `helidon` (only: security/providers/jwt security/providers/oidc security/providers/oidc-common) | https://github.com/helidon-io/helidon.git | 33a39e0 | 2026-12-22 |
| `hono-middleware` (only: packages/oauth-providers packages/oidc-auth) | https://github.com/honojs/middleware.git | b8db150 | 2026-12-24 |
| `hono` (link) | https://github.com/honojs/hono.git | d21b2d8 | 2026-12-20 |
| `http4k` (link) | https://github.com/http4k/http4k.git | b301403 | 2026-12-18 |
| `http4s` (link) | https://github.com/http4s/http4s.git | 473f5b7 | 2026-12-20 |
| `identitymodel-dotnet` | https://github.com/AzureAD/azure-activedirectory-identitymodel-extensions-for-dotnet.git | 5441bd5 | 2026-12-18 |
| `jwks-rsa-java` | https://github.com/auth0/jwks-rsa-java.git | bbd22a0 | 2026-12-17 |
| `keep` | https://github.com/Kotlin/KEEP.git | a421a82 | 2026-12-16 |
| `keycloak` (only: docs/documentation/server_admin server-spi-private/src/main/java/org/keycloak/protocol/oidc services/src/main/java/org/keycloak/protocol/oidc) | https://github.com/keycloak/keycloak.git | ce60841 | 2026-12-23 |
| `kompressor` | https://github.com/ensody/Kompressor.git | 4ed262a | 2026-03-02 |
| `kotlin` (v2.5.0, stdlib coroutines) | https://github.com/JetBrains/kotlin.git | 9e595e8c | 2026-11-30 |
| `kotlin-toolchain` | https://github.com/JetBrains/kotlin-toolchain.git | 246c49f | 2026-12-25 |
| `kotlinx.coroutines` (link, read with `git show 1.11.0:…`) | https://github.com/Kotlin/kotlinx.coroutines.git | 8564f6576 | 2026-05-07 |
| `kotlinx.serialization` | https://github.com/Kotlin/kotlinx.serialization.git | 99172ab | 2026-11-12 |
| `ktor` (link) | git@github.com:ktorio/ktor.git | 5adf9f793 | 2026-11-20 |
| `ktor-typed-endpoint` | https://github.com/HayatoYagi/ktor-typed-endpoint.git | 8c0a7c8 | 2026-08-20 |
| `kzstd` | https://github.com/meshtastic/kzstd.git | d34e97f | 2026-12-24 |
| `micronaut-security` | https://github.com/micronaut-projects/micronaut-security.git | c15d7d9 | 2026-12-23 |
| `microsoft-identity-web` | https://github.com/AzureAD/microsoft-identity-web.git | 089eb23 | 2026-12-23 |
| `native-builds` | https://github.com/ensody/native-builds.git | f8bdd62 | 2026-11-15 |
| `nimbus-jose-jwt` | https://bitbucket.org/connect2id/nimbus-jose-jwt.git | 497a21c | 2026-12-15 |
| `nimbus-oauth-sdk` | https://bitbucket.org/connect2id/oauth-2.0-sdk-with-openid-connect-extensions.git | a15e993 | 2026-12-10 |
| `oauth2-rs` | https://github.com/ramosbugs/oauth2-rs.git | 72ce744 | 2026-02-22 |
| `oauth4webapi` | https://github.com/panva/oauth4webapi.git | e3d6890 | 2026-12-07 |
| `okapi-go` | https://github.com/jkaninda/okapi.git | 2b772b0 | 2026-12-14 |
| `okapi-haskell` | https://github.com/monadicsystems/okapi.git | dbbc210 | 2026-07-29 |
| `okhttp` (parent-5.5.1, JVM/Android ws and connection) | https://github.com/square/okhttp.git | be5151a | 2026-10-22 |
| `openid-client` | https://github.com/panva/openid-client.git | 0aff2a7 | 2026-12-07 |
| `openidconnect-rs` | https://github.com/ramosbugs/openidconnect-rs.git | 9edc936 | 2026-12-05 |
| `openiddict-core` | https://github.com/openiddict/openiddict-core.git | 8293c42 | 2026-12-22 |
| `opentelemetry-java` (v1.68.0, context and extensions/kotlin) | https://github.com/open-telemetry/opentelemetry-java.git | 6700a70 | 2026-11-06 |
| `orpc` | https://github.com/unnoq/orpc.git | 2b2e28c | 2026-10-27 |
| `pydantic` (only: pydantic) | https://github.com/pydantic/pydantic.git | 99d50aa | 2026-12-26 |
| `quarkus` (only: docs/src/main/asciidoc extensions/oidc extensions/oidc-client extensions/oidc-client-filter extensions/oidc-common extensions/oidc-token-propagation-common) | https://github.com/quarkusio/quarkus.git | e5a274a5 | 2026-12-24 |
| `redoc` (redoc@3.4.2) | https://github.com/Redocly/redoc.git | e659591 | 2026-12-21 |
| `rsocket-kotlin` | https://github.com/rsocket/rsocket-kotlin.git | 2047f4d | 2025-03-12 |
| `runtime` (only: System.Text.Json schema exporter) | https://github.com/dotnet/runtime.git | 83d6db9 | 2026-12-26 |
| `scalar` (API reference, client, schemas and supporting packages) | https://github.com/scalar/scalar.git | 63c27ef | 2026-12-21 |
| `servant` | https://github.com/haskell-servant/servant.git | 854e7bf | 2026-12-23 |
| `spring-framework` (link) | https://github.com/spring-projects/spring-framework.git | fd5db19 | 2026-12-18 |
| `spring-security` | https://github.com/spring-projects/spring-security.git | c09e55a | 2026-12-22 |
| `springdoc-openapi` (only: starter-common/src/main) | https://github.com/springdoc/springdoc-openapi.git | a279a35 | 2026-12-26 |
| `springwolf-core` | https://github.com/springwolf/springwolf-core.git | 3b4954d | 2026-12-26 |
| `sttp-oauth2` | https://github.com/ocadotechnology/sttp-oauth2.git | c40126f | 2026-07-15 |
| `swagger-core` (only: modules/swagger-core/src/main) | https://github.com/swagger-api/swagger-core.git | 900fa56 | 2026-12-15 |
| `swagger-ui` (v5.36.0) | https://github.com/swagger-api/swagger-ui.git | d157bfe | 2026-11-23 |
| `swift-url-routing` | https://github.com/pointfreeco/swift-url-routing.git | e4be321 | 2026-12-14 |
| `tapik` | https://github.com/makiftutuncu/tapik.git | faa2a13 | 2026-12-23 |
| `tapir` (link) | git@github.com:softwaremill/tapir.git | fea785d5f | 2026-12-02 |
| `ts-rest` | https://github.com/ts-rest/ts-rest.git | 3d572e3 | 2026-10-26 |
| `typespec` (compiler decorators and OpenAPI 3 emitter) | https://github.com/microsoft/typespec.git | 4412052 | 2026-12-25 |
| `ws` (8.23.4) | https://github.com/websockets/ws.git | ad13b49 | 2026-12-18 |
| `zio-http` | https://github.com/zio/zio-http.git | 6b9359c | 2026-12-23 |
| `zio-schema` (only: zio-schema/shared/src/main) | https://github.com/zio/zio-schema.git | 95b92d6 | 2026-11-28 |
| `zitadel-oidc` | https://github.com/zitadel/oidc.git | 29c41e0 | 2026-12-24 |
| `zstd` (v1.6.0, lib headers) | https://github.com/facebook/zstd.git | 916e8e7 | 2026-11-23 |

To refresh one: `git -C <folder> pull --depth 1`. To add one: `git clone --depth 1 <url>` here, and a row above.
