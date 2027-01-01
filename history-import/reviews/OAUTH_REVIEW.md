# OAuth 2 and OpenID Connect review

**Recommendation at `2a3ed81` — hold the merge.** The most important fixes are to enforce DPoP
when requested, prevent credentials from following redirects, bind callbacks to the issuer that
started the login, and check trust in every ID token audience.

> This review covers `2a3ed815447815e3b1414d9850c5db1b93ca5a35`. The branch advanced by four
> commits to `4025185` before this report was saved. Those commits have not been reviewed here.
> All source locations refer to the reviewed revision. Use `git show 2a3ed81:path/to/file` to
> inspect the original lines.

The requested range `f8fefdf^..2a3ed81` contains nine commits. The branch had 45 commits since
its common ancestor with `main`, `aefaa07`. I reviewed the five new protocol features and followed
their dependencies into earlier client, login, session and token verification code. I read the RFCs
independently and checked the project documentation after forming the findings.

## Evidence

```sh
tack test http-oauth,http-oidc,http,kmp-jwt -p jvm
```

| Module | Passed | Failed |
| --- | ---: | ---: |
| `http-oauth` | 71 | 0 |
| `http-oidc` | 18 | 0 |
| `http` | 263 | 0 |
| `kmp-jwt` | 42 | 0 |
| **Total** | **394** | **0** |

**Tested** means an existing JVM test exercised the reported behaviour. **Reading** means I
traced the code without running a dedicated reproducer. No tests were added. The suite ran in
a shared worktree with concurrent edits. The quotations below are excerpts from the linked
sections. Where a finding concerns an API guarantee or a recommendation, the text distinguishes
it from a protocol requirement.

## High priority

### 1. The default token endpoint silently skips DPoP

**Reading** · `http-oauth/src/OAuthClient.kt:281,821–831` · `http-oauth/src/Metadata.kt:152–158` · `http-java/src/Java.kt:77–82`

```kotlin
OAuthClient(
    javaClient("https://id.example.com"),
    ClientAuthentication.Basic("app", secret),
    dpop = key,
).clientCredentials()
```

The default token endpoint is `"token"`. A relative path leaves `request.origin` null until the
engine resolves it. The proof middleware runs first and forwards the request unchanged. The issuer
can return an ordinary bearer token, which the client accepts.

