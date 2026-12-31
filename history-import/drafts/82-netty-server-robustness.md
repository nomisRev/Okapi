<!-- okapi-history-import:history/netty-server-robustness -->
# [History / local 82] Improve Netty response metadata and connection handling

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — historical implementation checkpoint**. Local draft; nothing published.

## Scope and outcome

Record three operational changes: emit Date from an injectable server clock, accept connections again after file-descriptor exhaustion, and deliver chunks that arrived together as one. These are server changes with their own historical commits; associating them with the broad engine contract alone would hide their outcomes.

## Historical evidence

- [56f4124](https://github.com/nomisRev/Okapi/commit/56f4124742fbf47f32a1e2d78fddb5500dbc1eab) — Say the time of a response in Date, from a clock that nettyServer is given (RFC 9110, 6.6.1) (2026-12-23; on snapshot main).
- [0595d61](https://github.com/nomisRev/Okapi/commit/0595d618b70198dcf8894eba896b85d8de61a96e) — Accept connections again after a server ran out of file descriptors (2026-12-23; on snapshot main).
- [be5320f](https://github.com/nomisRev/Okapi/commit/be5320fc22fe221fe5f492c42e0c5f06d784a69c) — Give a handler the chunks that arrived together as one (2026-12-23; on snapshot main).

Evidence entry points: `docs/standards.md`, `http-netty/src/Server.kt`, `http-netty/test/Http2Test.kt`, `http-netty/test/NettyConfigurationTest.kt`, `http-netty/test/DescriptorsTest.kt`.

## Related work

Local issue 6, Local issue 11, Local issue 21.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
