# 26. A JWT library without HTTP: `kmp-jwt` under `http-jwt`

**Status (2026-12-22): a comparison and a proposal, waiting for Simon's answer.** Nothing is moved, and nothing is built.

Simon on 2026-12-22:

> Also we probably want to split `http-jwt` into `kmp-jwt` and `http-jwt` where `kmp-jwt` is just the pure KMP JWT machinery.
> We should compare this to the other kmp-jwt libraries that we find on GitHub, and the JWT and JWKS RFCs

`kmp-jwt` is his name. **Every other new name here is a suggestion.**

## Where the line runs today

One function of `http-jwt` uses `http`: `Jwks(issuer: HttpClient, path, …)`, the last 22 lines of `http-jwt/src/Jwks.kt`. Everything
else imports Arrow, kotlinx.serialization, kotlinx.coroutines and cryptography-kotlin, and nothing of `http`.

| Today | Lines | After the split |
|---|---|---|
| `src/Jwt.kt`: `JwtProblem`, `JwtVerifier`, `Jwt.verifier`, `Jwt.sign` | 210 | `kmp-jwt` |
| `src/Keys.kt`: `Algorithm`, `Key`, `KeySource`, `SigningKey`, `jwkSet` | 378 | `kmp-jwt` |
| `src/Jwks.kt`: the class `Jwks`, and `Jwks { fetch }` | 111 | `kmp-jwt` |
| `src/Jwks.kt`: `Jwks(issuer: HttpClient, …)` | 22 | `http-jwt` |
| `test/JwtTest.kt`, `Rfc7515.kt`, `Published.kt`, and `JwksTest.kt` but its last test | 605 | `kmp-jwt` |
| `test/SecuredTest.kt`, and "the document is fetched with the client of this library" | 150 | `http-jwt` |

What the move takes:

- `kmp-jwt/module.yaml` names what it gets through `http` today: arrow-core, kotlinx-serialization-json and kotlinx-coroutines-core.
- `http-jwt` depends on `kmp-jwt` and exports it, so `example` and the tests of `http-netty` change nothing but, perhaps, their imports.
- The function that stays calls a constructor that is `internal`. Either that constructor becomes public, with a document as a
  `JsonObject`, or the function goes through `Jwks { fetch }` and gives the text.
- The package. Today it is `http.jwt`. A library without HTTP in a package named `http` contradicts itself, so I would name it `jwt`
  and keep `http.jwt` for what stays. That changes every import, and it is Simon's to say.
- `kmp-jwt` can have targets that `http` has none of. `http` is on the JVM, macOS and Wasm because its engines are; cryptography-kotlin
  has a provider for iOS, Android, Linux, Windows and JavaScript too. The other libraries below are judged on that first.
- `docs/standards.md`, `CLAUDE.md` and `PLAN.md` name the module.

**When.** `Jwt.kt` and `Keys.kt` have a change of another session that is not committed (2026-12-22). The files move after it is.

### What `http-jwt` is for, then

Today it is that one function. Three things need `http` and are not built. They are candidates, and nobody asked for them:

1. **A 401 that says why.** A token that is refused is answered `WWW-Authenticate: Bearer`, without `error="invalid_token"`
   (RFC 6750, 3 and 3.1, a SHOULD). The application maps `JwtProblem` to its own error by hand, as `example/src/Server.kt` does.
2. **Where the keys are.** The default path, `.well-known/jwks.json`, is a habit of some issuers and no standard. Of the four issuers
   whose key sets the tests hold, none serves it there (asked on 2026-12-22: Google, Microsoft and GitHub answer 404, and Apple 403).
   The standard way is the metadata of the issuer, whose `jwks_uri` names the document (RFC 8414, 2 and 3; OpenID Connect Discovery).
   All four publish it. Google's is on another host than its issuer (`accounts.google.com`, and the keys on `www.googleapis.com`), so
   a client for the host of the issuer is not enough to follow it.
3. **An access token, as RFC 9068 has it.** `typ`, `iss`, `aud` and `exp` can each be asked for, and nothing asks for all of them at once.

### Who uses it besides a server

A server that verifies access tokens is the main user, and not the only one.

- An application that signs a user in verifies the ID token with the keys of the issuer. That is a client, on a phone or a desktop.
- A client that proves who it is with a signed assertion signs (RFC 7523), often with a key that it has as PEM.
- A Worker verifies with a remote key set, and has no scope that outlives a request (issue 9).

