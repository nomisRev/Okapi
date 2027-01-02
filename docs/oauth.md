# OAuth 2: what is decided, and what is left out

`http-oauth` is a client of an issuer and the checks of an API; `http-oidc` is OpenID Connect on top of it. [Standards](standards.md)
has a row for each behaviour that an RFC decides. This page says the choices that an RFC leaves open, one section for each RFC,
so that nobody has to read the code to learn them.

For the original OAuth and OpenID Connect decisions, see [issue 35](https://github.com/nomisRev/Okapi/issues/35)
and the [implementation review](https://github.com/nomisRev/Okapi/issues/35#issuecomment-8218592025).

## Tokens that are bound to a key (RFC 9449, DPoP)

```kotlin
// The client: a key, and every token it asks for is bound to it.
val key = SigningKey.generate(Algorithm.ES256)
val app = OAuthClient(http, issuer = "https://id.example.com", client = secret, dpop = key)
val api = http.with(oauth, app.clientCredentialsTokens(["read"]))

// The API: a name, and an authentication that says the key of a token.
val oauth = Security.oauth2(flow).protectedResource("https://api.example.com")
val dpop = oauth.dpop()
val users = Endpoint(GET, "users", ok(text())).secured(dpop, "read")
val route = users.server(Authentication(dpop, scopes = { it.scopes }) { token ->
    val claims = verifier.verify(token)
    Bound(claims, claims.confirmation)
}) { who -> who.name }
```

The API:

- **The API has a name.** `dpop()` is of what `protectedResource(name)` returns, so an API without a name does not compile.
  A proof is about a URL (4.3), and its scheme, host and port are compared with the name. The `Host` of a request is what its
  sender wrote: an API that believed it would take a proof that was made for another API.
- **The authentication says the key.** A `dpop()` security is served by `Authentication(dpop, scopes = …) { … Bound(…) }` alone.
  The authentication of plain OAuth 2 does not compile for it. Its scopes are named `scopes` and not `granted`, so that the
  compiler still says which security is wrong when `granted` is said for a scheme without scopes.
- **`Bearer` is no credential**, unless `dpop(orBearer = true)`: then a token of no key is taken as a bearer token, and a token
  of a key never is (7.2). An error is said in the challenge of the scheme that the token came with, and a request without a
  credential is told both.
- **The method is compared as it is written, the URL as URLs are** (RFC 3986, 6.2): `HTTPS://API.example.com:443/users` is
  `https://api.example.com/users`. Query and fragment are left out (4.3).
- **A proof is good for 60 seconds**, `window`, give or take 30 for a clock that is off, `leeway`.
- **A proof is taken once** (11.1). Each `dpop()` gets its own `SeenOnce.inMemory()`
  by default. It remembers a hash of the verified key and proof ID until both
  the proof and any nonce window expire. Even a nonce challenge consumes the
  proof ID. `seen = null` disables replay checks and requires nonces to be off.
- **Algorithms**: every algorithm of a key pair that `kmp-jwt` reads. `ES256` is what the examples generate.
- **Server nonces are opt-in** (8.2, 9). Use
  `val dpop = oauth.dpop(nonces = DPoPNonces.inMemory())` to require them for
  HTTP and WebSocket requests. An otherwise valid proof with a missing or
  stale nonce gets a 401 with `use_dpop_nonce` and the current `DPoP-Nonce`.
  A successful response also carries the current nonce. Both responses use
  `Cache-Control: no-store`. Invalid or replayed proofs get no new nonce.
- **OpenAPI** has no words for it: the security is a scheme of the type `oauth2`, named `dpop`, whose description says how the
  token is sent.

Reuse the same security value for routes of the same API. The in-memory
policy keeps a window per API origin and verified key thumbprint. It rotates
on the first request after 30 seconds and accepts each nonce for up to 60
seconds from issuance, so concurrent calls can share it. Set `rotateEvery`
to change the interval. Each nonce lives for two intervals.

The in-memory stores are local to one process. If several instances serve
the same API, supply shared implementations of both `SeenOnce` and
`DPoPNonces`. Check and record each proof ID atomically. Read or rotate the
nonce window atomically, generating unpredictable values and returning only
unexpired ones. The window's `expiresAt` must cover both values.

The client:

- **One key for each `OAuthClient`.** It is not renewed.
- **Signed WebSocket handshakes** on Netty, OkHttp, Node and Deno share
  the API nonce with HTTP calls. A 401
  with a DPoP `use_dpop_nonce` challenge and one valid `DPoP-Nonce` permits
  one fresh proof with the same token. See [the handshake and its limits](engines.md#dpop-at-the-websocket-handshake).
- **One valid nonce per response** (8, 9) is kept for each origin, the one of an issuer apart from the one of an API there.
  An issuer's 400 JSON error or an API's 401 DPoP challenge with `use_dpop_nonce` permits one retry
  unless the request body is a stream. The nonces of the last 64 servers
  are kept. The 400 of an issuer that comes as a stream is read to see whether it asks for a nonce, up to 64 kB: one that
  says it is longer is given as it is, and one that does not say and turns out longer is a `BadResponse`, never a body that
  was cut. The 400 of an API is not read: an API asks in a header. Both numbers are ours.
- **Every request to the issuer has a proof.** The token endpoint of a client with a key is said as a whole URL, or the client
  is not made (`IllegalArgumentException`): a path alone has no URL to sign, and the token that came back would be bound to nothing.
- **A `dpop()` security writes `Authorization: DPoP`**, so a call that nothing proves, `http.with(dpop) { token }`, is refused by
  the API for its proof, and no bearer token was sent. With `orBearer = true` it writes `Bearer`, and a token that
  `AccessTokens` know to be bound goes as `DPoP` with its proof.
- **Where the API is, has to be known**, because the proof says it: the origin of the request, or `with(oauth, tokens, origin)`,
  or the name of the security. With none of them the call throws `IllegalStateException`: this is found when the call is
  made, not by the compiler. A `dpop()` security always has a name.
- **A token of type `Bearer` is taken** by a client with a key: the issuer decides. It goes without a proof to an API that
  takes bearer tokens. To an API of bound tokens alone it is not sent: the call throws `IllegalStateException`, which says
  that the issuer bound nothing. This is found when the call is made.
- **A token and its proof are chosen in one step.** `http.with(security, tokens)` sends the calls of `security` itself: it
  takes the token, writes it, proves it when the issuer bound it, and asks once more on a 401. Nothing is read back from a
  request, so clients of two issuers on one `HttpClient`, each with a key, never see each other's calls, and a request that
  is made by hand is not touched. It is how Duende's handler and oauth4webapi do it
  (`duende-foss/access-token-management/src/AccessTokenManagement/AccessTokenRequestHandler.cs`, `oauth4webapi/src/index.ts`,
  `resourceRequest`). It is built on `HttpClient.sending(security) { call -> … }` of `http`, which any credential can use.
  The middleware `renewedOnce()`, which found its token in the `Authorization` of a request, is gone.
- **A call that is written by hand** is proved by `app.proving(http)`, when it says `Authorization: DPoP <token>`.
- **A pushed login says `dpop_jkt`** (10) and has no proof of its own.

## Tokens and their life (RFC 6749)

- **`expires_in` of zero or less is a token that is over**: it is used for the call that asked for it, and the next call asks
  again. RFC 6749, 5.1 says that it is the lifetime in seconds, and nothing of a zero that means for ever. Spring takes it as
  expired a second after it was given (`OAuth2AccessTokenResponse.java:219` in `tools/review/research-frameworks/spring-security`).
  Without `expires_in` the life is not known, and the token is used until an API refuses it.
- **A renewed token is used by no call before `renewed` returned**: a call that comes while the application writes the tokens
  to a session waits for it.
- **A redirect of the token endpoint is not followed**, by any client of this library: `okHttpClient { }` is built without
  OkHttp's following of redirects, which would send the form again to where a 307 says. An `OkHttpClient` of your own is as
  you built it.
- **`tokenEndpoint()`, served, answers `Cache-Control: no-store` and `Pragma: no-cache`** (5.1).

## ID tokens (OpenID Connect Core, 3.1.3.7)

- **An ID token for this client and others is refused**, unless the others are in `IdTokenChecks(trustedAudiences = …)` (step 3),
  and so is a logout token (Back-Channel Logout 1.0, 2.6, 4). openidconnect-rs refuses the others by default
  as well (`set_other_audience_verifier_fn`, `tools/review/research-frameworks/openidconnect-rs/src/verification/mod.rs:159`). Spring and
  oauth4webapi take them when `azp` is this client (`OidcIdTokenValidator.java:80–92` in `tools/review/research-frameworks/spring-security`,
  `tools/review/research-frameworks/oauth4webapi/src/index.ts:4254`), and Nimbus checks only that this client is among them
  (`IDTokenClaimsVerifier.java:174` in `tools/review/research-frameworks/nimbus-oauth-sdk`).
- **An `azp` that a token has is this client, and none is asked for** (steps 4 and 5). The first text of the standard said
  that a token for several audiences should have one, and Spring, oauth4webapi and openidconnect-rs still ask for it; errata
  set 2 leaves it to extensions.

## Logins of a browser

- **A callback takes the answer to a login that was started for it**: the redirect URI of the pending login is its own, or it
  is a `BadCallback` and no issuer is asked (RFC 9700, 4.4.2.2). Two logins on one site may share their sessions.

- **A login that is started is kept on the server** for ten minutes, `lifetime`, and a browser that starts another replaces
  its own. A client that keeps no cookie leaves one for each `GET /login` until they are over: what limits that is a
  limit on requests, which is not here.
- **A `StepUp` with a `maxAge` shorter than the way back from the issuer** is met by no login: the callback answers
  `InsufficientLogin`, or the page asks for a login again, and the user has to log in each time. `maxAge` counts from when the
  user logged in at the issuer, without leeway. Nothing refuses a short one: no standard says what is too short.
- **A browser that keeps no session cookie** is sent to the issuer at every page. No counter stops that.
- **A logout that the issuer tells of is taken once** (OpenID Connect Back-Channel Logout 1.0, 2.6, where it is optional):
  `backChannelLogout(seen = …)` remembers the `jti` of a token until it expires, in memory by default, as `SeenOnce` does for
  the proofs of DPoP. A token that comes again is answered with a 400, also when the issuer only sends it again.
  It is remembered for as long as it is read: until it expires, and the leeway of `IdTokenChecks` after that.
- **A logout that failed is taken again**: when `ended` throws, as a store that is away does, the token is forgotten
  (`SeenOnce.forget`), the answer is the failure, and the issuer's next try ends the sessions (2.8). Two deliveries at the
  same moment end them once.
- **A logout token has no `nonce` member**, `null` neither (2.4).
- **A step-up in OpenAPI** is a description of the `WWW-Authenticate` header of the 401: OpenAPI has no field for it.

## Asking the issuer about a token (RFC 7662)

- `introspect(token)` is `null` for a token that is not in use, whatever the reason (2.2).
- Nothing is kept: the issuer is asked at every call, so a revoked token is refused at once. Keep answers yourself when the
  issuer is too far.
- `audience` is optional. With it, a token that the issuer says is for others is not in use, and neither is one whose `aud`
  is an empty list or no name. A token of which the issuer says no `aud` at all is taken: the member is optional (2.2).
- An issuer whose metadata lists `introspection_endpoint_auth_methods_supported` or `revocation_endpoint_auth_methods_supported`
  without the way of this client is not asked: a `BadResponse` (RFC 8414, 2). Each endpoint is held to its own list, so a
  resource server that the issuer knows at the introspection endpoint alone is made, and asks there; a client that no
  endpoint takes is refused when it is made.
- A token that the issuer says another issuer gave is a `BadResponse`.

## The metadata of an API (RFC 9728)

- The name of an API is said on the security: `Security.oauth2(flow).protectedResource(name)`. A 401 then says where the
  metadata is, and `protectedResource(ProtectedResource(…))` is the route that serves it.
- A client reads it with `protectedResource(http, name)`. Nothing reads `resource_metadata` out of a 401 by itself.
- **A URL out of a 401 is a URL that a stranger wrote.** `protectedResource(http, name, at = …)` asks it with the client that
  it is given, over https, without following a redirect, and reads 256 kB at most. It does not know which addresses are
  inside your network: a client that reads such URLs of APIs that it does not know is given an `http` that cannot reach them
  (RFC 9728, 7.7).
- The route of the metadata is at the path of the name. A name whose path has an empty segment, a slash at its end or an
  escaped `/` has no route in this library, and `protectedResource(ProtectedResource(…))` throws: serve it with a handler of your own.
- A name is a URL of https, or of http on this machine or on a host of `plainHttp` (1.2): `protectedResource("http://api:8080", plainHttp = ["api"])`.
  It is the list that a client has for its issuer, `PlainHttpHosts`, so one value says both. Authlib and oauth4webapi take
  https alone unless they are told otherwise (`AUTHLIB_INSECURE_TRANSPORT`, `allowInsecureRequests`); Spring, Quarkus and
  Micronaut do not check.

## Pushed logins (RFC 9126)

- `PushedRequests.WhenOffered` is the default: pushed when the metadata of the issuer has the endpoint. `Never` and `Always`
  are the others.
- Only a 201 is read (2.2), and its `request_uri` is a URI. `expires_in` is not used, whatever it says: the user is sent at once.
- A client that signs who it is says the token endpoint as the audience of its JWT, also here: an issuer has to take that
  (2). `ClientAuthentication.PrivateKeyJwt` takes another audience.

## Which API a token is for (RFC 8707)

- `resources` is said for each call: `authorization`, `refresh`, `clientCredentials`, `clientCredentialsTokens`, `userTokens`.
  A resource is an absolute URI without a fragment (2), each part with the characters that it may have (RFC 3986, 3), or the call throws `IllegalArgumentException`.
- The device flow takes none.

## Against an issuer that we did not write

`auth/http-oidc-tests/test/KeycloakTest.kt` runs against Keycloak in Docker: tokens of a client, introspection and revocation,
a login of a user with and without a pushed request, the UserInfo endpoint, a refresh, and a token that is bound to a key, at
the token endpoint, at the UserInfo endpoint and at an API of ours. The device flow and a logout that the issuer tells of are
not in it. Two things that Keycloak does and that are no mistake of either side:

- It says of a token only to a client that is in the `aud` of the token, and `{"active": false}` to every other: `introspect`
  is `null` then. A resource server is made an audience of the tokens that it asks about.
- It answers a pushed login with a redirect to its login page, where a login in the URL gets the page at once.

## Not built

| What | Standard | When |
|---|---|---|
| Nonces that an API gives for a proof | RFC 9449, 8 and 9 | Later |
| Tokens that are bound to a client certificate | RFC 8705 | Later |
| Token exchange | RFC 8693 | Later |
| Signed login requests and responses | RFC 9101, JARM | Not planned |
| Dynamic client registration | RFC 7591 | Not planned |
| Rate limits | | With resilience, not here |
