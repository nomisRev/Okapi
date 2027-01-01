<!-- okapi-history-import:history/event-controlled-tests -->
# [History / local 84] Review event-controlled coroutine and engine tests

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Open — prototype adoption review; not ready for execution**. Local draft; nothing published.

## Scope and outcome

Replace elapsed-time assumptions in selected streaming-failure, graceful-shutdown and pre-reservation HTTP/2 scenarios with observed events and gates. Keep the original tests for comparison. The commit records one-shot mandatory events and an internal reservation hook as choices for review, not production decisions. Its validation report names nine DSL tests on three platforms, 2,400 real-engine iterations and three detected negative controls. It also distinguishes a passing test result from an unfiltered run that exited 1 during simctl shutdown. The prototype exists on its own branch.

## Historical evidence

- [39a2832](https://github.com/nomisRev/Okapi/commit/39a283284b5223332befe7943adca91adb57fe6d) — Prototype named coroutine events and gates in isolated tests (2026-12-30; only on another captured ref).

Evidence entry points: `experiments/event-controlled-tests/README.md`.

## Related work

Local issue 23.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
