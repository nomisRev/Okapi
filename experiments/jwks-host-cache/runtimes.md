# Can WASI hosts share a JWKS record?

**No common storage and coordination interface worked across the tested hosts.**
Keep storage optional at component packaging time. A required import can fail
during linking, before Kotlin has a chance to select a fallback.

[WASI key-value](https://github.com/WebAssembly/wasi-keyvalue) is a Phase 2 proposal.
The [store contract](https://github.com/WebAssembly/wasi-keyvalue/blob/aa972c86e4294b97908b8d24d5950cc525ace7a6/wit/store.wit#L14-L25)
guarantees a client can read its own writes. Another client can see an earlier value.
The [tagged 0.2.0-draft](https://github.com/WebAssembly/wasi-keyvalue/blob/v0.2.0-draft/wit/atomic.wit)
provides an unsigned increment. The [draft2 interface](https://github.com/WebAssembly/wasi-keyvalue/blob/aa972c86e4294b97908b8d24d5950cc525ace7a6/wit/atomic.wit)
adds compare-and-swap and changes increment to signed. Neither provides a lease
with owner checks and expiry or a way for waiters to join the same issuer read.

## Host results on macOS ARM64

The [HTTP probe](portability/probe.py) opens the empty bucket name on each
request, checks for a marker, sets it and increments a separate counter.
Each row reports three sequential requests with new connections. The
[WAT guest](portability/probe.wat) uses HTTP 0.2.9 and a [subset of draft](portability/keyvalue.wit).
A second build uses the same operations with [draft2](spin/keyvalue.wit).

| Host | Marker already present | Counter | Interpretation |
|---|---|---|---|
| Wasmtime 52.0.1 `serve -S cli,keyvalue` | No, no, no | 1, 1, 1 | [Opening a bucket clones its initial data](https://github.com/bytecodealliance/wasmtime/blob/v52.0.1/crates/wasi-keyvalue/src/lib.rs#L162-L169). A custom embedding would need a shared backend. |
| wasmCloud `wash dev` 2.14.0 | No, yes, yes | 1, 2, 3 | Requests share the [development host's store](https://wasmcloud.com/docs/wash/developer-guide/language-support/rust/key-value-storage/). |
| jco 1.44.0, Node 22.22.2, preview2-shim 0.32.4 | No instance started | — | Transpilation succeeded. Loading the result failed because a `wasi:` import remained unresolved. |
| Same jco with [explicit mappings](https://bytecodealliance.github.io/jco/transpiling.html) | No, yes, yes | 1, 2, 3 | [Three instances](portability/check.mjs) imported the same [JS store](portability/store.mjs) in one process. |

Wasmtime and wash both rejected the draft2 store import at link time. In three
fresh wash projects, each with eight workers making 16 requests in total,
the counter returned each number from 1 through 16 once. This measures a
single host with the project's [wash configuration](../wasi-http/wash_host.py).
Production backends, restart durability and cross-process consistency were
outside that check. A unique counter value does not prevent an older writer
from overwriting a newer refresh or recover ownership if a guest exits.

[Spin 4.4.0](https://github.com/spinframework/spin/blob/v4.4.0/crates/factor-key-value/src/lib.rs#L55-L59)
links draft2. The [separate Spin probe](spin/README.md) measured shared
storage and restart persistence. The local SQLite backend allowed two swaps
that both started with an absent key to succeed. A design that claims the
initial refresh with a single such swap would allow multiple owners.

For WasmEdge the evidence is source only. The [released CLI](https://github.com/WasmEdge/WasmEdge/releases/tag/0.19.0)
and the [HTTP prototype previously tested here](../wasi-http/wasmedge/README.md)
are separate. The [host registrations in PR 5170 at f2a1974](https://github.com/WasmEdge/WasmEdge/blob/f2a19749565857c77826fe0fe8312ba467d3572e/lib/host/wasi/component/hosts.cpp#L30-L51)
include HTTP and omit key-value. We did not run a key-value guest there.

## Reproduce

From the repository root on Linux or macOS with Python assertions enabled,
prepare the pinned WIT and tools, then run the loopback tests. The
[existing harness](../wasi-http/runtime_host.py) prepares wash on demand.

```sh
./kotlin do packageWasi
python3 -B experiments/jwks-host-cache/portability/probe.py
```

To add jco, use Node 22.22.2 and install the probe dependencies in the
isolated output directory. The checks include the expected stock loader error.

```sh
npm install --prefix build/phase412-portability --no-save @bytecodealliance/jco@1.44.0 @bytecodealliance/preview2-shim@0.32.4
python3 -B experiments/jwks-host-cache/portability/probe.py --jco
```
