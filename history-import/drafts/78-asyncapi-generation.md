<!-- okapi-history-import:history/asyncapi-generation -->
# [History / local 78] Generate AsyncAPI documents for framed streams and typed sockets

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — historical implementation checkpoint**. Local draft; nothing published.

## Scope and outcome

Follow the AsyncAPI 3.1 investigation into the http-asyncapi module, shared operation metadata and typed WebSocket messages. Record binary message schema support and the comparison between HTTP framing, duplex contracts and socket termination. Related OpenAPI changes are shared infrastructure, not evidence that AsyncAPI was part of the original OpenAPI issue's scope.

## Historical evidence

- [987ca15](https://github.com/nomisRev/Okapi/commit/987ca159beec2bce4a4d95db86364e454bbc6344) — Investigate AsyncAPI 3.1 derivation from HTTP streams and typed sockets (2026-12-28; on snapshot main).
- [143836b](https://github.com/nomisRev/Okapi/commit/143836bbf9cf254d68b898098af1e116db012b0d) — Share HTTP documentation metadata and type WebSocket messages (2026-12-28; on snapshot main).
- [e935e6f](https://github.com/nomisRev/Okapi/commit/e935e6ff9e18812e6c76d3e702f57692e5d8ad63) — Generate AsyncAPI 3.1 from framed streams and typed sockets (2026-12-28; on snapshot main).
- [f214c03](https://github.com/nomisRev/Okapi/commit/f214c03c3c6f9a063ea027ea1cb8571fa5ca4ca5) — Document the shared OpenAPI and AsyncAPI operation list (2026-12-28; on snapshot main).
- [7334855](https://github.com/nomisRev/Okapi/commit/73348550af3a70e6c5d6a54397ee5306dac5d3c8) — Derive binary message schemas for OpenAPI and AsyncAPI (2026-12-28; on snapshot main).
- [aa288a8](https://github.com/nomisRev/Okapi/commit/aa288a8d020ddaded0cfb9d7c705a7eb2a7e5e92) — Measure WebSocket termination and compare duplex AsyncAPI contracts (2026-12-28; on snapshot main).

Evidence entry points: `experiments/asyncapi/README.md`, `research-frameworks/README.md`, `experiments/asyncapi/duplex/README.md`, `experiments/socket-lifetime/README.md`.

## Related work

Local issue 4, Local issue 47, Local issue 49, Local issue 77.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
