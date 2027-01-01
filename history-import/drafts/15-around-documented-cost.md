<!-- okapi-history-import:issues/15-around-parses-twice.md -->
# [History / local 15] Accept and document repeated capture parsing in middleware

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — accepted trade-off; no optimization landed**. This is a local review draft, not a published issue.
> Commit links below are proposed Okapi destinations. The local code history is not yet on its remote main branch.

## Decision

A wrapped route can parse typed captures twice. The measured alternative split matching from answering and added 88 bytes per request on the JVM, including requests that did not use this middleware. The decision was to document the existing cost.

A separate prototype cached captures on the request. It was not accepted because it introduced hidden mutable state and relied on callers not mutating the path list. Its patch remains historical material, not code to apply automatically.

## Evidence

- [33b9aae](https://github.com/nomisRev/Okapi/commit/33b9aae8ab2873ec20a9eeb183891808aaf7d56a) — Close issue 15: a capture inside around { } is parsed twice, and says so (2026-12-21)
- The closure modifies `Route.around` documentation, the roadmap and the issue.
- `issues/15-around-parses-twice.md` contains platform-specific measurements and review findings.
- Attachment: `issues/15-around-parses-twice.diff`; it is not a separate work item.

## Verification

The measurements are dated historical observations. The document explicitly says the allocation effect of the split on Native and Wasm was not measured. Closing this issue does not mean the second parse was removed.

## Import provenance

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. Original local IDs are not GitHub issue numbers.
No code tests were rerun for this historical import. Recorded results below are documentary claims, not independently recovered CI evidence.
