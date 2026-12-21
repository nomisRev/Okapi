---
name: pass-to-the-engines
description: Don't rebuild in `http` what an engine or its runtime already does (validate, trim, encode header values); pass values through and document how engines differ
metadata:
  type: feedback
---

`http` passes values to the engines; it does not re-implement what Netty, Node, Deno or `fetch` already do. On 2026-12-21 issue 18 put trimming and a Latin-1 check of header values into `Headers` so that every engine would agree, and then proposed stripping every control character and turning Netty's validation off. Simon: "Feel like we should just pass to the engines and not rebuild everything. This is the 3rd time I caught you with this issue... why are we doing that?" The change was reverted.

**Why:** every framework compared (Ktor, Spring, http4k, Tapir) hands header values to its backend and lets the backend decide. "The engines should agree" was my goal, not his. Each step (strip CR/LF in issue 5, then trim, then Latin-1, then all controls) widened a layer that duplicates the engines and costs a scan per value.

**How to apply:** when engines differ, the answer is a row in `docs/engines.md` (8.1/8.2) that says how, not normalisation in `http`. Fix an engine only where it breaks our own contract (e.g. a handler's failure must be a 500, not a dropped connection; Node writing the same value as different bytes). If the research shows the other frameworks pass through, that is the answer: don't read it as room for us to be stricter. Before adding a check or a transformation to `http`, ask whether an engine already does it. Related: [[strictness-needs-a-standard]], [[typed-http-decisions]].
