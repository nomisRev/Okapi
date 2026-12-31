<!-- okapi-history-import:history/dependency-reproduction-records -->
# [History / local 90] Keep dependency reproduction projects for manual upstream review

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Open — local findings awaiting separate upstream decisions**. Local draft; nothing published.

## Scope and outcome

Preserve the initial set of standalone dependency/compiler reproduction projects and draft reports under upstream-issues. The original commit explicitly says nothing was filed and the drafts await review. This historical issue indexes that local work; it neither publishes upstream reports nor repeats their technical investigations. No new reproduction or dependency analysis was performed during this import.

## Historical evidence

- [ef2f551](https://github.com/nomisRev/Okapi/commit/ef2f55187f8f8288ce8462078b6c5401c93763ff) — Add reproducers for findings in cryptography-kotlin and the Kotlin compiler (2026-12-20; on snapshot main).

Evidence entry points: `upstream-issues/`.

## Related work

Standalone historical work item.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
