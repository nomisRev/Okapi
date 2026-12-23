# 35. OAuth clients

Build on [form bodies](24-form.md) and the existing endpoint and client credential APIs.
Start with client credentials and authorization code with PKCE. Use the same typed form
and error handling in a test issuer and a real client. Keep acquiring a credential separate
from [verifying a JWT](26-jwt-without-http.md).

Before implementation decide who owns the redirect session, client authentication, scope
requests and refresh. Check the flows against RFC 6749, RFC 7636 and RFC 9700. Leave
provider-specific login pages to applications. Exercise a rejected redirect, cancellation,
a failed token request and a successful authenticated endpoint call with a fake issuer.
Check that diagnostics and request logs contain no credentials.

## The standards (2026-12-23)

`http-oauth` is the client: it gets tokens. An API that takes them has `Security.oauth2` in `http` (RFC 6750) and the verifier of
`kmp-jwt`. An issuer of our own is not planned; the one in the tests is `tokenEndpoint().server(…)`.

| Standard | What of it | State |
|---|---|---|
| RFC 6749, OAuth 2.0 | The token endpoint and its errors (3.2, 5), client authentication (2.3.1), authorization code (4.1), client credentials (4.4), refresh (6), `state` (10.12) | Built |
| RFC 6749, 4.2 and 4.3 | The implicit and the password grant | Never: RFC 9700, 2.1.2 and 2.4 |
| RFC 6750, bearer tokens | `Authorization: Bearer`, the 401 and its `error` | In `http` |
| RFC 7636, PKCE | `S256` for every login, of a confidential client too | Built |
| RFC 9700, security best current practice | PKCE always, no implicit and no password grant, the mix-up defence | Built as far as a client decides it. Open: refresh tokens that rotate are kept by the application |
| RFC 9207, `iss` in the redirect | Another issuer than the expected one is refused | Built. A missing `iss` is refused once the metadata says that the issuer sends it |
| RFC 8414, metadata of the issuer | `.well-known/oauth-authorization-server`: the endpoints, what the issuer supports | Next |
| RFC 7523 with RFC 7521, `private_key_jwt` | A client that authenticates with a signed JWT (`kmp-jwt` signs it), which RFC 9700, 2.5 prefers to a secret | Next |
| RFC 7009, revocation | Giving a token back at logout | Next |
| RFC 8252, native apps | The loopback redirect of a command-line tool or a desktop app, with a port of its own | Later, with an example |
| RFC 8628, device grant | A login on a device without a browser | Later |
| RFC 7662, introspection | An API that asks the issuer about an opaque token | Later, on the side of the API |
| RFC 9068, JWT access tokens | `typ: at+jwt`, `aud`, `scope` | In `kmp-jwt` (`type` of the verifier) |
| RFC 8707, resource indicators | `resource` in the requests | Later; `parameters` of `authorization` takes it today |
| RFC 9126 (PAR), RFC 9449 (DPoP), RFC 8705 (mTLS), RFC 9101 (JAR) | What FAPI 2.0 asks of a client | Later, and in this order |
| RFC 8693 token exchange, RFC 7591 dynamic registration, RFC 9728 metadata of the API | | Not planned |
| OAuth 2.1 (draft-ietf-oauth-v2-1) | RFC 6749 with RFC 7636, RFC 8252 and RFC 9700 in one text | It is what the rows above add up to; cited when it is an RFC |

OpenID Connect goes on top, as a module of its own (`http-oidc`, a name of mine) on `http-oauth`, `http-jwt` and `kmp-jwt`. It is not an RFC:
the specifications are the OpenID Foundation's.

| Specification | What of it |
|---|---|
| OpenID Connect Core 1.0 | The `openid` scope, `nonce`, the ID token and its validation (3.1.3.7: `iss`, `aud`, `azp`, `exp`, `nonce`, `at_hash`), the UserInfo endpoint (5.3) and that its `sub` is the one of the ID token |
| OpenID Connect Discovery 1.0 | `.well-known/openid-configuration`, and that its `issuer` is the one that was asked (4.3). It gives `jwks_uri` to `Jwks` |
| RP-Initiated Logout 1.0, Back-Channel Logout 1.0 | Logging out at the issuer, and being told of a logout |
| RFC 7515, 7517, 7518, 7519, 8725 | The signature and the claims of the ID token: `kmp-jwt` has them |
| FAPI 2.0 Security Profile | The strict profile: PAR, a sender-constrained token (DPoP or mTLS), `private_key_jwt` |

`Tokens.idToken` and the `parameters` of `authorization` (for `nonce`) are in `http-oauth` so that OpenID Connect needs no second token endpoint.

## Built (2026-12-23, branch `oauth`)

```kotlin
val id = nettyClient("https://id.example.com")
val app = OAuthClient(id, ClientAuthentication.Basic("app", secret), token = "oauth/token", issuer = "https://id.example.com")

// A token for the client itself. In `context(Raise<OAuthProblem>)`.
val tokens = app.clientCredentials(["users:read"])
val api = nettyClient("https://api.example.com").with(oauth) { tokens.accessToken }

// The login of a user. `login` is kept by the application until the redirect comes back.
val login = app.authorization("https://id.example.com/authorize", "https://app.example.com/callback", ["openid"])
// … redirect the browser to login.url …
val landing = Endpoint(GET, "callback", ok(text())) { callback }
landing.server { callback -> app.exchange(login, callback).accessToken }

app.refresh(tokens.refreshToken)
```

`tokenEndpoint(path)` is a `Secured` endpoint of this library: a form in, `Tokens` out, `OAuthError` for a 400 or a 401, and
`clientBasic` (`Security.basic().optional()`) for the client. The issuer of the tests (`http-oauth/test/Issuer.kt`) serves it.
`OAuthClientTest` has a rejected redirect, a failed token request, a call of an API with the token, and that the text of no value shows a credential.

Choices of mine, each the simplest that can change, for the four that the issue asks to decide first:

- **The redirect session is the application's.** `authorization(…)` gives an `Authorization` (url, state, verifier, redirect), which is
  serializable, and `exchange(login, callback)` takes it back. The library keeps nothing: it has no cookies and no sessions yet.
- **Client authentication is a value given once**: `Basic` (every issuer takes it, RFC 6749, 2.3.1), `Post`, `Public`. `private_key_jwt` is next.
- **Scopes are a `Set<String>` of each call.**
- **Refresh is a call**, `refresh(token)`. Nothing keeps a token and renews it yet.

And besides:

- `OAuthClient(http, …)` takes the HTTP client of the issuer's host and the path of the token endpoint, as `Jwks(issuer, path)`, and
  the authorization endpoint is a whole URL, because the browser goes there and not our client. The URLs of `Security.oauth2(…)` are not read.
- One `TokenRequest` for every grant, as the form is one, and not a sealed type of grants.
- `tokenEndpoint` builds its record with `record(…)` by hand, opted in to `GeneratedApi`: KSP is not set up for a KMP library module.
- A status that the standard does not have, or a body that is not the JSON of a token, is `BadResponse(reason)`; a network that fails stays the `IOException` of the client.
- The names: `OAuthClient`, `ClientAuthentication`, `Authorization`, `Callback`, `callback`, `Tokens`, `OAuthProblem`, `OAuthError`, `BadResponse`, `BadCallback`, `clientBasic`.

Not built: a token that is kept until it runs out and renewed for `client.with(oauth) { … }` (it needs a word on what the credential
of a client does when the issuer refuses), the metadata, cancellation in the tests, and no independent review yet.
