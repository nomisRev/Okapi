# Which middleware belongs in the contract?

[Endpoints](Sales.kt) · [Binding](Checks.kt) · [End-to-end tests](CheckTest.kt) · [Compiler checks](Wrong.kt)

A quota can reject a request with HTTP 429 and a typed `Retry-After` header.
A closed sale can reject a confirmation with 503. A customer should still
be able to look up a hold when the sale is closed.

| Operation | Authentication | Checks | Handler |
| --- | --- | --- | --- |
| Lookup | `Unauthorized` (401) | `Limited` (429) | `Nothing` |
| Confirm | `Unauthorized` (401) | `Admission` covering `Limited` (429) and `Closed` (503) | `Refusal` (409) |

## Contract

```kotlin
val quota = case(Status.TooManyRequests, Header.int("Retry-After"))
    .transform(::Limited, Limited::retryAfter)

val sales = authenticated.check(admission)

object Sales : Group() {
    val lookup by authenticated.check(quota)
        .get { "sales" / int("key") }
        .returns(issued)

    val confirm by sales
        .post { "sales" / int("key") / "confirm" }
        .parameters { key -> Parts.Pair(key, json<Order>()) }
        .errors(case(Status.Conflict, json<Refusal>()))
        .returns(issued)
}
```

`admission` is an ordinary `Output<Admission>`. This example defines its two
cases by hand because the experimental processor generates only clients.
An endpoint with a single check can use the case directly, as lookup does.
An overlapping status is rejected when building the endpoint.

## Server

```kotlin
typealias Check<P, M> = suspend Raise<M>.(P) -> Unit

val hours: Check<User, Closed> = {
    if (!salesOpen()) raise(Closed)
}

val limit: Check<User, Limited> = { user ->
    if (!quotaAvailable(user)) raise(Limited(30))
}

val readers = users.check(limit)
val buyers = users.check(hours, limit)

val routes = routes(
    Sales.lookup.server(readers) { user, key -> store.lookup(user, key) },
    Sales.confirm.server(buyers) { user, [key, order] ->
        store.confirm(user, key, order)
    },
)
```

Authentication runs first. The checks run in order, and the first rejection
ends the request. Input decoding starts only after all checks pass. The check has no
`next` function, so it cannot invoke the handler twice. Checks here need
only the principal. Rules that depend on the decoded order belong after
decoding, for instance in `store.confirm`.

The type of the check restricts the failures it can raise. A checked endpoint
requires at least one check. The compiler rejects installing `hours` on
lookup. It **accepts** installing only `limit` on confirmation, since every
`Limited` is an `Admission`. A response declaration describes possible
results. It cannot prove a particular implementation ran. When both checks
are mandatory, bind them together in the server's route factory and test
the order there.

Existing functions that take a `Raise` context compose directly in a check.
For example, if `hours(user)` needs `Raise<Closed>` and `limit(user)` needs
`Raise<Limited>`, this is sufficient.

```kotlin
val purchasing: Check<User, Admission> = { user ->
    hours(user)
    limit(user)
}
val buyers = users.check(purchasing)
```

A JVM compiler probe accepted this form. Passing `::hours` and `::limit`
directly to `users.check` required the corresponding contexts at the point
where the references were created.

## Client

The [ordinary group processor](../raise/ClientProcessor.kt) is unchanged.
Kotlin infers a two-context lookup and a three-context confirmation.

```kotlin
context(_: Raise<Unauthorized>, _: Raise<Admission>, _: Raise<Refusal>)
suspend fun SalesClient.book(seats: Int): Ticket {
    val held = lookup(7)
    return confirm(held.key to Order(seats))
}
```

`Raise<Admission>` is sufficient for the narrower `Raise<Limited>` on lookup.
A caller can supply one application error context for the entire workflow.
Here `Admission`, `Refusal` and `SignInRequired` implement `BookingFailure`.

```kotlin
context(errors: Raise<BookingFailure>)
suspend fun checkout(client: SalesClient, seats: Int): Ticket =
    errors.withError({ _: Unauthorized -> SignInRequired }) { client.book(seats) }
```

A fourth context also works. The [control experiment](CheckTest.kt) explicitly
splits `Admission` into `Raise<Closed>` and `Raise<Limited>` with `recover`
and an exhaustive `when`. It can recover the closed case alone. Generating
that split for every check would make client signatures change whenever a
server adds another check, even when the response contract stays identical.
A bare `either { client.confirm(...) }` still infers `Any` for unrelated errors.

## Scope of the experiment

- Keep [wire middleware](../../../http/src/Middleware.kt) for logging,
  compression and other work around HTTP messages. It cannot see the
  authenticated principal. The example uses a dedicated hook immediately
  after authentication and scope checks, before reading the body.
- The [previous adapter](../raise/SecuredDsl.kt) has one error slot at the
  interpreter boundary. This experiment uses `Either<A, Either<M, E>>`
  internally. It adds allocation on failure. The generated API exposes
  only the individual contexts and uses the original HTTP codecs.
- The scratch build makes the existing secured route and two private
  adapter helpers visible inside the HTTP module. The test covers bearer
  authentication, whole responses and an in-memory client. It uses a fake
  quota and a Boolean for opening hours. No rate-limiting algorithm is included.

Run `python3 experiments/http-values/middleware/run.py` from the checkout.
The script checks the contract without KSP, exercises a generated client on
JVM, Wasm/JS and macOS Arm64 and checks the marked Kotlin errors on JVM.
