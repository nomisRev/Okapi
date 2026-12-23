---
name: no-either-in-library-paths
description: "Simon wants no Either inside his libraries (allocations); errors travel through Raise, which he moves to context parameters"
metadata:
  node_type: memory
  type: feedback
  originSessionId: 05cffd05-9197-4c99-90aa-d43013408131
  modified: 2026-12-19T21:01:44.671Z
---

On 2026-12-19, while I was working in `~/Developer/typed-http`, Simon rewrote parts of `http/src` himself (`decode`, the route's `encode`, `Streaming`) and then wrote: "Sorry, that was me. We should get rid of Either, they are wasteful allocations."

What he did in the code, as I read it: a function that returned `Either<E, O>` now takes `context(raise: Raise<E>)` and returns `O` (imports from `arrow.core.raise.context`), a stored function is `suspend context(Raise<E>) (Response) -> O`, and a result is turned into a response with `recover({ … }) { … }`.

He then gave the rule himself: "TL;DR of the pattern is do not use either as a value but just use recover({ }) { } in place of `fold` or `when` it often saves on allocations and keeps code simpler. Properly leverage `inline` where applicable".

**Why:** an `Either` is an allocation for every request on a path that he wants "super efficient" on the JVM.

**How to apply:** in library code of [[typed-http-goal]] do not build an `Either` to carry a result: raise, and take `Raise<E>` as a context parameter. `either { }` at a call site in a test or an example is the caller's choice and he left those. I also turned the key parser of `http-jwt` from `Either<String, …>` into `Raise<String>`. The test helper `roundTrips` was test code in `src`: Simon had it moved out and duplicated into the two test modules that use it (2026-12-23), so `http/src` has no `Either` left.

Related working fact from the same day: he edits the sources in his IDE while I work in the same project. Before a change, look at the modification times of the files, re-read the region, keep edits small, and stay out of a file that he changed in the last minutes; tell him which files I touched.
