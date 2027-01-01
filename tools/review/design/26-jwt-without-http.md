# 26. A JWT library without HTTP: `kmp-jwt` under `http-jwt`

[Issuer refresh tests](../../../auth/http-jwt/test/IssuerRefreshTest.kt) cover key rotation,
outages and refill intervals. The [coordination design](https://github.com/nomisRev/Okapi/issues/26)
remains open. Its [Kotlin contract](https://github.com/nomisRev/Okapi/tree/design/26-shared-jwks/experiments/jwks-sharing),
[host measurements](https://github.com/nomisRev/Okapi/tree/design/26-shared-jwks/experiments/jwks-host-cache)
and [transport comparison](https://github.com/nomisRev/Okapi/tree/design/26-shared-jwks/experiments/jwks-transports)
share fixtures on one branch.

**Status (2026-12-22): split and built for 14 platforms; the verifier names its algorithms and reads UTF-8 strictly. `Jwks(issuer)`
reads the keys in the first request that needs them, behind a `Mutex`, as Auth0's `JwkProvider` does: a read at the start was
built and taken back the same day.**
Open: what a Worker gets in the place of the lock, which additions are wanted, and the list under "Still open". See
[Simon's answers](#simons-answers-and-what-is-built) at the end. The sections before it are the comparison as it was written, before
anything was moved.

Simon on 2026-12-22:

> Also we probably want to split `http-jwt` into `kmp-jwt` and `http-jwt` where `kmp-jwt` is just the pure KMP JWT machinery.
> We should compare this to the other kmp-jwt libraries that we find on GitHub, and the JWT and JWKS RFCs

`kmp-jwt` is his name. **Every other new name here is a suggestion.**

## Where the line runs today

One function of `http-jwt` uses `http`: `Jwks(issuer: HttpClient, path, …)`, the last 22 lines of `auth/http-jwt/src/Jwks.kt`. Everything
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
   (RFC 6750, 3 and 3.1, a SHOULD). The application maps `JwtProblem` to its own error by hand, as `examples/example/src/Server.kt` does.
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
| **Bytes that are not UTF-8 are accepted** | RFC 7519, 7.2, steps 4 and 10: "Verify that the resulting octet sequence is a UTF-8-encoded representation of a completely valid JSON object"; RFC 8725, 3.7 | Probed: a claim with the byte `FF` verifies, and the byte is read as U+FFFD. So does a header. `decodeToString()` replaces what it cannot read. **A defect, small:** the signature still covers the bytes. **Repaired** for the bytes: `Malformed`. The same sentence asks for "completely valid JSON", and that half is **not met**: see "The independent review", 1 |
| The caller cannot name the algorithms | RFC 8725, 3.1: "Libraries MUST enable the caller to specify a supported set of algorithms" | The keys say them. With a key set of an issuer, the issuer says them, out of the 13 that are built. **Built:** `algorithms` of `Jwt.verifier` |
| One key, two algorithms | RFC 8725, 3.1: "each key MUST be used with exactly one algorithm" | Only when the caller asks: `rsa = setOf(RS256, PS256)`. The default is one |
| `EdDSA` is written for an Ed25519 key | RFC 9864, 4.1.2: the name is "Deprecated", and `Ed25519` is to be used "in new deployments" | Both are read. `EdDSA` is written, which every verifier knows today |
| No thumbprint | RFC 7638 | Not built |
| The keys are where the caller says | RFC 8414, 2: `jwks_uri` of the metadata, which "MUST use the "https" scheme" | A path, with a default that no standard names. See `http-jwt` above |
| A refused token is not told `invalid_token` | RFC 6750, 3 and 3.1 | See `http-jwt` above |
| An access token | RFC 9068, 2.2 and 4 | `typ`, `iss`, `aud` and `exp` when asked; `sub`, `client_id`, `iat` and `jti` when the class of the claims has them |
| A `kid` that is new | OpenID Connect Core, 10.1.1: "The verifier knows to go back to the jwks_uri location to re-retrieve the keys when it sees an unfamiliar kid value" | Holds |
| Encryption; JWS as JSON; a payload that is not base64 (RFC 7797); a token inside a token; Ed448; ES256K | RFC 7516; RFC 7515, 7.2; RFC 7519, 7.2, step 8; RFC 8037; RFC 8812 | Not built. A token that needs one is refused |

The first row was the one to repair whatever else is decided, and is repaired: the bytes are read strictly, and the answer is `Malformed`.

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

## Simon's answers, and what is built

Asked on 2026-12-22: A or B for the first read; whether "a scope, or each caller reads" is right; the package and the targets; which of
the four additions; `algorithms` on the verifier. His answers, the same day:

- **The package and the targets:** "io.github.nomisrev.jwt, and add whatever targets we can add." Built. `kmp-jwt` has the tokens, the
  keys and `Jwks { fetch }`. `http-jwt` keeps `Jwks(issuer: HttpClient)` in `http.jwt` and exports `kmp-jwt`. The platforms are in
  `kmp-jwt/module.yaml`, with why tvOS, watchOS and `android` are not among them. On `wasmWasi` the application
  supplies [the provider](../../../wasi/cryptography-provider-wasi/README.md).
- **`algorithms` on the verifier:** "Yes, you said this is required by (RFC 8725, 3.1). We want to respect RFCs". Built:
  `Jwt.verifier<Claims>(keys, issuers = …, algorithms = setOf(Algorithm.ES256))`. Without it, the keys alone say. A token of another
  algorithm is refused before a key is looked for, so the keys of an issuer are not read for it. That the parameter comes after `type`
  is my choice: the callers that give `issuers` by position still compile.
- **Bytes that are not UTF-8**, the defect of the table above: repaired on the same principle, without asking.
- **The first read of the keys:** "I was thinking about making this `suspend`, Jwks(issuer, background). So a user should explicitly do
  `async { Jwks }` if they want to run it async, that also removes the `background` parameter." Built, and taken back the same
  day for the lazy read of `JwkProvider`: see below.
- "What?" to the second question and "What additions?" to the fourth: both were asked in one line without code, and are asked again.

### The first read, as a `suspend` function

**Taken back the same day**, see "Lazy after all" below. This section is what was built, in `9c88b19`.

```kotlin
fun main() = serverApp {
    val issuer = nettyClient("https://id.example.com")
    val keys = Jwks(issuer)                    // suspends until the document is read: no request is served before it
    nettyServer(app(keys, database()), port)
}

// In parallel with the rest of the start, by the hand of the application:
coroutineScope {
    val keys = async { Jwks(issuer) }
    val db = database()
    nettyServer(app(keys.await(), db), port)
}
```

This replaces the scope and `await()` of the section above: nothing of `kmp-jwt` starts a coroutine. It is A. B, a server that
takes requests before the keys are there, is no longer offered.

**What `Jwks(issuer)` does when the first read fails** was asked with two options: 1, it raises, and 2, it returns without keys
as before, and a token is answered 503 until a read succeeds. Simon: "1, but we might need an orThrow alternative since this will
short-circuit the server anyway." Built:

```kotlin
// kmp-jwt, and the same pair in http-jwt with `issuer: HttpClient` in the place of `fetch`.
context(_: Raise<JwtProblem.KeysUnavailable>)
suspend fun Jwks(…, fetch: suspend () -> String): Jwks          // reads, for no longer than `timeout`, and raises why it cannot

suspend fun JwksOrThrow(…, fetch: suspend () -> String): Jwks   // IllegalStateException("The keys cannot be read: …")
```

`examples/example/src/Server.kt` is `suspend fun app(issuer)` with `JwksOrThrow(issuer)`. What the compiler says for `Jwks(issuer)` with no
`Raise` in its context, and for either outside a coroutine, is in `MisuseTest`.

What it took away: a `Jwks` that starts without keys. No `Jwks` is in that state any more, so no verification raises
`KeysUnavailable`, and an API no longer answers 503 for it. The class still has the state, behind its internal constructor.

### `JwkProvider` and `axum-jwks`, read in their source

Simon asked how `JwkProvider` does this, and whether `axum-jwks` was reviewed. Read on 2026-12-22: `auth0/jwks-rsa-java` at 0.24.3,
`cdriehuys/axum-jwks` at 0.12.0, and Ktor's `JWTUtils.kt` and `JWTAuth.kt` on `main`. Nothing of them was run.

| | Auth0 `JwkProvider`, as Ktor uses it | `axum-jwks` | Here |
|---|---|---|---|
| The first read | In the first request with a token: `JwkProviderBuilder(…).build()` does no I/O | In the constructor: `Jwks::from_oidc_url(…).await` | In the first request with a token: `Jwks(issuer)` reads nothing |
| When it fails | That request: Ktor throws an `IOException` out of the authentication, a 500 unless the application handles it. Nothing is kept of it, so the next request tries again; each try takes one of the 10 of the bucket, which gets one back a minute | `Err(JwksError)`. The example ends the program with `.unwrap()` | That request, and those that waited for the same read, are refused with `KeysUnavailable`, which the application answers. Tokens can try again after `failureRetry` if a read is available |
| A later read | Only for a `kid` that is not in the document it has. The document itself never gets old; the cache of 5 keys for 10 hours is refilled from it | **None.** The keys are a `HashMap` that nothing writes to | After `refresh`, and for a `kid` that is new |
| A rotated key | Found | Refused until the process starts again | Found |
| A key that the issuer took out | Believed until a `kid` that is not known makes it read again, and then until its cache entry is 10 hours old | Believed until the process starts again | Accepted until the next successful read or `maxAge`, whichever comes first |
| Callers of the same moment | They block. Guava's `cache.get(kid, loader)` loads a `kid` once and the others wait, by its contract, which was not read again; under it `UrlJwkProvider` reads inside `synchronized (this)`, without looking again at what the caller before it read. Ktor moves the call to `Dispatchers.IO` | Nothing to wait for: `validate_claims` is not `async` | The first reads, and those with a `kid` that is not known wait at a `Mutex` |
| Made-up `kid`s | A bucket of 10 reads that refills with 1 a minute, and then `RateLimitReachedException`, which Ktor throws on as the same `IOException` | No read | After the initial burst, one read every `retry` and `KeysUnavailable` for unchecked misses |
| A read that hangs | No timeout unless `timeouts(connect, read)` is called | What `reqwest` does | `timeout`, 10 seconds |

`axum-jwks` reads once and nothing else: it also takes RSA keys only, and a set with a key that has no `kid` fails as a whole.
`JwkProvider` is the opposite: lazy, with locks that block a thread. The column "Here" is the tree after the section below.

### Lazy after all, as `JwkProvider`

Simon, after this table: "Okay, maybe we should model it after JwkProvider after all and think of something else for Cloudflare
(& co). There doesnt' seem to be a 'right' solution to avoid Mutex, or weirdness."

So `Jwks(issuer)` and `Jwks { fetch }` are functions that read nothing again: `9c88b19` is reverted, and `JwksOrThrow` with it. The
first token that arrives reads the document, the callers of that moment wait for that one read at the `Mutex`, and when it fails
they are refused with `JwtProblem.KeysUnavailable`, which the application answers as it likes: 503 in `SecuredTest`.

Simon, on what follows a first read that fails: "In Auth0 this happens on a new request, no? In our case all request fail for a
minute?" The first version held every read back for a minute, even after a single refused connection.
Two independent limits now apply to reads started by tokens.

- Simon, after the review, said "Bucket is good". Each `Jwks` allows a burst of `attempts` reads (ten by default)
  and restores one every `retry` (one minute). The first read, refreshes and unfamiliar key IDs share this budget.
- For `failureRetry` after a failed read finishes (one second by default), tokens cannot start another read.
  A caller gets an answer immediately. No coroutine sleeps and no attempt is spent during this interval.
  Set `failureRetry = Duration.ZERO` to allow immediate retries within the budget. A successful read clears the delay.

An unfamiliar key ID can signal rotation. When a successful read (including a matching 304) leaves no
eligible key, the caller and anyone sharing that read get `UnknownKey`. A later caller gets
`KeysUnavailable` if its lookup fails or either limit prevents it. The issuer could have published the key
since the last check. The WASI demo answers these two cases with 401 and 503 respectively. The verifier
leaves the HTTP response to the application.

If no key has a `kid`, a token naming one still tries the unnamed keys without triggering a refresh.
In a set with both named and unnamed keys, an unfamiliar `kid` triggers a read. If it fails or cannot
start, an eligible unnamed key can still verify the signature until the document expires. Otherwise the
caller gets `KeysUnavailable` because the issuer may have published a new key. Claim checks still apply.

What is `JwkProvider`'s is the first read in a request, and one lock that the callers of a read wait at. What is not, and was here
before this day:

| | `JwkProvider` | Here | Why |
|---|---|---|---|
| The lock | Blocks a thread | Suspends. A caller whose key is known may continue during a refresh until `maxAge` | Coroutines |
| The age of the document | None | `refresh` at five minutes and `maxAge` at fifteen minutes | A failed refresh cannot extend the lifetime of the keys |
| Made-up `kid`s | 10 reads and one more each minute, then an exception that Ktor throws on | The same budget, then `KeysUnavailable` | A new key might have appeared since the last read |
| A read that hangs | No timeout unless one is set | `timeout`, 10 seconds | The callers of that moment wait for it |
| Reads while no document was ever read | 10, and one more each minute | The same budget, with a pause of `failureRetry` after failure | Sequential failures can otherwise spend the entire budget in a burst |

Gone with the revert: a way to read the keys at the start, and a start that fails while the issuer is down. `JwkProvider` has
neither.

Back since, as a call next to the lazy read and not as the constructor. Simon: "Actually, a suspend read sounds like a good idea.
Flexible."

```kotlin
val keys = Jwks(issuer)
keys.read()          // raises JwtProblem.KeysUnavailable; keys.readOrThrow() throws an IllegalStateException
```

Before a server takes its first request, its first tokens do not wait for the issuer, and the application chooses whether a start
without keys is a start. An application can also call `keys.read()` in its own coroutine before `refresh` to keep the
keys current. An explicit read can start regardless of age, budget or failure delay. Only token lookups spend `attempts`. A request that
is under way when it is called answers it too. The names `read` and `readOrThrow` are mine, and so are these three rules.

### What a later read does to the callers of that moment

A token can start a read when the budget allows and any failure delay has elapsed.
Callers can join an ongoing read even if it takes the last attempt.

| State | When a read is underway | When a new read is blocked |
|---|---|---|
| A known key has reached `refresh` but is below the hard limit | Other callers can use it without waiting | Use it until the hard limit |
| Unfamiliar key ID | Wait for that read and use its result | `KeysUnavailable` unless an eligible unnamed key verifies |
| No document or expired document | Wait for that read and use its result | `KeysUnavailable` |

A single-use result belongs only to its caller. Each waiting caller then needs its own read.
A caller cancelled during a read leaves the previous keys, validation time and retry state intact.

Age counts from the last successful validation, including any age reported by the source. A new document replaces the previous keys immediately, even when its
key set is empty. A failed read leaves the age unchanged. Set `maxAge = refresh` to require a successful refresh
at that age, or `maxAge = Duration.INFINITE` to keep known keys available indefinitely during an outage.
An application that sets `refresh` above fifteen minutes must also set `maxAge` at least as high.

The rows where callers wait cannot run on a Worker, where a request cannot wait for what another request started
([issue 9](9-workers-env-and-ctx.md)): there each caller would read for itself, as `jose` does on Cloudflare. On a server that costs one
request to the issuer for each caller of that moment, at a rotation and for each made-up `kid` that the bucket lets through, where
the lock makes it one. The lock stays, and for a Worker Simon asks to "think of something else": what there is to choose from is under the
open questions of [issue 22](22-http-cloudflare.md), and nothing is built for it.

### Conditional reads of issuer keys

`Jwks(issuer)` sends the previous ETag and Last-Modified as conditions on the next read. This includes a read
triggered by a new key id or by `keys.read()`. It asks intermediaries to validate with `Cache-Control: no-cache`.
The initial request needs only Accept. A matching 304 confirms the existing parsed keys. An unrelated 304
cannot confirm them. If we sent validators, we try one full read within the same timeout and lookup attempt.
An unsolicited 304 fails. A 200 replaces the validators together with the keys, including when both are empty.

For a custom [source](../../../kmp-jwt/src/Jwks.kt), use `Jwks.revalidating { … }`. Return `Jwks.Update(document)`
to replace the keys or `Jwks.Update(null)` to confirm the previous document. An update can supply the next
read in `next`. That read becomes available only when decoding succeeds. This
keeps validators and keys together across a cancelled or malformed update. The text form `Jwks { text() }`
continues to work for sources that always return a full document.

The [cache metadata](../../../http/src/CacheMetadata.kt) counts the response's corrected age on both 200 and 304.
The [adapter](../../../auth/http-jwt/src/Jwks.kt) applies the [key reuse policy separately](26-http-revalidation.md).
An Age of 840 seconds leaves at most a minute with the default fifteen-minute limit. A shorter positive
max-age advances the next check. Expires relative to Date is the fallback. Neither a longer HTTP lifetime
nor stale-if-error can extend the application limit.

These are application keys as described by [RFC 9111 §6](https://www.rfc-editor.org/rfc/rfc9111.html#section-6).
The HTTP response is never served to another caller. The application keeps parsed keys for the configured
interval on no-cache or zero freshness alone. Keycloak 26.8.4 in a local test sent no-cache without
validators. A full HTTP request per token would exhaust the default ten reads within a burst.

- With must-revalidate there is no fallback once freshness ends. Without an explicit lifetime the configured
  refresh interval applies. With zero freshness the result is for one lookup.
- With no-store or Vary star, the current lookup alone may use the keys. No validator or key survives.
  Concurrent callers need separate reads. A warm-up cannot populate this cache. Set the lookup budget accordingly.
- Use a separate `Jwks` for each issuer and representation. Configure a stable client and URL, including any
  middleware that determines the remote host. The path alone need not identify the issuer.

For cross-origin browser clients, expose ETag, Age and Date. Allow If-None-Match, If-Modified-Since and
Cache-Control in the preflight. If only simple requests are possible, `Jwks(issuer, conditional = false)`
omits these request headers. A transport that hides age or serves an old response as new cannot establish
origin freshness. Use a transport that supplies the metadata or validates with the origin.

### The independent review

Simon asked for "an independent fable to review our implementation against any applicable RFCs and/or "golden standard" library in
Rust, Go and Elixir". The report is [26-jwt-review.md](26-jwt-review.md), as the reviewer wrote it. It found no way to have a forged
token or a token of another algorithm accepted. Its findings that were not run by it were run here on the JVM, macOS and Wasm:

| | Finding | Run here | State |
|---|---|---|---|
| 1 | A header or claims that are not JSON are read: `{"alg":"HS256","note":abc}`, `01`, `+1`, `NaN`, `0x10`, `'x'`, a raw newline or U+0001 in a string, `"nbf":1300818000d`. RFC 7515, 10.12: "any JSON inputs not conforming to the JSON-text syntax defined in RFC 7159 MUST be rejected in their entirety". The tree reader of kotlinx.serialization reads a value without quotes whatever `isLenient` says | Yes, the same on all three. Refused already: a name without quotes, a trailing comma, an escape that is none, text after the object, a byte order mark | **Repaired**: `isJson` checks the grammar of RFC 8259 before kotlinx.serialization reads the text, which has no setting for it. Simon: "we can create a non lenient parser here?" |
| 2 | A `fetch` that gives up by a timeout of its own threw `TimeoutCancellationException` out of `verify`, in a caller that nobody cancelled | Yes | **Repaired**: a cancellation that is not the caller's is a read that failed. A `Throwable` that is no `Exception`, as a browser has them, too |
| 3 | Before the first document, every token is a request to the issuer. Of the libraries read only `jwtk` does that; `jwt-authorizer` waits 10 seconds after a failure | Is what the test says | **Repaired**: the bucket. Simon: "Bucket is good" |
| 4 | A set whose key has no `kid` is read again every `retry` for tokens that name one, though they verify | Yes: 4 requests for 4 tokens, 2 minutes apart | **Repaired**: where no key has a `kid`, the `kid` of a token is no reason to read again. A set that has keys of both kinds still reads again for a `kid` that is new. The choice between the two is mine |
| 5 | With keys known, a read that fails is not said to anyone, and a token of a key that was rotated in is `UnknownKey` for `retry` | Read | **Repaired** with 3: such a token reads at once, and is `KeysUnavailable` when that read failed |
| 6 | One caller for each refresh waits for the issuer although its key is known | Is what the test says | In issue 8; the libraries that do not wait refresh in the background. An application that wants that calls `keys.read()` in a coroutine of its own, more often than `refresh` |
| 7 | `Jwks(issuer)` wants 200, a JSON media type when one is said, 256 kB at most, and follows no redirect. Rust and Go do not look at the media type; `joken_jwks` wants the same two | Not run | Left, and said in the documentation of `Jwks(issuer)`: an endpoint of this library reads the media types that it declares, and `http` has no body that reads any. An issuer that serves the document as something else is read with `Jwks { }`. Redirects are the engines' |
| 9 | One RSA key verifies two algorithms when `rsa` has two | | **Repaired**: `rsa: Algorithm = Algorithm.RS256`, one algorithm, as RFC 8725, 3.1 has it. The change of the parameter is mine to review |
| 10 | An `oct` key in a set that was fetched is believed | Not run | Left: no standard has a verifier drop it, and of the libraries the `jwkset` that `keyfunc` pins keeps it too. `Jwks { }` is also for keys of one's own, where a secret is at home |
| 11 | An `oct` JWK has to say `alg`, which RFC 7517, 4.4 leaves optional, and `SigningKey.jwk(key, algorithm)` did not hear its `algorithm` for it | Yes | **Repaired** for the key that signs: `SigningKey.jwk(secret, Algorithm.HS256)`. A secret in a key set still says its `alg`: nothing else there says which one algorithm it has |
| 12 | `EdDSA` is written though RFC 9864 deprecates it; `jsonwebtoken` and golang-jwt know no other name | | **Declared** under "Departures" in `docs/standards.md`: both of those libraries refuse a token that says `Ed25519` |
| 8, 13 | A future `iat` and `none` are refused on purpose, and were not under "Departures" | | **Repaired** in `docs/standards.md` |
| 14, 15, 16 | Keys that are known are believed for as long as the issuer cannot be read; the caching headers of the document are not read; a token without `kid` is tried with every key | | Left: as the libraries. 16 has its row now (RFC 7515, 4.1.4) |
| 17 | Small things in the claims, none against a MUST | | `token.split('.')` made a string for each period before the parts were counted: it stops at four, as golang-jwt stops at a third period for the same reason. The documentation of `Jwt.verifier` says that `iss` is the one claim that is not checked unasked. Left: an `aud` array with an element that is no string is read without it |
| 19 | What is stricter than the libraries with an RFC behind it had no row | | Rows added for the most bits of an RSA key, the constant-time comparison, the size of an ECDSA signature and of a coordinate, base64url, a name that is there twice, and `kid` as a hint. Not added: the salt of PSS, which is the default of cryptography-kotlin and nothing that this code says |

`docs/standards.md` said that an access token "says `typ: at+jwt` and has `exp`" under RFC 9068, 2.1 and 2.2. The code checks a
`typ` only when the verifier names a `type`: the row now says that, under RFC 9068, 4. It also had no row for the key set: a `kid`
that is not known reads the document again by OpenID Connect Core, 10.1.1.

Corrected by the review in what this issue and issue 8 said: `jsonwebtoken` does refuse a token without `exp` by default, and
`RequireFirstFetch` is of the new client of `jwkset`, where the version that `keyfunc` pins has `NoErrorReturnFirstHTTPReq`.

### Still open

1. What a Worker gets in the place of the lock ([issue 22](22-http-cloudflare.md), open question 4). Parked by Simon on
   2026-12-22: "Let's park worker key set".
2. Which of the additions are wanted, now that the targets are there: a key as PEM (`Key.pem(Algorithm.RS256, text)`), reading a
   token without verifying it, and the thumbprint of a key (RFC 7638). The names are mine.
3. `Jwks(issuer)` hands the document on as text, so it is parsed twice for each read. The other way is a public constructor of
   `JsonObject`.
