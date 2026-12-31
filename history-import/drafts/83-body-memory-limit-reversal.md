<!-- okapi-history-import:history/body-memory-limit-reversal -->
# [History / local 83] Record and reverse the Netty request-body memory limit

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — deliberately reversed**. Local draft; nothing published.

## Scope and outcome

Record both the introduced server-wide body-memory bound and the subsequent reversal. Preserve the explanation of what the heap must hold instead of presenting the reverted limit as current behavior. The later open request-body-limits plan is related work, not permission to restore this earlier policy.

## Historical evidence

- [935dd8b](https://github.com/nomisRev/Okapi/commit/935dd8b4c1936d75164be643da60b20384e0de41) — Limit the memory that nettyServer has for the bodies of requests (2026-12-23; on snapshot main).
- [d6fb770](https://github.com/nomisRev/Okapi/commit/d6fb770fdf6546131d8d6772901779bee60443fd) — Revert the limit on the memory for bodies, and say what a heap has to hold (2026-12-23; on snapshot main).

Evidence entry points: `arena/README.md`.

## Related work

Local issue 66.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
