<!-- okapi-history-import:history/endpoint-dsl-exploration -->
# [History / local 86] Compare endpoint descriptions and generated typed clients

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — research checkpoint recorded; production adoption remains separate**. Local draft; nothing published.

## Scope and outcome

Compare five ways to describe and group endpoint values, then prototype typed paths, delegated groups, reusable authentication/operation errors and generated client sessions. Include the Arrow Raise versus rich-error comparison. Record the experiments as evidence for API choices; do not treat every explored shape as an accepted public API.

## Historical evidence

- [c624a36](https://github.com/nomisRev/Okapi/commit/c624a3621b45fcfeb3ba9f597a58402e4d72f881) — Compare five ways to describe and group typed HTTP endpoints (2026-12-25; on snapshot main).
- [ecd9609](https://github.com/nomisRev/Okapi/commit/ecd9609dbcd99281302b3d11c62404ce85ff8051) — Prototype typed paths and generated clients for delegated HTTP groups (2026-12-25; on snapshot main).
- [b415814](https://github.com/nomisRev/Okapi/commit/b415814a87fc2bbc1c8a657e50ae5be4c473dcd3) — Compose typed authentication and operation errors in the fluent HTTP experiment (2026-12-25; on snapshot main).
- [64e2da9](https://github.com/nomisRev/Okapi/commit/64e2da9251bda6cb15b386ba0aa567914750b9d1) — Handle shared access errors once in a generated client session (2026-12-25; on snapshot main).
- [8aaac90](https://github.com/nomisRev/Okapi/commit/8aaac9047cbff814648b3aa8b98e804cdac316ee) — Compare Arrow Raise with Kotlin rich errors on the generated HTTP client (2026-12-25; on snapshot main).

Evidence entry points: `experiments/http-values/README.md`, `research-frameworks/README.md`, `experiments/http-values/fluent/README.md`, `experiments/http-values/fluent/rich/README.md`.

## Related work

Local issue 69, Local issue 85.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
