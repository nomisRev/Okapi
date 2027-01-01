<!-- okapi-history-import:history/native-server-feasibility-notes -->
# [History / local 91] Record native server feasibility and resource-lifetime findings

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — research notes recorded; no native engine delivered**. Local draft; nothing published.

## Scope and outcome

Preserve the uring-bench and SuspendApp notes, benchmark observations and resource-lifetime findings recorded in project memory. The commits contain notes about external prototypes; they are not a native HTTP engine implementation in this repository. A future native engine remains separate work.

## Historical evidence

- [2ff2997](https://github.com/nomisRev/Okapi/commit/2ff299759335c598a90a5831f772aa4e9f11b7b7) — Remember the uring-bench prototype and what its benchmarks showed (2026-12-21; on snapshot main).
- [924ad5b](https://github.com/nomisRev/Okapi/commit/924ad5b93a69bb4f99823a7ae9254da1f69c418b) — Remember the uring review and what detached work does to http-netty's stop (2026-12-21; on snapshot main).
- [b8230b5](https://github.com/nomisRev/Okapi/commit/b8230b5272fb3e1d41c2097f67bcabc2820bd5dd) — Remember what the SuspendApp example found (2026-12-21; on snapshot main).
- [71d9939](https://github.com/nomisRev/Okapi/commit/71d993946f70f42d7018d1da40d5b671b0c97321) — Note where the uring example and the SuspendApp fixes stand (2026-12-21; on snapshot main).

Evidence entry points: `.agents/memory/uring-bench-prototype.md`.

## Related work

Local issue 30.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
