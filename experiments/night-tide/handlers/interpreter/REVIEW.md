# E2 overlap checks, arity and integration review

2026-12-30. This is a tested experiment and a library integration plan.
The typed response foundation and [direct library interpreter](LIBRARY_INTEGRATION.md) are implemented. Simon accepted nine business errors
plus authentication; this is now the default. `--max-errors 3` retains the smaller
control. Simon approved the open Status direction; the requested
[Effect/http4s comparison](STATUS_COMPARISON.md) is complete. The [typed response implementation](FIRST_MIGRATION.md) records the first library step; E3 bound-client generation remains separate.

## The explicit Unit input

Simon's example is now an assigned, compiled function type in
[MatrixSignatures.kt](MatrixSignatures.kt), with a round trip in
[MatrixTest.kt](MatrixTest.kt):

```kotlin
val unitInput: suspend context(
    Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>,
) (Unit) -> Status.NoContent = client.unitInput
```

The declaration uses `.parameters { fixed(Unit) }`. Its handler takes
`(buyer: String, input: Unit)`. Omitting the parameter declaration on a literal
path produces a zero-argument client and a handler taking only the buyer.
This verifies the meaning discussed with Simon; input-shape representation is
still an implementation choice for production review.

## FIR checks

[Overlap.kt](Overlap.kt) inspects only the independent error slots of completed
direct endpoint types. The interpreter generator now emits the checker layout
table from the same type-parameter list, so adding an arity does not require
manually updating the slot offsets. Input, principal, credential and success
types do not participate in overlap checks.

The checker examines resolved function results, including user factories after
generic substitution. It also examines the receiver when binding `.server`
or `.client`, which catches an invalid endpoint supplied by another module.
It expands aliases, checks subtyping in both directions and checks two explicitly
nullable types, which share null. Diagnostics name the positions and types:

```text
Overlapping error types: authentication error (Parent) and business error #1
(Child) can share a Raise. Use distinct status objects or distinct domain error types.
```

For example, the generic factory itself is valid; this concrete call is rejected:

```kotlin
fun <A, B> contract(first: Output<A>, second: Output<B>) =
    Endpoint.get("booking").errors(first).errors(second).returns(Status.NoContent)

contract(case(Status.NotFound, fixed(Unit)), case(Status.Gone, fixed(Unit)))
// business error #1 (Unit) overlaps business error #2 (Unit)
```

The fixtures retain valid exact status objects, sibling domain objects,
invariant boxes, different list element types and contracts whose input/success
types happen to equal an error type. They reject equal types, aliases,
parent/child in both orders, covariance, stars, nullable pairs, authentication
collisions, nonadjacent errors and collisions hidden in reusable descriptions.

This is an optional diagnostic, not a proof of disjoint values. Unrelated
interfaces can have a common implementation; different covariant collections
can share an empty value. A generic declaration can remain unknown until a
concrete factory call or binding. Standalone property reads and declarations
without such a call are not checked by this function-call checker. No runtime
type guard is added, and contracts compiled without the plugin retain their
ordinary runtime behavior. Duplicate wire statuses are a separate existing
check performed at run time when a contract is created.

```sh
python3 -B experiments/night-tide/handlers/interpreter/checker.py --max-errors 3 --keep
python3 -B experiments/night-tide/handlers/interpreter/checker.py --keep
```

The three-error consumer reports exactly **20** expected named diagnostics; the
nine-error consumer reports **22**, including first/ninth and auth/ninth
collisions. Each runner then removes only the marked rejected expressions and
successfully builds the remaining valid consumer with the plugin enabled.

## Accepted arity policy

**Generate up to nine independent business error contexts, plus the authentication
context** (Simon, 2026-12-30). This is a capacity for independent
Kotlin types, not a limit on HTTP statuses. Keep `.errors(x, y)`, chained `.errors`
and reusable descriptions. The nine-error fixture compiles and round-trips
all nine errors, success and authentication failure through public/secured and
input/no-input generated clients. All four precise signatures compile on JVM
and Wasm JS. [IntermediateTest.kt](IntermediateTest.kt) adds the same four shapes
for every arity four through eight, preserving JSON, fixed domain values and
a response header. Every error, success and auth failure round-trips. The full
runner now executes **39 JVM tests**, with no skipped tests, and compiles all
precise generated-client signatures for JVM and Wasm JS.

