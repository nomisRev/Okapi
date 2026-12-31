# Two typed failures, one call

[Contract](Api.kt) · [Bindings](SecuredDsl.kt) · [Generated clients](ClientProcessor.kt) · [Tests](CompositionTest.kt) · [Rejected calls](Wrong.kt)

A lookup needs a valid bearer token. A confirmation can also discover that the
hold expired. Binding the [fluent contract](../fluent/Composition.md) to an HTTP
client produces ordinary Kotlin functions with these types.

```kotlin
val lookup: suspend context(Raise<Unauthorized>) (Int) -> Ticket
val confirm: suspend context(Raise<Unauthorized>, Raise<Refusal>) (Pair<Int, Order>) -> Ticket
```

The functions receive the error handlers when called. A client may outlive
any individual call to `either` or `recover`. The client still asks for the
credential on every request.

## Start with an ordinary group

`Desk` is a `Group` with the same two operations as `Staff`. The generator
binds each operation with `.client(http)`. Kotlin infers the function types.
The same bindings work directly on individual endpoints without KSP.

```kotlin
context(_: Raise<Unauthorized>, _: Raise<Refusal>)
suspend fun DeskClient.book(seats: Int): Ticket {
    val held = lookup(7)
    return confirm(held.key to Order(seats))
}
```

Handle access once at the boundary of the workflow. The remaining error is
exactly `Refusal`. The explicit result type also guides Kotlin's inference
through the nested builders.

```kotlin
suspend fun submit(client: DeskClient): Either<Refusal, String> = either {
    recover({
        client.book(1)
        "confirmed"
    }) { _: Unauthorized -> "login" }
}
```

When the application already has a suitable sealed error hierarchy, Arrow's
`withError` can translate the access error once. Here `SignInRequired` and
`Refusal` implement `BookingFailure`. `Unauthorized` is independent of it.

```kotlin
context(errors: Raise<BookingFailure>)
suspend fun checkout(client: DeskClient, seats: Int): Ticket =
    errors.withError({ _: Unauthorized -> SignInRequired }) { client.book(seats) }
```

## Alternatively, translate when binding

If many workflows use the same translation, `Staff : AuthenticatedGroup<Unauthorized>()`
lets the generator offer an optional second argument. It stores a plain value
conversion. Returning `SignInRequired` is sufficient. There is no need to capture
a live `Raise` in the mapper.

```kotlin
val staff = Staff.client(http) { SignInRequired }

context(_: Raise<BookingFailure>)
suspend fun reserve(client: StaffClient<SignInRequired>, seats: Int): Ticket {
    val held = client.lookup(7)
    return client.confirm(held.key to Order(seats))
}
```

`Raise` is contravariant. One `Raise<BookingFailure>` satisfies both required
contexts. `either { staff.confirm(7 to Order(2)) }` infers
`Either<BookingFailure, Ticket>` here. `Staff.client(http)` preserves the
original access type and can be used with separate contexts like `Desk.client(http)`.

## What to watch for

- With unrelated errors, `either { Desk.client(http).confirm(7 to Order(2)) }`
  infers `Either<Any, Ticket>` on Kotlin 2.5.0. The compiler rejects assigning it
  to `Either<BookingFailure, Ticket>`. Use explicit contexts, handle one source,
  or supply the mapping above when an exhaustive result matters.
- Contexts are selected by type. When both codecs produce `String`, both can
  resolve to the same handler. The tests map the access string to `Unauthorized`
  at binding and leave the operation string intact. Overlapping HTTP statuses
  are rejected when constructing the endpoint.
- A lookup has `Nothing` as its local error. Both available contexts could
  satisfy `Raise<Nothing>`, so the binding drops that parameter. The server
  handler still has `Raise<Nothing>`. Only the verifier can raise `Unauthorized`.
- The existing HTTP interpreter has one error slot. Internally the adapter
  uses `Either<A, E>` there and dispatches to the appropriate context at the
  client boundary. This still allocates a tag on failure. The HTTP status,
  body, challenge and OpenAPI cases stay unchanged.
- This experiment covers whole responses with one input, including explicit
  `Unit`, and required bearer credentials. The optional group mapper targets
  flat groups with a single named access type. Streaming and other security
  schemes need their own checks. The production library and generator are unchanged.

Run `python3 experiments/http-values/raise/run.py` from the repository root.
It compiles the contract without generation first, then exercises the generated
client on JVM, Wasm/JS and macOS Arm64 and checks compiler diagnostics on JVM.
