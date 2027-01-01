<!-- okapi-history-import:history/http-arena -->
# [History / local 81] Run HttpArena suites against the project

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — historical integration checkpoint**. Local draft; nothing published.

## Scope and outcome

Add the Docker-based arena integration and instructions for running the HttpArena suites against this tree. Preserve the distinction between benchmark infrastructure and particular performance results. Later server changes may use this harness without becoming part of its original delivery.

## Historical evidence

- [5b8120d](https://github.com/nomisRev/Okapi/commit/5b8120d8a121333a9ae45c32f422c05505299c0d) — Run the suites of HttpArena on this tree (2026-12-23; on snapshot main).

Evidence entry points: `arena/README.md`.

## Related work

Standalone historical work item.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
