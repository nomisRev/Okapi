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
| RFC 7523 with RFC 7521, `private_key_jwt` | A client that authenticates with a signed JWT (`kmp-jwt` signs it), which RFC 9700, 2.5 prefers to a secret | Built: `ClientAuthentication.PrivateKeyJwt` |
| RFC 7009, revocation | Giving a token back at logout | Built: `OAuthClient.revoke` |
| RFC 8252, native apps | The loopback redirect of a command-line tool or a desktop app, with a port of its own | Later, with an example |
| RFC 8628, device grant | A login on a device without a browser | Built: `deviceAuthorization` and `deviceTokens` |
| RFC 7662, introspection | An API that asks the issuer about an opaque token | Built: `OAuthClient.introspect`. Nothing is kept between two calls |
| RFC 9068, JWT access tokens | `typ: at+jwt`, `aud`, `scope` | In `kmp-jwt` (`type` of the verifier) |
| RFC 8707, resource indicators | `resource` in the requests | Built: a `resource` in `parameters` of `authorization` is said again by `exchange`; `refresh`, `clientCredentials` and the two token caches take `resources`. Not in the device flow |
| RFC 9126, pushed authorization requests | The login is sent to the issuer by the client, and the browser carries a reference | Built: `authorization` pushes when the metadata has the endpoint, as ASP.NET Core does; `PushedRequests` says otherwise |
| RFC 9449 (DPoP) | A token that is of use with the key of its client alone | Built, client and API: `OAuthClient(dpop = key)`, `oauth.dpop()`. The API issues no nonces yet |
| RFC 8705 (mTLS), RFC 9101 (JAR) | What FAPI 2.0 asks of a client besides | mTLS later; JAR not planned |
| RFC 9728, metadata of the API | Which issuer gives the tokens of an API, said by the API | Built: `Security.oauth2(flow).protectedResource(name)` for the 401, `protectedResource` for the document and for reading it |
| RFC 8693 token exchange, RFC 7591 dynamic registration | | Not planned |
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

`Tokens.idToken` and the nonce of a login that asks for `openid` are in `http-oauth`, so that OpenID Connect needs no second token endpoint.

### `http-oidc`, built

```kotlin
val google = OpenIdClient<StandardClaims>(http, "https://accounts.google.com", ClientAuthentication.Basic(id, secret))
val login = OAuthLogin(google, "https://app.example.com/callback", sessions, scopes = ["email"])
routes(login.start(), login.callback { signedIn -> User(signedIn.claims.subject, signedIn.claims.email) }, sessions.logout())
```

- The shape of Rust's `openidconnect`, which Simon chose: the claims are a class of the application (`StandardClaims` is the one of Core 5.1),
  and the only way to one is `OpenIdTokens.claims`, out of the check of Core 3.1.3.7. Nothing decodes an ID token without it.
- The check: a key of `jwks_uri` (`Jwks` of `http-jwt`), `iss`, `aud`, `azp` when there is one, `exp`, `iat`, `sub`, and the nonce.
  A failure is `BadIdToken`, a problem of `http-oauth`, so that one `Raise<OAuthProblem>` carries a login. Keys that cannot be read are a `BadResponse`.
- `OAuthLogin` takes a `LoginClient<T>`, which `OAuthClient` (`T = Tokens`) and `OpenIdClient<C>` (`T = OpenIdTokens<C>`) are.
- `logoutUrl(idToken, returnTo, state)` is the URL of RP-Initiated Logout 1.0, 2, or `null` when the provider has none.
- Choices of mine: the names `OpenIdClient`, `OpenIdTokens`, `StandardClaims`, `LoginClient`, `BadIdToken`, `logoutUrl`, `HttpClient.at(url, plainHttp)`;
  the nonce is made by `http-oauth` for the scope `openid`, as Spring makes it; `at_hash` is not compared (optional in the code flow, 3.1.3.8);
  an audience of several without `azp` is taken (3.1.3.7, 4 is a SHOULD); an issuer of a template, as Microsoft's `{tenantid}`, is not read.
