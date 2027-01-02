# 8. `http-jwt`: a key set that hangs, an audience that is not checked, a key that throws

The review of 2026-12-20 found these in `http-jwt`. Each was reproduced with a probe test on the JVM. The rest of the
module held: `none` and unknown algorithms are refused, an algorithm is pinned to its key, `crit` is refused,
base64url is strict, HMAC is compared in constant time, and an unknown `kid` refetches at most once per `retry`.

## 1. A refresh of the key set that hangs blocks every request

`Jwks.find` (`auth/http-jwt/src/Jwks.kt`) asks for the document again when the keys are older than `refresh` (one hour).
Every caller then waits on the mutex while one of them fetches, even for a `kid` that the known keys have. Nothing
bounds the fetch: no engine has a client timeout yet (PLAN, "Timeouts and limits").

```kotlin
val keys = Jwks(clock = clock) { awaitCancellation() } // after one good read
clock += 2.hours
verifier.verify(token) // never returns, for a token signed by a key that is known
```

An issuer that is slow, or a network in between that is, stops every authenticated request of the server.

**Fix.** Keys that are stale but known keep verifying while one refresh runs in the background (stale while
revalidate). A caller waits only when no keys were ever read, or when its `kid` is unknown. The fetch is bounded with
`withTimeout`, taken as a parameter of `Jwks` (`timeout: Duration = 10.seconds`). The background refresh needs a scope.
Either `Jwks` takes one, or the refresh runs in the caller that found the keys stale, and the others don't wait for it.
The second needs no scope: the first caller pays, and the rest go on with the old keys.

## 2. A token with an `aud` is accepted by a verifier that names no audience

`JwtVerifier.verified` checks `aud` only when `audience != null` (`auth/http-jwt/src/Jwt.kt`). RFC 7519, 4.1.3: "If the
principal processing the claim does not identify itself with a value in the "aud" claim when this claim is present,
then the JWT MUST be rejected." RFC 8725, 3.9, says the same for tokens of one issuer that are meant for different
services.

```kotlin
val verifier = Jwt.verifier<Claims>(keys, issuer = "https://id.example.com") // no audience
verifier.verify(tokenFor(aud = "billing")) // accepted
```

**Options.**
- (a) `audience` is required. A verifier that accepts every audience says so: `audience = Audience.Any`.
- (b) `audience == null` refuses a token that has an `aud`.

Option (b) changes no call site and is what the RFC says. Option (a) makes the choice visible where the verifier is made.

## 3. A key that the platform refuses throws out of `verify`

`Verifying.accepts` (`auth/http-jwt/src/Keys.kt`) decodes the key lazily with `check.get()`, outside its `try`. A JWK that
parses but that the platform refuses throws from there, through `verify`, and the server answers 500. `Memo` does not
remember the failure, so the key is decoded again for every such token.

Probe, on the JVM:
- an RSA key of more than 16384 bits: `InvalidKeySpecException: RSA keys must be no longer than 16384 bits`;
- more than 3072 bits with an exponent of more than 64 bits: `RSA exponents can be no longer than 64 bits if modulus is greater than 3072 bits`.

A token with `alg: RS256` and that key's `kid` (or no `kid`) is a 500 for anyone who sends one.

**Fix.** `check.get()` goes inside the `try`. A key that cannot be decoded is remembered as one that verifies nothing.
Also, `Key.jwk` refuses an RSA modulus over 16384 bits, so that `Key.jwks` leaves that key out of the set at once.

## 4. A token without `exp` never expires

A missing `exp` is accepted unless the claims class requires one. That is documented. RFC 8725 recommends
that a token has a lifetime. Should the verifier require `exp`, with an opt-out (`requireExpiry: Boolean = true`)?
This is a decision, not a defect.

## 5. Signatures whose strictness is the platform's

Nothing checks that ECDSA's `r` and `s` are in `1 until n`, or that Ed25519's `S < L`. The JDK refused an all-zero
ES256 signature, and WebCrypto, CryptoKit and OpenSSL were not probed. A signature that can be changed matters only
to a cache of tokens keyed by their text. Low priority. A probe on each platform comes before anything else.

## Order

1 and 2 first: each is a change in one function. Then 3. 4 and 5 wait for a decision.

## Built (2026-12-20)

