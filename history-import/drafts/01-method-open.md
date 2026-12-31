<!-- okapi-history-import:issues/1-method-is-open.md -->
# [History / local 1] Support extension HTTP methods

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — completed, subject to historical review**. This is a local review draft, not a published issue.
> Commit links below are proposed Okapi destinations. The local code history is not yet on its remote main branch.

## Outcome

Replace the fixed method enum with a validated string-backed value class. Valid extension methods reach routing instead of being refused solely because the library does not know them. Method names remain case-sensitive.

Constants use companion blocks; consuming code must enable `CompanionBlocks`. A missing method on an existing path and the eventual 405 behavior belong to local issue 10, not this change.

## Evidence

- [a2b7afd](https://github.com/nomisRev/Okapi/commit/a2b7afdfd5016e7bba0dec571fb3bebd881f7fd9) — Make `Method` an open set (2026-12-20)
- The commit changes `http/src/Method.kt`, `http/test/MethodTest.kt`, the shared engine contract, Netty/fetch implementations and compiler misuse configuration.
- `PLAN.md` marks this item completed. The issue's acceptance criteria require JVM, Wasm and native builds; no historical run artifact was recovered here.

## Source

`issues/1-method-is-open.md` at the snapshot revision. Preserve its detailed discussion of fetch restrictions and companion-block requirements.

## Import provenance

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. Original local IDs are not GitHub issue numbers.
No code tests were rerun for this historical import. Recorded results below are documentary claims, not independently recovered CI evidence.
