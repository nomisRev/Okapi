<!-- okapi-history-import:history/repository-foundations -->
# [History / local 72] Establish the repository, development conventions and research index

> Retrospective, reconstructed from repository documents and Git history.
> Proposed disposition: **Closed — historical foundation and maintenance record**. Local draft; nothing published.

## Scope and outcome

The initial import already contained the endpoint library, engines, compiler tooling and examples. Record that starting point, the roadmap, agent instructions, collection/destructuring conventions, standards index and reference-source inventory together. Include the OAuth branch integration and the independent remote README root as repository events, not feature implementations. This issue cannot reconstruct work performed before Git history began.

## Historical evidence

- [9f27306](https://github.com/nomisRev/Okapi/commit/9f273061ae0faf83c246672e0439c195489877cc) — Describe an HTTP endpoint once, as a value, for server and client (2026-12-20; on snapshot main).
- [b963dc7](https://github.com/nomisRev/Okapi/commit/b963dc74c01ec1718db58df76d6bedd4c6fd23df) — Add the plan for domain types without allocation (2026-12-20; on snapshot main).
- [682b892](https://github.com/nomisRev/Okapi/commit/682b8924d8a0b73bd8e82476d922e2bad3101300) — Drop the plan's note about a sketch test that is gone (2026-12-20; on snapshot main).
- [207ffa6](https://github.com/nomisRev/Okapi/commit/207ffa6d046441e140125b6ddb6284fb46412b02) — Turn the plan into a roadmap with boxes to tick (2026-12-20; on snapshot main).
- [b43d5f6](https://github.com/nomisRev/Okapi/commit/b43d5f68f6d6e5adeaf777e1223dbea6986946e3) — Cover the Kotlin sources with IDE CLI (2026-12-20; on snapshot main).
- [f5d427f](https://github.com/nomisRev/Okapi/commit/f5d427fc153db957866f7023a2ef8ffeabfe4472) — Tell coding agents how to build, test and read this project (2026-12-20; on snapshot main).
- [8164511](https://github.com/nomisRev/Okapi/commit/816451163e4069753724122ae94cd9a282542bb5) — Keep what agents learned about this project in the repo (2026-12-20; on snapshot main).
- [9ae139d](https://github.com/nomisRev/Okapi/commit/9ae139d59ff2f906c7a55e66f9be5e4a979183e2) — Write issues for what the review of 2026-12-20 found (2026-12-20; on snapshot main).
- [462baa1](https://github.com/nomisRev/Okapi/commit/462baa1c353bc94dd36fe2a3a46426da439e9389) — Put the done items of the core together, and TLS after http-jwt (2026-12-20; on snapshot main).
- [3f7a4cf](https://github.com/nomisRev/Okapi/commit/3f7a4cff7846638a22b2681e0f13d609d123d328) — Index the standards that the library follows (2026-12-20; on snapshot main).
- [4586c54](https://github.com/nomisRev/Okapi/commit/4586c54738f3305684495cad1c18cb9e267a0f6a) — Note that no issue is filed in Simon's name (2026-12-22; on snapshot main).
- [8c570c6](https://github.com/nomisRev/Okapi/commit/8c570c64982d11854681b7b8cb4e421e97e304af) — Plan server applications and fill in the missing framework issues (28–37) (2026-12-22; on snapshot main).
- [e3e5616](https://github.com/nomisRev/Okapi/commit/e3e5616e8d944172846a46b0143a3a8c57e524ca) — Move roundTrips out of the library into the two tests that use it (2026-12-23; on snapshot main).
- [9992d0a](https://github.com/nomisRev/Okapi/commit/9992d0a4c7f9f9eb25a0c721eb45e9660f7171b6) — Destructure by position with [a, b], and by name with (a, b), in every module (2026-12-23; on snapshot main).
- [ec3f518](https://github.com/nomisRev/Okapi/commit/ec3f518231be942ed2100b7c860ba5ce059648bf) — Write lists and sets as [a, b] everywhere (2026-12-23; on snapshot main).
- [1cb1dae](https://github.com/nomisRev/Okapi/commit/1cb1dae5ccf752f96ca5ee3abe7ddb3b011a6d3d) — Write the type of every set, and of numbers that are not Int (2026-12-23; on snapshot main).
- [0dfd3f7](https://github.com/nomisRev/Okapi/commit/0dfd3f779b873833ba90ba7022dabde7e8f1c507) — Build a list that is only built up with buildList (2026-12-23; on snapshot main).
- [f236909](https://github.com/nomisRev/Okapi/commit/f236909c1fcd28895219e814981ec87186160c8a) — Initial commit (2026-12-23; only on another captured ref).
- [27947af](https://github.com/nomisRev/Okapi/commit/27947af530f3a16793e41ac929bb1bf579cf283a) — Note: a feature is not questioned by our own use case (2026-12-24; on snapshot main).
- [866c89b](https://github.com/nomisRev/Okapi/commit/866c89bb9a4f282ae6ce437999a7433272a28a45) — Keep the sources of other frameworks in research-frameworks (2026-12-25; on snapshot main).
- [230d1a6](https://github.com/nomisRev/Okapi/commit/230d1a6d746e9f82b2983ff24018ab6a7ce12e11) — Merge main into oauth (2026-12-25; on snapshot main).
- [9a665ad](https://github.com/nomisRev/Okapi/commit/9a665ad84a5c3b779113ad8f2e7da48ba0301494) — Memory: read other frameworks from research-frameworks, and a credential that sends its calls (2026-12-25; on snapshot main).
- [ed26f8a](https://github.com/nomisRev/Okapi/commit/ed26f8a0b47091a91800c62cb0d1ff07017fb793) — Track the tested scope of compression, WebSockets, files and SSE (2026-12-25; on snapshot main).
- [ee76227](https://github.com/nomisRev/Okapi/commit/ee76227c2976d5c3dd1353c6fdb3e7d62e009235) — Track the new compression modules and WebSocket and static file targets (2026-12-25; on snapshot main).
- [628c618](https://github.com/nomisRev/Okapi/commit/628c618b6572ba9ffa661333796d332d46da759e) — Index the Go and Haskell Okapi references (2026-12-28; on snapshot main).

Evidence entry points: `experiments/coroutines/README.md`, `README.md`, `research-frameworks/README.md`.

## Related work

Local issue 1, Local issue 2, Local issue 3, Local issue 4.

## Verification and publication boundary

Commit messages and versioned documents are historical evidence. No historical CI logs were recovered and no application tests were rerun during the import. Assigning this history does not newly certify its correctness or close related plans.

Proposed commit links require publishing the local code history: the observed Okapi remote main contains only an unrelated README root. Branch-only changes must not be described as shipped on main.

Snapshot: `a93d4c0cf25364304816aa3aa4e4f84279728a48`. The full commit-to-issue mapping is preserved locally in `history-import/manifest.json`.