- Simon asked, 2026-12-23: "OAuthClient should check id token for openid. Do these primitives not allow this composition/setup?" It was a
  question, and moving the check is my recommendation, not yet his decision (`62f23d2` is the one commit that does it). The check is `OAuthClient.idTokenClaims`, in `http-oauth`, which
  depends on `http-jwt` for it. `exchange` and `refresh` check an ID token that the answer has, with the nonce of the login; a login with
  `openid` that is answered none is refused; a client that knows no keys (`jwksUrl`, or the issuer's `jwks_uri`) cannot ask for `openid`, and
  an ID token that it is answered all the same is not given. `OpenIdClient<C>` is what is left on top: the claims as a class.
- Built after it: `userInfo` (Core 5.3, its `sub` compared), `openId.logout(sessions)` (ends the session and redirects to `logoutUrl`),
  `logoutToken` and the route `backChannelLogout { }` (Back-Channel Logout 1.0, 2.6), `signedIn(tokens)` for the ID token of a refresh.
- More choices of mine: `IdTokenChecks(algorithms, leeway, clock)` as one parameter of `OAuthClient`; `signedClaims` and `idTokenClaims` as its two
  public checks, answering `JsonObject`; `OpenIdTokens.subject` and `sessionId`; `backChannelLogout` hands the token to a block, because a
  `SessionStore` finds a session by its key and not by `sid` or `sub`; a signed UserInfo answer (`application/jwt`) is not read; the route
  answers no `Cache-Control: no-store` (2.8 is a SHOULD); `jti` is given and not remembered.

## Built (2026-12-23, branch `oauth`)

Three layers. Each is written with the one under it, so the checks of a login are the same code at every height.

```kotlin
// 1. The least to write: the issuer's URL, and the routes of a login.
val http = nettyClient()
val id = OAuthClient(http, "https://id.example.com", ClientAuthentication.Basic("app", secret))   // the metadata is read at the first use
id.discover()                                                // or now, to find a wrong setup at the start

val sessions = Sessions<User>(InMemorySessions(Clock.System))            // a SessionStore: read, write, remove
val login = OAuthLogin(id, "https://app.example.com/callback", sessions, scopes = ["profile"])
val me = Endpoint(GET, "me", ok(json<User>()), case(Status.Unauthorized)).secured(sessions.security)

routes(
    login.start(),                                           // GET /login?return_to=/inbox
    login.callback { tokens -> User(tokens) },               // GET /callback, in Raise<OAuthProblem>
    sessions.logout(),                                       // POST /logout
    me.server(sessions.authentication(Unit)) { user -> user },
)

// … and a client of an API that always has a token.
val tokens = id.clientCredentialsTokens(["users:read"])
val api = nettyClient("https://api.example.com").with(oauth, tokens)        // throws OAuthException; asks once more after a 401
val raising = nettyClient("https://api.example.com").with(oauth) { tokens.token() }   // raises, for calls inside that Raise
val asUser = id.userTokens(stored, obtained) { renewed -> store(renewed) }

// 2. The steps, when the application keeps the login itself (a mobile app, a CLI).
val login = id.authorization("https://app.example.com/callback", ["profile"])   // url, state, verifier: serializable
val tokens = id.exchange(login, callback)                    // `callback` is a part of an endpoint
id.refresh(tokens.refreshToken); id.clientCredentials(scopes)

// 3. The wire: `tokenEndpoint(path)` is an endpoint of this library, `issuerMetadata(http, issuer)` a function,
//    `SetCookie` a value. An issuer of a test is `tokenEndpoint().server(…)`.
val id = OAuthClient(http, client, tokenUrl = "https://id.example.com/token", authorizationUrl = "…", issuer = "…")
// A session in the cookie itself, `Sessions<User>(CookieKeys(key))`, was taken out on 2026-12-25: no logout could end it.
// `SealedCookie`, which sealed it, went with it: nothing else used it.
```

What is safe without being asked for: PKCE `S256` and a new `state` on every login, `state` checked before anything of the redirect
is believed, `iss` compared (and required when the metadata says that the issuer sends it), the issuer of the metadata equal to the one
asked for, a login cookie that no script and no other site reads, a landing place on this site only, no credential in the text of a value.
None of these has a switch yet. When one gets one it is a value with a name that says what is lost, as `nopkce` of openid-client, and
never a `Boolean`.

`tokenEndpoint(path)` is a `Secured` endpoint of this library: a form in, `Tokens` out, `OAuthError` for a 400 or a 401, and
`clientBasic` (`Security.basic().optional()`) for the client. The issuer of the tests (`http-oauth/test/Issuer.kt`) serves it.

### What the others do

Read from their sources on 2026-12-23.

| | Keeps a token | Renews | Many callers | No `expires_in` | A refusal |
|---|---|---|---|---|---|
| Go `x/oauth2` | `ReuseTokenSource` | at the call, 10 s early | a mutex | for ever | the call fails |
| Spring Security | `AuthorizedClientManager` | at the call, 60 s early | nothing: each asks | 1 s | an exception |
| Duende `AccessTokenManagement` | a cache | at the call, 60 s early; once more on a 401 | one shared task, apart from the caller's cancellation | for ever | sends without a token |
| Auth0, Okta, Google | a cache | 120 s; 3 min with the old one still served | a shared future | 24 h / for ever | varies |
| Ktor client `Auth` | `BearerTokens` | on a 401 only | a mutex | not read | `null` sends without a token |
| **here** | `AccessTokens` | at the call, 60 s early | a mutex | until `forget()` | raised, or `OAuthException` |

| | Where the login is kept | PKCE | `state` | `iss` | Callback failure | Session |
|---|---|---|---|---|---|---|
| Ktor `auth-oidc` (new, experimental) | one AES-GCM cookie, Lax, 10 min | on | on | on | a challenge | its own cookie; the old session is dropped |
| Ktor `oauth` (classic) | nothing | off | not checked by default | no | `null` principal | `Sessions`, unsigned unless `transform` |
| Spring Security | the `HttpSession` | on | on | no | a redirect to `/login?error` | the servlet's |
| http4k | cookies, "insecure" by its own name | off | on | no | a sealed `OAuthCallbackError` | none |
| ASP.NET Core | protected `state` and two cookies, `SameSite=None` | on | on | no | "Correlation failed" | a protected cookie, cut in pieces of 4050 |
| Go, Rust `openidconnect` | the application | by hand; Rust refuses the claims without the nonce by type | by hand | no | by hand | another crate |
| openid-client 6, Auth.js | the application; three JWE cookies, Lax, 15 min | on; `nopkce` to opt out | on | on when the metadata says | a typed error | a JWE cookie in pieces, keys in a list |
| **here** | one AES-GCM cookie, Lax, 10 min | always | always | on; required when the metadata says | a 400 with a sentence; no login (`NoLogin`) apart from another one's (`BadCallback`) | a sealed cookie, `__Host-`, keys in a list |

### Simon's, 2026-12-23

Sessions on the server by default and the login kept the same way; no switch on what is safe; a credential that throws and one that raises,
both; the metadata read at the first use, as `Jwks`, and `discover()` to read it now; a middleware that asks an API once more after a 401;
the names.

### Choices of mine

Each the simplest that can change.

- **The redirect session.** `authorization(…)` gives a serializable `Authorization` and `exchange(login, callback)` takes it back; `OAuthLogin`
  keeps it in a sealed cookie. A store on the server is the same two calls.
- **Client authentication is a value given once**: `Basic` (RFC 6749, 2.3.1), `Post`, `Public`. `private_key_jwt` is next.
- **Scopes are a `Set<String>` of each call.**
- **A kept token**: renewed at the call 60 s early, one request for many callers by a mutex, a margin of at most half the life of a token,
  a refusal is not remembered, no `expires_in` means until `forget()`, a refresh token that the answer does not repeat is kept (RFC 6749, 6),
  and `renewedOnce()` leaves a request or a 401 whose body is a stream alone.
- **`tokenOrThrow()` and `OAuthException`** for the block of `client.with(oauth) { … }`, which raises nothing. It is an `Exception`, neither of the two families.
- **`userTokens(tokens, obtained) { renewed -> }`** is how a rotated refresh token is stored. `obtained` has no default: stored tokens are older than they look.
- **A request of new tokens is finished when its caller is cancelled**, so the caller waits for it, up to the timeout of the HTTP client.
- **`http` is refused** for an issuer and its endpoints, but on this machine and on the hosts of `plainHttp = ["keycloak"]` (Simon: a named list of hosts, a type of its own).
  The name `PlainHttpHosts` is mine.
- **A `SessionStore<User>` keeps `Stored<User>`** (Simon: typed), the session with its times, and a login that has not come back is a `Stored` without a session,
  so one store holds both. The key is the SHA-256 of the cookie's name and id, so who reads the store takes no session over. The id is 256 random bits, new at every login.
- **A session lasts 24 hours and 30 minutes unused**; it is written again when a tenth of the idle time has passed, not at every request.
- **`Sessions.secure` is `true`**, and `OAuthLogin` follows it: `secure = false` is said for `http://localhost`.
- **The sealed cookie** is AES-256-GCM with the name as associated data, refused over 4096 bytes and not cut in pieces.
- **Cookies are in `http`** (Simon: "Feel free to move Cookie to http module"): `Cookie.string("theme")` is a part as `Query` and `Header` have them, `In.Cookie`,
  and `Security.apiKey(Cookie.string("session"))` secures with one; `SetCookie` is there too. Mine: of a name that comes twice the first is read, and not refused;
  no `Security.cookie` of its own; setting a cookie is still a `Set-Cookie` header written by hand, and not a part of a response. Sealing stays in `http-oauth`.
- One `TokenRequest` for every grant; `tokenEndpoint` builds its record by hand under `GeneratedApi`.
- A status that the standard does not have, or a body that is not the JSON asked for, is `BadResponse(reason)`; a network that fails stays the client's `IOException`.
- The names: `OAuthClient`, `discover`, `ClientAuthentication`, `Authorization`, `Callback`, `callback`, `Tokens`, `OAuthProblem`, `OAuthError`, `BadResponse`,
  `BadCallback`, `clientBasic`, `IssuerMetadata`, `issuerMetadata`, `AccessTokens`, `clientCredentialsTokens`, `userTokens`, `LoginOver`, `OAuthException`,
  `OAuthLogin`, `Sessions`, `NoLogin`, `SetCookie`, `SameSite`.

An independent review and what became of each finding: [35-oauth-review.md](35-oauth-review.md).

`private_key_jwt`, revocation and the device grant are built. Choices of mine in them:
- A `private_key_jwt` is for the token endpoint (OpenID Connect Core, 9; what Okta, Microsoft and Google read), and `audience` says another. The draft
  that follows RFC 7523 asks for the issuer's identifier alone, which Auth0 reads; when that is an RFC the default changes.
- `http-oauth` depends on `kmp-jwt` for it, which knows no HTTP.
- `deviceTokens` waits in the coroutine of its caller with `delay`, and counts the seconds that it waited against `expires_in`: no clock.
- `revoke` and the device endpoints of a client whose endpoints are said are two more parameters, `revocationUrl` and `deviceAuthorizationUrl`.
- One internal form, `ClientForm`, for the three endpoints of a client. `TokenRequest` stays what a server reads, without the new fields.