The local corpus measurement is reproducible with [arity.py](arity.py), and
[arity-results.json](arity-results.json) records the input fingerprint and counts:

```sh
python3 -B experiments/night-tide/handlers/interpreter/arity.py \
  /Users/simonvergauwen/Developer/OpenAPI-kt/exploration/build/census-2026-12-03/specs \
  --output experiments/night-tide/handlers/interpreter/arity-results.json
```

It counts **100,980 operations in 2,528 cached documents**. The most recent
manifest in that directory describes a rerun subset; the measurement counts the
actual cached files and fingerprints their contents, rather than treating that
manifest as the complete selection.

| Capacity | Operations within it, counting declared 4xx/5xx entries | Excluding 401/403 as a separate proxy |
| --- | ---: | ---: |
| 3 | 85,269 (84.44%) | 90,388 (89.51%) |
| 6 | 97,569 (96.62%) | 98,525 (97.57%) |
| 9 | 100,184 (99.21%) | 100,581 (99.60%) |
| 12 | 100,819 (99.84%) | 100,819 (99.84%) |

These are response-entry counts, not measured Kotlin error-type counts.
43,314 operations declare no explicit 4xx/5xx entries; among the 57,666 that do,
nine entries cover 98.62%. Default responses appear on 11,183 operations and
4XX/5XX ranges on 11,498. A default or range can stand for many failures.
401/403 are not always authentication failures, and removing them is only a
comparison. Cached versions are counted separately. The largest operation
lists 65 response entries; the corpus therefore does not justify calling nine
universal or claiming that every API fits it.

Several statuses may deliberately belong to one domain error type. The already
tested domain constructor keeps that option without adding a context per case:

```kotlin
val bookingErrors = Cases.BookingError(
    unknownHold = case(Status.NotFound),
    rejected = case(Status.Conflict, json<BookingError.Rejected>()),
)
// .errors(bookingErrors) contributes one Raise<BookingError>.
```

Use a shared domain type when it describes the API; do not require unrelated
errors to be grouped merely to fit a library limit. A real need for more
independent contexts should lead to extending the generated capacity.

| Generated library surface | Three-error control | Nine-error default |
| --- | ---: | ---: |
| Endpoint families | 8 | 20 |
| Output/status finishers | 16 | 40 |
| Public server/client adapters | 32 | 80 |
| Interpreter and finisher source lines | 732 | 2,124 |
| UTF-8 source bytes | 34,083 | 118,671 |

These counts exclude the unchanged DSL, checker and fixtures. They measure
source growth, not runtime performance. The fresh nine-error run took 19.6 s
for JVM tests and 20.0 s for Festival Wasm compilation on this checkout; these
are observations, not a controlled comparison with the three-error build.

There is no tenth finisher. [run.py](run.py) verifies rejection without the
plugin. [checker.py](checker.py) verifies a named `DIRECT_TOO_MANY_ERRORS`
diagnostic at the finishing call, without a diagnostic-only API overload:

> This endpoint declares 10 independent business errors; the direct server/client adapters in this library support up to 9, plus authentication. Open an issue for higher arity support.

**This is not a KSP limitation.** The library source generator emits a finite
family of typed finishers and direct server/client adapters before the library
is compiled. Nine is the selected coverage of that family, not a special Kotlin
or KSP maximum. The optional KSP processor emits bound-client properties that
delegate to `endpoint.client(http)`; it has no separate error-count cap. Extending
the library families must also extend their recognition by the processor. Keep
that recognition derived from the same metadata during production integration.
Generating additional core families on demand in consumer KSP would be separate
work; the current processor does not do it. Removing only the diagnostic cannot
make an absent tenth finisher compile.

