<!-- okapi-history-import:history/shared-json-schema -->
# [History / local 77] Derive shared JSON Schema from actual serialization layouts

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — historical implementation checkpoint**. Local draft; nothing published.

## Scope and outcome

Extract shared JSON Schema derivation for document generators and validate the supported schema drafts against wire examples. Describe sealed cases, JSON value constraints, map keys and codec-specific constraints using the actual serialized layout, including transforms and negotiation. Keep schema derivation distinct from the separate AsyncAPI document generator.

## Historical evidence

- [0278c93](https://github.com/nomisRev/Okapi/commit/0278c93416c2947d069aec35b6f872acc68f719b) — Share JSON Schema derivation across document generators (2026-12-27; on snapshot main).
- [5ae93b0](https://github.com/nomisRev/Okapi/commit/5ae93b0f97b9472903938dbd7d69673bf4a38204) — Check both standalone schema drafts against the OpenAPI wire examples (2026-12-27; on snapshot main).
- [379d685](https://github.com/nomisRev/Okapi/commit/379d6857c64885c2d7ec92deca49d4973359a02d) — Derive sealed cases and JSON value constraints from the actual wire layout (2026-12-27; on snapshot main).
- [da4d7e4](https://github.com/nomisRev/Okapi/commit/da4d7e45b07a916dc4186de4497cde4bcc2c4164) — Keep wire constraints with each codec across transforms and negotiation (2026-12-27; on snapshot main).

Evidence entry points: `experiments/openapi-derivation/README.md`.

## Related work

Local issue 4, Local issue 78.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
