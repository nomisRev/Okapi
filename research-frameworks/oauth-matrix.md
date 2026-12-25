# OAuth and OpenID Connect: who builds what

Read from the sources in this folder on 2026-12-25, at the commits in `README.md`. Four agents read
the sources and reported paths; the rows marked ✔ were opened again by hand. Paths are relative to
this folder. "Ours" is the `oauth` branch at `e640d34`.

## Who ships an implementation at all

| Framework | In the framework | Where OAuth lives |
|---|---|---|
| Tapir | Reads the bearer header and describes the flow for OpenAPI; `tapir/doc/endpoint/security.md:32-36` says "for documentation" | Nowhere named; its examples do the code exchange by hand |
| http4s | OAuth 1 signing, `AuthMiddleware`, CSRF | Docs name `cryptobits` for signed cookies and no OAuth library |
| FastAPI | `fastapi/fastapi/security/oauth2.py` describes schemes and returns the raw bearer string | Authlib documents the integration (`authlib/docs/oauth2/client/web/fastapi.rst`) |
| Axum | Nothing; `axum-extra` has signed and encrypted cookie jars | `axum/examples/oauth/Cargo.toml`: the `oauth2` crate, no PKCE, a `MemoryStore` |
| Hono | Bearer, JWT and JWKS verification, signed cookies | `hono-middleware/packages/oidc-auth`, a wrapper over `oauth4webapi` |
| Ktor | Generic `oauth2` without PKCE; the new `ktor-server-auth-oidc` (experimental, JVM) is a full relying party and resource server | In the framework |
| http4k | Login, client filters, an authorization server; no ID token validation | In the framework |
| Spring Security, Quarkus, Micronaut, Helidon, ASP.NET Core | Relying party and resource server | In the framework |

Libraries read next to them: `oauth4webapi`, `openid-client`, Authlib, `oauth2-rs`, `openidconnect-rs`,
`zitadel-oidc`, Nimbus, Duende (`duende-foss`), OpenIddict (client and validation), Microsoft.Identity.Web,
`sttp-oauth2`.

## The standards we have not built

| Standard | Built in, and how it is switched on | Not found in | Ours |
|---|---|---|---|
| Introspection, RFC 7662 (resource server) | Quarkus: on by default once the endpoint is known ✔ (`OidcTenantConfig.java:1355`). Spring: `rs.opaqueToken { introspectionUri(..) }`. Ktor: `bearer { introspection { } }` ✔. Helidon: `validate-jwt-with-jwk: false`. Duende: `AddOAuth2Introspection`. OpenIddict: `UseIntrospection()`. Client call only: `oauth4webapi`, `openid-client`, `oauth2-rs`, `openidconnect-rs`, zitadel, Authlib, Nimbus, `sttp-oauth2` | ASP.NET Core, Micronaut, http4k, Microsoft.Identity.Web | No |
| PAR, RFC 9126 (client) | **On by default when discovery lists the endpoint**: ASP.NET Core ✔ (`OpenIdConnectOptions.cs:420`, `UseIfAvailable`), Duende OidcClient, OpenIddict. Quarkus: on when the issuer requires it, else one property. A function to call: `oauth4webapi`, `openid-client`, Nimbus | Spring client, Ktor, http4k, Micronaut, Helidon, Authlib client, the Rust crates, zitadel | No |
| DPoP, RFC 9449, resource server | Spring: `rs.dPoP { }` ✔, and it always refuses a DPoP-bound token sent as Bearer. Quarkus: `token.authorization-scheme=dpop`. `oauth4webapi` `validateJwtAccessToken`. Nimbus | ASP.NET Core, Ktor, http4k, Micronaut, Helidon, Authlib ("supports neither DPoP nor mTLS"), OpenIddict validation | No |
| DPoP, RFC 9449, client | Duende AccessTokenManagement (set `DPoPJsonWebKey`), `oauth4webapi`, `openid-client`, Nimbus; zitadel experimental | Spring, Quarkus, Ktor, the rest | No |
| Protected resource metadata, RFC 9728 | **On by default**: Spring ✔ (`OAuth2ResourceServerConfigurer.java:181`, `BearerTokenAuthenticationEntryPoint.java:80`), Micronaut. One call: Ktor `protectedResource(..)`, Quarkus `resource-metadata.enabled`, Authlib. Both sides: http4k. Client side: `oauth4webapi` | ASP.NET Core, Duende, OpenIddict, Nimbus, Helidon | No |
| Resource indicators, RFC 8707 | Ktor `resourceIndicators`, ASP.NET `Resource`, Duende, OpenIddict, Nimbus; http4k partly | Spring client, Quarkus (extra parameter only), Micronaut, Helidon | No |
| Certificate-bound tokens, RFC 8705, resource server | Spring: in the default validators. OpenIddict: on by default. Quarkus: `token.binding.certificate=true`. Nimbus | Everything else; Duende only as a sample | No |
| Request objects, RFC 9101, and JARM | `oauth4webapi`, `openid-client`, Nimbus; http4k partly; a Duende sample | Spring, Quarkus, ASP.NET Core, Ktor, Micronaut, Helidon, OpenIddict | No |
| Token exchange, RFC 8693 | Spring client, Quarkus `OidcClient`, OpenIddict, Duende IdentityModel, zitadel, Nimbus, the panva libraries | Ktor, http4k, ASP.NET Core, Micronaut, Helidon, the Rust crates | No |
| Dynamic registration, RFC 7591 (client) | `oauth4webapi`, `openid-client`, `openidconnect-rs`, Duende IdentityModel, Nimbus; Quarkus in a separate extension | Spring client, ASP.NET Core, Ktor, http4k, Micronaut, Helidon | No |
| Rich authorization requests, RFC 9396 | Quarkus, Nimbus; `openid-client` in its Passport strategy | Everything else | No |
| Front-channel logout | Quarkus, ASP.NET Core | Everything else | No |
| Rate limiting | None, in any module read | all | No |

