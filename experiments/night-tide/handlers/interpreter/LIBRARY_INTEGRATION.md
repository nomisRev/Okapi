# E2 library integration

The library builder now interprets zero through nine independent business errors,
plus authentication. This is direct development of the unpublished library.
The existing E1 paths, groups and builder form the prerequisite for this change.

## Public spelling and signatures

```kotlin
val declined = case(Status.Conflict, json<Declined>())
val shared = errors(Status.NotFound, declined)
val release = Endpoint.secured(Security.bearer()).errors(Status.Unauthorized)
    .delete { "holds" / int("key") }
    .errors(shared).errors(Status.Gone)
    .returns(Status.NoContent)
```

Comma and chained forms can mix status objects and response codecs. Reusable
descriptions flatten into the same error slots. No `.and` is needed.
The authentication declaration has one error codec, separate from the business errors.

Handler:

```kotlin
suspend context(
    Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Status.Gone>,
) (String, Int) -> Status.NoContent
```

Client:

```kotlin
suspend context(
    Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Status.Gone>,
) (Int) -> Status.NoContent
```

A literal path without parameters gives a no-argument call; explicitly declaring
`.parameters { fixed(Unit) }` retains `(Unit)`. A public operation with no errors
has no `Raise` context. Named context functions are called through a lambda adapter.
The compiled sample is in `docs-samples/src/Errors.kt`.

## Implementation

- `scripts/generate-endpoints.py` generates the bounded endpoint families, server
  and client adapters, comma overloads, reusable-description appenders, finishers,
  FIR layouts and runtime matrix. `--check` detects source drift. These are core
  library adapters; this capacity is not imposed by KSP.
- Finished endpoints retain their actual input, success and error codecs. There is
  no synthetic response codec or prototype bridge. Examples select a declared
  codec explicitly with `.errorExample(codec, value)`.
- Authentication uses the existing dispatch, including challenges, scopes,
  step-up and DPoP. It runs before business input decoding. Nested `recover`
  binds each business error independently; ordinary exceptions and cancellation escape.
- OpenAPI and AsyncAPI consume the common operation representation and actual
  codecs. Existing constructor endpoints remain ordinary supported APIs.
- FIR checks overlapping error types in concrete declarations, substituted
  factory results and adapter bindings, including `given` and scoped clients.
  The tenth business error diagnostic requests an issue for higher arity support.
  Kotlin also emits its normal overload diagnostic. Unrelated interfaces that
  happen to share an implementation remain outside the checker's proof.
- Streamed successes and errors stay within `HttpClient.exchange`. The integrated
  `endpoint.exchange(http, input) { response -> ... }` API moves error contexts to
  `response.decode()`, so recovery and collection can run before cleanup. `given`
  adapters add `given = { value }`; omitted input and explicit Unit remain distinct.
  Value clients and success-only callbacks still reject streamed error codecs and
  point to `exchange`. The [scoped-response prototype](../scoped/README.md) is the
  frozen control for the approved API. FIR checks exchange receivers and decode
  handles for error overlap; it does not statically prove stream ownership.

## Validation

The generated matrix covers all 40 combinations of arity 0–9, public/secured and
input/no-input through both value clients and scoped exchanges. Another 20 generated
cases cover each arity with given fields and input/no-input. Every declared error is
round-tripped, and client/response types are assigned explicitly. Additional fixtures
cover explicit Unit, partial recovery, malformed
requests, header/domain/fixed codecs, examples, groups, scopes, cancellation,
stream cleanup, codec overlap, capacity and documentation equivalence. The shared
engine contract checks authentication and two independent business errors over the
real transports. The docs sample is compiled and executed.

Run `./kotlin test` for the complete platform suite and
`python3 scripts/generate-endpoints.py --check` for generated source consistency.
The scoped integration passed the complete suite in an isolated checkout. Its JVM
reports contain 466 core tests, 239 example/compiler tests and 16 docs tests. All 22
scoped lifetime/given tests also passed with coroutine debugging disabled. The gated
streamed-error fixture passed with Netty and the in-memory engine: recovery collects
the first two records before the producer is allowed to finish.

The old disposable experiment is historical evidence, not the library test runner.

## Next

E3 is integrated in `http-ksp`: callable operation objects retain each error context
and the absent-input marker, with scoped `exchange` members and per-call given
suppliers. Public/authenticated views preserve nested groups and credential
isolation. KSP reads each core family's arity and adds no second ceiling.

The generator suite covers all 60 arity/access/input shapes, every declared status
through value and scoped calls, inherited generic properties, aliases, reusable
paths and multi-round parts generation. The compiled example includes public-view
misuse checks and nine runtime tests; all nine also passed with coroutine debugging
disabled. `scripts/check-bound-clients.py` runs those tests and the nine-plus-auth
maximum through real KSP output and downstream JVM/Wasm/macOS consumers. Same-module
KMP generation visibility remains a Toolchain limitation, not a required API layout.

The complete project suite passed in the working tree and in an isolated checkout
of `089548b` plus this change. JVM reports include 28 generator tests, 263 example
tests and 18 documentation tests. All 10 downstream consumer tests passed on JVM,
Wasm and macOS with byte-identical generated API sources. The initial parallel
full runs hit existing Netty browser timeouts; the browser fixtures passed on retry
and both full suites passed when run sequentially, without changing their timeouts.

Application hosting and the other stream/asset adapters remain separate work.
Do not revive the older opt-in handler-effect proposal in issue 69.
