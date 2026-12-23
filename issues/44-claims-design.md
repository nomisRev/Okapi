# 44. Claims: asked of a provider, and required of a token

**Status (2026-12-23): to be designed.** Nothing is built, and no shape is decided.

Two things are about claims, and one description could serve both:

- **Asking.** The `claims` parameter of a login says which claims the provider should answer, which are essential, and with which
  values (OpenID Connect Core, 5.5). `OpenIdClient.authorization` has no parameter for it: it goes in `parameters` as text.
- **Requiring.** A verifier that holds any JWT to its claims: on an API with `http-jwt` as much as after a login.

## What there is today

- `Jwt.verifier` checks `iss`, `aud`, `exp`, `nbf`, `iat` and `typ`, and decodes the rest into a class of the application. A claim
  that the class needs and the token lacks is `JwtProblem.WrongClaims`.
- What a claim must say (`acr` is of two factors, `email_verified` is true) is code that the application writes after `verify`.
- A login sends `acrValues` and does not compare the `acr` that comes back (issue 35): whether it is enough is the application's
  to say (Core, 3.1.3.7, 12), and this design is where a check of it would come from.

## To compare before a design

Authlib's `claims_options`, Nimbus' `OIDCClaimsRequest` and `IDTokenClaimsVerifier`, Spring's `OAuth2TokenValidator`, and Rust
`openidconnect`'s verifier hooks for `acr` and `auth_time`.
