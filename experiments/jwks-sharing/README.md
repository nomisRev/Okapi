# A Kotlin contract for sharing issuer keys

This experiment asks whether two independently constructed verifiers can behave
like one verifier when they share only a record of the last attempt. The earlier
[WASI prototype](../jwks-host-cache/README.md) used a loopback service and a
single-use guest. Here both long-lived and fresh verifiers use the same common
Kotlin code. The store runs in memory. The changes apply to a disposable copy
of `kmp-jwt` and `http-jwt` only.

## Call site under test

```kotlin
val cache = JwksCache.inMemory()
val issuerKeys = cache.forIssuer("https://a.example")
val local = Jwks(client)
val first = Jwks(client, shared = issuerKeys)
val second = Jwks(otherClient, shared = issuerKeys)
```

The two clients must target the same trusted issuer and representation. Use a
separate cache per trust domain and a configured binding per issuer or variant.
Never choose a binding from an unverified token. The name is a storage namespace.
Applications still configure issuer and audience checks on the verifier.

A repeated name in one cache selects the same slot. A different name selects
independent keys, budgets and failures. Reusing the same name with an incompatible
path, conditional request setting, algorithm or refresh policy fails at lookup
with `KeysUnavailable`. This is a conservative choice for review. A client is an
arbitrary handler, so the library cannot establish the issuer's identity from it.

## Contract

[The store](JwksCache.kt) has two internal operations per issuer.

```kotlin
suspend fun snapshot(): Snapshot
suspend fun refresh(observed: Long, mode: Mode, load: suspend () -> String): Snapshot
```

* A snapshot contains a revision and an opaque value. Only a genuinely empty slot
  has revision zero and no value. Reading the snapshot spends no credits and
  gives no evidence that a key is absent.
* The callback runs in the caller's coroutine. It contacts the issuer and
  prepares a record in Kotlin. The store serializes publication, runs the
  callback at most once and returns the completed revision. A newer revision
  satisfies the request without running the callback. A successful 304 and a
  failed issuer read each advance the revision even if the public keys are unchanged.
* `Refresh` can start a read or join another caller. `IfIdle` lets callers with
  usable keys continue during a refresh. `JoinOnly` allows an exhausted caller
  to share an existing attempt without starting one.
* An explicit `read()` consults the current snapshot and requests a refresh even
  during a failure delay or with no token credits. It preserves those credits.
  An unavailable, malformed or misrouted record fails closed. It cannot reset
  the budget or trigger an unsolicited request to the issuer.

[The integration](integration.patch) uses the existing Kotlin code for admission,
backoff, parsing, HTTP revalidation and key selection. The host sees no token or
requested key ID. [The record](SharedState.kt) carries the configured namespace,
policy, public JWK fields used for verification, corrected validation time,
effective deadlines, remaining credits, refill anchor, failure time and opaque
source metadata. A verifier restores the validator using its own HTTP client.
Stored failures omit exception details. A one-use answer returns only to the
owner and replaces the shared record with spent credits and no document.

## Checks

| Test suite | Behaviour |
|---|---|
| [SharingTest](SharingTest.kt) | A pre-existing verifier observes rotation and retirement by another verifier. A final 304 confirms one miss. Explicit reads bypass pacing. Issuers with identical key IDs are isolated. Incompatible configurations fail closed. |
| [ParityTest](ParityTest.kt) | One long-lived local verifier and a new shared verifier per request receive identical issuer scripts. The test compares verification outcomes, GET counts and validators after each lookup, including corrected age, exact expiry, one-use answers, invalid replacements, empty sets and mandatory revalidation. |
| [StoreTest](StoreTest.kt) | A changed revision suppresses duplicate work. Empty budgets cannot initiate reads. Unreadable records and misrouted issuer state fail closed. The stored record omits the tested private field, issuer extension and failure detail. |

The tests use signed ES256 tokens, an in-memory issuer and a controlled clock.
The callback contract leaves ownership and publication mechanics inside the
store. Its feasibility across a process boundary is still open. In particular,
a future implementation must handle cancellation, overlapping operations,
lost ownership, uncertain commits and restarts. The current store has no
eviction and expects a bounded set of configured names. The schema and API are
experimental. The WASI build checks compilation only. Separate WASI instances
cannot share this process-local map.

## Reproduce

From the repository root, `sh experiments/jwks-sharing/run.sh` runs the two JVM
suites and compiles `http-jwt` for WASI. Use `all` for both modules' default test
platforms. Use `stage` for the patched checkout alone. The script prints the
disposable directory under `build/` and uses the 4.12 commit `f168d87` so it
needs that Git history. For the full repository suite, run `./kotlin test` in
that checkout.
