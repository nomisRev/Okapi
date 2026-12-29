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
val commonErrors = errors(missingHold, declinedHold)

Endpoint.post { "reused" / int("key") }
    .errors(commonErrors)
    .errors(expiredBooking)
    .returns(Status.NoContent)

// Equivalently, compose before attaching to a request
Endpoint.post { "assembled" / int("key") }
    .errors(commonErrors.errors(expiredBooking))
    .returns(Status.NoContent)
```

**Agreed with Simon:** use `.errors(x, y)` for cases written together and
`.errors(x).errors(y)` for incremental composition, also on reusable descriptions.
The earlier `.and(...)` spelling is removed. For example:

```kotlin
val commonErrors = errors(missingHold).errors(declinedHold)
val complete = commonErrors.errors(expiredBooking)

Endpoint.post { "combined" / int("key") }
    .errors(missingHold, declinedHold)
    .errors(expiredBooking)
    .returns(Status.NoContent)
```

Each node stores an `Output` with its original codec and malformed-input policy.
Extending a description leaves the prefix unchanged. Duplicate wire statuses are rejected
when a description is extended; authentication and success collisions are
checked when the endpoint is finished.

Both variants use the same generated two/three-error finishers and the existing
experimental interpreter. The reusable variant adds six generated attachment
overloads (one, two and three errors for public and secured requests), plus six
handwritten construction/extension functions for single, pair and triple additions.
The flat finishers number eight: two and three errors, public and secured,
explicit output and typed status success.
Both variants also use ten generated comma overloads over full outputs, covering
request starts, public/secured builders and unfinished chains. One replaces the
earlier secured pair overload that finished immediately. The chain append functions
and interpreter overloads are unchanged.
Reusable descriptions therefore add reuse, not a way around Kotlin's arity
overloads. Three is the control interpreter's current limit, not a chosen
public maximum. Do not claim arbitrary finished chains.

The shared tests cover public and secured generated-client round trips for
404, transformed JSON 409, fixed object 410 and typed 204, handler-raised 401
with its challenge, declaration order, descriptions, explicit operation IDs,
transformed error examples, malformed input, conflicting malformed policies,
and duplicates across the prefix, local error, authentication and success.
Comma/chain mixtures preserve codec order, descriptions, malformed policy and
status collision checks. Additional reusable-only tests cover persistent extension,
comma/chained description equivalence, early duplicate rejection and attachment
shapes not used by the shared routes.

Both variants reject an undeclared error and a wrong success type, then run
the domain experiment's 12/8 negative fixtures. The runner reports fresh-project
JVM test and Wasm build durations. These are single sequential samples with
shared dependency/compiler caches, not a benchmark or evidence of a speedup.

Verified on 2026-12-29 with the agreed error syntax:

| Variant | JVM tests | JVM test command | Festival Wasm build | Generated finishers / attachments |
| --- | --- | --- | --- | --- |
| Flat | 18 passed | 19.1 s | 20.2 s | 8 / 0 |
| Reusable | 21 passed | 18.2 s | 25.4 s | 8 / 6 |

Both passed the two composition rejection checks and the 12/8 domain checks.
The root `./kotlin test` does not run these overlays. Its first run hit the
Netty client-certificate test: expected `ConnectionFailed`, received an HTTP/2
connection with no stream available. The isolated test and a full all-platform
rerun passed. No production Netty source changed. A root suite ran concurrently
during this comparison, so the timings include uncontrolled contention as well as shared-cache effects.
Both variants reported `No context argument` for the undeclared error and a
return-type mismatch naming `Status.NoContent` and `Status.Accepted` for the
wrong success. Neither added unrelated compiler errors.

The test for examples reaches through `Choices.base` and uses the existing
tagged result representation. This preserves current behavior but does not
settle a public example API. The next interpreter experiment must remove
those tagged results and preserve this coverage. Streams, typed references,
mixed bare-status/output comma arguments and a larger arity remain untested here.
