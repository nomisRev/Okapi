# Sharing issuer keys across WASI requests

**Keep the default verifier local. Offer sharing only when the application supplies
a trusted store that can coordinate refreshes.** The same Kotlin guest worked on
Wasmtime, Spin and wasmCloud with a separate coordinator over WASI HTTP. The
[native storage probes](runtimes.md) found different import versions, lifetimes and
atomic operations. A mandatory key-value import would exclude working HTTP hosts.

This is a research fixture. [The patch](guest.patch) applies only to disposable
sources during packaging. The library, component world and public API are unchanged.

## Measurements

We built from `91385d7` on macOS ARM64. The [live probe](probe.py) used the same
component on Wasmtime 52.0.1, Spin 4.4.0 and wasmCloud `wash dev` 2.14.0.
The demo issued signed ES256 and RS256 tokens. Token validation used real time.
Only the issuer-key clock was controlled. Each incoming request ran a fresh
verifier. The results in the first five rows held for both algorithms on all three
hosts. The remaining rows used RS256 on all three.

| Incoming requests or issuer change | Result per host |
|---|---|
| Four simultaneous cold requests, then twenty warm | 24 successes, one issuer GET. Nine coordinator calls for the cold group in the measured run, then twenty more. |
| Wrong issuer, wrong audience, missing scope with warm keys | 401, 401, 403. No issuer GETs. |
| Known, twelve unfamiliar, known | Ten issuer GETs including nine conditional 304s. Both known checks succeeded. Nine misses gave 401 and the last three gave 503. |
| Publish B alongside A at the one-minute refill, then retire A at the next scheduled refresh | An unrelated miss installed A+B. Both worked. After removal A returned 401 and B worked. |
| Initial Age of 240 seconds, then issuer offline | A refresh was due 60 seconds later. Known keys still worked at 659 seconds and stopped at 660, exactly 900 seconds after validation. |
| Fifteen-second mandatory lifetime and offline issuer | Two checks at expiry gave 503 after one failed refresh. |
| Invalid replacement, then a valid empty set | The invalid body left the old key and validator intact. The empty set retired the old key. |
| A 304 switches to `no-store` | Its caller succeeded. The next request made an unconditional GET. Only the budget was retained. |
| Broken record, unavailable storage or failed acquisition | 503 without an issuer GET. |
| Publication failed after a successful GET | 503. No uncommitted key was used. |

The [earlier lifetime probe](../wasi-http/jwks-lifetime.md) measured 24 issuer
GETs in 24 requests without sharing. These are counts from different experiments.
The coordinator exchanges move work to a local service. Every warm request still
transfers and parses the key set. We did not measure a latency improvement.

[The peer test](peers.py) started two Wasmtime processes and one Spin process.
One Wasmtime process and Spin shared a slot. The other Wasmtime process had a
separate slot and issuer endpoint with **the same issuer claim, key IDs and ETag**
but different signing keys. Each deployment fetched once. Each rejected the other's
signatures for both algorithms. Losing access to one slot did not affect the other.
This tests separate trusted bindings. It does not test a multi-tenant store's ACLs.

## Why restore state before lookup?

A wrapper around [`Jwks.Source.load`](../../kmp-jwt/src/Jwks.kt#L71) cannot
tell whether a read is explicit or which lookup triggered it. Returning a cached
200 there would spend a read, let an old snapshot confirm a missing key and
prevent an explicit refresh. It also risks publishing keys before Kotlin has
accepted the body. The experiment instead restores state before `find`.

1. The [guest](HostSlot.kt) reads one revision and an opaque record for a
   configured issuer. Kotlin reconstructs public keys, HTTP validators, corrected
   validation time, effective intervals, remaining reads, refill anchor and last
   failure time. A warm hit leaves all of them unchanged.
2. Kotlin decides if a refresh is needed. A guest with usable keys can try once
   and continue while another owner works. A cold or missing-key lookup waits
   for the owner. An exhausted caller may join an existing attempt.
3. The [coordinator](coordinator.py) grants one short lease for the observed
   revision or returns the newer completed record. It stores opaque data and
   coordinates access. It receives no bearer token or requested key ID.
4. Kotlin contacts the configured issuer, evaluates HTTP metadata and parses
   replacement keys. It commits the accepted state or a failed attempt with the
   prior document and unchanged validation time. A one-use answer clears the
   document and validators while retaining the spent credits. Each commit
   increments the revision, including 304s and failures. A late owner cannot
   commit after lease expiry or overwrite a newer record.

The fixture uses one loopback port per trust configuration. A production binding
must scope storage by deployment, configured issuer, JWKS endpoint and response
variant, policy and schema version. Select the binding from trusted configuration.
A writer can substitute verification keys. Protect it like the issuer itself.
See [RFC 8725 §3.8](https://www.rfc-editor.org/rfc/rfc8725#section-3.8) and
[OpenID Connect Discovery §3](https://openid.net/specs/openid-connect-discovery-1_0.html#ProviderMetadata).
The probe projects the public JWK fields used by this verifier and exercises the
[no-store rule](https://www.rfc-editor.org/rfc/rfc9111#section-5.2.2.5) on revalidation.

## What to build next

The [Kotlin contract experiment](../jwks-sharing/README.md) tests an optional
in-memory implementation against the existing local
[refresh policy](../jwks-refresh/README.md). Its call site is

```kotlin
val local = Jwks(issuer)
val issuerSlot = JwksCache.inMemory().forIssuer("https://a.example")
val shared = Jwks(issuer, shared = issuerSlot)
```

Keep snapshot and grant types internal until the protocol is tested. The host
should provide scoped storage, ownership, conditional publication and bounded
waiting. Kotlin should own refresh policy, signature verification and authorization.
A reusable host binding would need a per-lookup snapshot. This prototype's
`HostSlot` holds state for exactly one invocation.

Before choosing a transport, test cancellation, explicit reads joining refreshes,
a lost acknowledgement after commit, restarts, bounded payloads, response variants
and clock skew. The local coordinator uses memory, an unauthenticated loopback
endpoint, a 1.5-second lease and a synthetic key clock. An abandoned owner leaves
its lease until timeout. A process restart loses records and budgets. The fencing
test uses a simulated owner timeout in Python. No production service, durable
backend, new WIT requirement or automatic fallback is proposed here.

## Reproduce from the repository root

Use the [demo prerequisites](../wasi-http/README.md), Git and Python with assertions
enabled. The first command prepares the standard bindings and tools. The experiment
writes its own component under `build/phase412`.

```sh
./kotlin do packageWasi
source_dir=$(mktemp -d)
git archive 91385d7 | tar -xf - -C "$source_dir"
python3 -B experiments/jwks-host-cache/build.py "$source_dir"
python3 -B experiments/jwks-host-cache/probe.py
python3 -B experiments/jwks-host-cache/peers.py
```

The archived checkout preserves the original HTTP adapter expected by the prototype patch.
The [newer experiment](../jwks-transports/trust.md) uses the shared conditional GET.
The probe accepts a list of hosts, for example `wasmtime spin`. The peer test needs
both. The independent [storage tests](runtimes.md#reproduce) include jco and a
[Spin concurrency test](spin/README.md#reproduce-from-the-repository-root).
