# Direct E2 interpreter

Simon accepted **nine independent business errors plus authentication** on
2026-12-30. This is now the experiment's default. The [integration review](REVIEW.md)
records the checks. Simon approved the open Status direction; the
[typed response foundation](FIRST_MIGRATION.md) is implemented in the library. The requested
[Effect/http4s comparison](STATUS_COMPARISON.md) is complete. The [direct multi-error interpreter](LIBRARY_INTEGRATION.md) is integrated into the library builder.

This slice interprets zero through nine business errors directly through `Raise`
and `recover`, for both public and secured operations, with and without input.
Secured operations retain a separate authentication error. It keeps the agreed
comma/chained syntax and reusable descriptions. It changes only disposable
sources assembled by the runner. The library response-codec implementation is
separate from this historical overlay.

```sh
python3 -B experiments/night-tide/handlers/interpreter/run.py
```

The recorded runner evidence predates the library foundation change. These
overlays rewrite the old status and codec sources and have not been revalidated
against the new library; use the pre-foundation checkout for historical controls.

Use `--keep` to retain the project and its logs. Like the reusable control, this
depends on the shared Night Tide base, including files still untracked in this
checkout. It is not yet a standalone clean-checkout reproduction. The existing
two-module model/API layout keeps same-module KSP visibility separate from E2.

## Application boundary under review

[Contracts.kt](Contracts.kt) compiles this declaration. Explicit imports of
`http.direct.secured` and `http.direct.returns` select the experimental builder.
The broader [matrix](Matrix.kt) imports `http.direct.Endpoint` and
`http.direct.returns`; this keeps the public declaration spelling intact while
the original public builder remains available to the control tests.

```kotlin
val secure by Endpoint.secured(bearer).errors(Status.Unauthorized)
    .post { "secure-reused" / int("key") }.id("secureBooking")
    .errors(commonErrors).errors(expiredBooking)
    .returns(Status.NoContent)
```

The second fixture uses `.errors(missingHold, declinedHold, expiredBooking)`.
Both finish as
`DirectEndpoint<OfficeToken, InputPresent, Int, Status.Unauthorized, Status.NotFound, Declined, Expired, Status.NoContent>`.
The class name and internal representation are experimental.

The handler takes the authenticated principal and decoded input:

```kotlin
context(
    _: Raise<Status.Unauthorized>,
    _: Raise<Status.NotFound>,
    _: Raise<Declined>,
    _: Raise<Expired>,
)
suspend fun confirmBooking(buyer: String, key: Int): Status.NoContent

val route = Interpreted.secure.server(auth) { buyer, key ->
    confirmBooking(buyer, key)
}
```

The endpoint client and generated bound client's `secure` property both have
this compiled function type:

```kotlin
suspend context(
    Raise<Status.Unauthorized>,
    Raise<Status.NotFound>,
    Raise<Declined>,
    Raise<Expired>,
) (Int) -> Status.NoContent
```

Bind credentials with `Interpreted.client(http).with(OfficeToken("Ada"))` or a
provider lambda. The principal is a server argument; credentials belong to the
bound client. Recovering `Expired` alone leaves the other contexts required.

Kotlin currently rejects `.server(auth, ::confirmBooking)`: the reference tries
to bind the four contexts where it is created. The lambda above compiles. The
negative fixture records this limitation, alongside undeclared errors, wrong
success values, missing client contexts and use before credential binding.

## Zero errors and absent input

The matrix compiles all 16 combinations of public/secured, zero/one/two/three
business errors and present/absent input. [MatrixSignatures.kt](MatrixSignatures.kt)
assigns the generated properties to their precise function types in the consumer
module on JVM and Wasm JS. For no-input operations the client signatures are:

| Business errors | Public | Secured |
| --- | --- | --- |
| Zero | `suspend () -> O` | `suspend context(Raise<A>) () -> O` |
| One | `suspend context(Raise<X>) () -> O` | `suspend context(Raise<A>, Raise<X>) () -> O` |
| Two | `suspend context(Raise<X>, Raise<Y>) () -> O` | `suspend context(Raise<A>, Raise<X>, Raise<Y>) () -> O` |
| Three | `suspend context(Raise<X>, Raise<Y>, Raise<Z>) () -> O` | `suspend context(Raise<A>, Raise<X>, Raise<Y>, Raise<Z>) () -> O` |

A present input changes `()` to `(I)`. Public handlers have the same arguments
and contexts as their client; secured handlers additionally take the principal
first. There is no `Raise<Nothing>` in a zero-error public signature. A mixed
group exposes its public operations before credentials are bound and all
operations after `.with(...)`.

```kotlin
val health by Endpoint.get("health").returns(Status.NoContent)
val current by Endpoint.secured(bearer).errors(Status.Unauthorized)
    .get("current").errors(missingHold, declinedHold).returns(Status.NoContent)

health.server { Status.NoContent }
current.server(auth) { buyer -> /* use buyer and the declared Raise contexts */ Status.NoContent }
```

