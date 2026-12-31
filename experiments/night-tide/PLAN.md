# Night Tide handoff · E2 secured contracts

**E2 and E3 are integrated: independent-error endpoints and generated bound clients.**
Simon approved the open Status representation with custom singleton support on
2026-12-30. The requested [Effect/http4s comparison](handlers/interpreter/STATUS_COMPARISON.md)
is complete. The [library implementation](handlers/interpreter/FIRST_MIGRATION.md)
updates typed statuses, response codecs and callers directly, without compatibility
shims. The [library interpreter](handlers/interpreter/LIBRARY_INTEGRATION.md) now
uses the actual response codecs and shared authentication dispatch.

The approved scoped exchange API is integrated into the library, including `given`
adapters and FIR checks. `response.decode()` carries the independent error contexts,
so streamed business and authentication errors can be recovered and collected
inside the callback. Omitted input and explicit Unit retain their distinct call shapes.
The [scoped-response prototype](handlers/scoped/README.md) remains a frozen historical
control; current validation lives in the root library, compiler, engine and docs suites.

E3 registers `ClientProvider` alongside parts/cases generation. Finished builder
values in delegated groups become callable operation objects: `buyer.release(id)`
and `buyer.release.exchange(id) { response -> ... }`. Public and authenticated
views remain distinct, nested groups preserve that split, and suppliers run per
protected call. All core error arities, given fields, absent input and explicit
Unit are retained. The generated methods delegate to the library adapters.
Known streamed successes expose callback calls and exchanges, without a
value-returning invoke. Streamed errors are recovered through exchange.

Generator tests execute every status through all 60 arity/access/input shapes;
example misuse tests check the compiled generated API. Run
`python3 -B scripts/check-bound-clients.py` for real KSP output consumed by JVM,
Wasm and macOS modules, including streaming, cancellation and maximum arity.
This downstream-module probe keeps same-module KMP visibility separate; it does
not copy generated code into common sources. E4 streams/assets and the host track
remain separate work.