1. **Done.** A caller whose `kid` the old keys have only tries the lock: the first one reads the document again, and
   the others verify with the old keys at once. The request is bounded by `timeout` (10 seconds; `Duration.INFINITE`
   waits). The refresh runs in the caller that found the keys old, so `Jwks` needs no scope.
2. **Done, option (b).** A verifier without an audience refuses a token with an `aud`, with `WrongAudience`.
3. **Done.** A key that the platform refuses is remembered as one that verifies nothing, and `Key.jwk` refuses an RSA
   key of more than 16384 bits. Found on the way: on Wasm, WebCrypto throws a `JsException`, which is no `Exception`,
   so the old catches missed it there; they now catch every `Throwable` but cancellation and `Error`.
5. **Probed, nothing to change.** Ed25519 with S + L is refused on the JVM, in Chrome and on macOS (20 of 20 each), and
   `JwtTest` keeps that. An ECDSA `s` of n or more hardly fits in its bytes: for P-256, s + n overflows 32 bytes for
   nearly every s. ECDSA's other signature, (r, n - s), is valid by its mathematics on every platform; only a rule of
   low S would refuse it, and JWS has none.
4. **Done, decided by Simon: "I think B."** A token without `exp` is refused with `JwtProblem.NoExpiry`, unless the
   verifier says `requireExpiry = false`. RFC 7519, 4.1, makes every registered claim optional; RFC 9068, 2.2 (JWT
   access tokens) and OpenID Connect Core, 2 (ID tokens) require `exp`. auth0's java-jwt checks `exp` only when it is
   there.

### Compared with auth0 (java-jwt and jwks-rsa-java, read 2026-12-20)

| | auth0 | here |
|---|---|---|
| Leeway | 0 by default; one for all, and one each for `exp`, `nbf`, `iat` | 30 seconds, one for `exp` and `nbf` |
| `exp` missing | accepted | refused, unless `requireExpiry = false` |
| `iat` in the future | refused by default (`ignoreIssuedAt()` turns it off) | not checked |
| `aud` without an audience | accepted, not looked at | refused (RFC 7519, 4.1.3) |
| Audiences | `withAudience` (all of them), `withAnyOfAudience` (one) | one audience |
| Issuers | several | one |
| Other claims | `withClaim`, `withClaimPresence`, a predicate | the class of the claims: a claim without a default must be there |
| Keys, cached | 10 hours, 5 keys; a known key never leaves `UrlJwkProvider`'s list | read again after `refresh` (1 hour); a key taken out of the document is no longer believed |
| An unknown `kid` | read again, 10 at once and 1 more each minute (a bucket) | read again, at most every `retry` (1 minute) |
| A slow issuer | waits, synchronously | old keys keep verifying; `timeout` (10 seconds) |

### Others than auth0 (read 2026-12-20)

No library of this table refuses a token without `exp` by default. Rust's `jsonwebtoken` does: its `Validation` starts with `exp` in `required_spec_claims` (12.0.0, `src/validation.rs`; found by the review of issue 26). golang-jwt v5 has `WithExpirationRequired()`. go-jose v4, lestrrat-go/jwx v3
and jwt-scala have no way to require one. http4s has no JWT of its own, and its documentation names no library for it.

| | golang-jwt v5 | go-jose v4 | jwx v3 | jwt-scala |
|---|---|---|---|---|
| `exp` missing | accepted; `WithExpirationRequired()` | accepted | accepted | accepted |
| `iat` in the future | refused with `WithIssuedAt()` | refused | refused | not checked |
| Leeway | 0, one for all | 1 minute, one for all | 0, one for all | 0, for `exp` and `nbf` |
| `aud` without an audience | accepted | accepted | accepted | not checked |
| Audiences | any of several; `WithAllAudiences` all | any of several | | not checked |
| Issuers | one | one | | not checked |

### After the comparison (2026-12-20)

Simon: "iat in future needs to be refused", one leeway is enough, and several issuers and audiences now.
- `iat` later than now by more than the leeway is refused with `JwtProblem.IssuedInTheFuture`, as go-jose and jwx do.
- `issuers` and `audiences` are sets. A token's `iss` is one of the issuers, and one of the audiences is in its `aud`:
  a service known by several names, as golang-jwt's `WithAudience` and go-jose's `AnyAudience`.

