<!-- okapi-history-import:history/jwks-coordination-experiments -->
# [History / local 88] Explore coordinated issuer-key refresh across WASI guests

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — research checkpoint recorded; production adoption remains separate**. Local draft; nothing published.

## Scope and outcome

Measure host key-value lifetime and atomic operations, then compare shared refresh coordination through WIT, WASI HTTP and Spin key-value. Exercise publication confirmation, failed-refresh recovery and transport-independent sharing, including mutual-TLS transport scenarios. Record application-level caching and coordination behavior; do not conflate an HTTP cache with the issuer-key acceptance policy. These prototypes are not a completed production distributed-cache integration.

## Historical evidence

- [21cc41f](https://github.com/nomisRev/Okapi/commit/21cc41f108be1657f729613cfd3fde635c5b108d) — Measure WASI key-value lifetime and atomic operations across hosts (2026-12-28; on snapshot main).
- [f168d87](https://github.com/nomisRev/Okapi/commit/f168d87a440a215f5d6612d7ca66a930a1ed9e4e) — Prototype coordinated JWKS reads across WASI component instances (2026-12-28; on snapshot main).
- [1a6c97b](https://github.com/nomisRev/Okapi/commit/1a6c97bf10ef79edd133d99adc352b02588539c0) — Exercise a transport-independent JWKS sharing contract in Kotlin (2026-12-28; on snapshot main).
- [fc38d14](https://github.com/nomisRev/Okapi/commit/fc38d1482260874c45e4d7c16e9fcf535ea2a633) — Require confirmed JWKS publication and exercise refresh recovery (2026-12-28; on snapshot main).
- [cd3c8f9](https://github.com/nomisRev/Okapi/commit/cd3c8f9ad6fd92fb19db760d340890b4c857da65) — Compare JWKS coordination over WIT, WASI HTTP and Spin key-value (2026-12-28; on snapshot main).
- [696574d](https://github.com/nomisRev/Okapi/commit/696574dd9f281693503877cecff2c44ce28e9824) — Exercise mutual TLS and JWKS coordinator recovery on Spin (2026-12-28; on snapshot main).

Evidence entry points: `experiments/jwks-host-cache/spin/README.md`, `experiments/jwks-host-cache/README.md`, `experiments/jwks-sharing/README.md`, `experiments/jwks-transports/README.md`.

## Related work

Local issue 26, Local issue 58, Local issue 70.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
