<!-- okapi-history-attachment:issues/35-oauth-review.md -->
## Historical attachment: issues/35-oauth-review.md

Original snapshot material; this is not a new review or authorization to apply the patch.

# Review of `http-oauth` (2026-12-23)

An independent review of the branch `oauth` at `3442b66`, against the standards and against oauth4webapi, Go `x/oauth2`, Spring Security,
Duende and Django. It probed on the JVM, on Netty; nothing in a browser. Each finding below was reproduced by the reviewer unless it says "read".

## Fixed, each with a test

| Finding | What it was | Now |
|---|---|---|
| Open redirect | `return_to=/%09/evil.example.com` passed, and a browser reads it as `//evil.example.com`; a line end passed too | `local` takes visible ASCII only |
| Tokens in a problem | The decoder's message quoted the body of the token endpoint, into `BadResponse` and `OAuthException` | A fixed sentence |
| A rotated refresh token lost | A caller cancelled mid-request, or a `renewed` that threw, dropped the answer; the next call sent the spent token (RFC 9700, 2.2.2) | The request is finished under `NonCancellable`, and kept before `renewed` is told |
| `discover` refused public clients | Google and Microsoft do not list `none` (RFC 8414, 2: the list is optional) | `Public` is never refused by the list |
| Secrets in the clear | `http` issuers, and metadata that names an `http`, `javascript:` or relative endpoint, were taken (RFC 8414, 2; RFC 6749, 3.1 and 3.2) | `https`, or `http` on `localhost`, `127.0.0.1`, `[::1]`; a bad document is a `BadResponse` and no exception |
| Logout from another site | `POST /logout` cleared the cookie without looking at the session | Only a request that has the session ends it |
| `SetCookie` | `path` and `domain` were written unchecked; half a second was `Max-Age=0`; prefixes compared with case | Checked; rounded up; without case |
| Cookie parser | Trimmed Unicode space, so `\u00A0__Host-session` passed for `__Host-session`; took quotes off | A space and a tab only (RFC 6265, 5.2); quotes stay |
| Stored tokens looked new | `userTokens(tokens)` took `obtained` to be now | `obtained` is asked for |
| Short tokens | A 60 s token with the 60 s margin was asked at every call | The margin is at most half the life |
| `forget()` twice | Two callers refused with one old token renewed twice | `forget(refused)` |
| Parameters twice | `parameters` could repeat `state`, `redirect_uri`, …; a scope could have a space (RFC 6749, 3.1 and 3.3) | Refused |
| `iss` without an issuer; a login of another client | Believed; exchanged | `BadCallback`; an `Authorization` names its client and issuer |
| An empty `access_token` | Taken (RFC 6749, 5.1) | `BadResponse` |
| The login cookie | One name for every `OAuthLogin`; `HTTPS://` gave a cookie that is not secure | `name`; without case |

The full run of every platform also found that WebCrypto fails with a bare `Throwable`, which `SealedCookie.read` let through on Wasm (`3871e4c`).

## Open

- Fixed since: an answer with `error` is the `OAuthError` it says on a 200 (GitHub) and a 403; `expires_in` is read as a string and with
  a fraction, and `scope` as a list (Twitch); the path of a token URL is asked as it is written, `/o/token/` with its slash.
- **Redirects**: one of the token endpoint or of the metadata is refused where the client shows it. `okHttpClient` follows them itself,
  and sends the form again on a 307: the documentation of `OAuthClient` says to build it with `followRedirects(false)`. Not built: a check
  in `http-okhttp` that an engine cannot be asked for from `http`.
- **Waiters do not share a failure**: ten callers of an issuer that refuses make ten requests, one after another. The clock of the wall is used, and not a monotonic one.
- Fixed since: two `Cookie` lines and a comma in another cookie (`Cookie.string(name)` of `http` reads the session), and a session that a server can end (`SessionStore`).
- **A failed callback** leaves the login cookie for its ten minutes. Taking it away would let a forged callback end the login of a user.
- **A session larger than a cookie** (tokens with a JWT in it) throws at the callback, after the code is spent.
- **The sealed cookie is bound to its name only**: two services with one key and one name read each other's.
- Fixed since: a login that asks for `openid` has a nonce, and `OAuthClient` itself checks the ID token (`62f23d2`), so `OpenIdClient` of `http-oidc` only reads its claims.
- Matters of taste: `clientBasic` gives a server the credentials still form-encoded; `http.at(url)` carries the client's middleware to the issuer; `Sessions.secure` defaults to `true` also where `OAuthLogin.secure` is `false`.

## Second review (2026-12-23, of `3442b66..90e268e`)

