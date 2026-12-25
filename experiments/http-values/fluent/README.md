# A path, an endpoint and an optional group

[Contract](Api.kt) · [DSL](Dsl.kt) · [Composing security and errors](Composition.md) · [Path changes](paths.patch) · [Generated client processor](ClientProcessor.kt) · [Tests](DslTest.kt)

```kotlin
class Holds(private val root: String) : Group() {
    val confirm by Endpoint
        .post { root / int("key") / "confirm" }
        .parameters { key -> Parts.Pair(key, json<Order>()) }
        .errors(conflict)
        .returns(ticket)

    val lookup by Endpoint.get { root / int("key") }.returns(ticket)
}

object Office : Group() {
    val holds by Holds("v1/holds")
    val available by Endpoint.get { "available" }.returns(ok(json<Int>()))
}
```

The two inputs to `confirm` are an integer in the path and an order in the body.
The property has type `Endpoint<Pair<Int, Order>, Refusal, Ticket>`. Both handlers and
clients use the same pair. The existing `Parts.Pair` combines their codecs.
Literal paths accept either `get("health")` or `get { "health" }`. Both describe
the path and leave the operation ID alone. For a reusable path pass
the constructed value directly, as in `Endpoint.get(path)`. The overloaded builders
use Kotlin's lambda return type resolution to distinguish a string from a captured path.
The experiment exposes GET and POST, plus `Endpoint.request(method, path)` for other verbs.

A reusable base can also own authentication and shared failures.
See [the full example](Composition.md) for what the handler and the client each see.

```kotlin
val authenticated = Endpoint.secured(bearer).errors(unauthorized)
val lookup by authenticated.get { "staff/holds" / int("key") }.returns(ticket)
```

## Binding the client

```kotlin
val office = Office.client(http)
val confirm = office.holds.confirm
val ticket = confirm(7 to Order(2)) // inside a Raise<Refusal> scope

val other = Holds("v2/reservations").client(http)
val reservation = other.lookup(7)
```

When `Raise` is a context parameter, import the existing `http.invoke` operator
(`http.*` includes it). It supplies the receiver of the bound function.

```kotlin
context(_: Raise<Refusal>)
suspend fun buy(http: HttpClient): Ticket =
    Office.client(http).holds.confirm(7 to Order(2))
```

The processor writes only the bindings. In particular the parent binds the actual
child instance, including its root. The generated classes amount to the following.

```kotlin
class OfficeClient internal constructor(api: Office, http: HttpClient) {
    val holds = api.holds.client(http)
    val available = api.available.client(http)
}

class HoldsClient internal constructor(api: Holds, http: HttpClient) {
    val confirm = api.confirm.client(http)
    val lookup = api.lookup.client(http)
}

fun Office.client(http: HttpClient) = OfficeClient(this, http)
fun Holds.client(http: HttpClient) = HoldsClient(this, http)
```

Kotlin resolves each `.client(http)`. The processor needs no knowledge of the input,
body, success or error types. The server continues to use `Office.holds.confirm.server { … }`.
Direct endpoint bindings and the entire contract compile with KSP disabled.

The prototype targets public top-level classes and objects extending `Group` or `AuthenticatedGroup<A>` directly,
with nested groups in the same package and a separate consumer module. It assumes
each public delegated property is an endpoint or a child group. A public `by lazy`
helper would also be selected. Secured operations reuse the
[credential-aware binding](../../app-observation/modules/http/src/SecuredBinding.kt).
`Given` operations still need a separate binding rule. No change to the production
processor or FIR checker is included.

An `AuthenticatedGroup<A>` also gets a [session](Composition.md#handling-access-once)
that handles a shared access failure across a workflow. See [rich errors and
Raise](rich/README.md) for a JVM adapter compiled separately with Kotlin 2.5.20.

## What delegation means

```kotlin
val unnamed = Endpoint.get()
val index by Endpoint.get()
val health by Endpoint.get("health").id("ping").returns(ok(text()))
```

For these examples a bare `get()` means GET on the root with an empty 200 response.
That default is a choice to review. Paths with a response description use `.returns`.

| Declaration | Endpoint metadata | OpenAPI |
|---|---|---|
| `unnamed` | No explicit ID | The existing writer derives one from method and path |
| `index` | `index` | `index` |
| `health` | `ping` | `ping` |
| `Office.holds.confirm` | `confirm` | `confirm` |

A group also collects delegated operations in declaration order. Use
`openApi(info, Office.operations)`. A plain `=` inside a group opts out of both
collection and generated bindings. An explicit `.id(…)` wins over
the property name. This matters when renaming Kotlin properties or including
two versions in one document. The existing OpenAPI writer rejects duplicate IDs
at run time when building the document. The duplicate test mounts two instances
of `Holds` under different roots and checks this diagnostic.

## Why keep two types for a path?

```kotlin
val path = Path { "v1" / string("venue") / int("key") }
val lookup = Endpoint.get(path).returns(ticket)
val update = Endpoint.post(path)
    .parameters { venue, key -> Parts.Triple(venue, key, text()) }
    .returns(noContent())
```

The inferred path is `Path2<String, Int>`. Its two properties relevant to callers are
the default input `Pair<String, Int>` and the signature of a lambda accepting two parts.
One capture transformed to a pair would have the same default input and a different
lambda signature. The [experiment](paths.patch) keeps both pieces of information.

```kotlin
sealed class Captures<in F, T> // F is the parameter lambda and T is the default input
typealias Path<A> = Captures<*, A>
typealias PathDSL = Captures.Companion
```

`Path { … }` returns the concrete subtype. `val typed: Path<Pair<String, Int>> = path`
is useful for passing a path to code that only needs the result type. It deliberately
hides the arity, so `Endpoint.get(typed).returns(ticket)` compiles and a two-argument
`.parameters` lambda on that widened value fails to compile. Keep the inferred type
or use `Path2<String, Int>` where the arity matters.

Zero captures give `Unit`, one gives its value, two give a pair and three a triple.
For four through nine this experiment uses the existing Arrow tuple codecs. A custom
parameter block bypasses construction of that default input. A missing capture is
still checked at run time when the endpoint is built.

## Construction and cost

Storing a `PathDSL.() -> P` stores a function. The tests count evaluations.
Two endpoints sharing `Path(build)` use the same path instance and evaluate the
block once. Two endpoints taking the stored builder directly evaluate it twice.
Encoding requests adds no evaluations. In the JVM bytecode for `Holds`, the inline
path block becomes direct calls to `int` and the path operators. The parameter block
is a separate lambda. Execution time was not measured.

The existing path object stores segments and prepared matching data. A wrapper
around it would still require that object. The prototype keeps this representation.
A separate optimization to measure would be preparing matching data only for the
final path instead of every intermediate slash expression.

## Reproduce

Run `python3 experiments/http-values/fluent/run.py`. It patches a temporary copy,
compiles the API without KSP alongside the existing JVM path tests, and tests a
generated client against an in-memory server on JVM, Wasm/JS and macOS Arm64.
The JVM build also checks that Kotlin rejects each marked line in [Wrong.kt](Wrong.kt).