[CapacityProbe.kt](CapacityProbe.kt) checks a public tenth error, a secured tenth
business error, eleven errors and a substituted factory result. The count is
computed from the reusable description, excluding authentication; the capacity
is generated with the family layouts. All four calls also receive Kotlin's
ordinary overload diagnostic. The accepted consumer keeps public nine, auth plus
nine, larger unfinished descriptions/builders and an unrelated user extension
named `returns`. The plugin does not prevent assembling a reusable description
above capacity. Generic or erased descriptions whose length is unknown are not
reported by this check.

## Library integration order

The library now has open typed statuses, `StatusCase<S>`, `fixed(value)` and
typed generated object-branch codecs. Its core endpoint still has one error type
and the KSP service file still registers only `PartsProvider`. Older Access/Unit
examples in [issue 69](../../../../issues/69-http-app.md#handler-decision) are
historical; use the agreed interpreter signatures for the remaining work.

1. **Typed response foundation implemented; E1 remains shared work.** Preserve
   `Path<F>`, captures, IDs, delegation and groups from the shared E1 work.
   The reviewed typed status/case behavior and `fixed(value)` now include their
   affected call sites and domain-generator parameter types. This is a source
   and representation change: `case(Status.NotFound)` moves from `Case<Unit>`
   to `StatusCase<Status.NotFound>`, and `.returns(Status.NoContent)` returns
   `Status.NoContent` instead of Unit. Keep explicit Unit values explicit.
2. **Integrate the direct interpreter into the real builder.** Remove the
   experiment-only `http.direct.Endpoint` import by implementing the agreed
   expressions on the real entry point. Keep individual typed codecs and
   `recover` boundaries. Generate interpreter and checker layouts together;
   commit generated library sources reproducibly so consumers do not need
   KSP to create an endpoint. Retain the accepted nine-plus-auth capacity and
   explicit-Unit/absent-input distinction; settle the marker representation here.
   Complete the method and custom-parameter overload matrix, including comma
   forms of bare statuses: the current facade implements only a DSL subset.
3. **Extract shared response-producing dispatch helpers.** Reuse the existing
   authentication route for challenges, scopes, step-up and body-read ordering.
   Replace the prototype's `Encoded : Output<Response>` bridge before generic
   production integrations depend on it: its `select` and `decoder` deliberately
   throw. Likewise, `DirectFailures<A>` exposes all error documentation but
   decodes only auth errors. Keep actual codecs available to examples and
   documentation, and make malformed-request selection a direct response path.
   Audit `Operation` consumers, `Given`, conditional responses, examples,
   OpenAPI and existing streaming adapters together; the bridge is not a
   general replacement for `Endpoint<I, E, O>`.
4. **Install the optional FIR diagnostic.** Register the new checker and its
   diagnostic container in the real plugin. Preserve capture/body/stream
   diagnostics and test source and compiled-library consumers. Retain the
   generic factory and receiver fixtures, and migrate the tested capacity message.
   Do not promise complete disjointness.
5. **Integrate generated clients as E3.** Register `ClientProvider` beside
   `PartsProvider`, migrate the type recognition from the same family metadata,
   and add generator snapshots plus misuse fixtures. Preserve public operations
   before `.with`, credential renewal and isolation, rejection of multiple
   credential types, and the construction-time check for distinct same-type
   security schemes. Keep endpoint-level clients usable without KSP.
6. **Migrate consumers and close the overlay.** Update the real sample,
   docs-samples, OAuth/OIDC signatures and issue 69 to the agreed design in
   buildable commits. Remove each corresponding overlay only after its production
   tests pass. Verify the clean checkout and all platforms. Streaming/assets
   remain E4; preserve the existing low-level APIs while their migration is
   still separate.

Steps 2 and 3 form one integration change if separating them would expose the
prototype bridge as a public contract. Every public API change must include its
affected callers in the same buildable commit. These are reviewable boundaries,
not instructions to make partial commits that fail to compile.

Same-module common KSP visibility remains a separate Toolchain integration
limitation. The working model/API control proves these signatures on JVM and
Wasm; it does not establish common generation in one module or impose a public
module split. Native runtime coverage of the new overlay remains a release check.
The root all-platform suite exercises production modules, not this overlay.