Of the code written after the first review: lazy discovery, `renewedOnce`, the typed store, `PlainHttpHosts`, cookies in `http`, the lenient
answers, `http-oidc`, `private_key_jwt`, revocation and the device grant. No finding of high severity. Nothing found in the `https` rule, in
`state`, the nonce and PKCE, in the check of an ID token, in what `toString` shows, in the device loop, in the lazy reads.

| Finding | What was wrong | Now |
|---|---|---|
| A logout undone | A request that had read a session wrote its `seen` back after a logout removed it: a copy of the cookie worked again | `SessionStore.extend` writes only what is still kept |
| `GET /login` and the store | Each new key walked all of `InMemorySessions` under its lock | It sweeps once a minute at most |
| `renewedOnce` | A refused Bearer of another credential was sent again with these tokens; with no token to be had, the 401 became an exception | Only a token of these is replaced; the 401 is the answer |
| A session without an end | `Duration.INFINITE` wrapped to a time before now | Refused where `Sessions` is made |
| `Set-Cookie` read | A `Max-Age` that is no number, or a value in quotes, refused the whole response | Ignored, and read (RFC 6265, 5.2.2 and 4.1.1) |
| `BadIdToken.reason` | It had the token's `iss`, `aud`, `kid`, and could quote a claim | A fixed sentence for each reason |

Open after it:
- **A `Set-Cookie` of another server with a space or a comma in its value** is still refused with its response: `SetCookie` holds what it reads to what it writes.
- **A pending login is a row of the store** for ten minutes, for anyone who asks `GET /login`: a limit of requests is the application's.
- **`expires_in` of zero or less** is read as a life that the issuer does not say: the token is used until an API refuses it.

## Third review (2026-12-23, of `a513bd4..8f24175`)

Of the ID token check in `OAuthClient`, UserInfo, the two logouts and `signedIn`. No finding of high severity: no path gives an ID token that
was not checked, and no token gets past the signature. Nothing found in the checks of `iss`, `aud`, `exp`, `azp`, the nonce and `alg`, in
the CSRF and the redirects of `logout`, in what a forged logout token can do, in where `userInfo` sends the access token, in the lazy reads.

| Finding | What was wrong | Now |
|---|---|---|
| A refresh lost | An ID token of a refresh that failed its check, or whose keys could not be read, raised after the issuer had spent the refresh token: the new one was lost. The device grant as well | Without a nonce, the ID token is left out and the tokens are given. A login still fails |
| A logout that did not log out | A provider that could not be reached threw, before the session here was ended | The session ends first, and the browser goes to `otherwise` |
| `openid` without keys | A `jwks_uri` that was relative or `http` failed every grant, and metadata without one threw an `IllegalStateException` at `GET /login` | Only a login with `openid` is refused, with a `BadResponse` that says why. A client that was told no `jwksUrl` still throws, as for any endpoint it was not told |
| A nonce and no keys | The ID token was dropped and the login went on | Refused |
| One token for another | Read without a nonce, a logout token or an access token of the issuer for this client passed as an ID token | `events`, and a `typ` of `at+jwt` or `logout+jwt`, are refused |
| Logout token | `iat` and `jti` were not required (Back-Channel Logout, 2.4) | Required, and `LogoutToken.id` is not nullable |
| The user of a refresh | Nothing compared the `sub` of a refreshed ID token (Core, 12.2) | `signedIn(tokens, subject = …)` |
| `userInfo` | It read a body of any size, and claims that did not fit were a `BadIdToken` | 256 kB, and a `BadResponse` |

Open after it:
- **A logout token without `exp`**, as providers on drafts of the standard sent, is refused. Not confirmed against a provider.
- **`docs/standards.md` says Basic credentials are UTF-8**, and `Basic.read` in `http` reads bytes that are not as U+FFFD ([issue 19](https://github.com/nomisRev/Okapi/issues/19)). The row or the code is to change, on `main`.
- The `jti` of a logout token is not remembered. The sessions that it names are ended since `7664a86`, and ending them twice does nothing.

## After the comparison with other frameworks (2026-12-23)

Built, each with tests: the cross-site check inside the cookie scheme (`d38cd83`), scopes compared by the route with the errors of
RFC 6750 (`b0a9e17`), a back-channel logout that ends sessions (`7664a86`), `securityHeaders` (`32b1c9d`), `at_hash`, `max_age`,
`client_secret_jwt` and a signed UserInfo (`78d5e82`), JWE (`42fab91`).

Not built: DPoP (RFC 9449) and PAR (RFC 9126), token introspection (RFC 7662), and of JWE the algorithms ECDH-ES, AES key wrap and
`dir`. Rate limiting waits for a design of resilience.
