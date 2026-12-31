<!-- okapi-history-import:history/trailers-and-proxies -->
# [History / local 79] Carry response trailers across engines and verify proxy interoperability

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — historical implementation checkpoint**. Local draft; nothing published.

## Scope and outcome

Exercise Netty against h1spec and four reverse proxies, then cover response trailers across JVM clients and proxy paths. Add deferred trailers to the engine contract and repair forwarding and middleware ownership. Preserve the protocol harness and regression coverage as part of the deliverable. This history does not assert universal behavior through untested proxies.

## Historical evidence

- [fc1eecb](https://github.com/nomisRev/Okapi/commit/fc1eecbbe098c3fc9e14e1b1b39b347a804c69d0) — Exercise Netty with h1spec and four reverse proxies (2026-12-28; on snapshot main).
- [90d4136](https://github.com/nomisRev/Okapi/commit/90d4136e2aa787cdf35e43dd9984d1b336d6807f) — Cover response trailers across Netty clients and all proxy paths (2026-12-28; on snapshot main).
- [719a704](https://github.com/nomisRev/Okapi/commit/719a70435355959ba6fd3e446339bf06bbd2f4e6) — Add deferred response trailers to HTTP engines (2026-12-29; on snapshot main).
- [b10ca77](https://github.com/nomisRev/Okapi/commit/b10ca77122ba351d6da3f7510501aeb1db344d84) — Fix trailer forwarding and middleware ownership (2026-12-29; on snapshot main).

Evidence entry points: `tools/interop/README.md`.

## Related work

Local issue 6, Local issue 11, Local issue 23.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
