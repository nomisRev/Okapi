# Composing authentication and operation errors

A ticket lookup can fail authentication. Confirming a hold can also fail because
the hold expired. Both endpoints need the same bearer scheme, challenge and 401
codec. Only one should promise to decode a 409.

The [contract](Api.kt) defines the common part once.

```kotlin
data object Unauthorized
val bearer = Security.bearer()
val unauthorized = case(Status.Unauthorized).transform({ Unauthorized }, { })
val authenticated = Endpoint.secured(bearer).errors(unauthorized)

object Staff : AuthenticatedGroup<Unauthorized>() {
    val confirm by authenticated
        .post { "staff/holds" / int("key") / "confirm" }
        .parameters { key -> Parts.Pair(key, json<Order>()) }
        .errors(conflict)
        .returns(ticket)

    val lookup by authenticated
        .get { "staff/holds" / int("key") }
        .returns(ticket)
}
```

`authenticated` is an immutable value. The same methods build an ordinary
request from `Endpoint` and an authenticated one from `authenticated`.
`.returns` chooses the final type. No registration order is involved.
An intermediate request can also be reused. Give the resulting operations
distinct routes if you intend to serve both in one application.

## What each side sees

| Operation | Authentication raises | Handler can raise | Client sees |
|---|---|---|---|
| `Staff.lookup` | `Unauthorized` | `Unauthorized` through the existing secured handler | `Unauthorized` |
| `Staff.confirm` | `Unauthorized` | `Refusal` | `SecuredError<Unauthorized, Refusal>` |

The second row uses a [server overload](SecuredDsl.kt) that adapts the verifier
and handler independently. The [checks](CompositionTest.kt) use the ordinary
authentication implementation. The demo verifier accepts a single test value.

```kotlin
val staff = Authentication(bearer, unauthenticated = { Unauthorized }) { token ->
    if (token != "valid") raise(Unauthorized)
    "clerk"
}

val route = Staff.confirm.server(staff) { user, [key, order] ->
    if (order.seats < 1) raise(Refusal.Expired)
    Ticket(key)
}
```

The client must be able to handle either source. Both errors keep their
original status and body. There is no extra discriminator in the HTTP response.

```kotlin
val client = Staff.client(http.with(bearer) { token() })
val result = recover({
    client.confirm(7 to Order(2))
}) { failure: SecuredError<Unauthorized, Refusal> ->
    when (failure) {
        is SecuredError.Access -> signInAgain(failure.error)
        is SecuredError.Operation -> explain(failure.error)
    }
}
```

Here `token`, `signInAgain` and `explain` stand for application code. A client
without a configured credential fails locally using the ordinary secured call
path. An invalid credential sent to this server produces a typed access error.
The group client gets its binding from KSP and uses the configured credential
on each call.

## Handling access once

The low-level client preserves both sources of failure for callers that need
them. The [generated session](ClientProcessor.kt) gives a workflow another option.
The [booking example](SessionTest.kt) defines an application-owned sealed
`BookingFailure` with `SignInRequired` and `Refusal` as its two alternatives.

```kotlin
context(_: Raise<BookingFailure>)
suspend fun book(client: StaffClient, seats: Int): Ticket =
    client.session(onAccess = { raise(SignInRequired) }) { staff ->
        val held = staff.lookup(7)
        staff.confirm(held.key to Order(seats))
    }
```

The callback can also return a fallback of the workflow's result type. It runs
once and ends the workflow, even if the second call loses access. There is no
implicit retry. Inside the block, `lookup` is a suspending function from `Int`
to `Ticket`. Only `confirm` needs `Raise<Refusal>`. The original server split
and HTTP representations stay the same.

The [session bindings](Session.kt) use the credential-aware client. They capture a
scoped `Raise`, so do not retain the session or its functions after the block.
Kotlin does not enforce that lifetime. The prototype covers a flat group of
whole-response operations with one input each and a single named, non-generic
access error. KSP reads that type from `AuthenticatedGroup<A>`. Scoped access
handling is optional. Ordinary groups continue to use `Group`.

The [rich-error comparison](rich/README.md) tries a flat union at this same boundary.

## Why this shape?

I read the implementations directly in the [reference checkouts](../../../research-frameworks/README.md).

- [Effect's error type](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http-api/HttpApiEndpoint.ts#L582-L603)
  forms a TypeScript union from the endpoint and middleware errors. Its
  [schema collection](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/http-api/HttpApiEndpoint.ts#L418-L430)
  also includes both at runtime.
- [Tapir's error variants](https://github.com/softwaremill/tapir/blob/fea785d5fc5a67e98091bb57b8621d8e755cc9be/core/src/main/scala/sttp/tapir/Endpoint.scala#L179-L208)
  widen to a common supertype and dispatch on the value to encode it. Its
  default matcher requires runtime type information.

If the application already has a single exhaustive error type and codec shared
by all its endpoints, put that output on the base and omit the second
`.errors`. That keeps one client error type. It also means every endpoint
declares every case in the shared output.

For two independent outputs this experiment uses a sealed sum. Kotlin can
distinguish the sources even when both codecs produce the same Kotlin type.
The trade-off is an extra object on a failure and an extra branch at the
client. Supporting arbitrary chains by nesting more sums would make handling
failures progressively harder. The DSL currently permits one shared security
output and one local output.

## Checks and boundaries

- [Compiler checks](Wrong.kt) cover losing either branch, raising the wrong
  failure in the handler and ignoring the remaining error inside a session.
- At runtime, constructing the endpoint rejects overlapping error statuses or
  two policies for malformed requests. Either would be ambiguous to interpret.
- [OpenAPI](../../../http-openapi/src/Content.kt) also describes automatic
  transport responses. The lookup lists 200, 400 and 401. Confirmation adds
  409, 413 and 415. Only 401 and 409 are declared typed errors for confirmation.
- The prototype covers required bearer credentials. The adapter depends on
  the internal verifier representation in the disposable HTTP copy. Before
  making it public, move error mapping into the authentication implementation
  and check scoped security, step-up and credential-bound tokens independently.
