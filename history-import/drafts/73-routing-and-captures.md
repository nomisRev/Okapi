<!-- okapi-history-import:history/routing-and-captures -->
# [History / local 73] Build the routing tree and preserve parsed path captures

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — historical implementation checkpoint**. Local draft; nothing published.

## Scope and outcome

Select routes through a tree rather than scanning every endpoint. Preserve literal-before-capture precedence, the root-path decision and typed-capture failure behavior. Record the capture-allocation changes and routing measurements across JVM, Native and Wasm. Local issue 15 separately records the decision to retain a second parse inside middleware; it does not negate the unwrapped-route improvements.

## Historical evidence

- [6a62a69](https://github.com/nomisRev/Okapi/commit/6a62a693d51647b387193883178ada3ea53f7e2e) — Pin how routes(…) picks the route of a request (2026-12-20; on snapshot main).
- [b9ac718](https://github.com/nomisRev/Okapi/commit/b9ac718df59987d43719adf91e5a2f8529ce5f7e) — Find the route of a request in a tree, not by asking every route (2026-12-20; on snapshot main).
- [be51efc](https://github.com/nomisRev/Okapi/commit/be51efcf5348837fb975d9ccf710dc589dd48c98) — Measure routes(…) on three real route tables (2026-12-20; on snapshot main).
- [b2b1f53](https://github.com/nomisRev/Okapi/commit/b2b1f5345b3075d62e5c4e3f67f950d1288727af) — Answer with a word before a capture, as OpenAPI does (2026-12-20; on snapshot main).
- [c5aced8](https://github.com/nomisRev/Okapi/commit/c5aced81dfcdfaa02f982ccc995c8a48d4d41e0b) — Remember the decision on routing order (2026-12-20; on snapshot main).
- [8ad9cd4](https://github.com/nomisRev/Okapi/commit/8ad9cd4ba423f0e9747ddd3b676cf31d8da39311) — Remember the decision on the path of the root (2026-12-20; on snapshot main).
- [6a6a2a1](https://github.com/nomisRev/Okapi/commit/6a6a2a1c61abd2c1d0755e5bedc205e4820bdd35) — Answer with the most specific route, and refuse when none is (2026-12-20; on snapshot main).
- [cf099a5](https://github.com/nomisRev/Okapi/commit/cf099a58c5a03d822ef3d3c9b573a04a19ffccf7) — Remember the decision on capture types in routing (2026-12-20; on snapshot main).
- [d4c73cc](https://github.com/nomisRev/Okapi/commit/d4c73ccea98e5301c4ae581f4328a1b3dd5afe8a) — Remember that the limits of the routing check were accepted (2026-12-20; on snapshot main).
- [07bcb38](https://github.com/nomisRev/Okapi/commit/07bcb38d3241d38d3f5c01be9cf798a7dba00cfb) — Keep a 404 for a capture that does not parse, and remember why (2026-12-20; on snapshot main).
- [9788907](https://github.com/nomisRev/Okapi/commit/9788907eec51b802b8b1da6515722e900b44921b) — Match a capture without an exception (2026-12-20; on snapshot main).
- [942465d](https://github.com/nomisRev/Okapi/commit/942465de78fe6bdcb3498efb937e6e90317fa42e) — Hold the captures of a match in two arrays, not a LinkedHashMap (2026-12-20; on snapshot main).
- [181cc50](https://github.com/nomisRev/Okapi/commit/181cc508268207256f82fafa99764c7c826d16ea) — Parse a capture once: keep the value that matching parsed (2026-12-20; on snapshot main).
- [71e0bb2](https://github.com/nomisRev/Okapi/commit/71e0bb21261766bfbc23208b89f16c5ddadd598e) — Answer a miss without allocating a list of methods (2026-12-20; on snapshot main).
- [6681f69](https://github.com/nomisRev/Okapi/commit/6681f69a529d1da02232a3359ada49ad155a5e64) — Measure the routing experiment after the changes to captures (2026-12-20; on snapshot main).
- [9447eab](https://github.com/nomisRev/Okapi/commit/9447eab15d22ff728995a7f2b06341d4d2e093e3) — Check that a path matches without keeping its captures (2026-12-20; on snapshot main).
- [93c226f](https://github.com/nomisRev/Okapi/commit/93c226f78600fed20f0f276339270eb63faa3322) — Measure routing on native and Wasm (2026-12-20; on snapshot main).

Evidence entry points: `experiments/routing/README.md`.

## Related work

Local issue 10, Local issue 15, Local issue 45.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
