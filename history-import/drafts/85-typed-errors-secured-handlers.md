<!-- okapi-history-import:experiment/night-tide-e2-interpreters -->
# [History / local 85] Explore typed errors and secured endpoint handlers

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Open — active API decision; production migration separate**. Local draft; nothing published.

## Scope and outcome

Explore reusable error descriptions, domain mappings and public/secured handlers, with zero through three errors and with or without input. Record the same-module KSP visibility boundary and the move to a compiler-independent interpreter experiment. The latest captured commit reports 33 JVM tests, Wasm client signatures, 19 negative expressions and full-root-suite verification; these remain documentary claims. Explicit fixed(Unit) retaining a Unit argument is still a review choice. “E2” appears in original commit titles because it was the application plan's secured-contracts step; it is not the name of this work item.

## Historical evidence

- [24ff303](https://github.com/nomisRev/Okapi/commit/24ff30348986066296f9971dc443fab3abf5a6dc) — Hand off the E2 error composition and compiler experiments (2026-12-29; on snapshot main).
- [bc5c7ac](https://github.com/nomisRev/Okapi/commit/bc5c7ac501a467b6b66212a78f0702790e8929a9) — Compare typed status cases and Unit across Night Tide handlers and clients (2026-12-29; on snapshot main).
- [7e1e393](https://github.com/nomisRev/Okapi/commit/7e1e393f2e00c11a6a01cda2ffb5ddfe24c52a40) — Prototype domain mappings for typed status cases in Night Tide (2026-12-29; on snapshot main).
- [4e09589](https://github.com/nomisRev/Okapi/commit/4e095897882f5e6ecb52befa378b1e2400666215) — Use fixed parts for Night Tide domain mappings (2026-12-29; on snapshot main).
- [92ed505](https://github.com/nomisRev/Okapi/commit/92ed5055d062e7e600d476d005444a8f2c160ecb) — Start the E2 handoff with the current domain runner and KSP reproduction (2026-12-29; on snapshot main).
- [177f355](https://github.com/nomisRev/Okapi/commit/177f35552ac7e4bc98ee125ed5449337a256488d) — Identify Night Tide same-module KSP visibility boundary (2026-12-29; on snapshot main).
- [77ae900](https://github.com/nomisRev/Okapi/commit/77ae90087a4c05ea054750dc773a1c9cdfccc5c6) — Continue E2 with reusable error composition independent of Toolchain (2026-12-29; on snapshot main).
- [fe9ba7c](https://github.com/nomisRev/Okapi/commit/fe9ba7cc2cf74f86a89d3efcc67c2a9f0569e66d) — Use errors consistently for reusable and comma composition (2026-12-29; on snapshot main).
- [84ec398](https://github.com/nomisRev/Okapi/commit/84ec39838404456cb8b2ba4885b3c47bee5cf542) — Experiment with direct E2 secured interpreters (2026-12-29; on snapshot main).
- [a93d4c0](https://github.com/nomisRev/Okapi/commit/a93d4c0cf25364304816aa3aa4e4f84279728a48) — Extend E2 interpreters across arities and absent input (2026-12-30; on snapshot main).

Evidence entry points: `experiments/night-tide/handlers/reusable/README.md`, `experiments/night-tide/handlers/interpreter/README.md`.

## Related work

Local issue 13, Local issue 69, Local issue 86.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
