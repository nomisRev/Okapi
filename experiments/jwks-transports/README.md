# Sharing issuer keys across WASI component instances

The [follow-up on trust and recovery](trust.md) tests mutual TLS and coordinator
restarts on Spin with the reusable HTTP revalidation code.

Keep the local verifier for applications that can reuse it. For disposable guests,
the first candidate for an **opt-in** adapter is a trusted coordinator reached
through WASI HTTP. It ran on all three stock hosts below. An application that
controls its embedding can avoid that network hop with a custom WIT import.
Spin's SQLite store worked with a provisioned record under narrower conditions.

This is a transport comparison against the [4.14 contract](../jwks-sharing/README.md).
The [build](build.py) stages that experiment, copies [the bridge](Bridge.kt) into
the disposable verifier module and wires it to the existing [secured route](../wasi-http/src/Crypto.kt).
It uses generated Kotlin bindings for both the [custom import](cache.wit) and
[Spin's draft2 interfaces](../jwks-host-cache/spin/keyvalue.wit).
The HTTP-only build has neither import. No published module changes.

## What crossed the boundary

One coordinator or bucket per trusted fixture. Kotlin verifies the signed token,
checks claims and scopes, decides when to read the issuer and saves the 4.14
record. A hit still requires reading and decoding the entire record. The
coordinator sees public keys, including their IDs, and cache metadata. Its
protocol has no token, claims or requested key ID field. The embedded test host
supplies a disposable token to the guest as input to the probe.

The guest reads a generation and revision, claims a refresh and publishes only
with the same version and owner ticket. A lost or ambiguous publication returns
503 to that caller. A subsequent request may observe the committed record.
The [in-memory coordinator](fixture.py) uses a monotonic 1.5 s lease and checks
expiry under the lock that publishes the record. A trapped guest leaves its
lease to expire. These values suit the demo's one-second issuer timeout. A
200-attempt polling cap can end a wait before expiry. The server route also
has a two-second timeout. The experiment does not guarantee eventual success.

[Native storage](Native.kt) checks the entire observed record on swap. A takeover
changes the serial so a displaced writer cannot overwrite the new owner. The
guest checks wall time **before** the swap. A pause can cross the deadline
without a takeover, so this cannot prove atomic expiry. A missing slot returns
503 before any issuer read. [The earlier Spin probe](../jwks-host-cache/spin/README.md)
showed why provisioning matters. Seed only a new store before serving, never
delete a live key and never reuse a generation after a reset. These tests use
a fresh temporary store per run. See [the runtime survey](../jwks-host-cache/runtimes.md)
for the other hosts' missing draft2 support and consistency limitations.

## Experiments

Both harnesses send four concurrent requests with ES256 and RS256 tokens, then
time sequential ES256 requests and check authorization, conditional revalidation
and rotation. Shared runs check a 304 on an unfamiliar key, replacement on a
new key and rejection of the retired key. The embedded harness also checks
rejected publication, ambiguous confirmation, single-use responses and the
issuer failure retry delay. Its deterministic clock test checks expiry and
superseded tickets independently of the guest.

The measurements below are local observations on macOS ARM64. Each cell gives
p50 / p95 milliseconds over 100 requests after priming. The two columns vary
an artificial sleep at the loopback issuer. Shared hits never incur the sleep.
Each uncached cell made 100 issuer reads. Each shared or reused cell made zero.
Compilation and host startup are excluded. Compare within each harness. The
machine was shared and these samples are unsuitable as performance thresholds.

### Embedded Wasmtime 51.0.0

[The Python embedding](embedded.py) calls an extra export on one compiled
component. All four cases execute the same Kotlin route. Each fresh case
includes store construction, instantiation, the call and teardown. The reused
case measures the call on a warmed instance. There is no inbound HTTP hop.

| Guest lifetime and lookup | No delay | 10 ms added |
|---|---:|---:|
| Reused local verifier | 1.150 / 1.204 | Skipped |
| Fresh, uncached | 9.761 / 10.162 | 25.253 / 25.936 |
| Fresh, WIT | 8.090 / 8.358 | 8.134 / 8.467 |
| Fresh, HTTP | 9.771 / 9.995 | 9.827 / 10.177 |

WIT saved about 1.7 ms at the median relative to loopback HTTP in this
embedding. Reusing the verifier also avoids instantiating the guest and
restoring keys on every request. That advantage depends on the host's
instance lifetime.

### Stock HTTP servers

[The live harness](servers.py) opens a new connection per request and measures
through reading the response body. The unshared route made one issuer request
per invocation on each host. The HTTP coordinator used the same Python slot
as the embedded WIT test. Each warm HTTP or WIT hit made one coordinator call.

| Runtime and lookup | No delay | 10 ms added |
|---|---:|---:|
| Wasmtime 52.0.1, uncached | 5.151 / 5.585 | 20.657 / 21.206 |
| Wasmtime, HTTP | 5.858 / 6.218 | 5.209 / 5.558 |
| Spin 4.4.0, uncached | 25.416 / 25.890 | 40.604 / 41.654 |
| Spin, HTTP | 26.992 / 28.175 | 27.102 / 29.267 |
| Spin, native SQLite | 27.165 / 28.506 | 27.069 / 27.850 |
| wasmCloud `wash dev` 2.14.0, uncached | 11.116 / 11.945 | 27.759 / 28.055 |
| wash, HTTP | 11.786 / 12.245 | 12.331 / 13.205 |

The reliable gain was fewer issuer requests. A coordinator exchange can
cost as much as an immediate loopback issuer fetch. With a delayed issuer
the shared paths saved time on every host in this run.

### Four cold requests

We delayed the issuer by 120 ms to create overlap. Each unshared group made
four issuer requests. Each shared group made one and all four callers got
200. Scheduling influences the coordinator traffic. With 5 ms polling,
embedded WIT took 60 calls. For HTTP we ran two cold groups per server,
each starting with an empty slot. Polling took 63 calls on Wasmtime, 57 on
Spin and 60 on wash. Letting the HTTP worker wait for publication for up
to 500 ms reduced that to nine on each server and in the embedding. Those
were four snapshot reads, four attempts to claim or join and one commit.
The worker releases the lock while waiting. The synchronous WIT import
returns immediately and lets Kotlin suspend. Native store operations were
not counted.

## Reproduce

From the repository root with the usual WASI build prerequisites, Node, Python
3.13 and uv installed, run the following. The staging script needs the Git
history containing `f168d87`. Toolchain supplies the pinned generator, component
tools, generated HTTP bindings and crypto backend. The live server harness uses
the repository's Spin and wash installers.

```sh
./kotlin do packageWasi
uv venv --python 3.13 build/phase415/venv
python=build/phase415/venv/bin/python
uv pip install --python "$python" wasmtime==51.0.0
"$python" -B experiments/jwks-transports/build.py
"$python" -Bu experiments/jwks-transports/embedded.py 100
"$python" -Bu experiments/jwks-transports/servers.py 100 spin wasmtime wash
```

All endpoints are temporary loopback fixtures. **The coordinator can supply
trusted key material.** The HTTP fixture has no peer authentication, transport
protection, persistence or multi-tenant isolation. Its serial numbers are local
ownership checks. They grant no authority outside this fixture. Before exposing
an adapter, specify how to bind it to a trusted deployment and issuer, protect
the channel, bound waits and handle service restarts and dropped replies.
Keep the transport optional and fail closed when a configured coordinator is
unavailable.
