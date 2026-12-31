<!-- okapi-history-import:issues/5-header-validation.md -->
# [History / local 5] Record header stripping and its later reversal

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — superseded by local issue 19**. This is a local review draft, not a published issue.
> Commit links below are proposed Okapi destinations. The local code history is not yet on its remote main branch.

## Historical outcome

On 2026-12-20, header construction stripped CR, LF and NUL. The implementation avoided scanning decoded headers again through `addUnsafe`.

On 2026-12-21, this was intentionally undone: `Headers` preserves supplied values, `addUnsafe` was removed, and engine runtimes enforce their header rules. This issue records the earlier behavior; it is not a request to restore stripping.

## Evidence and successor

- Original implementation: [c8ef486](https://github.com/nomisRev/Okapi/commit/c8ef486cef4463798a02d907322ae19cc1eec67c) — Strip CR, LF and NUL from header names and values (2026-12-20)
- Reversal: [414ffb1](https://github.com/nomisRev/Okapi/commit/414ffb11b97d6ad38b25088029a61d0fb58f9763) — Leave a CR, an LF and a NUL in a header to the engine (issue 19) (2026-12-21)
- Successor: `issues/19-too-strict-in-the-core.md`; related value-handling decisions: `issues/18-header-value-ends-and-non-ascii.md`.
- The original commit records tests covering both scanning paths on JVM, Wasm and macOS and wire checks on Netty, Node, Deno and in memory. Those logs were not recovered.

## Source

`issues/5-header-validation.md` explicitly records the reversal. Preserve its benchmarks as historical measurements, not current guarantees.

## Import provenance

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. Original local IDs are not GitHub issue numbers.
No code tests were rerun for this historical import. Recorded results below are documentary claims, not independently recovered CI evidence.
