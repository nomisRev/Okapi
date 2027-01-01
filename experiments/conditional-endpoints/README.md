# Conditional writes and typed request failures

This branch keeps two runnable comparisons for [issue 71](https://github.com/nomisRev/Okapi/issues/71).
The issue also discusses conditional reads before rendering. These examples focus on writes.

1. [Explicit errors](current/README.md) pairs a required If-Match header with a typed 428.
   A stale tag produces a 412. The store checks the condition and updates the product atomically.
2. [Errors supplied by request parts](contributions/README.md) compares independent errors
   with a grouped report. When two fields fail, can a client recover from one failure
   without losing the other? How should the endpoint describe those responses in OpenAPI?

Run from the repository root with Git history available. Each runner stages a pinned
revision in a temporary directory. Omit `--wasm` for JVM only.

```sh
python3 -B experiments/conditional-endpoints/current/run.py --wasm
python3 -B experiments/conditional-endpoints/contributions/run.py --wasm
python3 -B experiments/conditional-endpoints/contributions/run.py --grouped-only
```

The [earlier comparisons](https://github.com/nomisRev/Okapi/tree/26a04b365263ddb511390134e846ccb29115ad62/experiments/conditional-endpoints)
and [research record](https://github.com/nomisRev/Okapi/issues/87) cover conditional reads,
secured handlers, streaming and the alternative write APIs.
