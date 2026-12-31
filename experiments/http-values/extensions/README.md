# Extending a published error model

[Downstream API](Renewals.kt) · [Two-output binding](Split.kt) · [Generic model](Planned.kt) · [Runtime checks](RenewalsTest.kt) · [Rejected calls](Wrong.kt)

The [orders API](../outputs/Orders.kt) publishes `Output<Shared>` for 404
and 429. A separately compiled module adds renewal and transfer. They both
add 409 with different meanings. The original error model has no dependency
on either feature.

The three renewal implementations use the same credentials, paths of the
same shape and the same response status, headers and body. OpenAPI describes
the same response status set for each. The differences are in the Kotlin
types and the points at which the application translates errors.

| Choice | Business errors required by the client | Where the conversion lives |
| --- | --- | --- |
| Two outputs | `Raise<Shared>`, `Raise<TooLate>` | Optional, at a workflow boundary |
| Downstream sealed type | `Raise<RenewalFailure>` | Wrap the imported family at each boundary into the local type |
| Generic upstream family | `Raise<HoldFailure<TooLate>>` | Wrap each local reason in `Rejected` |

Every client also requires `Raise<Unauthorized>`. Only the first two
choices work with the existing orders model unchanged.

## Keep the outputs independent

```kotlin
val tooLate = case(Status.Conflict).transform({ TooLate }, {})

val renew by authenticated.post { "holds" / int("key") / "renew" }
    .errors(shared, tooLate)
    .returns(issued)
```

The two-argument overload supplies both contexts to the handler. With
`arrow.core.raise.context.raise` imported, this works directly.

```kotlin
Renewals.split.server(customers) { _, key ->
    val hold = findHold(key)
    if (key == 2) raise(TooLate)
    hold
}
```

The client can chain both requests. Existing `findHold` and `lookup`
keep their `Raise<Shared>` requirement.

```kotlin
context(_: Raise<Unauthorized>, _: Raise<Shared>, _: Raise<TooLate>)
suspend fun extend(orders: OrdersClient, renewals: RenewalsClient, key: Int): Ticket =
    renewals.split(orders.lookup(key).key)
```

A transfer adds `Raise<Locked>` and reuses the same `Raise<Shared>`.
There is only one matching handler for lookup in this workflow. The
[previous design](../outputs/README.md) had two matching sibling handlers.
The cost here is an extra context for each independent reason the caller
propagates. The tests show how nested recovery becomes verbose.

## Name the combined failure downstream

```kotlin
@Cases sealed interface RenewalFailure
data class Lookup(val reason: Shared) : RenewalFailure
data object TooLate : RenewalFailure

val renewal = Cases.RenewalFailure(
    lookup = shared.transform(::Lookup, Lookup::reason),
    tooLate = case(Status.Conflict),
)
```

The client requires one business context. Translating an imported function
takes `withError(::Lookup) { findHold(key) }`. Handlers and consumers can
exhaustively match `Lookup` and `TooLate`. The test exercises the generated
constructor from the consuming module. The feature itself uses the
handwritten equivalent because the experimental KMP build exposes
generated constructors to downstream modules.

These approaches can coexist. For example, keep the two-output endpoint
and translate both lookup and renewal once at the workflow boundary.

```kotlin
context(_: Raise<Unauthorized>, errors: Raise<RenewalFailure>)
suspend fun submit(orders: OrdersClient, renewals: RenewalsClient, key: Int): Ticket =
    errors.withError(::Lookup) { extend(orders, renewals, key) }
```

Here `Raise<RenewalFailure>` also handles `TooLate` by contravariance.

## Plan for extension in the original model

The independent [generic alternative](Planned.kt) starts with
`Common : HoldFailure<Nothing>` and `Rejected<E> : HoldFailure<E>` where
`HoldFailure` is covariant. The upstream module can ship
`common.including(local)` once. The endpoint declares
`.errors(common.including(tooLate))`. The handler can call a function
requiring `Raise<Common>` directly, and writes `raise(Rejected(TooLate))`
for the local error. This requires an up-front design decision by the
owner of the shared model.

## An inference trap

With outer `Raise<Unauthorized>` and `Raise<Shared>` in scope, return types
change **which handler receives a failure**.

```kotlin
context(_: Raise<Unauthorized>, _: Raise<Shared>)
suspend fun inferred(client: RenewalsClient, key: Int) =
    either { client.split(key) }

context(_: Raise<Unauthorized>, _: Raise<Shared>)
suspend fun localOnly(client: RenewalsClient, key: Int): Either<TooLate, Ticket> =
    either { client.split(key) }
```

In the first function Kotlin infers `Either<Any, Ticket>`. The inner receiver
can handle all three failures. A 404 returns `Left(Missing(0))` from the
inner block. The second version passes that same failure to the outer
shared handler. The test checks the actual nested results. This risk
also applies to two unrelated contexts such as authentication and one
business error. Use an explicit result type or a typed `recover` lambda
when selectively handling a failure.

## Boundaries

The prototype covers whole-response, authenticated endpoints with one
input. The generated group processor stays unchanged. The two-output
adapter uses a tagged `Either` internally, on top of the existing bearer
adapter. It keeps both tags out of the endpoint's HTTP representation.
Overlapping status codes within a single endpoint are rejected. Kotlin
selects contexts by type, so two sources of the same Kotlin error type
would need distinct domain types to be handled independently.

Run `python3 experiments/http-values/extensions/run.py` from the checkout.
The script uses the [outputs experiment](../outputs/run.py) in a temporary
project. The separate `renewals` module depends on `api`, which depends on
`failures`. The additional generic example is an independent fixture in
`api`. The production library and the original orders sources stay untouched.
