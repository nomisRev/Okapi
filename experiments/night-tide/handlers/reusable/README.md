# Reusable errors on the domain control

Run from the repository root:

```sh
python3 -B experiments/night-tide/handlers/reusable/run.py
```

This continues E2 independently of Toolchain's same-module KSP limitation,
using the passing two-module domain experiment. All changes are assembled
in disposable projects; production modules are untouched.

The runner compares generated finishers with a reusable description adapter:

```kotlin
// Flat variant
Endpoint.post { "reused" / int("key") }
    .errors(missingHold).errors(declinedHold).errors(expiredBooking)
    .returns(Status.NoContent)

// Reusable variant
val commonErrors = errors(missingHold).and(declinedHold)

Endpoint.post { "reused" / int("key") }
    .errors(commonErrors)
    .errors(expiredBooking)
    .returns(Status.NoContent)

// Equivalently, compose before attaching to a request
Endpoint.post { "assembled" / int("key") }
    .errors(commonErrors.and(expiredBooking))
    .returns(Status.NoContent)
```

`errors(...).and(...)` is a candidate spelling for review. Each node stores
an `Output` with its original codec and malformed-input policy. Extending a
description leaves the prefix unchanged. Duplicate wire statuses are rejected
when a description is extended; authentication and success collisions are
checked when the endpoint is finished.

Both variants use the same generated two/three-error finishers and the existing
experimental interpreter. The reusable variant adds six generated attachment
overloads (one, two and three errors for public and secured requests), plus two
handwritten construction functions. The flat finishers number eight: two and
three errors, public and secured, explicit output and typed status success.
The existing chain append functions and interpreter overloads are unchanged.
Reusable descriptions therefore add reuse, not a way around Kotlin's arity
overloads. Three is the control interpreter's current limit, not a chosen
public maximum. Do not claim arbitrary finished chains.

The shared tests cover public and secured generated-client round trips for
404, transformed JSON 409, fixed object 410 and typed 204, handler-raised 401
with its challenge, declaration order, descriptions, explicit operation IDs,
transformed error examples, malformed input, conflicting malformed policies,
and duplicates across the prefix, local error, authentication and success.
Additional reusable-only tests cover persistent extension, early duplicate
rejection and attachment shapes not used by the shared routes.

Both variants reject an undeclared error and a wrong success type, then run
the domain experiment's 12/8 negative fixtures. The runner reports fresh-project
JVM test and Wasm build durations. These are single sequential samples with
shared dependency/compiler caches, not a benchmark or evidence of a speedup.

Verified on 2026-12-29:

| Variant | JVM tests | JVM test command | Festival Wasm build | Generated finishers / attachments |
| --- | --- | --- | --- | --- |
| Flat | 16 passed | 16.7 s | 50.4 s | 8 / 0 |
| Reusable | 18 passed | 17.3 s | 22.7 s | 8 / 6 |

Both passed the two composition rejection checks and the 12/8 domain checks.
The root `./kotlin test` passed on all platforms separately. It does not run
these overlays. A root suite ran concurrently during this comparison, so the
timings include uncontrolled contention as well as shared-cache effects.
Both variants reported `No context argument` for the undeclared error and a
return-type mismatch naming `Status.NoContent` and `Status.Accepted` for the
wrong success. Neither added unrelated compiler errors.

The test for examples reaches through `Choices.base` and uses the existing
tagged result representation. This preserves current behavior but does not
settle a public example API. The next interpreter experiment must remove
those tagged results and preserve this coverage. Streams, typed references,
all comma/chain mixtures and a larger arity remain untested here.
