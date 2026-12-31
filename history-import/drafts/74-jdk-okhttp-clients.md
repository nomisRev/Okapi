<!-- okapi-history-import:history/jdk-okhttp-clients -->
# [History / local 74] Add JDK and OkHttp client engines with scoped streaming

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — historical implementation checkpoint**. Local draft; nothing published.

## Scope and outcome

Add http-java and http-okhttp as engines delegating transport behavior to their underlying clients. Keep request-stream execution in the caller's context, document blocking behavior, support full-duplex HTTP/2 where the transport allows it, and disable automatic redirects in the OkHttp construction path. Later WebSocket support belongs to issue 55. This records the delivered client adapters rather than closing every future client feature.

## Historical evidence

- [975bb6d](https://github.com/nomisRev/Okapi/commit/975bb6de1d1e0a173848aa4a8d111e936bf62e1d) — Note Simon's decision that client engines delegate (2026-12-22; on snapshot main).
- [52ca0a6](https://github.com/nomisRev/Okapi/commit/52ca0a6f5c527a37806217a11779f1d2a0310e5f) — Add http-java, a client engine on the JDK's HttpClient (2026-12-22; on snapshot main).
- [5e4725c](https://github.com/nomisRev/Okapi/commit/5e4725c2b234055b428dba3b6233f77de3397318) — Add http-okhttp, a client engine on OkHttp (2026-12-22; on snapshot main).
- [818c119](https://github.com/nomisRev/Okapi/commit/818c119f2e8ea38a9510b05c949468ed14783c76) — Read the stream of a request in the context of its call, on the JDK and OkHttp (2026-12-22; on snapshot main).
- [b148abc](https://github.com/nomisRev/Okapi/commit/b148abca412e895d5e57dbfda7406d529a27314a) — Let OkHttp's client say where it blocks, and send a stream in full duplex over HTTP/2 (2026-12-22; on snapshot main).
- [6fd92ab](https://github.com/nomisRev/Okapi/commit/6fd92abdf75c7f0e1e6e11c194753efef725e936) — Build okHttpClient without OkHttp's following of redirects (2026-12-25; on snapshot main).

Evidence entry points: `upstream-issues/okhttp/README.md`.

## Related work

Local issue 17, Local issue 23, Local issue 55.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
