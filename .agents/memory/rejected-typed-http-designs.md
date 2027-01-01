---
name: rejected-typed-http-designs
description: Designs Simon rejected for typed-http, with his words; do not offer them again
metadata:
  type: feedback
---

- **Annotations that describe an endpoint.** See [[no-annotation-driven-apis]].
- **A hand-written way back for each field** (`part of { it.x }`, `int(SaveUser::id)`): "Okay, that sucks... I am very meh on this design." (2026-12-18). He did not say which part; my reading is the hand-written getters.
- **A capture declared as a shared value and given twice**, to the path and to the record: "Here there is no link between the path parameter, and how it is 'linked' into the 'parts'." (2026-12-19). A capture is declared in the path and handed to the input block.
- **A JSON-only shorthand** (`ok<User>()`): "What about other formats?" A format is a value, and none is hard-wired.
- **A wrapper around parts**: `with(Parts.Pair(tenant, region))` "should just be `with(tenant, region)`".
- **Nested `with` chains**: "B seems much nicer" chose flat tuples.
- **The name `Resolver`**: "I dislike 'Resolver'".
- **A fourth type parameter on `Endpoint` for security**: "Secured stating its won type sounds good".
- **Engines built on Ktor or http4k**: "We don't want adapters with http4k or Ktor perse". Engines are written directly: bare Netty, Wasm `fetch`, later Kronos.
- **A timer or a garbage-collector net for a resource nobody releases**: "The timer with timout seems kind-of bad." A type or a block ends the resource.
- **An `Either` as a value in library code**: see [[no-either-in-library-paths]].
- **A failed worker stopping the app or a worker outliving its dependencies** (2026-12-21, updated 2027-01-01). The earlier rejection of a built-in scope was superseded for [managed applications](../../issues/30-server-app.md). Each execution owns a supervisor and joins it before closing application resources.
- **A session in the cookie itself** (`Sessions<User>(keys)`, sealed, no store): removed on 2026-12-25, "Remove cookie-only mode". No logout, of the user or of the issuer, could end it before its time.

**Why:** each was offered and turned down, some of them again after his earlier attempts.
**How to apply:** do not propose these again. If a new design needs one of them, say so with the reason before building it.