## What we built, against the same sources

| Feature | Others | Ours |
|---|---|---|
| PKCE | Default on: Spring ✔, Ktor OIDC, ASP.NET OIDC, Duende, `oauth4webapi` ✔, hono oidc-auth. Opt-in: Quarkus, Helidon, http4k, Authlib, the Rust crates, zitadel. Absent: `sttp-oauth2`, Axum's example | Yes |
| `iss` on the response, RFC 9207 | Ktor, Quarkus, OpenIddict, `oauth4webapi`, Nimbus. Not in Spring, ASP.NET Core, Micronaut, Helidon, http4k, Authlib, `openidconnect-rs` | Yes |
| Access token as `at+jwt`, RFC 9068 | Required: `oauth4webapi`, OpenIddict. Accepted: Ktor. Opt-in: Spring. Absent: Micronaut, Helidon, ASP.NET Core | Yes |
| `private_key_jwt`, `client_secret_jwt` | Quarkus, `oauth4webapi`, `openid-client`, Authlib, OpenIddict (no `client_secret_jwt`), Nimbus; Spring with a converter. Not in Ktor, Micronaut, Helidon, ASP.NET Core, the Rust crates | Yes |
| Device flow, revocation | The panva libraries, OpenIddict, Duende, zitadel, the Rust crates, Nimbus. Not in Spring client, Ktor, ASP.NET Core | Yes |
| Back-channel logout | Spring, Quarkus, OpenIddict, Nimbus. Not in Ktor, ASP.NET Core, Micronaut, Helidon, Authlib (issuer side only), zitadel, `openid-client` | Yes |
| Step-up, RFC 9470 | Quarkus `@AuthenticationContext`; a Duende sample. Not in Spring, ASP.NET Core, Ktor, any library | Yes |
| Encrypted ID tokens | `openid-client` (ECDH-ES family, RSA-OAEP family), Quarkus (RSA-OAEP, RSA-OAEP-256, A256GCMKW), Helidon, Nimbus, OpenIddict. Refused: Ktor, `openidconnect-rs`. Stub: zitadel | RSA-OAEP with A256GCM; no ECDH-ES |
| Session after login | Server store: Ktor OIDC (cookie holds an id), Spring (`HttpSession`), Axum's example. In the cookie, encrypted: ASP.NET Core by default (`ITicketStore` for the server side, a sample only), Quarkus by default (JWE, chunked; database and Redis as extensions), Helidon. In the cookie, signed only: hono oidc-auth, with the refresh token readable. Plaintext: http4k's `InsecureCookieBasedOAuthPersistence` | Server store only |
| An encrypted cookie of a typed value | ASP.NET `SecureDataFormat<TData>`, Ktor `SessionTransportTransformerEncrypt`, `axum-extra` `PrivateCookieJar`, gorilla `securecookie` in zitadel. None in Spring, Quarkus, Micronaut, http4k, Hono (signed only) | `SealedCookie`, unused |