Simon decided on 2026-12-29 that Toolchain must not block this work. Keep
[single-module KSP visibility](#single-module-ksp-visibility) as a separate
build-integration limitation. The temporary model module is an experiment
control, not a required public API layout.

The latest slice is the [direct interpreter](handlers/interpreter/README.md):
zero through nine business errors, public and secured, with and without input,
interpreted through `Raise` and `recover` without nested result values. Secured
operations keep their authentication error. It preserves the tagged control's
wire contracts and [reusable descriptions](handlers/reusable/README.md).
Simon accepted `.errors(x, y)` and `.errors(x).errors(y)`, including reusable
descriptions; `.and` is removed. Handler and generated client signatures are
compiled and ready for review. A named handler with error contexts needs a lambda adapter:
Kotlin tries to bind contexts at a direct function reference. Simon accepted
**nine independent business errors plus authentication** on 2026-12-30. This is
now the default; `--max-errors 3` retains the smaller control. The matrix compiles
the precise generated signatures and distinguishes absent input to avoid
ambiguous no-argument lambdas. Explicit
`.parameters { fixed(Unit) }` retains a Unit argument.
The [new review](handlers/interpreter/REVIEW.md) adapts FIR to the generated
layouts, generic factory results and server/client bindings. Every arity now has
JVM round trips for public/secured and input/no-input calls, plus precise Wasm
client signatures. The tenth-error diagnostic names the limit and says to open
an issue for higher arity support. Kotlin also emits its ordinary overload error.
The limit belongs to the pre-generated core library adapters, not KSP. Bound-client
generation must support every core arity without a separate restriction.
The approved [typed response foundation](handlers/interpreter/FIRST_MIGRATION.md) is implemented.
The library interpreter replaces the prototype response-codec bridge. The historical
overlay below records the design experiments; use the root library suites for current validation.

The [domain mapping decisions](#domain-mappings) are recorded in `4e09589`.
Keep typed `case(status)`, use `fixed(value)` for standalone mappings and
preserve the short generated object syntax. Leave `noContent()` and
`asValue` out. The handler signatures and first migration direction are approved.

## Establish the checkout first

1. Read [AGENTS.md](../../AGENTS.md), the [roadmap](../../PLAN.md#server-applications)
   and [issue 69](../../issues/69-http-app.md). Run `git status --short` and
   `git log -3 --oneline`. The last domain experiment used `4e09589` **plus
   local changes**. A fresh checkout of that commit lacks the untracked
   Night Tide base, including [run.py](run.py), [the telemetry patch](http/telemetry.patch)
   and [the plain runner](handlers/plain/run.py). Preserve the shared
   working tree and other contributors' edits.
2. Check [EndpointBuilder.kt](../../http/src/EndpointBuilder.kt),
   [Group.kt](../../http/src/Group.kt), [Path.kt](../../http/src/Path.kt),
   [Output.kt](../../http/src/Output.kt) and the [builder tests](../../http/test/EndpointBuilderTest.kt).
   E1 keeps the original meaning of `Path<F>`. Public endpoints, optional
   delegation for operation IDs, explicit `.id(...)` and nested groups are the
   baseline. Check the actual diff before declaring anything merged.
3. Start with [Model.kt](handlers/domain/Model.kt), [Domain.kt](handlers/domain/Domain.kt),
   [Mapping.kt](handlers/domain/Mapping.kt) and [DomainTest.kt](handlers/domain/DomainTest.kt).
   The files under
   [festival](festival/src/Storefront.kt) and the handler section in issue 69
   show **earlier alternatives**. The latest client, checkout function and
   handler signatures are assembled by the runners in disposable projects.

From the repository root, with the Kotlin toolchain, Python 3 and `patch` available, run

```sh
python3 -B experiments/night-tide/handlers/domain/run.py
```

The [domain runner](handlers/domain/run.py) assembles the earlier experiments,
executes the JVM tests including two Festival loopbacks, builds Festival
for Wasm JS and checks the negative fixtures with and without the competing
generic overload. It deletes its temporary project on exit. The separate
[composition runner](handlers/composition/run.py) exercises mixed errors
and FIR overlap diagnostics using the earlier Unit success model.

### Verification at handoff

| Check | Result |
| --- | --- |
| Fresh composition runner | 14 JVM tests passed, including login, concurrent buyers and the two deliberate misrouting reproductions |
| [FIR consumer](handlers/composition/checker.py) | 11 expected overlap diagnostics with no other errors in the fixture |
| [Plain consumer](handlers/plain/Checks.kt) | 14 expected errors and four accepted examples |
| [Success comparison](handlers/success/run.py) | Eight JVM tests passed per variant. Verified nine expected compiler errors with typed shorthand and twelve with typed cases |
| Kotlin/Wasm JS | `./kotlin build -m festival -p wasmJs` passed in the temporary composition and typed case projects before inserting Checks.kt. Compile only |
| [Domain comparison](handlers/domain/run.py) | 12 JVM tests passed including Festival. Festival compiled for Wasm JS. The compiler rejected 12 expressions without the generic value overload and eight with it |
| [Reusable comparison](handlers/reusable/README.md) | Flat: 18 JVM tests. Reusable: 21. Both compiled Festival for Wasm JS and rejected two composition expressions plus the 12/8 domain fixtures. Agreed comma/chained syntax. Root all-platform rerun passed after an intermittent Netty certificate test failure; details in the comparison README |
| [Direct interpreter](handlers/interpreter/README.md) | 2026-12-30: 33 JVM tests; Festival Wasm JS compilation with precise client signatures; 19 direct negative expressions plus two composition and 12/8 domain expressions. Root all-platform suite passed separately. All 16 arity/security/input combinations covered. Initial 28-test run had seven executed direct tests; the omitted unexpected-status test now returns Unit so JUnit executes it |
| [FIR and capacity review](handlers/interpreter/REVIEW.md) | Nine-error candidate: 34 JVM tests and Wasm signatures, tenth-error rejection, existing negative fixtures. New FIR: 20 expected diagnostics at three errors, 22 at nine, and accepted consumers compile. Corpus: 100,980 operations in 2,528 documents; capacity proposal and production integration order recorded. Root all-platform suite passed separately |
| [Accepted nine-plus-auth capacity](handlers/interpreter/README.md#capacity-and-next-slice) | 2026-12-30: 39 JVM tests with none skipped; every arity 0–9 has all four security/input shapes. Arity 4–8 fixtures preserve JSON, fixed domain values and a response header. JVM/Wasm precise signatures; 22 overlap diagnostics; four capacity diagnostics with issue invitation; accepted consumers compile. Tenth rejection without plugin and existing negative checks pass. Root all-platform suite passed separately. First production step documented for review |
| [Library typed response foundation](handlers/interpreter/FIRST_MIGRATION.md) | 2026-12-30: typed status objects, custom singleton recovery, `StatusCase<S>`, checked `fixed(value)`, generator/body-check adaptations and all affected callers. Final root all-platform suite passed in both the shared checkout and an isolated `46f540d` archive plus only this patch. Concurrent E1 work stays separate. Historical overlays were not rerun; direct interpreter integration is next. |
| Root `./kotlin test` | Passed on `4e09589` plus local changes. The root suite does not run Night Tide |

### Single-module KSP visibility

**Investigation, 2026-12-29.** The two-module domain runner passed again:
12 JVM tests, Festival Wasm compilation, and 12/8 rejected expressions.
A fresh single-module build reproduced the unresolved constructor on JVM
and Wasm JS. Both platforms emitted byte-identical API sources, including
`unknownHold: http.StatusCase<*>` and the `only(unknownHold, Case0)` body.
The JVM compiler arguments assign `api/src/Domain.kt` to `common` and
`CasesOfBookingError.kt` to `jvm`, with `jvm:common` refinement. Common
cannot depend on declarations in that platform fragment.

This matches the [Toolchain's documented KSP limitation](https://kotlin-toolchain.org/latest/user-guide/builtin-tech/ksp/#multiplatform-support):
processing runs separately per platform and its output is unavailable to
common and intermediate sources. Changing the generated signature or adding
an import cannot correct this source-set boundary.

Run the repeatable probe:

```sh
python3 -B experiments/night-tide/handlers/domain/visibility.py --keep
```

It retains a temporary project and failure logs, checks both expected build
failures and the generated signature, and compares all API output byte for
byte. As a **diagnostic control only**, it copies that output into the same
module's common sources, disables that module's KSP and deletes its build
directory before running the JVM tests, Festival Wasm build and negative
fixtures. It does not handwrite the constructor or change production modules.
Omit `--keep` to remove the temporary project afterwards. The clean common-source
control passed all 12 JVM tests, Festival Wasm compilation and the 12/8 negative
expressions, including the reusable helper below.

The next build-integration task is to arrange common generation before
compiling a consumer, or assess a build that supports that wiring. Do not
present the staged control as native same-module KSP support, and do not
turn the model-module control into a required public API layout.

The domain fixture also exercises a reusable helper with an explicit narrow
return type:

```kotlin
private inline fun <reified S : Status> describedStatus(status: S, text: String): StatusCase<S> =
    case(status).description(text)
```

Its generated object branch retains the description and rejects payload cases
as before. `Case<S>` would lose the bare-status guarantee needed by that branch.

#### Original direct reproduction

The passing experiment generates the sealed constructor in `model` and
consumes it from `api`. To reproduce the failure, run the following from
the repository root. It moves only the temporary copy of the model into
`api`, restores the direct HTTP dependency and prints the scratch path.
Keep that path for the generated sources and subsequent builds.

```sh
python3 -B - <<'PY'
from pathlib import Path
import runpy, subprocess, tempfile
probe = runpy.run_path("experiments/night-tide/handlers/domain/run.py")
root = Path(tempfile.mkdtemp(prefix="night-tide-ksp-"))
print(root, flush=True)
probe["prepare"](root)
(root / "model/src/Model.kt").rename(root / "api/src/Model.kt")
probe["edit"](root / "api/module.yaml", ("../model: exported", "../http: exported"))
probe["edit"](root / "project.yaml", ("  - model\n", ""))
subprocess.run(["./kotlin", "build", "-m", "api", "-p", "jvm"], cwd=root, check=True)
PY
```

On `4e09589` the build exits 1 with `Unresolved reference 'BookingError'`
at `api/src/Domain.kt:7:27` on `Cases.BookingError(...)`. A secondary
`errors(status: Int)` diagnostic follows. Running
`./kotlin build -m api -p wasmJs` from the printed directory fails at the
same call. KSP emitted the extension for both targets. Inspect
`build/generated/api/<target>/src/ksp/kotlin/tickets/CasesOfBookingError.kt`
with `<target>` set to `jvm` or `wasmJs`. Check which source sets the compiler
sees and compare the emitted signature with the temporary project's
`http-ksp/src/PartsProcessor.kt`. The [runner](handlers/domain/run.py) adapts
[PartsProcessor.sum](../../http-ksp/src/PartsProcessor.kt) to accept
`StatusCase<*>`. The source-fragment cause is established above. Keep the two-module setup as a control.

The success criterion is a fresh single-module build that resolves the
generated constructor in common code on JVM and Wasm JS. In the scratch
directory run `./kotlin test -m night -p jvm` and
`./kotlin build -m festival -p wasmJs`. Preserve the object and JSON round
trips, OpenAPI descriptions and the [compile failures](handlers/domain/Checks.kt).
This criterion remains open independently of the [ordered work](#ordered-work-and-exit-criteria);
it no longer blocks composition or interpreter experiments.

For comparison use `python3 -B experiments/night-tide/handlers/run.py open`
for role-aware handlers and status checks, `wrapped` or `callback` for the
[access alternatives](handlers/denied/README.md), or
`python3 -B experiments/night-tide/handlers/plain/run.py` for the previous
two-status experiment. [Night Tide's README](README.md) covers the browser
demo, baseline tests and older source overlays. The suites have different
fixtures. Their pass counts are not competing scores.

## Direction Simon accepted for exploration

- One endpoint value for handlers, clients, examples and OpenAPI. Grouping and
  KSP are optional. Preserve flat calls and named groups. Do not revive rich
  errors, a client session wrapper, `SecuredError` or a custom request scope.
- Try **plain Arrow Raise per error type**. A handler may raise a declared
  authentication error. The verifier still runs first. Keep authentication
  separate in the HTTP contract for challenges, scopes, step-up and docs.
  A public endpoint declaring a 401 does not become secured.
- Purposeful widening is valid. `Raise<Status>` can receive several declared
  statuses. It can also recover an upstream 401, which must be intentional.
  An undeclared response still throws `UnexpectedStatus`. Transport exceptions
  and cancellation escape. No automatic catch-all or implicit success.
- Keep the public path free of `Either`. The comparison harness still uses a
  nested tagged representation in [Choices.kt](handlers/status/Choices.kt)
  and [SecuredDsl.kt](http/SecuredDsl.kt). This is an experimental shortcut.
  Replace it before migration. Use inline recovery and typed codec selection.
- No JVM metadata dependency or global registry of application statuses.
  The [status experiment](handlers/status/README.md) covers numeric equality,
  cached lookup, custom reason phrases, subclass opt-in, the checker, Netty
  and JMH. A custom object is recovered from the endpoint's case. Looking up
  its number returns the canonical numeric value. The domain probe can
  represent a numeric status using `case(Status(299), fixed(Released))`.
  The singleton checker is optional. Without it
  a variable class can pass assembly and a different instance fails on write.
  Adopting open Status still changes the root value-class design.

## The candidate and its limits

```kotlin
val confirm by Endpoint.secured(bearer).errors(Status.Unauthorized)
    .post { "mixed" / int("key") }
    .errors(Status.NotFound)
    .errors(case(Status.Conflict, json<Refusal>()).description("Seat unavailable"))
    .errors(case(Status.Gone, fixed(Expired)))
    .returns(Status.NoContent)
```

The generated operation takes an integer and needs four contexts, one each
for `Status.Unauthorized`, `Status.NotFound`, `Refusal` and `Expired`.
The handler sees the principal and key. A missing credential never enters the
handler. A handler-raised 401 still receives the Bearer challenge. Scope and
step-up coverage must be repeated before release.

```kotlin
context(_: Raise<Unauthorized>, _: Raise<Missing>)
private suspend fun OfficeClient.checkout(key: Int): Confirmation =
    attempt(
        { Confirmation(holds.confirm(key), false) },
        { _: Expired -> Confirmation(account().ticket, true) },
    )
```

Here the storefront uses domain values. The caller chooses which errors to
recover. Unhandled types remain required. Reversing callback order is valid.
[Recovery generation](handlers/status/recovery.py) covers one through nine
callbacks. This number is independent of endpoint arity.

**Why Unit and B both appear.** The composition probe decodes a fixed empty success as
`Unit`. In `attempt({ confirm(key) }, { s: Status -> s.code })`, Kotlin infers
`Any` from Unit and Int. Changing a type parameter's name cannot convert
success. Map success inside the block, or use the tested Arrow operation

```kotlin
val code: Int = fold(
    block = { client.confirm(key) },
    recover = { s: Status -> s.code },
    transform = { _: Unit -> Status.NoContent.code },
)
```

This uses [Orders.confirm](handlers/plain/Contracts.kt), whose only success
is 204 and whose failures are both statuses. A fixed 204 cannot reconstruct
multiple success codes. The typed variant below lets the caller read
`.code` directly on a recovered status.

**Chaining.** [More.kt](handlers/composition/More.kt) stores each full output
and checks duplicate wire statuses when appended. The final contract checks
overlap with authentication and success. Single additions can be repeated,
but only two and three operation errors have finishers. The existing comma
form works for status pairs and triples. Separate public and secured routes
round-trip the mixed example in different orders, retaining JSON, status and
OpenAPI description. The prototype does not cover every comma/chain mixture,
examples after chaining, streaming, or every no-input and reference overload.

## Domain mappings

**Decided with Simon.** Keep `case(status)` typed for successes and errors.
Use `.returns(Status.NoContent)` and drop `noContent()`. The previous
comparison below retains the shortcut only to reproduce both historical variants.

Run `python3 -B experiments/night-tide/handlers/domain/run.py` from this
working tree. The untracked Night Tide base is still required. Its
`http/telemetry.patch` now matches the response trailer cleanup in `719a704`.
The runner builds a temporary project and leaves the actual modules alone.

**Preferred mapping.** Use [fixed(value)](handlers/domain/Mapping.kt) as
the second argument of `case` for a domain value with no wire fields.
This keeps the existing `Part<A, Anywhere>` and `Case<A>` signatures.
The experiment removes `asValue`. A response carrying headers or a body
uses the existing two-way `transform` to preserve its codec.

```kotlin
val denied = case(Status.Unauthorized, fixed(Unauthorized))
val missing = case(Status.NotFound, fixed(Missing))
val expired = case(Status.Conflict, fixed(Expired))
val released = case(Status.NoContent, fixed(Released))
```

In the [sealed example](handlers/domain/Domain.kt) the generated constructor
already knows the object. Its generated-only helper `only` attaches
`fixed(value)` and keeps the description. A data variant still needs its
own codec. Keep `StatusCase<S>` for the object parameter because it
guarantees the case has no wire fields, including after `description`.
Even a `Case<Status.NotFound>` can carry a header through `transform`.
The compiler rejects that case where the generator needs a bare status.

```kotlin
val bookingErrors = Cases.BookingError(
    unknownHold = case(Status.NotFound).description("Unknown hold"),
    rejected = case(Status.Conflict, json<BookingError.Rejected>()),
)
```

- [Round trips](handlers/domain/DomainTest.kt) cover a 204 decoded as
  `Released`, a 404 object, a 409 JSON value, descriptions, a header and
  a numeric status. A fixed value is checked for equality at write time.
  Kotlin only knows the enum type, so returning another entry fails at
  runtime. For compile-time distinctions use separate objects in a sealed
  hierarchy. Use a codec for variable data.
- The [generic overload](handlers/domain/Overload.kt) makes
  `case(Status.NotFound, Missing)` work. It also accepts a raw string,
  a nested case and a query part passed by name as `value`. A positional
  query part still fails. See the [compiler comparison](handlers/domain/Checks.kt).
- The probe uses `fixed(value)` for dynamic codes. It also permits explicit
  `fixed(Unit)` so the earlier forwarding control still runs. The dedicated
  `empty` function is internal for WebSocket defaults. OAuth revocation and
  OIDC user info use typed statuses. These are exploratory choices.
- With the current KMP build, KSP emits the sum constructor into a platform
  fragment, which common API code in the same module cannot access. A separate [model](handlers/domain/Model.kt)
  module works on JVM and Wasm JS. The source-fragment limitation is established
  above; common-generation integration remains open. No module split has been
  chosen for the user-facing design.

## Typed case comparison

Run `python3 -B experiments/night-tide/handlers/success/run.py` from the same
working tree. The [runner](handlers/success/run.py) builds two variants of the
composition experiment in a disposable project. Both use the existing exact
status codec for `.returns(Status.NoContent)`. No new FIR rule runs here.

| Declaration | Typed shorthand only | Typed cases too |
| --- | --- | --- |
| `.returns(Status.NoContent)` | `Status.NoContent` | `Status.NoContent` |
| `.returns(case(Status.NoContent).description("Released"))` | `Unit` | `Status.NoContent` |
| `.returns(noContent())` | `Unit` | `Status.NoContent` |
| `.errors(case(Status.NotFound))` | `Raise<Unit>` | `Raise<Status.NotFound>` |
| `.returns(case(Status.NoContent, Header.string("ETag")))` | `String` | `String` |

The second variant established the chosen behaviour. A description preserves the result
type. The box office adds `Status.NoContent` after the call to
`inventory.release(subject, key)`. The storefront already forwards the
generated client result and needs no change. Consumers can ignore a success
or use the actual value, as in the [round trips](handlers/success/SuccessTest.kt).

```kotlin
val status = attempt({ client.confirm(key) }, { s: Status -> s })
val code: Int = status.code
```

Changing only the error callback to `s.code` still infers `Any`. Kotlin
also discards a final `Status.Conflict` expression in a Unit handler and
the server sends 204. The [compiler checks](handlers/success/Checks.kt)
require a typed handler to reject that expression, a bare Unit and a
forwarded 202. An undeclared 202 received over HTTP throws `UnexpectedStatus`.

The second variant calls the low-level Unit factory `empty(status)` to
measure the migration cost. The [control](handlers/success/Forward.kt)
calls it `unitCase` across both runs. WebSocket defaults, conditional
responses, OAuth revocation, OIDC user info and domain transforms use
such a codec in this earlier overlay.
An ordinary `Output<Unit>` can already travel through a generic builder.
Rejecting one call spelling cannot enforce a general rule about Unit.

### Forwarding between contracts

Read [DistinctTest](handlers/composition/MixedTest.kt) before extending the
checker. One upstream error `case(Status.Unauthorized)` and one downstream
error `case(Status.NotFound)` both use Unit. A direct proxy call compiles
and emits **404 for an upstream 401**. Neither endpoint has duplicate error
types. The test records the defect deliberately. Do not interpret a green
test as an endorsement of this behaviour. The success runner repeats this
with a generated client and a generic endpoint factory. The typed version
rejects the mismatched call through both client forms and a helper. Matching
types preserve 401. To translate it explicitly inside a 404 handler, use

```kotlin
attempt({ client.typed() }, { _: Status.Unauthorized -> raise(Status.NotFound) })
```

Two different domain objects also force a mapping. Giving the same domain
object different wire codes still translates implicitly. Arrow sees the
domain type in both places. No endpoint-local overlap check can distinguish
intent in that example.

There are three different questions.

| Question | Current evidence | Next action |
| --- | --- | --- |
| Can a response be decoded unambiguously? | The same wire status twice is rejected at run time, including nonadjacent alternatives. | Preserve across auth, operation, success, descriptions and composed outputs. |
| Can one declaration supply independent Raise contexts? | The [direct FIR probe](handlers/interpreter/Overlap.kt) expands aliases and compares error slots at resolved factory results and server/client bindings. It also checks two explicitly nullable types. Diagnostics name both types and error positions. The capacity diagnostic reports a tenth business error and invites an issue for higher arity. | Review the optional diagnostic's limits and test compiled-library consumers during production integration. |
| Does forwarding between declarations preserve meaning? | Distinct types force an explicit mapping. Shared Unit or a shared domain type permits translation. | Prefer exact status types. Preserve deliberate domain mapping and broad recovery. |

[Compiler fixtures](handlers/composition/OverlapProbe.kt) reject equal types,
aliases, parent/child in both orders, covariance, star projections, nullable
and non-null versions of the same type, broad status types and hidden
auth/business collisions. They accept sibling objects, invariant boxes and
different list element types. Two unrelated interfaces may have a common
implementor. The earlier composition check accepted unrelated nullable pairs
and generic factories whose substitutions merge error types. The new
[direct fixtures](handlers/interpreter/OverlapProbe.kt) reject both, and check
server/client bindings of supplied endpoint values. Unrelated interfaces and
other shared-value cases remain possible. This is an optional diagnostic for
known endpoint layouts, not a proof of disjointness. It adds no runtime
protection to consumers without the plugin.

### Ordered work and exit criteria

1. **Domain values.** Same-module KMP generation remains a separate build task,
   not a gate on E2 (Simon, 2026-12-29). Use the passing two-module control.
   Preserve the concise generated object branch and explicit `fixed(value)`
   for standalone mappings. Check how a reusable helper can keep the
   more specific `StatusCase` type for a generated object branch.
2. **Composition.** Compare a generated flat set of finishers against a
   reusable typed error description. Preserve codecs, declaration order,
   transformed examples, operation IDs, malformed-input selection and
   status uniqueness. Test combining a reusable prefix and a local error.
   Measure overload count, build times and diagnostics before committing
   to any public arity. Do not claim arbitrary finished chains yet.
3. **Interpreter.** Remove the experimental nested result values. Compare
   emitted server, client and OpenAPI contracts for 0, 1, 2, 3 and the
   chosen maximum. Verify typed references, no-input calls with `Nothing` errors, KMP,
   negative fixtures, cancellation and credential isolation. Settle the
   handler signatures with Simon before changing `http`. The zero-through-nine
   [direct slice](handlers/interpreter/README.md) covers public and secured
   operations, with and without input, at every arity. The accepted nine-plus-auth
   capacity and its diagnostic are in the [integration review](handlers/interpreter/REVIEW.md).
   The [typed response foundation](handlers/interpreter/FIRST_MIGRATION.md) is implemented.
   The interpreter and generated bound clients are integrated. Explicit Unit input retains an argument; absent input does not.
   Named references with error contexts currently fail; a typed lambda adapter works.
4. **Library integration.** Reconcile the handler section in issue 69, preserve the
   full sample and check a clean checkout. Land E2 in small tested commits.
   Follow E3 for generated clients and E4 for streams and assets. Keep
   H1–H4 and I1–I3 in [issue 69](../../issues/69-http-app.md#host-track).
   Applications own supervised workers and release them before resources.
   Keep the engine replaceable, session stores explicit, observability
   optional and route tests independent of real sockets. See issues 59–68
   for the separate middleware and outbound-client work.
5. Before each commit run the root suite following AGENTS.md. Run the
   experiment separately. A green root build does not exercise overlays.
   Never push. Leave roadmap boxes open until the corresponding work lands.

## Source comparisons

- Arrow [fold](https://apidocs.arrow-kt.io/arrow-core/arrow.core.raise/fold.html)
  separates recovery and success transformation. Local source at
  `research-frameworks/arrow/arrow-libs/core/arrow-core/src/commonMain/kotlin/arrow/core/raise/Fold.kt`,
  revision `4c85819`, lines 106–120.
- [Tapir](https://tapir.softwaremill.com/en/latest/endpoint/oneof.html)
  supports adding one or several alternatives under a common error type.
  See `research-frameworks/tapir/core/src/main/scala/sttp/tapir/Endpoint.scala`,
  revision `fea785d5f`, lines 194–243, for `errorOutVariant` and `errorOutVariants`.
- [ZIO HTTP](https://ziohttp.com/reference/endpoint/) composes one error
  codec per `outError` call or variants of a parent via `outErrors`. See
  `research-frameworks/zio-http/zio-http/shared/src/main/scala/zio/http/endpoint/Endpoint.scala`,
  revision `6b9359c`, lines 1126–1178. These are precedents for the DSL.
  Kotlin still needs a representation that preserves each Raise context.
