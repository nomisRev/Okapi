# How long does a WASI component keep issuer keys?

On macOS ARM64, Wasmtime `serve` 52.0.1, Spin 4.4.0 and wasmCloud
`wash dev` 2.14.0 each fetched the key set once per authenticated request.
Reusing the HTTP connection made no difference. Within a single invocation,
six checks shared one fetch.

These are local measurements of the [demo](README.md#controlled-issuer)
at `632b32d` with the [runtime harness](../../tests/hosts/runtime_host.py). They describe
the guest state visible in these configurations. A host could create an
instance or reset one between requests. The probes cannot tell which.

## Across incoming requests

| Probe | Wasmtime | Spin | wash dev |
| --- | ---: | ---: | ---: |
| Requests starting with fresh Kotlin state | 60/60 | 60/60 | 60/60 |
| Issuer GETs for 24 valid requests | 24 | 24 | 24 |
| Peak overlapping issuer GETs for four simultaneous clients | 4 | 4 | 4 |
| Issuer GETs for 24 requests during rotation and outage | 24 | 24 | 24 |
| Issuer GETs for a known key, 12 unknown-key requests and the known key again | 14 | 14 | 14 |

The lifetime probe used an isolated build with two top-level variables.
The hello handler kept the first request name and incremented a counter
before and after a three-millisecond suspension. Each response showed its
own name with counts 1 and 2. One host process served 12 requests on one
connection, 12 on separate connections, four groups of eight simultaneous
clients, then four more requests on one connection.

The other probes used the unmodified `server.wasm` and counted
`GET /jwks.json` at a loopback issuer. For each [signed token](../../tests/hosts/jwks.mjs)
we sent four requests on one HTTP/1.1 connection, four on new connections
and four together. The concurrent group came last for ES256 and first for
RS256. The issuer delayed those responses by 150 ms to measure overlap.
All 24 requests returned the expected subject. The issuer received no
caller credentials.

## Rotation and issuer failure

We changed the public keys served on the same URL while keeping the host
and HTTP connection open. Both algorithms gave the same results. For a
control, a separate build invoked the same [secured route](src/Crypto.kt)
repeatedly inside a single handler. We advanced only the clock supplied to
[`Jwks`](../../../auth/http-jwt/src/Jwks.kt) by two hours to trigger a refresh.
Token validation still used real time.

| Issuer change | Separate requests | Checks sharing one verifier |
| --- | --- | --- |
| Publish B with a new `kid` alongside A | Both accepted | B triggered a fetch and both worked |
| Remove A | A returned 401 on the next check | A worked until the next successful refresh, then returned 401 |
| Replace B with C under B's `kid` | C worked immediately and B returned 401 | C returned 401 and B worked until refresh, then C worked and B returned 401 |
| Return 503 | Known and unknown keys both gave 503 without a challenge | After a failed refresh a known key still worked and an unknown key gave 503 |
| Restore the document | Next valid request succeeded | Next successful refresh supplied the keys |

Within one invocation four concurrent checks followed by two sequential
checks of the same token made one GET in total. The known, 12 unknown,
known sequence made ten GETs. Both known checks succeeded and all unknown
checks returned 401 at that revision.

The [cache, lock and lookup budget](../../../kmp-jwt/src/Jwks.kt) belong to
one `Jwks` object. The defaults allow ten reads and restore one per minute.
At the measured revision, refreshes were due after one hour and failed
reads left known keys usable indefinitely. The [current policy](../../../tools/review/design/26-jwt-without-http.md#what-a-later-read-does-to-the-callers-of-that-moment)
refreshes after five minutes and stops using keys at fifteen minutes
from the last successful read. The policy applies within one instance.

We repeated the single-invocation control with the new defaults on all
three hosts. With the issuer offline, a known key worked at five and ten
minutes. At exactly fifteen minutes four concurrent checks shared one
failed refresh and all returned 503. A successful read at minute five
moved that cutoff to minute twenty. ES256 and RS256 behaved alike.

## Retry delay and exhausted reads

We ran the same control on all three hosts after adding `failureRetry`.
Within one invocation the first known token spent one read. Of twelve
subsequent checks for an unfamiliar key ID, nine got 401 after an issuer read
and three got 503 without a read. The known key still worked. Four
concurrent lookups that shared a final 304 all got 401. A later miss got
503. A newly published key worked at the one-minute refill.

With the issuer offline at five minutes, twelve consecutive checks of
the known key made one failed GET. An unfamiliar key got 503 through
999 ms and worked after a successful read at one second. A failure half
a second before expiry still stopped use of the keys at exactly fifteen
minutes. The delay and budget belong to the same `Jwks` instance.

For rotation use a new `kid` and publish overlapping keys, as described in
[OpenID Connect Core §10.1.1](https://openid.net/specs/openid-connect-core-1_0.html#RotateSigKeys).
The [shared cache experiment](https://github.com/nomisRev/Okapi/blob/design/26-shared-jwks/experiments/jwks-host-cache/README.md) preserves the
age of keys across requests and counts issuer and coordinator calls separately.
