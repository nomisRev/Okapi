# 7. The scopes of an endpoint are dropped by an authentication that does not take them

## Problem

An endpoint secured with OAuth 2 can ask for scopes: `.secured(oauth, "admin")`. The scopes reach the server only through
the `verify` of an `Authentication` that takes two parameters, `{ token, scopes -> … }`. Its one-parameter
form compiles for OAuth 2 too, and then the scopes go nowhere:

```kotlin
val oauth = Security.oauth2(clientCredentials("https://id.example.com/token"))
val admin = Endpoint(GET, "admin", ok(json<String>())).secured(oauth, "admin")

// Compiles. Any token that `verify` lets in reaches the handler, with or without the scope "admin".
val tokens = Authentication(oauth) { token -> users[token] ?: raise(Unauthorized) }
routes(admin.server(tokens) { user -> "secret" })
```

A probe in the review answered `200` with the body, to a token without the scope. Nothing says it: not the compiler,
not the route when it is made, not the request.

The cause is in `http/src/Security.kt`. `RequiredScoped` is a subtype of `Required`, so `Security<String, RequiredScoped>`
is a `Security<String, Required>`. That matches the overload for a security without scopes:

```kotlin
fun <C, P, E> Authentication(
    security: Security<C, Security.Required>,
    unauthenticated: (Raise<E>.() -> E)? = null,
    verify: suspend Raise<E>.(credential: C) -> P,
): Authentication<C, P, E> = Verifying(security, unauthenticated) { credential, _ -> verify(credential) }
```

The same holds for `Optional` and `OptionalScoped`.

## Options

1. **A compile error.** `RequiredScoped` stops being a `Required`, and `OptionalScoped` stops being an `Optional`:

   ```kotlin
   sealed interface RequiredScoped : Scoped
   sealed interface OptionalScoped : Scoped
   ```

   `Authentication(oauth) { token -> … }` no longer compiles: the lambda must take the scopes, even to ignore them
   (`{ token, _ -> … }`). Ignoring them is then written in the code. `optional()` already has its own overload for
   `RequiredScoped`, so nothing else needs one. The cost is the case where no endpoint asks for scopes: there the
   `_` is noise.
2. **A check at run time, when the route is created.** `Verifying` records whether its `verify` takes the scopes. A
   route whose endpoint asks for scopes, with an authentication that does not take them, fails `check(…)` when
   `server(…)` is called. Nothing changes for an endpoint without scopes.
3. **A rule in the FIR checker**: the call of `server(authentication)` on an endpoint with scopes, where the
   authentication was made with the one-parameter `verify`. The checker cannot see through a value that is passed
   around, so option 2 is still needed behind it.

## Recommendation

Option 1. It is a type change in one place, the mistake cannot be written, and the `_` says that scopes are ignored.
Option 2 is the fallback if the `_` is too much noise for OAuth 2 without scopes.

## Built (2026-12-20)

Option 1, as recommended. `RequiredScoped` and `OptionalScoped` are only `Scoped`, so `Authentication(oauth) { token -> … }`
and `Authentication(oauth.optional()) { token -> … }` no longer compile: "none of the following candidates is
applicable". Two tests in `SecurityTest` were themselves the mistake: a round trip of OAuth 2 through a helper for
`Required`, and a destructured `oauth.with(…)` that ignored the scopes. Both now take them, and ignore them with `_`.

## Tests

In `SecurityTest`: an endpoint with a scope, a token without it, and an authentication that checks scopes → 403 (or
the error of the API). In `MisuseTest`: the one-parameter `Authentication(oauth) { token -> … }` and the compiler's
message.

## Since (2026-12-23, branch `oauth`)

The route compares the scopes itself: `Authentication(oauth, granted = { it.scopes }) { token -> … }` says the scopes of a principal, and a token
without those of an endpoint is answered with 403 and `error="insufficient_scope"` (RFC 6750, 3.1). The verification no longer takes them,
so none can ignore them. Simon: "Let's enforce it, and provide proper errors."
