# E2 handler and status comparison

Run `python3 experiments/night-tide/handlers/run.py` from the repository root.
Pass `narrow`, `unified`, `named`, `roles`, `open`, `wrapped` or `callback` to run a single variant. Each builds a
disposable [Night Tide](../README.md), runs the JVM tests and compiles the
[handler](Boundary.kt) and [error](Errors.kt) fixtures against that API.
The runner checks the actual set of rejected lines, including unexpected
failures on positive calls. No public API has been selected.

| Kotlin 2.5 JVM variant | Tests passed | Calls accepted | Calls rejected |
| --- | ---: | ---: | ---: |
| Narrow, verifier opt-in and HttpError | 28 | 9 | 20 |
| Unified, contextual handler and HttpError | 28 | 10 | 19 |
| Named, contextual handler and singleton Status | 28 | 10 | 19 |
| Roles, access context and HttpError | 30 | 9 | 20 |
| Open Status with access context and callback recovery | 51 | 20 | 38 |
| Wrapped authentication rejection | 53 | 24 | 40 |
| Separate access with a named denial callback | 54 | 23 | 41 |

The first three suites include a [reproduction of wrong HTTP responses](CollisionTest.kt).
The last four check [correct routing and an explicit conversion](RoleTest.kt).
The open suite also deliberately reproduces a 409 becoming a 404 with
[unlabelled Unit errors](status/RecoveryTest.kt).
The open variant also checks [custom statuses](Custom.kt) and
[status alternatives](Alternatives.kt) and [callback recovery](Recoveries.kt), plus 21 additional diagnostics in a separate compiler plugin consumer.
The [access comparison](denied/README.md) shows why the wrapped variant
returns 204 for an upstream 401 inside a generic business fallback.
See [status experiments and benchmarks](status/README.md).
The totals alone cannot tell these designs apart.

The separate [plain Raise experiment](plain/README.md) removes all three
roles and compares chained status declarations with comma-separated ones.
It includes the storefront and its own compiler fixtures.

## Why two ordinary Raise arguments are fragile

Consider an upstream operation with empty 401 and 404 responses. Its client
requires two arguments of type `Raise<Unit>`. The proxy has a typed
`Unauthorized` access failure and a bodyless 404 represented by `Unit`.

```kotlin
val upstream = units.client(http)
val proxy = other.server(auth) { _, key -> upstream(key) }
```

Kotlin can use the proxy's single `Raise<Unit>` for **both** arguments.
An upstream 401 then becomes a 404. This happens with an ordinary narrow
handler and with two contextual raises. The same issue arises with an
access-only client requiring just one `Raise<Unit>` inside a handler whose
only `Unit` error is local. Merely requiring distinct types on each endpoint
doesn't prevent a match across roles.

Two other cases matter. If both contexts fit the same request at equal
priority, Kotlin reports ambiguity. `Raise` is contravariant, so this also
happens with a subtype and its parent. And a contextual helper can capture
an enclosing `either` at registration. A separate probe invoking the handler
after that scope ended threw `RaiseLeakedException`. Keep route factories
outside unrelated error scopes. This experiment provides no lifetime proof.

## A role for the access failure

The [roles patch](roles.patch) changes **both** the handler and the client.
The [Access](Access.kt) context contains the failure continuation. It doesn't
implement `Raise` or expose the continuation to a separate consumer module.

```kotlin
// Handler
suspend context(Access<A>) Raise<E>.(P, I) -> O

// Client
suspend context(Access<A>, Raise<E>) (I) -> O
```

The [storefront](../festival/src/Storefront.kt) can drop the verifier opt-in.
The [office](../festival/src/BoxOffice.kt) can still call domain code that
requires only `Raise<Missing>`.

```kotlin
val buyers = sessions.authentication(Unauthorized)

release.server(buyers) { buyer, key ->
    office.with(buyer.token).holds.release(key)
}
```

| Call in an ordinary release handler | Narrow | Unified / named | Roles |
| --- | --- | --- | --- |
| `raise(Missing)` | Yes | Yes | Yes |
| `raise(Unauthorized)` | No | Yes | No |
| `client.holds.release(key)` | No | Yes | Yes |
| `client.holds.confirm(key)` with extra `Expired` | No | No | No |
| `Raise<Missing>::release` as a reference | Yes | No | Yes |
| Upstream access `Unit` can silently use local `Unit` | Yes | Yes | No |

Narrow has a separate `.propagateAccessErrors()` opt-in. The [unified
patch](unified.patch) gives every handler two raises. Roles allows a matching
upstream client in every authenticated handler, so it deliberately relaxes
one restriction of narrow. It rejects the mismatched client until we specify
a mapping, e.g. `source.client(http) { Unauthorized }`. The access context
distinguishes roles, not two authentication providers with the same error type.

### Costs of the roles prototype

* A standalone caller must supply access explicitly. The experiment uses
  `eitherAccess { client.holds.release.attempt(key) }` for a typed
  `Either<Unauthorized, Either<Missing, Unit>>`. A public route that already
  has a matching business error uses `context(Access(this)) { client.account() }`.
  This conversion is explicit because it crosses roles.
* A helper like `checkout` now takes `context(_: Access<Unauthorized>, _: Raise<Missing>)`.
  Plain domain functions keep using Arrow. The extra `OperationHandler` fun
  interface supports narrow references on routes with input. Two equally
  ranked function overloads made ordinary lambdas ambiguous in a separate probe.
* A full three-way call uses `Access<A>`, `Shared<S>` and `Local<E>`.
  The latter two delegate to Arrow so ordinary domain helpers still work.
  Calling `attempt` supplies the local role explicitly and leaves the shared
  failure in the caller's `Raise<S>`. A direct `raise(Unit)` in a handler
  with **two business** `Unit` roles still needs explicit disambiguation.
  Three-way proxying itself works with all three types equal. These wrappers
  add API surface and potential allocations. No throughput benchmark was run.
