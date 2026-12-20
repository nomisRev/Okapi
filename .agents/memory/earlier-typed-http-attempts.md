---
name: earlier-typed-http-attempts
description: Where Simon's earlier typed-HTTP attempts live under ~/Developer, oldest first, for when an old idea comes up again
metadata:
  type: reference
---

All under `~/Developer`, oldest first:

- `endpoint-dsl` (2025-06): `endpoint { val name by path<String>(); Profile(name) }`, server only.
- `ktor-tapir copy` (2025-05/06): `Params2`..`Params22` tuples. Also `ktor-route-simple`, a `@Serializable` class decoded from the request.
- `typed-api-root` (2025-05 to 2026-04): annotated classes with delegates, plus a K2 plugin.
- `ktor-routing-fluent-dsl` (2026-02): `ParamsN` / `OrN`; its client is unfinished.
- `spine` (2026-10): a fork of OpenSavvy Spine with nested `Or` response specs; it has uncommitted work.
- `ktor-typed-http-experiment` (2026-11/12): `And`/`Or` plus FIR call refinement. `IDEA.md` and `docs/` explain it.
- `fast-http-experiment/experiments/endpoint` (2026-12): a plugin-free `Endpoint<P, S, I, O>` spike, with Netty and Kronos benchmarks. Kronos is the Linux-only io_uring runtime of github.com/MDA2AV/kron.
- `flow-codec` (2026-12): a port of scodec. Its `record { val id by int32 { it.id } }` is the trick for a product that reads and writes.

Related: [[typed-http-goal]].
