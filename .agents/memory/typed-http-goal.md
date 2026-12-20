---
name: typed-http-goal
description: What Simon wants typed-http to become, the frameworks he measures it against, and where the design stands
metadata:
  type: project
---

Simon wants a functional HTTP framework in Kotlin with batteries included, "maybe similar to ZIO ecosystem but nicer and much simpler" (2026-12-18). One typed description of an endpoint serves both server and client. It targets KMP, native and Wasm included, beside a "super efficient JVM". He cares deeply about type safety and functional programming.

His yardsticks:

- **Tapir**: he loves it, but says Kotlin lacks proper product and sum types.
- **http4s**: he dislikes its pattern matching for routes.
- **http4k**: he likes its simplicity, but it has no coroutines and no KMP.

The shape in `src` since 2026-12-19 is `Endpoint(method, path, success, errors) { input }` with Arrow's `Raise`. It got his first positive verdict: "I am kind-of liking this API." The roadmap is `PLAN.md` in the repo.

Related: [[earlier-typed-http-attempts]], [[typed-http-decisions]], [[rejected-typed-http-designs]], [[typed-http-unconfirmed-choices]].
