<!-- okapi-history-import:history/default-authentication-response -->
# [History / local 92] Provide a default 401 response for missing credentials

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — historical implementation checkpoint**. Local draft; nothing published.

## Scope and outcome

Make Authentication's unauthenticated response optional. When omitted, a request without credentials receives a bodyless 401 and the scheme's WWW-Authenticate challenge. This allows an endpoint without application errors to be secured. Keep the explicitly supplied application-error response available. The commit includes endpoint/security implementation changes, example code and security/compiler misuse tests.

## Historical evidence

- [1d2d3b3](https://github.com/nomisRev/Okapi/commit/1d2d3b35a9010590b5e2ccdb11bfcf68ef9340d2) — Answer a request without a credential with the plain 401 by default (2026-12-20; on snapshot main).

Evidence entry points: `example/src/Server.kt`, `example/test/ApiTest.kt`, `example/test/MisuseTest.kt`, `http/src/Readings.kt`, `http/src/Security.kt`.

## Related work

Local issue 7, Local issue 85.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
