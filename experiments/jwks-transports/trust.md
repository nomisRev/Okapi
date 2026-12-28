# Who can supply issuer keys?

The coordinator is the service that stores the last accepted key set and decides
which caller gets to refresh it. Kotlin still checks the signature, issuer,
audience and scope. If someone replaces the stored public keys, the verifier
can check a signature against the wrong key. That is why the coordinator and
every application allowed to write those keys are part of the trust decision.
See [RFC 8725 §3.8](https://www.rfc-editor.org/rfc/rfc8725.html#section-3.8).

For applications that can reuse one verifier, keep the keys in the application.
For short-lived guests, the [earlier measurements](README.md) motivate an
optional shared store. This experiment asks whether an ordinary WASI HTTP guest
can authenticate that store without handling a private key.

## What Spin handled

The [secure guest](Secure.kt) uses the regular WASI HTTPS client. Its only
coordinator address is configured by the host. The test allows outbound calls
to that address and a separate loopback issuer. Spin 4.4.0 supplies the client
certificate and trusts a temporary CA for the coordinator, using its
[per-component TLS settings](https://github.com/spinframework/spin/blob/v4.4.0/crates/factor-outbound-networking/src/runtime_config/spin.rs#L26-L46).
The test generates the CA and certificates under a temporary directory, without
changing system roots. Neither private keys nor user tokens go to the
coordinator. Spin holds the client private key.

[The service](coordinator_tls.py) requires a verified client certificate and
maps each exact certificate to one allowed slot. It checks the requested path
against that grant. The deployment name also scopes the issuer binding in the
stored Kotlin record, so a misplaced record fails before key use. Both fixtures
use the same issuer claim, key IDs and ETag, with different signing keys.
All writers within one binding must trust the same issuer and representation.
Mutual TLS authenticates the peers. It cannot establish that an authorized
writer supplied the right keys.

## What the live test observed

| Scenario | Result |
|---|---|
| Four concurrent cold ES256 and RS256 requests | Four 200 responses and one issuer GET |
| A token signed for the other deployment using the same key ID | 401 |
| Missing client certificate or an unrelated server CA | 503 without reaching either slot or the issuer |
| Valid client certificate requesting the other deployment | Coordinator refused the request with 403. The guest returned 503 without an issuer read |
| Wrong record delivered over an authenticated connection | 503 without an issuer read |
| Coordinator held a read open | 503 before the two-second route deadline. The next request succeeded |
| Connection closed after SQLite committed but before the reply | The original caller got 503. A new guest read the saved result and returned 200 without another issuer read |
| Coordinator closed and reopened against the same SQLite file | The committed value and revision survived. The old ticket was rejected and a fresh guest reused the keys |
| An unfamiliar key after restart | The [conditional GET](../../http/src/RevalidatingGet.kt) sent the saved ETag. A 304 advanced the revision and the guest returned 401 |

The restart test reopens the listener and database in one Python process.
It creates a pending claim directly through the slot to check the generation
change. The service persists the record before replying. An uncommitted claim
does not survive restart. A running service uses a 1.5 s lease and a bounded
500 ms wait. The guest caps each exchange at 750 ms. These are fixture values.

This is a single-coordinator experiment with a controlled HTTP issuer on
loopback. An actual deployment also needs a trusted connection to the issuer.
The fixture assumes an intact database and one active service. It does not
test failover, backup rollback, certificate rotation, untrusted writers sharing
a slot, or the TLS configuration of other runtimes. No TLS option or shared
store is enabled by default in the library.

## Reproduce

Use the [WASI demo prerequisites](../wasi-http/README.md), Git with the
4.14 staging history, Python with SQLite and TLS support, Node and OpenSSL.
The guest uses the 4.14 sharing contract with the current HTTP sources. The
build stages both under `build/phase415` and emits a separate `secure.wasm`.
The original comparison builds remain available.

```sh
./kotlin do packageWasi
python3 -B experiments/jwks-transports/build.py secure
python3 -Bu experiments/jwks-transports/trust.py
```
