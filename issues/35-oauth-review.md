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
- Fixed since: a login that asks for `openid` has a nonce, and `OpenIdClient` of `http-oidc` checks the ID token. An `OAuthClient` that asks for `openid` still reads no ID token: it has the nonce and nothing compares it.
- Matters of taste: `clientBasic` gives a server the credentials still form-encoded; `http.at(url)` carries the client's middleware to the issuer; `Sessions.secure` defaults to `true` also where `OAuthLogin.secure` is `false`.
