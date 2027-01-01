# OAuth 2 and OpenID Connect review, round 2

**Recommendation at `9077e55` — hold the merge.** Two issues take priority. Stacking credentials
on one HTTP client can replace a valid DPoP proof with one signed by the wrong key. A temporary
session-store failure can also leave a user logged in while the server rejects the provider's
logout retry.

This review covers the ten commits in `2a3ed81..9077e55` on `oauth`. It follows up on
[the first review](OAUTH_REVIEW.md). All line numbers refer to
`9077e55ea22c474da0f5871984853d5200186a38`. To inspect a file at that revision, use
`git show 9077e55:path/to/file`.

| Disposition of the 19 original findings | Count | Original numbers |
| --- | ---: | --- |
| Resolved for the reported case | 11 | 1, 3, 4, 5, 7, 9, 10, 11, 17, 18, 19 |
| Partially resolved | 5 | 2, 12, 13, 14, 15 |
| Deliberately retained and documented | 3 | 6, 8, 16 |

## Evidence

```sh
tack test http-oauth,http-oidc,http,kmp-jwt,http-okhttp,http-openapi -p jvm
tack test http-oidc-tests -p jvm
```

| Module | Passed | Failed |
| --- | ---: | ---: |
| `http-oauth` | 77 | 0 |
| `http-oidc` | 18 | 0 |
| `http` | 263 | 0 |
| `kmp-jwt` | 42 | 0 |
| `http-okhttp` | 153 | 0 |
| `http-openapi` | 40 | 0 |
| `http-oidc-tests` | 5 | 0 |
| **Total** | **598** | **0** |

The five integration tests ran against Keycloak 26.8.4 in Docker. They cover client credentials,
introspection, revocation, login with and without PAR, ID tokens, UserInfo, refresh and DPoP.
They do not exercise back-channel logout or multiple signers on a shared client.

**Tested** means an existing passing test exercises the reported behaviour. **Reading** means
I traced the implementation without running a dedicated reproducer. Suggested regression cases
below are proposals. No tests were added.

## New findings

### R2-1. Stacked credentials can replace another client's DPoP proof

**High · Reading** · `http-oauth/src/AccessTokens.kt:70–80,183–184,199–214` ·
`http-oauth/src/DPoP.kt:109–114` · `http/src/Client.kt:231–243`

Configure two distinct DPoP securities for the same API origin. Give each client a different key.

```kotlin
val http = engine
    .with(securityA, clientA.clientCredentialsTokens())
    .with(securityB, clientB.clientCredentialsTokens())
```

A request for B first gets a proof from B. The inner middleware for A sees `Authorization: DPoP`
and selects A's signer without checking ownership. `proved` removes the existing proof header and
replaces it. A conforming server rejects B's token with A's proof.

The bearer path has a related problem. When a token falls outside the current and previous
tokens, `proves` falls back to `!plain`. A client that has never received a bearer response can
therefore convert an unrelated bearer credential into a DPoP request. Once the client has received
a bearer response, a delayed bound token can instead go out as bearer on a mixed-scheme endpoint.