The first attempt overloaded `(Unit) -> O` and `() -> O` on the same endpoint
type. Kotlin found `.server { ... }` ambiguous: the lambda could ignore an
implicit argument. The experiment now carries an `InputPresent` or `InputAbsent`
type marker. Only one handler/client shape applies to each endpoint. `Unit` stays
inside the no-input wire bridge, while `Nothing` describes no declared errors.

Explicitly supplying `.parameters { fixed(Unit) }` marks
input as present, so the handler/client takes `Unit`. Leaving `.parameters` out
on a literal path takes no argument. The marker is experimental and can be
replaced without changing the agreed declaration spelling.

## Interpreter and evidence

[generate.py](generate.py) emits 20 endpoint families and 40 output/status
finishers in the disposable project. Each family has input-taking and no-input
server/client adapters. It stores each declared codec. Nested `recover` blocks encode
the matching error directly to a `Response`; they create no nested `Either`.
The client dispatches by declared status and raises the decoded value through
the matching context. Unexpected responses and ordinary exceptions still escape.

An internal `Secured<..., Response>` bridge reuses authentication, challenges,
scopes, step-up and credential providers. The runner temporarily exposes the
existing route/exchange helpers and adds adapters for malformed input,
documentation, group security and generated clients. These are integration
points to design before migration, not additional production APIs.
Public routes use the existing request matching, response boundary and transport
exchange. They finish multipart validation only after a successful handler,
before success encoding. [Direct.kt](Direct.kt) shares documentation and
malformed-input adapters across the families.

For a transformed example, the prototype takes the declared codec explicitly:
`.errorExample(declinedHold, Declined(Refusal.SoldOut), "sold")`. It checks codec
identity at run time. This selector is a choice to review, not agreed syntax.

Verified on 2026-12-30: **39 JVM tests passed** (21 controls, eight original
direct-interpreter tests, four matrix tests, five intermediate-arity tests and
one nine-error test). Festival compiled for Wasm JS,
including all generated-client signature assignments. All 19 direct negative
expressions, two composition expressions and 12/8 domain expressions were
rejected as expected. The separate root all-platform suite passed.

The matrix adds round trips for all 16 combinations, OpenAPI parity for all no-input variants,
mixed-group credential gating, a declared malformed-body response and an
explicit Unit input. It also checks zero-error no-input unexpected responses
and transport failures.

The initial 28-test run had **seven** executed direct tests and 21 controls:
JUnit had excluded the unexpected-status test because its expression body
inferred a non-Unit return. The test now explicitly returns Unit. The runner
also refuses JUnit's "will not be executed" warning so that omission cannot
silently count as a successful run again.

Retained coverage:

- Direct and tagged paths produce equal status, headers, body and
  OpenAPI, including malformed-input selection and transformed examples.
- Authentication, scope and step-up reject before body collection. Tests retain
  challenges, check generated client recovery, interleave two bound clients,
  refresh a credential provider and cancel an active call with cleanup.
- Festival compiled for Wasm JS, including the direct API fixture. This is
  compilation evidence, not a Wasm runtime test.
- Nineteen direct negative expressions cover undeclared errors at arities zero
  through three, wrong success values, missing/extra inputs, missing error contexts,
  credential binding and the named-context-reference limitation. The two
  composition expressions and 12/8 domain expressions remain in the runner.
- Root `./kotlin test` passed across its configured platforms. It does not run
  these overlays.

## Capacity and next slice

Run the interpreter and optional checker separately:

```sh
python3 -B experiments/night-tide/handlers/interpreter/run.py --keep
python3 -B experiments/night-tide/handlers/interpreter/checker.py --keep
```

Use `--max-errors 3` for the smaller control. The default checker verifies 22
named overlap diagnostics and four capacity diagnostics, then compiles accepted
consumers. Its layout table and capacity come from the interpreter generator.
The tenth business error is rejected with:

> This endpoint declares 10 independent business errors; the direct server/client adapters in this library support up to 9, plus authentication. Open an issue for higher arity support.

This is the capacity of the library overloads emitted by [generate.py](generate.py),
not a KSP limit. Endpoint-level server/client adapters work without KSP. The
optional bound-client generator delegates to those adapters and must support
every arity the core supports, without adding a separate restriction.

Kotlin also emits its ordinary overload error at the same finishing call.
Without the optional plugin, only that ordinary error appears. Unfinished
builders and reusable descriptions may contain more errors; the diagnostic
applies when finishing an HTTP contract. Authentication does not consume one
of the nine slots.

[IntermediateTest.kt](IntermediateTest.kt) round-trips success, every error and
auth failure for arities four through eight, each public/secured and with/without
input. These 20 endpoint shapes preserve JSON, fixed domain values and a response
header as well as status values. All precise generated client signatures also
compile on JVM and Wasm. Together with the original matrix and nine-error fixture,
every supported arity has runtime coverage of all four shapes.

The approved [typed response foundation](FIRST_MIGRATION.md) is now implemented.
Next integrate direct handlers and shared response dispatch into the real builder.
Streaming and assets remain separate work; common KSP visibility
remains a build-integration task rather than a gate on these experiments.