[RFC 9449 §5](https://www.rfc-editor.org/rfc/rfc9449.html#section-5) says “the client MUST provide
a valid DPoP proof JWT” when requesting a bound token. The missing proof is the defect.
Section 5 permits accepting a bearer response when the application does not require binding.

`docs/standards.md:209` promises a proof on every token request. The token-endpoint examples in
`http-oauth/test/DPoPTest.kt:73,99–104` use absolute URLs.

**Fix first.** Resolve the destination before signing or fail locally when the signing middleware
cannot determine it. Give callers a way to require a bound response.

### 2. A DPoP-secured endpoint can send a bearer credential

**Reading** · `http/src/Security.kt:333,543–547,945–953` · `http-oauth/src/OAuthClient.kt:606–611` · `http-oauth/src/AccessTokens.kt:61–66,179–189`

```kotlin
val users = Endpoint(GET, "users", ok(text())).secured(dpop)
val call = users.client(http) { accessToken }
```

Invoking this client writes `Authorization: Bearer` without a proof. `DPoP.write` delegates to
`Bearer.write`. The separate `app.proving(http)` middleware only acts on a request that already
uses the DPoP authorization scheme.

There is also a race in the automatic middleware. Pause a request after it obtains token A,
renew twice to B and C, then resume the request. The lookup only knows the current and previous
tokens. A can go out as bearer because the middleware no longer knows its type.

[RFC 9449 §7](https://www.rfc-editor.org/rfc/rfc9449.html#section-7) requires “both a DPoP proof”
and the access token for a DPoP-protected resource. The compatibility allowance in §7.2 for a
bearer-only resource does not explain the behaviour of an endpoint explicitly declared DPoP-only.

**Fix first.** Carry the token type and signer together through request encoding. Refuse an
unproved send on a DPoP-only endpoint.

### 3. OkHttp can forward client secrets and refresh tokens across redirects

**Reading, including OkHttp 5.5.1** · `http-oauth/src/OAuthClient.kt:255–257,615–631` · `http-okhttp/src/OkHttp.kt:58–69,116–126`

Use the default OkHttp engine with `ClientAuthentication.Post`. A refresh request receives
`307 Temporary Redirect` or `308 Permanent Redirect` with a different HTTPS origin in `Location`.
The engine can forward the form containing `client_secret` and `refresh_token` before `asked()`
sees a response. Dropping the Authorization header does not remove credentials in the body.
The PAR and introspection senders inherit the same behaviour.

[RFC 6749 §10.4](https://www.rfc-editor.org/rfc/rfc6749.html#section-10.4) says refresh tokens
“MUST be kept confidential in transit and storage”. See OkHttp's
[redirect handling](https://github.com/square/okhttp/blob/parent-5.5.1/okhttp/src/commonJvmAndroid/kotlin/okhttp3/internal/http/RetryAndFollowUpInterceptor.kt#L274-L308)
and [method selection](https://github.com/square/okhttp/blob/parent-5.5.1/okhttp/src/commonJvmAndroid/kotlin/okhttp3/internal/http/HttpMethod.kt#L43-L49).

The client KDoc warns about this, while `docs/standards.md:186` promises that redirects are
refused. Enforce that policy at the transport boundary for issuer requests.

### 4. Distinct callback routes do not reliably prevent issuer mix-up

**Reading** · `http-oauth/src/Login.kt:112–115,170–176` · `http-oauth/src/OAuthClient.kt:473–489`

Configure two issuers manually. Both use client ID `app`, omit the issuer identifier and return
no `iss`. Give them different callbacks, `/callback/a` and `/callback/b`, with a shared `Sessions`
instance and the default pending-login cookie name.

Start a login through A. Submit its code and matching state to B's callback in the same browser.
B can read A's pending login. The client IDs match and both issuer identifiers are null. Nothing
checks the pending redirect URI against the callback route receiving the response. B's token
endpoint can receive A's code and PKCE verifier even if the exchange ultimately fails.

[RFC 9700 §4.4.2.2](https://www.rfc-editor.org/rfc/rfc9700.html#section-4.4.2.2) says,
“If there is a mismatch, the client MUST abort the flow.”

**Fix first.** Bind pending authorizations to the client configuration and compare the stored
redirect URI with the configured callback before exchanging the code.

### 5. OpenID Connect accepts additional audiences without establishing trust

**Tested** · `kmp-jwt/src/Jwt.kt:181–189` · `http-oauth/src/OAuthClient.kt:738–750,791–795` · `http-oidc/test/OpenIdClientTest.kt:138–140`

An otherwise valid ID token contains `{"aud":["other","app"],"azp":"app"}`. The generic verifier
finds `app` in the array and the OpenID layer checks `azp`. Neither establishes that the client
trusts `other`. The existing test explicitly expects a successful login and passed.

[OpenID Connect Core §3.1.3.7, step 3](https://openid.net/specs/openid-connect-core-1_0.html#IDTokenValidation)
requires rejection if the ID token “contains additional audiences not trusted by the Client.”

Keep generic JWT audience matching separate. In the OpenID layer, require explicit trust in any
additional audiences.

### 6. Dynamic resource discovery can reach internal destinations

**Reading** · `http-oauth/src/ProtectedResource.kt:60–75` · `http-oauth/src/Metadata.kt:93–107,119–130`

With an untrusted `at` value such as `https://127.0.0.1/metadata`, the URL policy permits an
outbound request. Loopback HTTP is also implicitly trusted. Comparing the returned resource
identifier happens after the connection attempt. Actual reachability depends on the transport
and deployment.

[RFC 9728 §7.7](https://www.rfc-editor.org/rfc/rfc9728.html#section-7.7) says,
“Clients SHOULD take appropriate precautions against SSRF attacks”.

Provide a destination policy for dynamic discovery, separate from the development-time HTTP
exception. The risk arises when applications pass through URLs from untrusted resource challenges.

## DPoP correctness and state

### 7. Authorization-server and resource-server nonces overwrite one another

**Reading** · `http-oauth/src/DPoP.kt:47–48,70–77` · `http-oidc/src/OpenIdClient.kt:319–329`

1. `https://id.example.com/token` supplies nonce A on a successful response.
2. `https://id.example.com/userinfo` receives A and supplies nonce B.
3. The next refresh sends B to the token endpoint.

Both endpoints share one `Origin` entry in the same `Proofs` instance.
[RFC 9449 §8.2](https://www.rfc-editor.org/rfc/rfc9449.html#section-8.2) says,
“The client MUST use the new nonce value” until the authorization server replaces it.
[Section 9](https://www.rfc-editor.org/rfc/rfc9449.html#section-9) distinguishes resource-server
nonces from authorization-server nonces.

Separate nonce state by server role and identity. The map also retains every origin that has
supplied a nonce for the lifetime of the client, without a capacity or expiry policy.

### 8. Proof URL comparison equates distinct reserved characters

**Reading** · `http-oauth/src/DPoP.kt:182–183` · `http/src/Engine.kt:124–143,198–200`

```text
Signed htu    https://api.example.com/accounts;a
Request       https://api.example.com/accounts%3Ba
```

Both paths become the same decoded segment. An otherwise valid proof for one passes the URL
comparison for the other. This matters when an intermediary distinguishes those targets.

[RFC 9449 §4.3, item 9](https://www.rfc-editor.org/rfc/rfc9449.html#section-4.3) requires
matching the target URI. [RFC 3986 §2.2](https://www.rfc-editor.org/rfc/rfc3986.html#section-2.2)
states, “URIs that differ in the replacement of a reserved character with its corresponding
percent-encoded octet are not equivalent.”

Preserve enough of the original request target to distinguish reserved escapes during verification.

### 9. Replay protection has an expiry boundary error and accepts infinite windows

**Reading** · `http-oauth/src/DPoP.kt:127–134,156–165,185–190`

Set `window = 60.seconds` and `leeway = Duration.ZERO`. Accept a proof issued at second 100, then
present it again at exactly second 160. The freshness check accepts equality while the replay
store treats the entry as expired at equality. The same proof can pass twice at the boundary.

Separately, `window = Duration.INFINITE` passes configuration validation. It removes the age
limit and makes replay-store entries effectively permanent.

[RFC 9449 §11.1](https://www.rfc-editor.org/rfc/rfc9449.html#section-11.1) requires acceptance
for “a limited time”. Single-use tracking is optional under the RFC, but the default store promises
it. Use consistent expiry comparisons and validate window and leeway settings.

### 10. Streamed nonce challenges are never retried

**Reading** · `http-oauth/src/DPoP.kt:70–77,91–100` · `http-java/src/Java.kt:125–128`

Return HTTP 400 with `DPoP-Nonce: A` and chunked JSON `{"error":"use_dpop_nonce"}` without a
Content-Length. The JDK engine returns `Content.Stream`. `asksNonce` only parses `Content.Bytes`,
and `send` independently skips retries for streamed responses.

[RFC 9449 §8](https://www.rfc-editor.org/rfc/rfc9449.html#section-8) describes the client as
“expected to retry” the token request. This is an interoperability issue. Response framing alone
prevents an otherwise replayable request from being retried. `docs/standards.md:211` promises
the retry, and the existing nonce tests use buffered bodies.

## Introspection, metadata, PAR and resource indicators

### 11. An explicitly empty audience bypasses the requested audience check

**Reading** · `http-oauth/src/Introspection.kt:29–34` · `http-oauth/src/OAuthClient.kt:551–557`

Call `api.introspect("token", audience = "https://billing.example")`. An issuer response of
`{"active":true,"aud":[]}` returns an active result. The audience check runs only when the parsed
set is nonempty. An incorrectly typed `aud` also becomes an empty set.

[RFC 7662 §2.2](https://www.rfc-editor.org/rfc/rfc7662.html#section-2.2) defines `aud` as a
“Service-specific string identifier or list of string identifiers representing the intended
audience for this token”.

Omission is legitimate and the issuer may already have checked the resource server. When the
caller requests audience validation, distinguish omission from an explicitly empty or malformed
claim. This is an API safety concern.

### 12. Introspection depends on the token endpoint's authentication methods

**Reading** · `http-oauth/src/Metadata.kt:23–42` · `http-oauth/src/OAuthClient.kt:922–940,974`

An otherwise valid metadata document advertises different methods for the two endpoints.

```json
{
  "token_endpoint_auth_methods_supported": ["private_key_jwt"],
  "introspection_endpoint_auth_methods_supported": ["client_secret_basic"]
}
```

A resource server using Basic for introspection is rejected during discovery because the token
endpoint does not accept Basic. The introspection-specific metadata is never read.

[RFC 8414 §2](https://www.rfc-editor.org/rfc/rfc8414.html#section-2) defines
`introspection_endpoint_auth_methods_supported` as a “JSON array containing a list of client
authentication methods supported by this introspection endpoint.”

An introspection-only consumer should be able to use this issuer.

### 13. Protected-resource metadata fails for valid encoded paths

**Reading** · `http-oauth/src/ProtectedResource.kt:43–46` · `http/src/Path.kt:76–80,213,222` · `http/src/Security.kt:267–272`

```kotlin
protectedResource(ProtectedResource("https://example.com/team%20one"))
```

The route registers the literal segment `team%20one`. The HTTP parser delivers `team one`.
A GET to `/.well-known/oauth-protected-resource/team%20one` cannot match the advertised route.
Splitting the route into words also loses empty segments.

[RFC 9728 §3](https://www.rfc-editor.org/rfc/rfc9728.html#section-3) says resources supporting
metadata “MUST make a JSON document” available at the derived URL. Separately, the security
builder accepts `http://example.com` even though [§1.2](https://www.rfc-editor.org/rfc/rfc9728.html#section-1.2)
defines an identifier that “uses the https scheme and has no fragment component”.

### 14. Resource indicators are only partially validated

**Reading** · `http-oauth/src/OAuthClient.kt:983–988`

Each of the following passes `resourceIndicator` when supplied in `clientCredentials(resources = …)`.

```text
https://api.example.com/a b
https://api.example.com/%ZZ
éxample:api
```

The validator checks the scheme-like prefix and absence of a fragment. It permits non-ASCII
scheme characters and does not check the remaining URI syntax.

[RFC 8707 §2](https://www.rfc-editor.org/rfc/rfc8707.html#section-2) says,
“Its value MUST be an absolute URI, as specified by Section 4.3 of [RFC3986].”

Use URI validation that also preserves valid non-HTTP identifiers such as `urn:example:files`.

### 15. PAR accepts malformed successful responses

**Reading** · `http-oauth/src/TokenEndpoint.kt:184–187` · `http-oauth/src/OAuthClient.kt:454–456`

Both HTTP 201 bodies below lead to an authorization URL.

```json
{"request_uri":"not a URI"}
```

```json
{"request_uri":"urn:example:request","expires_in":-1}
```

[RFC 9126 §2.2](https://www.rfc-editor.org/rfc/rfc9126.html#section-2.2) defines `expires_in` as
“A JSON number that represents the lifetime of the request URI in seconds as a positive integer.”

The immediate redirect explains why the client does not schedule expiry. It still accepts a
missing or negative lifetime and checks the URI only for an empty string. This is a response
validation gap. Section 2.2 describes the issuer's response format.

### 16. PAR JWT authentication defaults to the token endpoint audience

**Reading** · `http-oauth/src/OAuthClient.kt:448,619–622,834–841`

With issuer `https://id.example.com` and token endpoint `https://id.example.com/token`, the
default PAR assertion uses the token endpoint URL.

[RFC 9126 §2](https://www.rfc-editor.org/rfc/rfc9126.html#section-2) says the issuer identifier
“SHOULD be used as the value of the audience”. This is a recommendation with limited
interoperability risk. A compliant authorization server must also accept the token endpoint URL.

## Additional findings in the older commits

### 17. Refresh rotation publishes tokens before persistence completes

**Reading** · `http-oauth/src/AccessTokens.kt:54–58,77–93,131–135`

Caller A receives rotated tokens and suspends in `renewed(tokens)` while writing to persistent
storage. Caller B enters `token()`, observes the new volatile `kept` value and returns it without
waiting for persistence. The API promises that `renewed` runs before any call uses the new tokens.

[RFC 6749 §6](https://www.rfc-editor.org/rfc/rfc6749.html#section-6) requires replacing the old
refresh token. [RFC 9700 §4.14.2](https://www.rfc-editor.org/rfc/rfc9700.html#section-4.14.2)
explains the consequence of rotation. “The previous refresh token is invalidated”.

If persistence fails and the process terminates, the session can be left with the spent token.
`http-oauth/test/AccessTokensTest.kt:138–148` confirms that tokens remain available in memory after
a failed write. It does not exercise concurrent publication. Add a test that suspends the callback
and checks when the second caller can proceed.

### 18. An immediately expired token becomes indefinitely fresh

**Reading** · `http-oauth/src/OAuthClient.kt:646` · `http-oauth/src/AccessTokens.kt:70–73`

```json
{"access_token":"a","token_type":"Bearer","expires_in":0}
```

`takeIf { it > 0 }` converts zero to null. The cache treats null as no known expiry and continues
returning the token until a resource server rejects it.

[RFC 6749 §5.1](https://www.rfc-editor.org/rfc/rfc6749.html#section-5.1) defines `expires_in` as
“The lifetime in seconds of the access token.” [Appendix A.14](https://www.rfc-editor.org/rfc/rfc6749.html#appendix-A.14)
permits zero in the grammar. Preserve the difference between zero and an omitted lifetime.

### 19. The public token endpoint omits mandatory cache protection

**Reading** · `http-oauth/src/TokenEndpoint.kt:96–97`

A handler returning `Tokens("secret", "Bearer", 3600)` through `tokenEndpoint().server(...)`
produces a JSON response without declaring either required cache header.

[RFC 6749 §5.1](https://www.rfc-editor.org/rfc/rfc6749.html#section-5.1) requires
`Cache-Control: no-store` and `Pragma: no-cache` on these responses. The endpoint appears primarily
intended for test issuers, which reduces its practical impact. It is public and documented as an
issuer endpoint.

## Suggested order of work

1. Make proof generation mandatory for DPoP-only requests and explicit when obtaining tokens.
2. Enforce the issuer redirect policy before the transport can forward credentials.
3. Bind callbacks to their issuer configuration and redirect URI.
4. Require trust in additional ID token audiences and revise the existing acceptance test.
5. Separate nonce state and add deterministic replay-boundary and refresh-publication tests.

## Review boundaries

I reviewed token introspection, protected-resource metadata, pushed authorization requests,
resource indicators and DPoP. I also traced relevant earlier OAuth, OpenID Connect, session and
JWT paths. I did not exhaustively audit every line of all 45 commits, cryptographic primitives,
JWE, browser-specific behaviour, every HTTP engine or the OpenAPI generator. I did not run
Wasm, Native or live-provider integration tests. No source or test files were changed for this review.
