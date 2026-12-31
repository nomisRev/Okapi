<!-- okapi-history-import:issues/69-http-app.md -->
# [History / local 69] Integrate Night Tide contracts and application modules

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Open — proposed plan with work in progress**. This is a local review draft, not a published issue.
> Commit links below are proposed Okapi destinations. The local code history is not yet on its remote main branch.

## Intended outcome

Run the Night Tide storefront from the root build using ordinary dependencies and generated clients, without source overlays. Consumers of the HTTP contract should continue to need only `http`.

## First bounded delivery

Introduce a minimal fluent endpoint builder alongside the current constructor. Exercise literal GET and POST, explicit parameters, optional typed error output and a required success output. Compare the inferred types and wire behavior, preserve OpenAPI output and compile existing consumers.

Paths/groups, secured contracts, generated clients and portable hosting are subsequent tasks. The parent should not close when only the builder lands.

## Historical context

- The typed-error and secured-handler prototype commits `84ec39838404456cb8b2ba4885b3c47bee5cf542` and `a93d4c0cf25364304816aa3aa4e4f84279728a48` are related experiments, not evidence that the planned production work is finished.
- The working tree includes uncommitted builder/group implementation and tests. They were not attributed to a historical commit.
- The source asks for the example and compiler fixtures to be preserved together and for a fresh-checkout baseline before migration.

## Source and review boundary

`issues/69-http-app.md` is **untracked at this snapshot**. Its exact text and SHA-256 are preserved in `history-import/manifest.json`; it has no valid committed-source permalink yet. Publish as an open plan only after reviewing that text and its relationship to the current work.

## Acceptance still required

Fresh-checkout example execution, compiler rejection fixtures, equivalent old/new endpoint behavior, preserved OpenAPI output, and the project's required JVM/Wasm/macOS validation. This import does not claim those gates are satisfied.

## Import provenance

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. Original local IDs are not GitHub issue numbers.
No code tests were rerun for this historical import. Recorded results below are documentary claims, not independently recovered CI evidence.
