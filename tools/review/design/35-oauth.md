# 35. OAuth 2 and OpenID Connect clients

The OAuth 2 and OpenID Connect clients are built. `http-oauth` acquires and renews tokens using
[form bodies](24-form.md). `http-oidc` adds typed claims, UserInfo and logout. [JWT verification](26-jwt-without-http.md)
stays in `kmp-jwt`. The client tests cover a local issuer and Keycloak.

In the API corpus, 1,005 APIs (40%) declare OAuth 2. Their 1,287 flows include 894 implicit grants,
343 authorization code grants, 41 client credentials grants and 9 password grants.

## The standards

An API accepts tokens through `Security.oauth2` in `http` (RFC 6750). The test issuer uses
`tokenEndpoint().server(…)`. A production authorization server is outside the scope of this issue.

| Standard | What of it | State |
|---|---|---|
| RFC 6749, OAuth 2.0 | The token endpoint and its errors (3.2, 5), client authentication (2.3.1), authorization code (4.1), client credentials (4.4), refresh (6), `state` (10.12) | Built |
| RFC 6749, 4.2 and 4.3 | The implicit and the password grant | Never: RFC 9700, 2.1.2 and 2.4 |
| RFC 6750, bearer tokens | `Authorization: Bearer`, the 401 and its `error` | In `http` |
| RFC 7636, PKCE | `S256` for every login, of a confidential client too | Built |
| RFC 9700, security best current practice | PKCE always, no implicit and no password grant, the mix-up defence | Built as far as a client decides it. Open: refresh tokens that rotate are kept by the application |
| RFC 9207, `iss` in the redirect | Another issuer than the expected one is refused | Built. A missing `iss` is refused once the metadata says that the issuer sends it |
| RFC 8414, metadata of the issuer | The issuer's endpoints and supported features | Built. `issuerMetadata` tries OpenID Connect discovery first, then `/.well-known/oauth-authorization-server` on a 404. `OAuthClient` discovers on first use or on `discover()` |
| RFC 7523 with RFC 7521, `private_key_jwt` | A client that authenticates with a signed JWT (`kmp-jwt` signs it), which RFC 9700, 2.5 prefers to a secret | Built: `ClientAuthentication.PrivateKeyJwt` |
| RFC 7009, revocation | Giving a token back at logout | Built: `OAuthClient.revoke` |
| RFC 8252, native apps | The loopback redirect of a command-line tool or a desktop app, with a port of its own | Later, with an example |
| RFC 8628, device grant | A login on a device without a browser | Built: `deviceAuthorization` and `deviceTokens` |
| RFC 7662, introspection | An API that asks the issuer about an opaque token | Built: `OAuthClient.introspect`. Nothing is kept between two calls |
| RFC 9068, JWT access tokens | `typ: at+jwt`, `aud`, `scope` | In `kmp-jwt` (`type` of the verifier) |
| RFC 8707, resource indicators | `resource` in the requests | Built: a `resource` in `parameters` of `authorization` is said again by `exchange`; `refresh`, `clientCredentials` and the two token caches take `resources`. Not in the device flow |
| RFC 9126, pushed authorization requests | The login is sent to the issuer by the client, and the browser carries a reference | Built: `authorization` pushes when the metadata has the endpoint, as ASP.NET Core does; `PushedRequests` says otherwise |
| RFC 9449 (DPoP) | Bind a token to the client's key | Built. `OAuthClient(dpop = key)` sends proofs and `oauth.dpop()` verifies them. Resource servers opt into issuing nonces with `oauth.dpop(nonces = DPoPNonces.inMemory())` |
| RFC 8705 (mTLS), RFC 9101 (JAR) | What FAPI 2.0 asks of a client besides | mTLS later; JAR not planned |
| RFC 9728, metadata of the API | Which issuer gives the tokens of an API, said by the API | Built: `Security.oauth2(flow).protectedResource(name)` for the 401, `protectedResource` for the document and for reading it |
| RFC 8693 token exchange, RFC 7591 dynamic registration | | Not planned |
| OAuth 2.1 (draft-ietf-oauth-v2-1) | RFC 6749 with RFC 7636, RFC 8252 and RFC 9700 in one text | It is what the rows above add up to; cited when it is an RFC |

`http-oidc` builds on `http-oauth`, `http-jwt` and `kmp-jwt` to implement the OpenID Foundation's specifications.

