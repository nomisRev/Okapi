# HTTP as a value

The [next experiment](fluent/README.md) combines fluent endpoints, delegated
operation IDs and generated clients for nested groups. The [Raise experiment](raise/README.md)
uses the same operations with independent access and business errors. The
[typed checks experiment](middleware/README.md) adds quota and opening-hours
checks between authentication and input decoding. The [output composition
experiment](outputs/README.md) reuses named error families with the existing
`.errors(...)` DSL and two Raise contexts.

[Extending a published error model](extensions/README.md) compares three ways
to add failures from a downstream module, including a Kotlin inference trap. The
[selective recovery comparison](inference/README.md) tests that trap against
typed recovery, explicit forwarding and a compiler warning.

**Start with a Kotlin object for a fixed API and a class for a reusable group.**
Keep each member an ordinary `Endpoint<I, E, O>`. Whether to collect the members
and how to spell a single endpoint are independent choices.

[Five runnable contracts](Contracts.kt) · [Client and server checks](ValuesTest.kt) ·
[Source comparison across 16 frameworks and libraries](Research.md)

All five use the [box office model](../app-observation/modules/box-office-api/src/Api.kt)
and the [method overloads](../app-observation/modules/http/src/Api.kt).
Both operations return a ticket or a typed refusal. These two values are shared.

```kotlin
private val conflict = case(Status.Conflict, json<Refusal>())
private val ticket = ok(json<Ticket>())
```

## 1. A fixed namespace

```kotlin
object BoxOffice {
    object Holds {
        private const val root = "v1/holds"
        val reserve = POST(root, ticket, conflict) { json<Order>() }
        val confirm = POST(root / Path.int("key") / "confirm", ticket, conflict)
    }
}
```

`BoxOffice.Holds.confirm` is an `Endpoint<Int, Refusal, Ticket>`. Moving it between objects
changes the Kotlin name. The wire path is still visible in the declaration. You can
import `Holds` directly. An object needs no framework base class or marker.

## 2. A group you can construct

```kotlin
class Holds(root: String) {
    val reserve = POST(root, ticket, conflict) { json<Order>() }
    val confirm = POST(root / Path.int("key") / "confirm", ticket, conflict)
    val operations: List<Operation> = [reserve, confirm]
}

object OfficeV1 {
    val holds = Holds("v1/holds")
}
```

This is my pick for the box office. A second instance can use `"v2/bookings"`.
The root is fixed when you take a reference to a member. No later mounting step can
leave that reference pointing to an old path. Omit the list unless you want to
enumerate the group. An explicit list makes a public subset easy and can drift.

You can bind either side independently, without a generated client.

```kotlin
val holds = OfficeV1.holds
val route = holds.reserve.server { order -> store.reserve(order) }
val reserve = holds.reserve.client(http)
```

**What happens under `/venues/{venue}`?** A captured parent changes the contract.
Passing the path as a value makes that change visible at compile time.

```kotlin
class VenueHolds(root: Path1<String>) {
    val reserve = POST(root, ticket, conflict) { venue -> Parts.Pair(venue, json<Order>()) }
    val confirm = POST(root / Path.int("key") / "confirm", ticket, conflict)
}

val holds = VenueHolds("venues" / Path.string("venue") / "holds")
val confirm: Endpoint<Pair<String, Int>, Refusal, Ticket> = holds.confirm
```

The pair keeps this example short. A named input is preferable when two IDs have
the same type. This is also why a group-wide string prefix would be too limited.

## 3. A fluent declaration

```kotlin
val reserve = POST(root)
    .input { json<Order>() }
    .errors(conflict)
    .returns(ticket)

val confirm = POST(root / Path.int("key") / "confirm")
    .errors(conflict)
    .returns(ticket)

val available = GET("v1/available").returns(ok(json<Int>()))
```

[The stages](Fluent.kt) accept input first, optional errors second, then success.
The final call always returns an ordinary endpoint. A captured path supplies its
default input. An explicit input lambda can combine the capture with a body.
This reads in request order at the cost of a new intermediate type that carries the
input lambda signature. The sketch covers literal paths and paths with a default
capture input. Larger paths requiring an explicit input still need the existing DSL.

## 4. A discoverable group

```kotlin
class ListedHolds(root: String) : Group() {
    val reserve by POST(root, ticket, conflict) { json<Order>() }
    val confirm by POST(root / Path.int("key") / "confirm", ticket, conflict)
}

object Catalogue : Group() {
    val holds by ListedHolds("v1/holds")
}
```

[The delegate](Group.kt) records the property name and the operation in the owning
instance. `Catalogue.holds.confirm` retains its precise type. Iterating
`Catalogue.operations` also finds it under `"holds.confirm"`. The runnable version
includes a secured operation. Discovery needs neither reflection over members nor KSP.

The price is construction-time registration. A plain `=` silently opts out. Child entries
are copied on inclusion. This sketch assumes a tree and does no collision checking.
A rename affects local keys. Use `.documented(id = …)` for a stable external ID.
I would add this only if enumerating the declared contract independently of installed
routes is a common need.

## 5. A reusable resource

```kotlin
object Bookings {
    private val holds = Resource("v1/holds", ticket, conflict)
    val reserve = holds.post { json<Order>() }
    val confirm = holds.post(Path.int("key") / "confirm")
}
```

This removes the most repetition when the responses genuinely match. It also
makes a deviation, such as a different success status for reservation, harder to see.
The sketch implements only the two `post` shapes shown. I would keep this local to a
feature until we know which operations benefit from shared responses.

## What the checks cover

Run `python3 experiments/http-values/run.py` from the repository root.
The runner creates a temporary Kotlin project, exposes the existing private endpoint
factory internally in that copy for the fluent stages, and tests JVM, Wasm/JS and
macOS Arm64. No production module or compiler plugin changes are required.

The same server receives requests from all five declarations. The tests check URLs,
decoded tickets and typed refusals, distinct roots, typed parent captures, identity
in the catalogue and inference for fluent declarations. They exercise the ordinary
HTTP client. The earlier [generated client experiment](../app-observation/README.md#from-endpoints-to-clients)
only handles top-level objects whose public values are operations. The
[new generator](fluent/ClientProcessor.kt) also binds group instances.