## The other libraries

Found on 2026-12-22 with GitHub's search (`jwt`, `jose`, `jwk`, `jws` and `kjwt`, by language and by the topics `kotlin-multiplatform`,
`kmp` and `multiplatform`) and with the search of Maven Central for artifacts of Wasm and iOS. Read in their sources, at the commit of that
day. **None was run on that day.** jwt-kt 1.3.2 and Touchlab's kjwt 0.1.0 were run earlier, on Kotlin 2.5.0, before Simon decided to build
our own: what that found is in `.agents/memory/typed-http-decisions.md`, and the source of jwt-kt shows the same for its key sets.

Three other libraries are for general use on more than one platform. nefilim's is for the JVM only, and is here because it is written with Arrow.

| | here | [jwt-kt](https://github.com/Appstractive/jwt-kt) 1.3.2 | [kjwt](https://github.com/touchlab/kjwt) 0.1.0 (Touchlab) | [Signum](https://github.com/a-sit-plus/signum) 4.0.0-alpha, `indispensable-josef` | [kjwt](https://github.com/nefilim/kjwt) 1.0.0 (nefilim) |
|---|---|---|---|---|---|
| Targets | JVM, macOS, Wasm | JVM, Android, JS, Wasm, Apple, Linux, Windows | the same, and Android native | types everywhere; its cryptography on JVM, Android and iOS | JVM |
| Cryptography | cryptography-kotlin | cryptography-kotlin | cryptography-kotlin, behind an interface | its own, on the keys of the platform and of hardware | the JDK's |
| Signs and verifies | HS, RS, PS, ES, EdDSA | HS, RS, PS, ES | HS, RS, PS, ES, Ed25519, Ed448 | ES, RS, PS, ML-DSA | HS, RS, ES, ES256K |
| An Ed25519 token | reads `EdDSA` and `Ed25519`, writes `EdDSA` | none | only `Ed25519`: `EdDSA` is an unknown algorithm | none | none |
| `none` | refused | refused; with a key set the header is not looked at, and the key decides | refused, unless `allowUnsecured(true)` | cannot be read | refused |
| Keys come as | JWK, a raw secret | PEM, DER, a raw secret; a JWK only inside a key set | PEM, DER, raw, JWK with private keys | JWK (public), X.509, PEM, keys of the platform | keys of the JDK, a public JWK |
| Least size of a key | HMAC: the hash; RSA: 2048 bits | none: an empty secret is the default | none | | none |
| A key set that is fetched | refresh, retry, timeout, old keys stay in use | ktor's client; no timeout; a lock around every verification | none | none | `URL.openConnection`, every 5 minutes |
| A `kid` that is new | read again, at most every minute | never read again: the `kid` stays refused | | | |
| A key of the set that it has no use for | left out (RFC 7517, 5) | the whole set fails | | one that it cannot read fails the set | left out |
| The algorithm comes from | the key | the header, or the key of a set | a registry by `alg` and `kid`; a key has one algorithm | the caller, who compares the header by hand | the caller, as a type |
| `crit` | refused | not looked at | not looked at | its place is checked, its names are not | |
| Claims | your `@Serializable` class | `JsonObject`, and a builder | `JsonObject`, and a builder | your class that implements `JwtPayload` | a map with `Option`, and a builder |
| Checked without asking | signature, `exp` (required), `nbf`, `iat`, an `aud` that nobody named | signature | signature, `exp` and `nbf` when there | nothing: the signature is a call of its own, and no claim is checked | signature |
| Leeway | 30 seconds | 0 | 0 | | none |
| `aud` as an array | yes | throws | | | read as one string |
| The clock | a parameter | the time when the verifier was made | the system's | | a parameter |
| A refusal is | a `JwtProblem`, raised | `false`, or an exception of the parser | one of 8 exceptions, and `IllegalStateException` | one of 4 exceptions | an `Either` of sealed errors |
| Read without verifying | no | `JWT.from` | `noVerify()` | reading and verifying are two steps | `JWT.decode` |
| Thumbprint of a key (RFC 7638) | no | no | yes | yes | no |
| Encryption (JWE) | no | no | `dir`, RSA-OAEP; AES-GCM, AES-CBC with HMAC | the types, no operation | no |
| JWS as JSON (RFC 7515, 7.2) | no | no | no | yes | no |
| Examples of the RFCs as tests | RFC 7515, A.1 to A.5; the key sets of four issuers | none | RFC 7638; keys of RFC 7517 and 8037 | RFC 7638; keys of RFC 7517 and 8037 | |

Two more are multiplatform and small. [KotJWT](https://github.com/iNoles/KotJWT) (370 lines) never reads the header, writes `alg` values
of its own (`SHA256withRSA`), and makes a new key pair inside every ECDSA signature and every verification.
[KMM-Jwt-Parser](https://github.com/developer--/KMM-Jwt-Parser) (110 lines) reads the payload and verifies nothing.

Found while reading, kept here and filed nowhere:

- jwt-kt: `expiresAt()` stores the time when the verifier is made, so a verifier that is kept checks against an old clock. A `kid` that was
  unknown once stays refused, and its entry is never dropped. A missing `typ` fails the parser, and a missing `alg` is read as HS256.
- Touchlab's kjwt: the key and the IVs of an encryption come from `kotlin.random.Random`. The tag of AES-CBC with HMAC is compared with
  `contentEquals`. A time with a fraction fails to parse (`decodeLong`).
- nefilim's kjwt: an HMAC is compared as a string, with `==`.

### What it says

- **What is here is the only one that an API can verify access tokens with as it is.** No other one has both a key set that follows a
  rotation and claims that are checked without asking. That fits the decision to build our own.
- **As a library on its own it lacks what the others are used for.** In the order in which I would add them:
  1. *Targets*: iOS, Android, Linux, JavaScript. That is configuration, once `http` is not in the way.
  2. *A key as PEM.* The key that signs for Apple's push service, for a GitHub App and for a Google service account comes as PEM.
     cryptography-kotlin reads it.
  3. *Reading a token without verifying it*: to choose the issuer of a token by its `iss` before its keys are known, and for a client that
     wants to know when its own token expires. The four others have it, and KMM-Jwt-Parser is nothing else. It needs a name that does not
     read as "verified".
  4. *The thumbprint of a key* (RFC 7638): the `kid` that many issuers give a key, and what DPoP binds a token to (RFC 9449).
- **Not worth following:** claims as a builder over `JsonObject` (ours is the class of the user), `none` on request, encryption, JWS as
  JSON, keys in hardware.

## Against the RFCs

What holds is in `docs/standards.md` under "Tokens", and in [issue 8](8-jwt-hardening.md). Probed again on 2026-12-22, on the JVM, with
tokens signed by hand: a claim that is there twice is read as its last value, and so is a header parameter (RFC 7515, 4, and RFC 7519, 4
allow that); a token inside a token (`cty: JWT`) and text after the claims are `Malformed`.

| | RFC | Here |
|---|---|---|
| **Bytes that are not UTF-8 are accepted** | RFC 7519, 7.2, steps 4 and 10: "Verify that the resulting octet sequence is a UTF-8-encoded representation of a completely valid JSON object"; RFC 8725, 3.7 | Probed: a claim with the byte `FF` verifies, and the byte is read as U+FFFD. So does a header. `decodeToString()` replaces what it cannot read. **A defect, small:** the signature still covers the bytes |
| The caller cannot name the algorithms | RFC 8725, 3.1: "Libraries MUST enable the caller to specify a supported set of algorithms" | The keys say them. With a key set of an issuer, the issuer says them, out of the 13 that are built |
| One key, two algorithms | RFC 8725, 3.1: "each key MUST be used with exactly one algorithm" | Only when the caller asks: `rsa = setOf(RS256, PS256)`. The default is one |
| `EdDSA` is written for an Ed25519 key | RFC 9864, 4.1.2: the name is "Deprecated", and `Ed25519` is to be used "in new deployments" | Both are read. `EdDSA` is written, which every verifier knows today |
| No thumbprint | RFC 7638 | Not built |
| The keys are where the caller says | RFC 8414, 2: `jwks_uri` of the metadata, which "MUST use the "https" scheme" | A path, with a default that no standard names. See `http-jwt` above |
| A refused token is not told `invalid_token` | RFC 6750, 3 and 3.1 | See `http-jwt` above |
| An access token | RFC 9068, 2.2 and 4 | `typ`, `iss`, `aud` and `exp` when asked; `sub`, `client_id`, `iat` and `jti` when the class of the claims has them |
| A `kid` that is new | OpenID Connect Core, 10.1.1: "The verifier knows to go back to the jwks_uri location to re-retrieve the keys when it sees an unfamiliar kid value" | Holds |
| Encryption; JWS as JSON; a payload that is not base64 (RFC 7797); a token inside a token; Ed448; ES256K | RFC 7516; RFC 7515, 7.2; RFC 7519, 7.2, step 8; RFC 8037; RFC 8812 | Not built. A token that needs one is refused |

The first row is the one to repair whatever else is decided: read the bytes strictly, and answer `Malformed`.

## The first read of the keys, in a scope of the server

Simon on 2026-12-22, after [issue 9](9-workers-env-and-ctx.md) found that requests of a Worker cannot wait on each other at the lock of `Jwks`:

> Server has the concept of `CoroutineScope` which allows us to run background tasks, so we could run this here when server is starting
> (in-parallel). This would leave us to A) Await this in `suspend fun start()` B) Await in request that needs this jwt check

Both have the same machinery: a coroutine of that scope is the only one that reads the document. **Not built, and not run.**

```kotlin
fun main() = serverApp {
    val issuer = nettyClient("https://id.example.com")
    val background = supervisor()          // a scope as a resource, after the client that it uses: released before it
    val keys = Jwks(issuer, background)    // the first read starts here, and this line does not wait for it
    val db = database()                    // the rest of the start runs while the document travels

    keys.await()                           // A. Without this line it is B.
    nettyServer(app(keys, db), port)
}
```

- **B is not a choice: it is always there.** A request that finds no keys, or a `kid` that the keys do not have, waits for the read that
  runs, or asks for one, for at most `timeout`. A leaves that as it is, because the first read can fail, and because a key can be rotated in
  while the server runs.
- **A is one line of the application.** What it does when the read fails is the caller's, if `await()` raises `KeysUnavailable`: without a
  `recover` the start fails, and with one the server starts and its requests are answered 503 until a read succeeds.
- **It costs the start little.** The read runs next to the rest of the start, so the start is as long as its longest part, and the wait is
  bounded by `timeout`. What it costs is the tie: with A and no `recover`, a server cannot start while its issuer is down.

What others do, from [issue 9](9-workers-env-and-ctx.md#and-how-servers-read-them-sources-read-on-2026-12-22):

| | The first read | When it fails |
|---|---|---|
| Go, `jwkset` (under `keyfunc`) | `New` returns after it; a goroutine reads again each hour | the start goes on, and it is tried again; `RequireFirstFetch` fails the start |
| Rust, `axum-jwks` | the constructor awaits it | the start fails |
| Rust, `tower-oauth2-resource-server` | a task that is spawned, every 60 seconds; requests never read | the metadata of the issuer is awaited at the start, and fails it |
| Go, `coreos/go-oidc`; Spring Security | the first token | that token is refused |

So A is Go's `jwkset`: a reader in the background, and a start that waits for its first read and goes on without it.

**What I would build:** the reader, with `await()` for the application that wants A. The example would call it.

### What it does to the lock, and to a Worker

- With a scope, one coroutine writes the keys, and the `Mutex` is not needed: a request reads what is there, or waits for the next read.
  A request whose client leaves cancels its own wait, and not the read.
- Without a scope, nothing can read for the others. Then each caller that needs the document reads it, as `jose` does on Workers
  (issue 9). That is the form for a Worker, and for a program that has no scope to give.
- So the rule is what the caller gives, and not which platform it runs on: **a scope, and one coroutine reads; none, and each caller
  reads.** No `Mutex` is left in either.
- The cost is on a server that gives no scope: as many requests to the issuer as tokens arrive at once, at the start and at a rotation.
  Today that server makes one.
- Such a reader needs coroutines and nothing of `http`, so it is `kmp-jwt`'s. `http-jwt` passes the scope on.

## Open, for Simon

1. A or B: is the reader with `await()`, one line of the application, the answer?
2. Is "a scope, or each caller reads" right, with what it costs a server that gives none?
3. The split: the name of the package, and whether `kmp-jwt` gets more targets at once.
4. Which of the four additions (targets, PEM, reading without verifying, thumbprint) are wanted.
5. A verifier that names its algorithms (RFC 8725, 3.1): `algorithms: Set<Algorithm>`, empty for "what the keys say"?
