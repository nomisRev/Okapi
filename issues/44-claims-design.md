# 44. Claims: asked of a provider, and required of a token

**Status (2026-12-24): requiring is built; step-up is built for an API and its client, not yet for a browser session; asking stays text.**

- **Requiring** (decided, built): `verifier.require("tenant") { it.tenant in tenants }` gives `JwtProblem.ClaimRefused("tenant")`, and
  `openId.require("email_verified") { it.emailVerified }` a `BadIdToken`. That a claim is there is a property without a default.
- **One description that asks and checks** (dropped): the `claims` parameter is taken by Keycloak, by Google for two claims and by
  Entra in a form of its own; a provider must not fail when an essential claim is missing (Core, 5.5), and no library compares
  what came back with what it asked.
- **Asking** stays `parameters = ["claims" to json]`.
- **Step-up on an API** (RFC 9470: a 401 with `insufficient_user_authentication`, `acr_values` and `max_age`): on the endpoint,
  as scopes are: `.secured(oauth, "pay", stepUp = StepUp(acr = ["urn:mfa"], maxAge = 5.minutes))`, and
  `Authentication(oauth, granted = { … }, authenticated = { Authenticated(it.acr, it.authTime) })`. A token without `auth_time`
  does not pass a `maxAge` (Quarkus falls back to `iat`, which a refresh renews). A client gets a `StepUpRequired`.
  Not built: `OAuthLogin` sending a browser session to the provider with the values and back to where it was.

Two things are about claims, and one description could serve both:

- **Asking.** The `claims` parameter of a login says which claims the provider should answer, which are essential, and with which
  values (OpenID Connect Core, 5.5). `OpenIdClient.authorization` has no parameter for it: it goes in `parameters` as text.
- **Requiring.** A verifier that holds any JWT to its claims: on an API with `http-jwt` as much as after a login.

## What there is today

- `Jwt.verifier` checks `iss`, `aud`, `exp`, `nbf`, `iat` and `typ`, and decodes the rest into a class of the application. A claim
  that the class needs and the token lacks is `JwtProblem.WrongClaims`.
- What a claim must say (`acr` is of two factors, `email_verified` is true) is code that the application writes after `verify`.
- A login sends `acrValues` and does not compare the `acr` that comes back (issue 35): whether it is enough is the application's
  to say (Core, 3.1.3.7, 12), where that login ends.

## To compare before a design

Authlib's `claims_options`, Nimbus' `OIDCClaimsRequest` and `IDTokenClaimsVerifier`, Spring's `OAuth2TokenValidator`, and Rust
`openidconnect`'s verifier hooks for `acr` and `auth_time`.
