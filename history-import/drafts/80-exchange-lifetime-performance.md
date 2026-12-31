<!-- okapi-history-import:history/exchange-lifetime-performance -->
# [History / local 80] Decide which exchange-lifetime optimizations to adopt

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Open — parked adoption decision; not ready for execution**. Local draft; nothing published.

## Scope and outcome

Record coroutine builder comparisons, cancellation/tracing controls, residual thread-state reproduction and frame-aware context forwarding. Follow exchange-cleanup, direct-reader, allocation, lazy-tracking, atomic-registration and checked-flow experiments with their counterexamples and paired measurements. Several proposed library optimizations exist only on experiment/exchange-cleanup, so their presence in this issue does not mean they landed on main. Conditional-response guard measurements belong here as performance evidence, not as the conditional-response feature implementation.

## Historical evidence

- [96e0a3b](https://github.com/nomisRev/Okapi/commit/96e0a3bf85e81a1adb28ae3ca786571024e69a4d) — Measure coroutine context costs and test the JVM entry and return paths (2026-12-27; on snapshot main).
- [46a1dc3](https://github.com/nomisRev/Okapi/commit/46a1dc38d26eb42c3fae35ba36a8be5035092122) — Reproduce residual thread state after a suspended flowOn response (2026-12-27; on snapshot main).
- [4f346b1](https://github.com/nomisRev/Okapi/commit/4f346b116a5e941eccc1a8d236fdc582c2bb9661) — Trace request ownership and dispatch through the HTTP engines (2026-12-27; on snapshot main).
- [c23c7d7](https://github.com/nomisRev/Okapi/commit/c23c7d71d999081d8a5c825a000ffe90e891a78c) — Compare three coroutine builders with cancellation and tracing controls (2026-12-27; on snapshot main).
- [418100d](https://github.com/nomisRev/Okapi/commit/418100d16cdec616ddb94394a54e737edcbd6f0d) — Record builder safety limits and the Netty loopback comparison (2026-12-27; on snapshot main).
- [8807cf7](https://github.com/nomisRev/Okapi/commit/8807cf7c45cdad119492b2e0d65ddd20779f70b6) — Test frame-aware context forwarding in real client exchanges (2026-12-27; on snapshot main).
- [b2d41d8](https://github.com/nomisRev/Okapi/commit/b2d41d8ca5eb07c22f0a63821dd5226577ff5a28) — Document exchange lifetime counterexamples and JVM measurements (2026-12-27; on snapshot main).
- [757b9b8](https://github.com/nomisRev/Okapi/commit/757b9b85fac8b2280e936eda521c85aaa40eb23d) — Measure client work that can be skipped inside a structured exchange (2026-12-27; on snapshot main).
- [2a4128c](https://github.com/nomisRev/Okapi/commit/2a4128c5d2d6b4a526c8af8cccd31c7ea7d0d3b6) — Record isolated cleanup savings and the inlining tradeoff (2026-12-27; on snapshot main).
- [3cba201](https://github.com/nomisRev/Okapi/commit/3cba2015c03ba26d3e9bfc7975a1e560da37abf3) — Skip exchange cleanup when all stream collectors have completed (2026-12-28; only on another captured ref).
- [b0048f1](https://github.com/nomisRev/Okapi/commit/b0048f173055e490b1a5d41e3eb383b64869775c) — Isolate exchange inlining costs across nine JVM builds (2026-12-28; only on another captured ref).
- [c78119c](https://github.com/nomisRev/Okapi/commit/c78119c1853295e59cebbf1ee4a089db4fcfb498) — Experiment with a direct byte reader inside the client exchange (2026-12-28; only on another captured ref).
- [82453f5](https://github.com/nomisRev/Okapi/commit/82453f50d997939bb545b99de4ae342c616e1a9e) — Compare HotSpot inlining and allocations for whole and typed calls (2026-12-28; only on another captured ref).
- [e4eec12](https://github.com/nomisRev/Okapi/commit/e4eec123deb3203721a0fb9dbfc8f979b22fa029) — Isolate handler switches from first suspension and caller changes (2026-12-28; only on another captured ref).
- [1ed45d2](https://github.com/nomisRev/Okapi/commit/1ed45d2c4936f960aaa0028ac3a31a92fb2c334f) — Document HotSpot traps and paired middleware measurements (2026-12-28; only on another captured ref).
- [a33b618](https://github.com/nomisRev/Okapi/commit/a33b6189aaf2604c55121e73fefe58ce0d401157) — Reuse default headers, literal paths and total client readers (2026-12-28; only on another captured ref).
- [f09e9ea](https://github.com/nomisRev/Okapi/commit/f09e9eabdffb2a21e88395c123169ff2228f0ad7) — Measure individual typed endpoint edits and record allocation sites (2026-12-28; only on another captured ref).
- [dfb2b04](https://github.com/nomisRev/Okapi/commit/dfb2b04ef9fe1d27f7b9e6a4cb6dba40302ae2f3) — Document typed client allocation profiles and five-fork comparisons (2026-12-28; only on another captured ref).
- [a30fbb3](https://github.com/nomisRev/Okapi/commit/a30fbb35bcef9920eeba197897516202768a387f) — Prototype lazy exchange tracking and protect queued registrations from cancellation (2026-12-28; only on another captured ref).
- [5801221](https://github.com/nomisRev/Okapi/commit/58012215c4908213f36a383c782238286eb9555a) — Model exchange interleavings and benchmark eager and lazy trackers (2026-12-28; only on another captured ref).
- [d507e24](https://github.com/nomisRev/Okapi/commit/d507e24c4b547d069ca35f4d62d0d569a10684e8) — Document exchange ownership, cancellation and paired benchmark results (2026-12-28; only on another captured ref).
- [f9dc7ac](https://github.com/nomisRev/Okapi/commit/f9dc7ac7e2b11faa3801ffc95aa0a822534063f8) — Prototype atomic exchange registration and drain resources in order (2026-12-28; only on another captured ref).
- [27e72d7](https://github.com/nomisRev/Okapi/commit/27e72d7b59e16886e69f4fa032edea28224a7a60) — Measure resource handoffs, suspension and concurrent registration (2026-12-28; only on another captured ref).
- [c858b71](https://github.com/nomisRev/Okapi/commit/c858b7101c7d51a41a1a5049ee7cb1d511c21df0) — Document atomic handoff safety and allocation trade-offs (2026-12-28; only on another captured ref).
- [f3c51c4](https://github.com/nomisRev/Okapi/commit/f3c51c49d07b6eeedf7cab0c08dbd9363240446d) — Prototype a checked flow on the opened stream record (2026-12-28; only on another captured ref).
- [3155392](https://github.com/nomisRev/Okapi/commit/31553929f855a049d7208fae66ae7c4801524165) — Benchmark flow forwarding, checked guards and collection scopes separately (2026-12-28; only on another captured ref).
- [4474d2f](https://github.com/nomisRev/Okapi/commit/4474d2f1912a875eca76a974f41b2baa1ccfed66) — Document guard allocation profiles and cancellation counterexamples (2026-12-28; only on another captured ref).
- [85a7472](https://github.com/nomisRev/Okapi/commit/85a747293ada7479c9bb3bda9a4c5f7a21a449b7) — Document coroutine boundaries, guarded flows and HotSpot experiments as project skills (2026-12-28; on snapshot main).
- [b8d9e9b](https://github.com/nomisRev/Okapi/commit/b8d9e9b2b73c5e869fac309e23106baa10da1ce0) — Measure conditional response guards on JVM clients and middleware (2026-12-28; only on another captured ref).

Evidence entry points: `upstream-issues/kotlinx-coroutines/1-flowon-context/ISSUE.md`, `experiments/coroutines/README.md`, `research-frameworks/README.md`.

## Related work

Local issue 6, Local issue 17, Local issue 75.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
