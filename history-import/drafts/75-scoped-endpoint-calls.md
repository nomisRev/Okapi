<!-- okapi-history-import:history/scoped-endpoint-calls -->
# [History / local 75] Call endpoints and credentials within application-owned resource scopes

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — historical API and ownership decisions**. Local draft; nothing published.

## Scope and outcome

Record context-based endpoint invocation, credential-owned calls and the decision that applications own engine resource scopes. Preserve rejection of a Job supplied as the server context and the examples that exercised the public calls. Early app-edge sketches are included as design provenance. This does not claim that the later portable application-module plan was delivered.

## Historical evidence

- [a4ece6d](https://github.com/nomisRev/Okapi/commit/a4ece6dbee9f1b4b28dbfb55269b0d70f84784b7) — Remember what Simon decided about apps, the edge of the world (2026-12-21; on snapshot main).
- [0f2be86](https://github.com/nomisRev/Okapi/commit/0f2be869f775369dc7400f266688e9d6b6fe13eb) — Remember that Simon wants the app handed a CoroutineScope, not a type of ours (2026-12-21; on snapshot main).
- [d43f160](https://github.com/nomisRev/Okapi/commit/d43f16054dbc3d6388000f19122a7284b5b445b0) — Sketch the edge of a server, and calls with the client in the context (2026-12-21; on snapshot main).
- [5c8e0ce](https://github.com/nomisRev/Okapi/commit/5c8e0ce78068313bfb8bf32f707b52446db03f00) — Note the directions for the whole experience, and which shapes of the sketch are unconfirmed (2026-12-21; on snapshot main).
- [2103f29](https://github.com/nomisRev/Okapi/commit/2103f29297b7da5ea24d705bd6919cb40142e690) — Call an endpoint as it is, with the client in the context (2026-12-21; on snapshot main).
- [62727fa](https://github.com/nomisRev/Okapi/commit/62727fa8f38dbdd364c6e459f4aece399818140e) — Take the resource scope of an engine from the context (2026-12-21; on snapshot main).
- [de204c1](https://github.com/nomisRev/Okapi/commit/de204c1ce3695c0b6e6977100a19e022ef7177f5) — Run the sketch of the edge on the calls of the library (2026-12-21; on snapshot main).
- [d1327cc](https://github.com/nomisRev/Okapi/commit/d1327cc1c44093ae59e749d23d9d5da4d896b2c0) — Note Simon's answers on the calls, the credential, the engines and the checker (2026-12-21; on snapshot main).
- [baedf34](https://github.com/nomisRev/Okapi/commit/baedf340daadc5f67d402707694defc763fcb4af) — Refuse a Job in the context of a server (2026-12-22; on snapshot main).
- [30bb9b5](https://github.com/nomisRev/Okapi/commit/30bb9b54a6e1cbcf9bd1355f4a6ea1466b01c303) — Note that a server refuses a Job in its context by his decision (2026-12-22; on snapshot main).
- [e768b2b](https://github.com/nomisRev/Okapi/commit/e768b2b04740688379043962e2f80bc3f0f5a25d) — Let a credential send its own calls, so a token is never read back from a request (2026-12-25; on snapshot main).

Evidence entry points: `experiments/app-edge/README.md`.

## Related work

Local issue 30, Local issue 69.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