[RFC 9449 §6](https://www.rfc-editor.org/rfc/rfc9449.html#section-6) requires that the proof key
“matches the one bound to the access token”.

**Fix and verify.** Carry the credential's type and signer through request construction. Test both
middleware orders, an unrelated bearer credential and a request delayed across two renewals.
Assert the thumbprint of the proof that reaches the wire.

### R2-2. A failed logout consumes the token before the session is cleared

**High · Reading** · `http-oidc/src/OpenIdClient.kt:440–447,454–455` ·
`http-oauth/src/SeenOnce.kt:34–42`

1. A provider sends a valid logout token. `firstOf` records its identifier.
2. The session store is temporarily unavailable. `ended(logout)` fails before removing the session.
3. The provider retries the same token while it is still valid.
4. The replay check returns HTTP 400 before the session store is called. The session remains active.

[OpenID Connect Back-Channel Logout §2.5](https://openid.net/specs/openid-connect-backchannel-1_0.html)
allows retransmission following “potentially recoverable errors”. Section 2.6 makes replay
detection optional. The reliability issue is that the store cannot distinguish a failed attempt
from a completed logout.

**Fix and verify.** Coordinate reservation, completion and failure with the logout action, or make
session removal and deduplication atomic. Moving `firstOf` after `ended` alone would let concurrent
duplicates through. Test a store that fails once before removing anything, a successful retry and
two simultaneous deliveries.

### R2-3. Logout replay protection can expire before token validity ends

**Medium · Reading** · `http-oidc/src/OpenIdClient.kt:426–427,443–444` ·
`http-oauth/src/OAuthClient.kt:129–134,827–830` · `kmp-jwt/src/Jwt.kt:168–173`

Set `IdTokenChecks(leeway = 5.minutes)`. Process a valid logout token, then deliver it again two
minutes after its `exp`. JWT verification still accepts it, but the replay record ended at
`exp + 1.minutes`. A subject-wide logout can run again and terminate sessions established since
the first delivery.

[Back-Channel Logout §2.6, step 8](https://openid.net/specs/openid-connect-backchannel-1_0.html)
says “Optionally verify that another Logout Token with the same `jti` value has not been recently received.” The library
promises single use when replay tracking is enabled.

**Fix and verify.** Derive the replay deadline from the verifier's actual expiry and configured
leeway. Preserve fractional seconds. Test a clock with leeway greater than one minute.

### R2-4. Logout tokens bypass the additional-audience trust check

**Medium · Reading** · `http-oidc/src/OpenIdClient.kt:417–427` ·
`http-oauth/src/OAuthClient.kt:725,764–781`

An otherwise valid logout token contains `{"aud":["app","untrusted-client"],"sub":"user-1"}`.
The generic verifier finds `app`. The logout path calls `signedClaims` and skips the check of
additional audiences in `checked`. The same audience list now fails ID token validation by default.

[Back-Channel Logout §2.6, step 4](https://openid.net/specs/openid-connect-backchannel-1_0.html)
says “Validate the `iss`, `aud`, `iat`, and `exp` Claims in the same way they are validated in ID Tokens.”

**Fix and verify.** Share the audience trust check across both paths. Keep ID-token-specific
requirements separate. Exercise an untrusted additional audience and an explicitly trusted one.

### R2-5. A logout token containing a null nonce is accepted

**Medium · Tested** · `http-oidc/src/OpenIdClient.kt:420` · `http-oidc/test/OpenIdClientTest.kt:74–80,450–454`

The passing positive test constructs a logout token with `"nonce":null` and expects HTTP 200.
The validator explicitly allows `JsonNull`.

[Back-Channel Logout §2.4](https://openid.net/specs/openid-connect-backchannel-1_0.html)
prohibits the member. “A `nonce` Claim MUST NOT be present.”

**Fix and verify.** Check membership with `"nonce" in payload`. Omit the member from the valid
fixture and reject both null and string values in separate cases with fresh token identifiers.

### R2-6. Reading a streamed nonce challenge can truncate an unrelated error

**Medium · Reading** · `http-oauth/src/DPoP.kt:85–106,118–130`

Return HTTP 400 with a `DPoP-Nonce` header and a streamed 70 KiB application error unrelated to
nonce negotiation. The middleware reads the body before deciding whether to retry. It stops at
the first chunk that would exceed 64 KiB and returns only the previous chunks. A single 70 KiB
chunk becomes an empty body.

[RFC 9449 §8](https://www.rfc-editor.org/rfc/rfc9449.html#section-8) permits other fields in
nonce responses. The 64 KiB limit is a local policy. The defect is silent loss of response data
when the middleware passes the response back to its caller.

**Fix and verify.** Preserve the body or signal an explicit size failure. Test the same error
as one large chunk and as several smaller chunks. The result should be independent of framing.

## Follow-up on the first review

Numbers below refer to [the first report](OAUTH_REVIEW.md). “Resolved” applies to the reported
case. The new findings above describe separate paths that can still fail.

### Resolved for the original cases

| Original | What changed |
| ---: | --- |
| 1 | Construction rejects a relative token endpoint when DPoP would otherwise be silently omitted. |
| 3 | Library-built OkHttp clients disable automatic redirects. Callers supplying their own clients still control that setting. |
| 4 | Distinct callback URIs now bind the callback to the issuer that started the login. |
| 5 | ID token validation checks additional audiences against `trustedAudiences`. See R2-4 for logout tokens. |
| 7 | Nonce storage separates issuer and resource roles and bounds the number of entries. |
| 9 | DPoP replay tracking covers the inclusive validity boundary and requires a finite window. |
| 10 | The client recognises streamed nonce challenges. See R2-6 for large responses. |
| 11 | Introspection rejects an explicit empty audience array when checking the audience. |
| 17 | Concurrent callers wait for `renewed` to complete before using the refreshed token. A concurrency test covers this. |
| 18 | A zero-lifetime token can be returned once. The next call renews it. |
| 19 | Token endpoint responses now set `Cache-Control: no-store` and `Pragma: no-cache`. |

### Partially resolved

**#2 — A DPoP request can still leave without a proof.**

**Tested** · `http/src/Security.kt:343–347` · `http-oauth/test/DPoPTest.kt:150–162`

`http.with(dpop) { "by-hand" }` sends `Authorization: DPoP by-hand` without a proof.
A separate case arises when a configured signer receives a bearer token from the issuer.
On a DPoP-only endpoint, changing the scheme and signing the request cannot bind that token
to the key. [RFC 9449 §7](https://www.rfc-editor.org/rfc/rfc9449.html#section-7) requires
both a bound token and a proof. The server rejects the request. The client could report the
configuration error before sending it.

**#12 — Introspection still depends on token endpoint authentication.**

**Reading** · `http-oauth/src/OAuthClient.kt:546–548,969–975` · `http-oauth/test/GrantsTest.kt:191–198`

Consider discovery metadata with these two fields.

```json
{
  "token_endpoint_auth_methods_supported": ["private_key_jwt"],
  "introspection_endpoint_auth_methods_supported": ["client_secret_basic"]
}
```

A Basic client intended only for introspection fails discovery at line 970 before it can call
`taken()`. The test covers the reverse mismatch. [RFC 8414 §2](https://www.rfc-editor.org/rfc/rfc8414.html#section-2)
defines the settings separately. Check the method for the endpoint the caller actually uses.

**#13 — Metadata paths can still lose structure.**

**Reading** · `http-oauth/src/ProtectedResource.kt:45–49` · `http/src/Path.kt:213`

The original `%20` case works. For `https://example.com/team//billing`, constructing the
metadata URL drops the empty segment. For `https://example.com/team%2Fbilling`, construction
throws. [RFC 9728 §3.1](https://www.rfc-editor.org/rfc/rfc9728.html#section-3.1) describes
inserting the well-known suffix before the path. Preserve the encoded path during insertion.

**#14 — URI validation still accepts malformed components.**

**Reading** · `http-oauth/src/OAuthClient.kt:1033–1045`

The original examples are handled. The shared validator for resource indicators and PAR request
URIs still accepts `https://example.com:abc/path`, `https://[broken/path` and
`https://example.com/a[b]`. It checks permitted characters without checking where they occur.
[RFC 3986 §3.2.3](https://www.rfc-editor.org/rfc/rfc3986.html#section-3.2.3) specifies
`port = *DIGIT`. [§3.2.2](https://www.rfc-editor.org/rfc/rfc3986.html#section-3.2.2) and
[§3.3](https://www.rfc-editor.org/rfc/rfc3986.html#section-3.3) constrain host and path syntax.

**#15 — A PAR response can omit its lifetime.**

**Reading** · `http-oauth/src/TokenEndpoint.kt:193–196` · `http-oauth/src/OAuthClient.kt:465–469`

HTTP 201 with `{"request_uri":"urn:example:request"}` succeeds. Adding `"expires_in":-1`
also succeeds. [RFC 9126 §2.2](https://www.rfc-editor.org/rfc/rfc9126.html#section-2.2)
requires the issuer to provide a “positive integer”. Accepting a malformed issuer response is
a client leniency issue. I would not block the merge on this alone.

### Deliberately retained decisions

| Original | Assessment |
| ---: | --- |
| 6 | The supplied HTTP client controls outbound destinations. Deployments accepting untrusted URLs need an explicit policy against server-side request forgery. See [RFC 9728 §7.7](https://www.rfc-editor.org/rfc/rfc9728.html#section-7.7). |
| 8 | DPoP comparison treats `/a;b` and `/a%3Bb` as equivalent. That matches the router's decoded paths. Intermediaries that distinguish them need to account for the documented departure from [RFC 3986 §2.2](https://www.rfc-editor.org/rfc/rfc3986.html#section-2.2). |
| 16 | Using the token endpoint URL as the audience for a PAR client assertion is interoperable with conforming issuers. [RFC 9126 §2](https://www.rfc-editor.org/rfc/rfc9126.html#section-2) requires them to accept that value. Close this concern. |

## Additional interoperability concern

**Requiring `azp` for multiple trusted audiences is a local policy.**

**Tested** · `http-oauth/src/OAuthClient.kt:779` · `http-oidc/test/OpenIdClientTest.kt:146–147`

With `other` explicitly trusted, the test expects rejection of an ID token containing
`"aud":["other","app"]` and no `azp`. [OpenID Connect Core, errata set 2, §3.1.3.7](https://openid.net/specs/openid-connect-core-1_0.html#IDTokenValidation),
steps 4 and 5, discuss validating `azp` when present. They no longer recommend requiring it
solely because multiple audiences are present. Document the stricter policy explicitly or
make it configurable.

## Priorities and limits

1. Preserve the association between each credential and its signer through request construction.
2. Make failed logouts retryable, align replay retention with token validity and share audience
   validation. Reject any logout token containing a `nonce` member.
3. Preserve application responses during nonce handling and separate introspection discovery
   from token endpoint authentication. Follow up on URI parsing and PAR lifetime handling.

I did not rerun Wasm or Kotlin/Native tests, audit cryptographic primitives or add regression
tests. The JVM results cover existing suites only. Cases marked **Reading** still need targeted
tests.
