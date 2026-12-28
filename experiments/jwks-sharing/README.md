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
suspend fun refresh(observed: Version, mode: Mode, load: suspend () -> String): RefreshResult
```

* A snapshot contains a version and an opaque value. A version pairs a store
  generation with a revision within that generation. Only a genuinely empty slot
  has revision zero and no value. Reading the snapshot spends no credits and
  gives no evidence that a key is absent.
* The callback runs in the caller's coroutine. It contacts the issuer and
  prepares a record in Kotlin. The store serializes publication, runs the
  callback at most once and reports the result below. A newer revision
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

## What changed after testing ownership

The original experiment inferred success from a callback running and the
revision increasing by one. In the [delayed owner test](RecoveryTest.kt),
the first caller paused while loading A. Its lease expired. A second caller
published B at revision one. Returning that revision to the first caller
allowed its unpublished A to verify a token in the original implementation.

The store must check ownership, generation and revision together when it
publishes. The verifier now distinguishes three results.

| Result | What Kotlin may use |
|---|---|
| `Committed(version)` | This caller's private answer, only after confirmation for its exact next version. |
| `Current(snapshot)` | The current record when this caller's callback never ran. An unchanged version provides no new confirmation. |
| `Unconfirmed` | Nothing from the attempt. Return `KeysUnavailable` and let the next lookup observe the authoritative record. |

This last choice can refuse a request whose write actually succeeded. It
avoids repeating an issuer call on an ambiguous acknowledgement. An issuer
failure is different. Kotlin can commit that failure and continue to use an
eligible prior key until its original deadline.

Cancellation before publication leaves the record and budget untouched.
Cancellation after publication cannot roll back a result already visible to
other callers. A one-use answer whose acknowledgement is lost cannot be
recovered from the slot. The next request must obtain its own answer.

## Checks

| Test suite | Behaviour |
|---|---|
| [SharingTest](SharingTest.kt) | A pre-existing verifier observes rotation and retirement by another verifier. A final 304 confirms one miss. Explicit reads bypass pacing. Issuers with identical key IDs are isolated. Incompatible configurations fail closed. |
| [ParityTest](ParityTest.kt) | One long-lived local verifier and a new shared verifier per request receive identical issuer scripts. The test compares verification outcomes, GET counts and validators after each lookup, including corrected age, exact expiry, one-use answers, invalid replacements, empty sets and mandatory revalidation. |
| [StoreTest](StoreTest.kt) | A changed revision suppresses duplicate work. Empty budgets cannot initiate reads. Unreadable records and misrouted issuer state fail closed. The stored record omits the tested private field, issuer extension and failure detail. |
| [CoordinationTest](CoordinationTest.kt) | Sixteen cold token checks and one explicit read share a callback. Owner and waiter cancellation, expiry during refresh and a one-use final credit have separate tests. |
| [HttpOverlapTest](HttpOverlapTest.kt) | Eight callers share one final 304. A later miss is unconfirmed. An exhausted caller can join an explicit refresh and learn a rotated key. |
| [ThreadedTest](ThreadedTest.kt) | Eight JVM threads observe the same version before each of 100 rounds. Each round permits exactly one callback and one commit. |
| [RecoveryTest](RecoveryTest.kt) | A controlled store models ownership expiry, a competing publisher, lost acknowledgements, post-commit cancellation and restart with a retained record. |
| [ProcessRestart](ProcessRestart.kt) | Two separate JVM launches transfer just the public record. The reader restores the validator, checks the spent credit and rejects the key at its original deadline. |

The verifier tests use signed ES256 tokens and a controlled key clock. The
restart model retains serialized state and changes generation. It preserves
the original age and remaining credits. An old operation cannot publish even
if the numeric revision is unchanged. The model assumes a current record and
an authoritative store. It cannot detect storage rollback to an older backup.

The in-memory implementation has no eviction and expects a bounded set of
configured names. Restarting a real process loses its map and budgets. The
JVM test explicitly seeds a new map from a checkpoint. It checks record
portability independently of the model's ownership checks. These tests
exercise no durable backend, process crashes or remote protocol. The
WASI build checks compilation only. Independent WASI instances cannot share
this map. Any transport candidate still needs to demonstrate atomic ownership
checks, bounded waits, restart behaviour and trustworthy commit confirmation.

## Reproduce

From the repository root, `sh experiments/jwks-sharing/run.sh` runs the two JVM
suites and compiles `http-jwt` for WASI. Use `all` for both modules' default test
platforms. Use `restart` for the separate JVM checkpoint test or `stage` for
the patched checkout alone. The script prints the
disposable directory under the system temporary directory, outside the
repository's pnpm workspace. It uses the 4.12 commit `f168d87` so it
needs that Git history. For the full repository suite, run `./kotlin test` in
that checkout.