* Even an isolated handler can't prove effects are used. Kotlin can discard
  an expression in a `Unit` lambda. See [the success test](SuccessTest.kt).

## How a status becomes a type

Today [Status](../../../http/src/Status.kt) is an inline integer.
`val NotFound: Status = Status(404)` introduces a property. Its static type
is identical to that of `Unauthorized`. The compiler never compares codes
to pick a `Raise`.

The [HttpError prototype](HttpError.kt) keeps the integer and declares
a separate **object** for each error. An object declaration introduces a
type and its only instance. Each singleton is also an `Output` for exactly
itself, backed by an empty response case. No new builder overload is needed.

```kotlin
import http.HttpError.Unauthorized
import http.HttpError.NotFound

val release = Endpoint.secured(bearer).errors(Unauthorized)
    .post { "api" / int("key") }.errors(NotFound).returns(Status.NoContent)

// Checked after inference, so the annotation cannot drive overload selection.
val proof: AuthenticatedEndpoint<OfficeToken, Int, Unauthorized, NotFound, Unit> = release
```

Both `raise(Conflict)` and `raise(Status(404))` are rejected. The decoder
chooses the case by the actual response code and returns the singleton.
Use a domain type for a particular reason, e.g. `Expired`. Two different
reasons with the same empty wire status still can't be decoded independently.

The [named variant](named.py) instead replaces the inline class and generates
all named objects. The important parts of this alternative are shown below.

```kotlin
sealed class Status private constructor(val code: Int) {
    sealed class Named<S : Named<S>> protected constructor(code: Int) : Status(code)
    object Unauthorized : Named<Unauthorized>(401)
    object NotFound : Named<NotFound>(404)
    // The full version also has a factory for known and custom numeric codes.
}

// On an error builder
fun <S : Status.Named<S>> errors(status: S) = errors(case(status, constant(status)))
```

Now `.errors(Status.NotFound)` infers the type `Status.NotFound`.
A widened `val raw: Status = Status.NotFound` or a numeric `Status(404)`
has only type `Status`. In this variant `.errors(raw)` still selects the
old Unit overload. Widening therefore changes the contract. A mutable
`var status = Status.Unauthorized` also needs an explicit `: Status`
before it can be reassigned to another code. JVM `javap -p` on
`http.Response` showed a field change from `int` to `http.Status`.

A separate JVM probe with an invariant generic inline `Status<S>` preserved
the primitive field. It required `Status<*>` at general use sites and
`Status<Status.NotFoundCode>` for an exact 404. Using a typealias for the
star projection broke the nested `Status.Kind` type. The marker also erases
at runtime. `filterIsInstance<Status<Status.NotFoundCode>>()` accepted a 401
without a compiler warning. Nominal objects avoid that particular problem.

## Open Status without Named

Run `python3 experiments/night-tide/handlers/run.py open` for the
[open variant](open_status.py) combined with `Access`. The built-in
objects extend `Status` directly. The protected constructor permits a
consumer in another module to do exactly the same.

```kotlin
@OptIn(CustomStatusCode::class)
object QuotaExceeded : Status(460, "Quota Exceeded")

val release = Endpoint.secured(bearer).errors(Status.Unauthorized)
    .post { "api" / int("key") }.errors(QuotaExceeded).returns(Status.NoContent)

// The inferred business error type is QuotaExceeded.
release.server(auth) { _, _ -> raise(QuotaExceeded) }
```

[The round trip](OpenStatusTest.kt) sends a number through a transport
that reconstructs `Status(460)`. The client matches the code and returns
the object captured in the endpoint description. A global registry of
user objects is unnecessary. The same code can have different names in
different applications. Equality and hashing use the numeric code, so
declaring two alternatives with the same code is rejected. Two distinct
objects with that code have distinct Kotlin types.

The new single overload is `inline fun <reified S : Status> errors(status: S)`.
In a separate Kotlin 2.5 probe the old non-generic `errors(Status)` won
over `errors<S : Status>(S)` even for a singleton argument. Removing it
changes an existing E1 contract. Code that needs Unit uses
`.errors(case(Status.NotFound))`, also the path for dynamic codes such
as `.errors(case(Status(code)))`.

The [multi-status prototype](status/README.md#choosing-an-error-to-recover)
treats two or three singleton statuses as peers. Each gets its own Arrow
context. A generated client can be used in a handler whose declarations
use a different order. Explicit output pairs retain the `Shared` and
`Local` behaviour described above.

A generic bound cannot demand that the argument be a Kotlin object.
The prototype checks for widening during endpoint assembly. Otherwise
`val s: Status = Status.NotFound` would let `.errors(s)` admit a 409 in
a 404 handler. An open subclass can also take a variable code. Two
instances of that class can have different codes, so the encoder checks
identity with the declared instance. The compiler plugin provides the earlier
rejection of variable classes on all targets where it is enabled.
The [experimental checker](status/StatusChecks.kt) also rejects known
non-singleton error types at compile time. The [bodyless response checker](../../../http-checker/src/BodilessChecks.kt)
is [adapted in the test copy](status/checker.py) to handle nested objects.
The JVM field representation changes. See [measurements](status/README.md)
for the allocation and timing effects.

## Empty successes

A fixed `.returns(Status.NoContent)` always encodes 204. In the success test,
`{ Status.Conflict }` also compiled there and still sent 204. For an explicit
acknowledgement, `case(Status.NoContent).transform({ Released }, {})` gives
a result type of `Released`. The compiler fixture requires that value and
rejects the wrong status. Choosing this default for every empty success
would require every side-effecting handler to return a marker.