| Specification | What of it |
|---|---|
| OpenID Connect Core 1.0 | The `openid` scope, ID token validation (3.1.3.7), `at_hash` when present (3.1.3.8) and the matching UserInfo subject (5.3) |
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

- **`OAuthClient` checks ID tokens** for every login with the `openid` scope, including logins without `OpenIdClient`.
  `exchange` requires an ID token and checks its signature, issuer, audience, expiry, issue time, subject,
  the authorized party when present and the login nonce (Core 3.1.3.7). It checks `at_hash` against the access token
  when present (3.1.3.8) and checks `auth_time` when the login requested `max_age`.
- `refresh` checks a new ID token without the login nonce (Core 12.2). If the check fails, the caller receives the
  other tokens and the `refused` callback gets the problem. This preserves a rotated refresh token.
- `OpenIdClient<C>` delegates to `OAuthClient` and decodes the checked claims into the application's type `C`
  or `StandardClaims`. Use `signedIn(tokens, subject = …)` to check that a refreshed ID token names the same user.
- `OAuthLogin` takes either client through `LoginClient<T>`. Its callback receives `Tokens` or `OpenIdTokens<C>`.
- `userInfo` accepts JSON or a signed JWT and checks the subject against the ID token (Core 5.3).
- `openId.logout(sessions)` ends the local session and redirects to the provider when available.
  `backChannelLogout(sessions)` ends sessions named by a verified logout token. By default the route remembers
  the token ID to prevent replay and sends `Cache-Control: no-store` on success (Back-Channel Logout 1.0, 2.6 and 2.8).

## Using the client

Three layers. Each is written with the one under it, so the checks of a login are the same code at every height.

```kotlin
// 1. The least to write: the issuer's URL, and the routes of a login.
val http = nettyClient()
val id = OAuthClient(http, "https://id.example.com", ClientAuthentication.Basic("app", secret))   // the metadata is read at the first use
id.discover()                                                // or now, to find a wrong setup at the start

// The browser carries an opaque ID. The server stores both pending logins and sessions.
val sessions = Sessions<User>(InMemorySessions(Clock.System))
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
```

What is safe without being asked for: PKCE `S256` and a new `state` on every login, `state` checked before anything of the redirect
is believed, `iss` compared (and required when the metadata says that the issuer sends it), the issuer of the metadata equal to the one
asked for, a login cookie that no script and no other site reads, a landing place on this site only, no credential in the text of a value.
None of these has a switch yet. When one gets one it is a value with a name that says what is lost, as `nopkce` of openid-client, and
never a `Boolean`.

`tokenEndpoint(path)` is a `Secured` endpoint of this library: a form in, `Tokens` out, `OAuthError` for a 400 or a 401, and
`clientBasic` (`Security.basic().optional()`) for the client. The issuer of the tests (`auth/http-oauth/test/Issuer.kt`) serves it.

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
| **here** | `SessionStore`, 10 min | always | always | required when the issuer advertises it | 400 with `NoLogin` or `BadCallback` | `SessionStore` with an opaque ID in a cookie |

### Simon's, 2026-12-23

Sessions on the server by default and the login kept the same way; no switch on what is safe; a credential that throws and one that raises,
both; the metadata read at the first use, as `Jwks`, and `discover()` to read it now; a middleware that asks an API once more after a 401;
the names.

### Choices of mine

Each the simplest that can change.

- **The redirect session.** `authorization(…)` returns a serializable `Authorization` for `exchange(login, callback)`.
  `OAuthLogin` keeps it in the same server-side store as the session.
- **Client authentication** is configured once with `Basic`, `Post`, `Public`, `SecretJwt` or `PrivateKeyJwt`.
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
- **Session expiry** defaults to 24 hours overall and 30 minutes idle. The store updates the last access time
  after a tenth of the idle interval has elapsed. `InMemorySessions()` uses the surrounding
  `Clock` for expiry and cleanup. An explicit clock takes precedence. Pass the same clock to `Sessions` when
  overriding its default of `Clock.System` so the session and its store agree on expiry.
- **`Sessions.secure`** defaults to `true`, and `OAuthLogin` follows it. Use `secure = false` for `http://localhost`.
- **Cookies are in `http`**. `Cookie.string("theme")` reads a request cookie, `Security.apiKey(Cookie.string("session"))`
  secures an endpoint and `setCookies` writes response cookies.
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
