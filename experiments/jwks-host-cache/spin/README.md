# Spin host storage across requests

The [probe](probe.py) ran on macOS ARM64 with Spin 4.4.0 (`87e239c`), its
default SQLite key/value store and Rust 1.92.0. The [HTTP guest](probe.rs)
uses [a subset](keyvalue.wit) of Spin's
[`wasi:keyvalue@0.2.0-draft2` imports](https://github.com/spinframework/spin/tree/v4.4.0/wit/deps/keyvalue-2024-10-17).
It stores revision markers and exercises host coordination. It performs no JWT verification.

**An empty store allowed multiple winners.** In one request, two compare-and-swap
handles read the same initial value before either wrote. The first wrote `first`
and the second attempted to write `second`. The two cases were deterministic.

| Starting state | Second swap | Final bytes | Separate race with eight requests |
|---|---|---|---|
| Existing key with `v1` | Conflict | `first` | 1 success, 7 conflicts |
| Absent key | Success | `second` | 8 successes |

The concurrent race split requests across two components. Each waited 100 ms
between the read and swap. Scheduling can change the counts. A request
arriving after the write reports `late`. The probe prints cold outcomes so a
host with different behaviour can be compared.

The [SQLite implementation](https://github.com/spinframework/spin/blob/v4.4.0/crates/key-value-spin/src/store.rs#L422-L461)
checks the previously read bytes on updates. For a missing value it inserts and
overwrites on conflict. Consequently a cold refresh cannot rely on this swap
to elect one owner. A pre-provisioned record with a never-reused revision
could support further experiments. Eight atomic increments returned distinct
values from 1 through 8, which alone says nothing about recovery after a writer exits.

Both components with a grant read the same record. A distinct key was empty
and an ungranted component got `access-denied`. Every invocation observed
fresh guest memory. Restarting Spin with the same `--state-dir` preserved the
record. A new directory started empty. Key names separate entries, while the
store grant controls access to the whole store. These observations cover the
local backend only.

## Reproduce from the repository root

Use Linux or macOS with Rust's `wasm32-wasip2` target. Prepare the project's HTTP WIT
and pinned Spin executable once, then run the probe with Python assertions enabled.

```sh
./kotlin do packageWasi
(cd experiments/wasi-http && python3 -B -c 'from spin_release import ensure_spin; ensure_spin()')
python3 -B experiments/jwks-host-cache/spin/probe.py
```

The build stays under `build/phase412-spin`. The loopback server and SQLite
state live in a temporary directory for the duration of the probe.
