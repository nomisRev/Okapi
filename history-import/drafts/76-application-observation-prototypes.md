<!-- okapi-history-import:history/application-observation-prototypes -->
# [History / local 76] Explore portable application hosting, tracing and typed test observations

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — research checkpoint recorded; production adoption remains separate**. Local draft; nothing published.

## Scope and outcome

Collect app-edge tracing and app-compose/app-observation prototypes: resource-owned applications, in-memory and Netty hosts, background jobs, readiness, typed spans/counters and test traces without requiring an OpenTelemetry provider. Follow their separation into core, test and JVM launcher modules and the box-office/ticket-storefront examples. Retain the prototypes and their decisions as experiments; future production modules need their own acceptance checks.

## Historical evidence

- [f8c4b3e](https://github.com/nomisRev/Okapi/commit/f8c4b3ea72b9cf71f59a28483696dd07b41c1642) — Note the trial of a tracer that a handler is given, and Simon's answer to it (2026-12-22; on snapshot main).
- [6938010](https://github.com/nomisRev/Okapi/commit/69380102d018828256346ab13cd902ffaaff6c9d) — Note what OpenTelemetry Kotlin has, and that the sketch's tracing runs on it (2026-12-22; on snapshot main).
- [06b6a77](https://github.com/nomisRev/Okapi/commit/06b6a771048b9be13d4ca2863a03e3391a208096) — Park tracing, and keep its port to OpenTelemetry Kotlin with the sketch (2026-12-22; on snapshot main).
- [80a260e](https://github.com/nomisRev/Okapi/commit/80a260e1801a38c0bece847aee06236b437a0737) — Prototype a typed application shared by Netty and in-memory tests (2026-12-24; on snapshot main).
- [2645a6c](https://github.com/nomisRev/Okapi/commit/2645a6c43cf5dba55764c5b78871805d8ffb34d7) — Probe typed spans and HTTP tests without implicit coroutine receivers (2026-12-24; on snapshot main).
- [aafbb3a](https://github.com/nomisRev/Okapi/commit/aafbb3a1626db11cf2b04e98663eb614ec81331a) — Accept coroutine context on background jobs and reject parent overrides (2026-12-24; on snapshot main).
- [ee0c984](https://github.com/nomisRev/Okapi/commit/ee0c9843f92a53d1c6f01eb2d0fc8e8e89893cce) — Exercise server-owned coroutines and typed instruments in the application experiment (2026-12-24; on snapshot main).
- [0b2ebf7](https://github.com/nomisRev/Okapi/commit/0b2ebf7f931a6480b4255730fad5846bc4bc5566) — Try readiness values and portable counters with agent-aware Netty tracing (2026-12-25; on snapshot main).
- [85791af](https://github.com/nomisRev/Okapi/commit/85791af395cffe4c54e1ac9175881443a26ff5bb) — Compare inline tracing with typed span descriptions in the app experiment (2026-12-25; on snapshot main).
- [78e3acb](https://github.com/nomisRev/Okapi/commit/78e3acbba71fcf05b9cc8bf80f4443af2a1561c2) — Use span values with composable input and result attributes in the experiment (2026-12-25; on snapshot main).
- [d4533b8](https://github.com/nomisRev/Okapi/commit/d4533b8e4b7cd8ccbb0a54c8bf331e8d5c54a43a) — Explore typed error policies on span values in the app experiment (2026-12-25; on snapshot main).
- [2f74bb5](https://github.com/nomisRev/Okapi/commit/2f74bb56d931d9d398f638ae91f91003dd888df8) — Share typed error classifiers between spans and counters in the experiment (2026-12-25; on snapshot main).
- [2999219](https://github.com/nomisRev/Okapi/commit/2999219fa59416b30d21f2c5a0b9f172535694ff) — Derive plain span error fields from the endpoint in the observation experiment (2026-12-25; on snapshot main).
- [1466e78](https://github.com/nomisRev/Okapi/commit/1466e78b83267c6134e430fae8d700140a6bc810) — Prototype failure traces for HTTP tests without an OpenTelemetry provider (2026-12-25; on snapshot main).
- [9ac4f7c](https://github.com/nomisRev/Okapi/commit/9ac4f7cd5882faf0a4bc0d082469cb0cf7ac0c87) — Pair HTTP observers with tracing and metrics and test typed trace snapshots (2026-12-25; on snapshot main).
- [7d151d5](https://github.com/nomisRev/Okapi/commit/7d151d5a65222621eb45f2eb367b280c378fe7fc) — Prototype shared error reasons from declared HTTP cases (2026-12-25; on snapshot main).
- [6dfb7ec](https://github.com/nomisRev/Okapi/commit/6dfb7ecccef043b78ae73a7633f551046babba43) — Prototype application-owned telemetry and operation-specific error labels (2026-12-25; on snapshot main).
- [1d6632a](https://github.com/nomisRev/Okapi/commit/1d6632adfe88abfc640a45a648a401a321301c9f) — Give the application experiment its own isolated host and HTTP patches (2026-12-25; on snapshot main).
- [cf6db6b](https://github.com/nomisRev/Okapi/commit/cf6db6bd7cdff94e89e313cf9e7b6590ec00e64a) — Run one resource-owning application through Netty, tests and trace recording (2026-12-25; on snapshot main).
- [3f01a34](https://github.com/nomisRev/Okapi/commit/3f01a340a55b26966278a88c9cf1c07cc2a2f6ff) — Split the application experiment into portable core, test host and JVM modules (2026-12-25; on snapshot main).
- [65efd5a](https://github.com/nomisRev/Okapi/commit/65efd5abe2765998be5f9058a2c53230b2ea32ff) — Separate the JVM launcher from Netty and exercise portable hosting with a box office (2026-12-25; on snapshot main).
- [a717df5](https://github.com/nomisRev/Okapi/commit/a717df5b7a513bada331f8246993b8ac166fc114) — Share the engine contract and put the JVM launcher in http-app (2026-12-25; on snapshot main).
- [0dd0ab6](https://github.com/nomisRev/Okapi/commit/0dd0ab68a31d271a4ad01c0017acd6be3b9ce58f) — Exercise two typed upstreams and OIDC in the ticket storefront (2026-12-25; on snapshot main).
- [81ce9ba](https://github.com/nomisRev/Okapi/commit/81ce9ba806d73c3cef956ee927605f21d632ecd9) — Prototype method calls and typed clients for shared endpoint objects (2026-12-25; on snapshot main).
- [383aac9](https://github.com/nomisRev/Okapi/commit/383aac913ed21f30bc1886b2ff16319deb7c3116) — Check method declarations and document optional client generation (2026-12-25; on snapshot main).

Evidence entry points: `experiments/app-edge/README.md`, `experiments/app-compose/README.md`, `experiments/app-observation/README.md`, `research-frameworks/README.md`.

## Related work

Local issue 30, Local issue 31, Local issue 32, Local issue 33, Local issue 69.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
