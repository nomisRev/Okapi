<!-- okapi-history-import:history/conditional-endpoint-examples -->
# [History / local 87] Exercise conditional reads and atomic product updates

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — research checkpoint recorded; production adoption remains separate**. Local draft; nothing published.

## Scope and outcome

Use catalogue/product examples to compare conditional endpoint interpretations on JVM and WasmJS, existing and secured handlers, negotiation and 406 mapping. Exercise real Netty/HTTP2 reads and atomic renames, including versioned If-Match writes. Keep the storage check and mutation together. These examples inform the open conditional-response plan; they are not proof that all production work in that plan is finished.

## Historical evidence

- [c701313](https://github.com/nomisRev/Okapi/commit/c701313896c558e391b795d831a91e6cf0b9cc0e) — Compare conditional endpoint interpretations on JVM and WasmJS (2026-12-29; on snapshot main).
- [f3ad3c0](https://github.com/nomisRev/Okapi/commit/f3ad3c0832bbb22e5ae4d50ce74766304ff955df) — Compare conditional handlers on existing endpoints and secured streams (2026-12-29; on snapshot main).
- [2f99395](https://github.com/nomisRev/Okapi/commit/2f9939575efda13f2f26d03e8600cc9630ac142e) — Walk through a conditional catalogue over Netty and H2 (2026-12-29; on snapshot main).
- [bcf7015](https://github.com/nomisRev/Okapi/commit/bcf7015bb1c5d6d182973499bb1f3a48aeed91f7) — Show the negotiated handler result and its 406 mapping (2026-12-29; on snapshot main).
- [0f39839](https://github.com/nomisRev/Okapi/commit/0f398394a4aef7f7a7d68643b527cfacee889786) — Exercise conditional product reads and atomic renames over Netty and H2 (2026-12-29; on snapshot main).
- [352e408](https://github.com/nomisRev/Okapi/commit/352e408491632d33c0ca7857b03c5f51aacc820f) — Exercise versioned reads and typed If-Match writes on one product (2026-12-30; on snapshot main).
- [7c895d2](https://github.com/nomisRev/Okapi/commit/7c895d27a8f370b40fa49bae1c59a0fc303a6123) — Compare conditional HTTP APIs and document the product edit walkthrough (2026-12-30; on snapshot main).

Evidence entry points: `experiments/conditional-endpoints/README.md`, `experiments/conditional-endpoints/composition/README.md`, `experiments/conditional-endpoints/direct/README.md`, `experiments/conditional-endpoints/secured/README.md`, `experiments/conditional-endpoints/streaming/README.md`, `experiments/conditional-endpoints/walkthrough/README.md`.

## Related work

Local issue 65, Local issue 70, Local issue 71.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
